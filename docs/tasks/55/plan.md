# 파티 종료 후 후기 작성과 본인 공유 이미지용 정보 조회 계획

상태: 진행 중 · 갱신: 2026-12-29

## 진행 상황

- [x] 기존 `community`, `party`, `play` 모듈과 `08-review.yaml`, `ArchitectureTest` 구조 확인.
- [x] `ThemeReviews` 인터페이스에 `writeParty`, `frame`, `ReviewFrame`, `ReviewAlreadyExists`, `ReviewNotFinished` 추가.
- [x] `PostgresThemeReviews`에 파티 후기 작성(예약 버전·종료 조건 검증, `requestId` 멱등 재시도, 중복 작성 롤백)과 본인 공유 프레임 조회 구현.
- [x] `ReviewHttpModels`, `ReviewHttpApi`, `ReviewHttpContract`에 `writePartyReview`, `reviewFrame` 엔드포인트·오류 매핑·OpenAPI 계약 추가.
- [x] `docs/api/mobile/08-review.yaml`의 2개 오퍼레이션 `x-status: develop` 갱신.
- [x] `PartyReviewHttpTest` Testcontainers 통합 테스트 작성 및 `ThemeReviewHttpUnitTest` 대역 동기화.
- [x] 로컬 Docker(Testcontainers) 통합 테스트, `ktlintCheck`, `detektCheck`, `check_docs.py` 실행.
- [ ] 독립 리뷰 통과 및 Draft PR 생성.
- [ ] 원격 CI 확인.
