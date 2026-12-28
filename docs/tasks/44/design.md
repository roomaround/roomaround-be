# 파티 초대 링크 설계 (be-44)

## 범위

- `POST /api/v1/parties/{partyId}/invite-links` (`issueInviteLink`)
- `POST /api/v1/invite-links/preview` (`previewInvite`) — 게스트 접근 허용
- `POST /api/v1/invite-links/accept` (`joinWithLink`)

## 핵심 결정

1. **토큰 저장 및 로깅 보호**
   - `SecureRandom` 32바이트를 URL-safe Base64(no padding)로 인코딩한 원문을 발급 응답 `url`에만 포함한다.
   - DB(`V17__party_invite_link.sql`)에는 `SHA-256` 해시(`token_hash`)만 저장하며 원문은 저장하거나 로그에 남기지 않는다.
   - 기본 URL은 `roomaround.invitation.link-base-url` (기본값 `https://example.org/join`), 기본 유효기간은 `roomaround.invitation.link-ttl-days` (기본값 7일)과 파티 `expectedAt` 중 이른 시각으로 결정한다.

2. **게스트 미리보기 최소 노출과 호출 제한**
   - `ApiSecurity.kt`에서 `POST /api/v1/invite-links/preview`만 익명 접근을 허용한다.
   - 응답은 `name`, `expectedAt`, `vacancies`, `availability`만 포함한다. 참여자 명단, 방장 ID, 파티 ID, 소개, 조건은 노출하지 않는다.
   - `auth_quota` 테이블을 재사용해 회원 ID 또는 클라이언트 주소 해시 기준 분당 호출 한도를 제한한다(`InviteLinkPreviewQuota`).

3. **동시성, 멱등성과 거부 조건**
   - 수락 시 `PartyStore.lock(partyId)`로 파티 행(`FOR UPDATE`)을 잠가 마지막 자리 경쟁을 직렬화한다.
   - 이미 활성 참여자인 회원의 수락 재요청은 `PartyDetail`과 함께 `200`으로 멱등 응답한다.
   - 만료(`expires_at <= now` 또는 `expected_at <= now`), 해산(`disbanded_at`), 모집 종료(진행 중 투표·선정·예약 존재)는 `409 INVITE_EXPIRED`를 반환한다.
   - 정원 초과는 `409 PARTY_FULL`, 방장 또는 링크 발급자와의 차단 관계·비활성 계정은 `409 STATE_CONFLICT`를 반환한다.
   - 이전 이탈자(`left_at is not null`)는 모집 중·여석 있음·비차단 조건에서 `participant.left_at = null`로 재참여할 수 있다.

4. **모듈 경계**
   - `view` 모듈은 `com.roomaround.party.InviteLinks` 공개 인터페이스만 참조한다.
   - 미리보기 한도 검사는 `PostgresInviteLinks.preview` 내부에서 수행해 `party.internal` 참조를 방지한다.

## 후속 과제

- `dev` 프로필(Caddy 프록시 뒤, `forward-headers-strategy=none`)에서는 게스트 미리보기 호출 제한 키(`request.remoteAddr`)가 동일 프록시 IP로 묶일 수 있다. `ClientAddress` 공개 API 승격 등 별도 작업에서 신뢰 프록시 기준 IP 추출을 연동한다.
