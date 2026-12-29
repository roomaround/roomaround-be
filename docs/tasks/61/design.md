# 탈퇴 사전 확인과 계정 정리, 재가입 처리 설계

## 확정된 탈퇴 정책

1. **개인정보 파기·보존**
   - `member_account.auth_status`를 `WITHDRAWN`으로 전환하고 `email = null`, `avatar = null`, `nickname = 'withdrawn:<memberId>'`로 즉시 비식별화한다.
   - `preferred_region`, `preference`, `bookmark`, `notification`, `member_block`(양방향), `login_session`(전 기기 폐기), `refresh_token`(삭제), 미완료 `signup` 행을 즉시 정리한다.
   - `consent`와 `report`는 개인식별정보 없이 `member_id` UUID만 보존한다.
2. **작성 콘텐츠 (A안)**
   - 비공개 `play_record`와 `play_completion`은 즉시 삭제한다.
   - 공개 `post`, `review`, `post_comment` 행은 유지한다. `public_member_profile` 뷰가 `auth_status = 'ACTIVE'` 회원만 노출하므로 작성자 프로필은 자연 비노출되며, 테마 별점 통계는 활성 작성자 기준으로 재계산되고 댓글 흐름은 삭제 자리표시로 보존된다.
3. **재가입**
   - `social_identity` 연결을 삭제해 동일 소셜 계정으로 즉시 신규 재가입(새 `member_id` 발급, 과거 데이터 미복구)을 허용한다.
   - 비식별화된 닉네임(`withdrawn:<uuid>`)은 정상 닉네임 규칙과 충돌하지 않으며 기존 닉네임을 즉시 재사용할 수 있게 한다.
4. **소셜 외부 연결 해제**
   - Apple(iOS): 탈퇴 트랜잭션 안에서 `apple_grant`의 암호화 refresh token을 `apple_revocation`(`PENDING`)으로 이관하고 `apple_grant`를 삭제한다. 이로써 외부 해제가 지연되더라도 동일 Apple 계정의 즉시 재가입과 충돌하지 않는다.
   - 탈퇴 트랜잭션 커밋 후 `apple_revocation` 행을 원자적으로 `REVOKING` 선점(중복 호출 방지)하고 AES-GCM 복호화(AAD = `subject`) 및 동적 `client_secret`(ES256, `AppleClientSecret` 재사용)으로 `POST https://appleid.apple.com/auth/revoke`를 호출한다.
   - 성공 시 `REVOKED` 전환과 함께 `encrypted_token = null`로 파기한다. 실패 시 커밋된 탈퇴에 영향을 주지 않고 `FAILED`와 비민감 오류 코드만 기록해 재시도 가능 상태로 격리한다. 로그에 토큰·시크릿·식별자를 남기지 않는다.
   - Google·카카오: 서버가 외부 토큰을 보관하지 않으므로 `social_identity`와 서비스 세션만 폐기한다.
5. **파티 참여 정리**
   - 활성(미해산) 방장 파티가 존재하면 `GET /api/v1/members/me/withdrawal`은 상태 변경 없이 `requiresAction = true`와 `ownedParties`를 반환하고, `POST /api/v1/members/me/withdrawal`은 `409 OWNER_ACTION_REQUIRED`로 거절한다.
   - 일반 참여자 파티는 #41 파티 나가기 규칙(`PartyMembership.leave`)으로 자동 이탈하며, 대기 중 수신 초대는 만료되고 대기 중 방장 위임 제안은 취소되며 외부 예약(`booking`)은 유지된다.
   - `withdraw` 요청은 `confirmed == true`와 `requestId` UUID를 검증하고 `member_withdrawal(member_id, request_id)`로 멱등성을 보장한다.

## Flyway V19 스키마

`src/main/resources/db/migration/V19__member_withdrawal.sql`을 단독 추가하며 기존 V1~V18은 변경하지 않는다.

- `member_withdrawal`: 회원당 1건의 탈퇴 완료 및 `request_id` 멱등 키 기록.
- `apple_revocation`: Apple 외부 연결 해제 상태(`PENDING`, `REVOKING`, `REVOKED`, `FAILED`), 시도 횟수, 비민감 오류 코드, 재시도 인덱스.

## 모듈 경계

- `com.roomaround.member.MemberWithdrawal`: 계정 잠금, 멱등성 검사, 개인정보·세션·소셜 신원 정리 및 커밋 후 Apple `/auth/revoke` 선점·재시도 경계. 다른 도메인 모듈에 의존하지 않아 순환 의존이 없다.
- `com.roomaround.party.PartyMembership.leaveAllForWithdrawal`: 활성 파티 행 잠금 후 방장 파티 검사, 일반 참여 파티 자동 이탈, 수신 초대 만료, 대기 위임 취소.
- `com.roomaround.play.PlayRecords.deleteAllForMember`: 비공개 `play_record`와 `play_completion` 즉시 삭제.
- `com.roomaround.notification.Inbox.deleteAllForRecipient`: 수신 알림 즉시 삭제.
- `com.roomaround.view.PartyScreens.ownedActiveCards`: 활성 방장 파티 카드 목록을 상태 변경 없이 계산.
- `com.roomaround.view.internal.WithdrawalOrchestrator`·`WithdrawalHttpApi`·`WithdrawalHttpContract`: HTTP 계약과 도메인 간 탈퇴 흐름을 조율.
