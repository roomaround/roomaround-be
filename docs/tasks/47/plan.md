# 초대와 투표 알림 조회, 배지 및 읽음 처리 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `notification` 모듈, `V1`/`V4` 스키마, `10-notification.yaml`, `ArchitectureTest` 규칙 확인.
- [x] `Inbox` 인터페이스 확장 및 `PostgresInbox` 구현.
- [x] `NotificationHttpModels`, `NotificationHttpApi`, `NotificationHttpContract` 구현.
- [x] `docs/api/mobile/10-notification.yaml`의 `x-status` 및 예시 갱신.
- [x] 단위 테스트(`NotificationHttpUnitTest`)와 Testcontainers 통합 테스트(`NotificationHttpIntegrationTest`) 작성.
- [x] `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `NotificationHttpUnitTest` 실행.
- [x] 독립 리뷰 통과 및 초안 PR 생성.
- [ ] 원격 CI(Testcontainers 통합 테스트, 문서 검사) 확인.
