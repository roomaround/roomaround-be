# 신고 접수와 중복 방지 및 운영자 알림 실패 처리 설계

이슈: #56 · [명세](spec.md)

## 모듈 경계

- 기존 `community` 모듈이 `report` 테이블과 `Community.report(...)`를 소유하므로, 신규 공개 계약 `Reports`, `OperatorReportNotifier` 및 모델(`ReportTargetType`, `ReportSubmission`, `ReportReceipt`, `OperatorReportAlert`, `ReportNotificationOutcome`)을 `com.roomaround.community`에 둔다.
- HTTP 계층(`ReportHttpApi`, `ReportHttpModels`, `ReportHttpContract`)은 `com.roomaround.view.internal`에 둔다.
- `ApiSecurity`는 기본 `anyRequest().authenticated()`로 `/api/v1/reports`를 보호하므로 수정하지 않는다.

## 스키마 변경 (V18)

기존 `report` 테이블의 `id`, `reporter_id`, `post_id`, `member_id`, `reason` 컬럼과 호환성을 유지하면서 아래를 추가한다.

- `receipt_id uuid not null default gen_random_uuid()` (unique): 외부 응답용 영수증 UUID.
- `request_id uuid` (`unique (reporter_id, request_id)`): 요청 키 멱등성. PostgreSQL에서 `NULL`은 중복으로 보지 않으므로 레거시 `Community.report(...)` 삽입과 충돌하지 않는다.
- `comment_id bigint references post_comment(id)`, `party_id uuid references party(id)`: 댓글·파티 대상 확장.
- 기존 `report_check`를 `report_exactly_one_target`으로 교체해 4개 대상 컬럼 중 정확히 하나만 `NOT NULL`임을 보장한다.
- `(reporter_id, <target_column>) where <target_column> is not null and request_id is not null` 부분 고유 인덱스를 추가해 동시 요청을 포함한 동일 신고자의 중복 대상을 병합한다.
- `created_at`, `notification_status` (`PENDING`, `SENDING`, `SENT`, `FAILED`), `notification_attempts`, `notified_at` 컬럼과 재시도 조회 인덱스(`report_notification_pending`)를 추가한다.

## 통지 실패 격리와 중복 방지

- `PostgresReports`는 `TransactionTemplate`으로 신고 저장 트랜잭션을 먼저 커밋한 뒤, 신규 생성된 경우에만 `ReportNotificationDispatcher.dispatch(receiptId)`를 호출한다. 따라서 통지 실패가 신고 저장을 롤백하지 않는다.
- `ReportNotificationDispatcher`는 `notification_status in ('PENDING', 'FAILED')`인 행만 원자적으로 `SENDING`으로 선점하고 `notification_attempts`를 1 증가시킨 뒤, 트랜잭션 밖에서 `OperatorReportNotifier.notify(alert)`를 호출한다.
- `OperatorReportAlert`에는 `reportId`, `targetType`, `targetId`, `receivedAt`만 담아 신고자 식별 정보와 원문 사유 노출을 구조적으로 차단한다.
- 채널 미확정 상태의 기본 구현 `UnconfiguredOperatorReportNotifier`는 `DEFERRED`를 반환해 상태를 `PENDING`으로 유지한다.
- 예외 발생 시 `FAILED`로 기록하고 경고 로그에는 `reportId`와 예외 클래스명만 남긴다.
