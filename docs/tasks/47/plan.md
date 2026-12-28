# 초대와 투표 알림 조회, 배지 및 읽음 처리 계획

1. 기존 `notification` 모듈, `V1`/`V4` 스키마, `10-notification.yaml`, `ArchitectureTest` 규칙 확인 (완료)
2. `Inbox` 인터페이스 확장 및 `PostgresInbox` 구현 (완료)
3. `NotificationHttpModels`, `NotificationHttpApi`, `NotificationHttpContract` 구현 (완료)
4. `docs/api/mobile/10-notification.yaml`의 `x-status` 및 예시 갱신 (완료)
5. 단위 테스트(`NotificationHttpUnitTest`)와 Testcontainers 통합 테스트(`NotificationHttpIntegrationTest`) 작성 (완료)
6. `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `NotificationHttpUnitTest` 실행 (통과; Testcontainers 통합 테스트는 Docker/Colima 미기동으로 컴파일만 확인)
7. 독립 리뷰 요청 후 통과 시 Draft PR 생성 및 이슈 상태 동기화 (진행)
