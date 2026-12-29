# 홈 통합 조회 구현 계획 (#57)

상태: 진행 중 · 갱신: 2026-12-29

## 목표

- `GET /api/v1/home` (`home`)에서 개인별 파티 할 일, 상위 추천 최대 2건, 모집 중인 글, 미확인 알림 수를 한 번에 조회한다.
- 기존 `party`, `catalog`, `community`, `notification` 공개 읽기 계약을 재사용하고, 카드 수 증가에 따른 반복 DB 호출(N+1)과 과도한 응답 크기를 방지한다.

## 설계 결정

- 목록 상한: `parties` 20건, `recommendations` 2건, `recruitments` 10건.
- `ThemeDiscovery.cards(ids, viewer)` 배치 조회를 추가해 모집글 테마 카드를 단일 SQL과 단일 후기 집계 쿼리로 결합한다.
- `HomeHttpApi.home`에 `@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)`를 적용해 스냅샷 일관성을 유지한다.

## 진행

- [x] `ThemeDiscovery.cards` 배치 조회 인터페이스·구현 추가
- [x] `HomeHttpApi` 및 `HomeHttpContract` 구현
- [x] `docs/api/mobile/09-community.yaml`의 `/api/v1/home` 상태를 `develop`으로 갱신
- [x] 통합·단위 테스트 및 N+1 방지 검증 추가
- [x] `ktlintCheck`, `detektCheck`, `ArchitectureTest`, `check_docs.py` 통과
- [ ] Docker 기반 `HomeHttpTest` 실행 (로컬 Docker 미기동으로 CI에서 검증)
- [ ] 독립 리뷰 및 Draft PR 게시
