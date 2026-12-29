# 마이페이지 프로필과 활동 통계 조회 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `member`, `play`, `community`, `party`, `view` 공개 인터페이스와 `02-member.yaml`, `ArchitectureTest` 구조 확인.
- [x] `PlayRecords.summary(actor)` 및 `PlaySummary` 추가 (`PostgresPlayRecords` 단일 집계 쿼리).
- [x] `ThemeReviews.myReviewCount(actor)` 추가 (`PostgresThemeReviews` 삭제/미확정 제외 집계 쿼리).
- [x] `ThemeReviewHttpUnitTest` 대역에 `myReviewCount` 반영.
- [x] `MySummaryHttpApi`, `MySummaryHttpContract` 구현 (`GET /api/v1/members/me/summary`).
- [x] `docs/api/mobile/02-member.yaml` `x-status: develop` 갱신.
- [x] `MySummaryHttpTest` Testcontainers 통합 테스트 작성 및 실행.
- [x] `ktlintCheck`, `detektCheck`, `check_docs.py` 및 로컬 Docker 통합 테스트 통과.
- [ ] 독립 리뷰 통과 및 Draft PR 생성.
- [ ] 원격 CI 확인.
