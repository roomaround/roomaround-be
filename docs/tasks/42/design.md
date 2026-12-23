# 회원 차단과 해제 및 양방향 조회 경계

[도메인 결정](../15/design.md) · [모바일 차단 계약](../../api/mobile/11-moderation.yaml) · [모듈 경계](../../decisions/0001-modular-monolith.md)

## 이번 구현 범위

이슈 #42는 회원 간 차단 상태 저장, 멱등 등록·해제, 내 차단 목록 커서 조회와 다른 도메인 모듈이 사용할 양방향 차단 조회 인터페이스를 구현한다.

- 스키마: `V12__member_block.sql`에 `member_block(blocker_id, blocked_id, blocked_at)` 테이블을 추가한다. `(blocker_id, blocked_id)` 기본 키와 `blocker_id <> blocked_id` 제약으로 중복과 본인 차단을 DB 수준에서도 막는다.
- HTTP 경로:
  - `GET /api/v1/members/me/blocks`: 내가 차단한 활성 회원만 최근 차단 순(`blocked_at desc, blocked_id desc`) 서명 커서로 반환한다. 커서는 조회 회원(`viewer`)에 묶어 다른 사용자의 커서 재사용을 거절하고, 응답은 `Cache-Control: no-store`로 보호한다.
  - `PUT /api/v1/members/me/blocks/{memberId}`: 본인 차단은 `400 SELF_BLOCK`, 없거나 비활성(`PENDING`, `BLOCKED`, `WITHDRAWN`) 회원은 `404 NOT_FOUND`로 거절한다. 중복 차단은 기존 시각을 유지하며 `204`로 멱등 처리하고 상대방에게 알림을 보내지 않는다.
  - `DELETE /api/v1/members/me/blocks/{memberId}`: 이미 해제했거나 대상 회원이 없거나 탈퇴한 경우에도 남아 있는 차단 행을 정리하고 `204`로 멱등 처리한다.
- 공개 인터페이스: `com.roomaround.member.MemberBlocks`는 `block`, `unblock`, `blockedMembers`와 함께 양방향 조회(`isBlockedBetween`, `blockedRelations`, `blockedRelationsAmong`)를 제공한다. 다른 모듈에는 차단 방향이나 사유를 노출하지 않는다.

## 없는·비활성·탈퇴 회원 처리

공개 프로필 조회(`GET /api/v1/members/{memberId}`)와 같은 기준으로 없는 회원과 비활성(`PENDING`, `BLOCKED`, `WITHDRAWN`) 회원을 구별하지 않는다.

| 동작 | 대상 상태 | 결과 |
| --- | --- | --- |
| `PUT /members/me/blocks/{memberId}` | 없음·`PENDING`·`BLOCKED`·`WITHDRAWN` | `404 NOT_FOUND` |
| `GET /members/me/blocks` | 차단 후 `WITHDRAWN`·`BLOCKED` 전환 | 목록에서 제외(프로필 비노출) |
| `DELETE /members/me/blocks/{memberId}` | 없음·비활성·이미 해제됨 | 남아 있는 행 삭제 후 `204` 멱등 성공 |

## 도메인 결정 대조 및 후속 적용 범위

[도메인 결정](../15/design.md)과 대조해 각 경로의 적용 범위와 미결정 정책을 구분한다.

- **계정 정지(`member_account.auth_status = 'BLOCKED'`)와의 구분**: 도메인 결정의 "차단 시 세션 폐기"는 운영 정책에 의한 계정 정지에 해당한다. 사용자 간 차단(`member_block`)은 상대방 세션을 폐기하거나 알림을 발송하지 않는다.
- **초대(후속 이슈 #43)**: `party` 모듈은 이번 이슈에서 변경하지 않는다. #43에서 지명 초대 발송·수락 경로에 `MemberBlocks.isBlockedBetween`을 연결해 양방향 차단 관계를 검증한다.
- **게시글·댓글(후속 이슈 #52)**: 커뮤니티 목록·상세·댓글 조회 및 작성 경로에 `MemberBlocks.blockedRelations` 또는 `MemberBlocks.blockedRelationsAmong`을 연결해 양방향 차단 대상의 콘텐츠 노출과 상호작용을 제한한다.
- **이미 같은 파티에 있는 경우(미결정 정책)**: 도메인 결정에 기존 파티 참여 중 차단 시 자동 강퇴·이탈 또는 파티 내 화면 숨김 규칙이 확정되어 있지 않다. 이번 구현은 기존 파티 참여 상태를 자동으로 변경하지 않으며, 세부 파티 내 노출 정책은 별도 정책 확정 후 반영한다.
