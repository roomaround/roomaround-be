# 신고 접수와 중복 방지 및 운영자 알림 실패 처리 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `report` 테이블(V1), `Community`, `11-moderation.yaml`, `ArchitectureTest` 구조 확인.
- [x] Flyway `V18__report_receipts.sql` 작성.
- [x] `Reports`, `OperatorReportNotifier`, `PostgresReports`, `ReportNotificationDispatcher`, `UnconfiguredOperatorReportNotifier` 구현.
- [x] `ReportHttpModels`, `ReportHttpApi`, `ReportHttpContract` 구현.
- [x] `docs/api/mobile/11-moderation.yaml`의 `x-status` 갱신.
- [ ] 단위 테스트(`ReportHttpUnitTest`)와 Testcontainers 통합 테스트(`ReportHttpTest`) 작성.
- [ ] `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `ReportHttpUnitTest`, `check_docs.py` 실행.
- [ ] 독립 리뷰 통과 및 초안 PR 생성.
- [ ] 원격 CI(Testcontainers 통합 테스트, 문서 검사) 확인.
