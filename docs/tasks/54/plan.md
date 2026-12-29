# 공개 테마 후기 작성과 조회, 별점 변경 및 내 후기 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `community` 모듈, `PublicThemeReviews`, `ThemeDiscoveryContract`, `ApiSecurity`, `08-review.yaml`, `ArchitectureTest` 구조 확인.
- [x] `ThemeReviews` 인터페이스 및 `PostgresThemeReviews` 구현.
- [x] `ReviewHttpModels`, `ReviewHttpApi`, `ReviewHttpContract` 구현.
- [x] `ApiSecurity`에 게스트 허용 GET 2건(`/api/v1/themes/{themeId}/reviews`, `/api/v1/reviews/{postId}`) 추가.
- [x] `docs/api/mobile/08-review.yaml`의 구현 대상 5개 오퍼레이션 `x-status: develop` 갱신.
- [x] 단위 테스트(`ThemeReviewHttpUnitTest`)와 Testcontainers 통합 테스트(`ThemeReviewHttpTest`) 작성.
- [x] `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `ThemeReviewHttpUnitTest`, `check_docs.py` 실행.
- [ ] 독립 리뷰 통과 및 Draft PR 생성.
- [ ] 원격 CI(Testcontainers 통합 테스트, 문서 검사) 확인.
