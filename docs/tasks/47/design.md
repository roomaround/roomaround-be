# 초대와 투표 알림 조회, 배지 및 읽음 처리 설계

## Flyway 스키마 변경 생략 판단

기존 `notification` 테이블(V1, V4)에 다음 제약과 인덱스가 이미 존재한다.

- `notice_once` 유니크 인덱스: `(recipient_id, coalesce(invitation_id, round_id), kind)`
- `inbox_order` 인덱스: `(recipient_id, created_at desc)`
- `INVITED`는 참여자가 아닌 수신자(`recipient_id`)에게, `ACCEPTED`/`DECLINED`는 방장(`sender`)에게 발행된다.
- `VOTE_STARTED`는 `round_id`가 채워지고 `invitation_id`는 null이다.

따라서 한 수신자에게 `coalesce(invitation_id, round_id)`는 고유한 UUID 알림 식별자(`notificationId`)로 동작한다.
별도 `id` 컬럼을 추가하는 `V17` 마이그레이션 없이 기존 테이블과 `Inbox.read(actor, sourceId)` 계약을 그대로 보존할 수 있고,
V16 병합 전 환경에서 `DevSchema`의 연속 버전 검증에 충돌하지 않는다.

## 모듈 경계

- `com.roomaround.notification.Inbox`에 `NotificationEntry`, `NotificationCursorKey`, `listPage`, `unreadCount`, `markRead`를 추가한다.
- 기존 `list`, `read`, `readAll` 시그니처는 유지해 기존 테스트 및 내부 호출자와 호환된다.
- HTTP 계층은 `com.roomaround.notification.internal`의 `NotificationHttpApi`, `NotificationHttpModels`, `NotificationHttpContract`에 둔다(`ServiceNoticeApi`와 동일한 구조).
- `ApiSecurity`는 기본 `anyRequest().authenticated()` 정책으로 `/api/v1/notifications/**`를 보호하므로 수정하지 않는다.

## 오류 및 멱등성 처리

- `markRead`는 먼저 `read_at is null` 조건으로 `UPDATE`해 최초 읽음 시각을 유지한다.
- 갱신 행이 0건이면 본인 소유의 알림이 존재하는지 확인한다. 존재하면 이미 읽은 알림으로 간주해 `true`(`204`)를 반환하고, 없으면 `false`(`404 NOT_FOUND`)를 반환한다.
- 타인 알림 ID와 존재하지 않는 ID 모두 동일하게 `404 NOT_FOUND`를 반환해 정보 노출을 막는다.
