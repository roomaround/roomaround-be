# 파티 추천과 재추천, 회차 이력 및 후보 확정 계획

상태: 진행 중 · 갱신: 2026-12-22

## 완료 조건

- [명세](spec.md)의 4개 API 구현 및 정상·거부 응답 통합 테스트 통과
- `docs/api/mobile/06-recommendation.yaml` 4개 연산 `x-status: develop` 갱신 및 계약 일치 확인
- Flyway `V9__recommendation_request.sql` 추가 및 로컬 마이그레이션 검증 통과
- `./gradlew ktlintCheck detektCheck`, Docker 환경 `./gradlew build`, 문서 검사 통과
- 독립 리뷰(`@reviewer`) 승인 후 `feat/be-45` 초안 PR 생성

## 진행 상황

- [x] `V9__recommendation_request.sql`로 `recommendation.request_id`, `previous_round_id` 및 부분 유니크 인덱스 추가
- [x] `PartyRounds`, `RoundStore`, `PostgresPartyRounds`로 파티 잠금 내 추천·이력·확정 도메인 구현
- [x] `RoundPresenter`, `RoundHttpModels`, `RoundHttpApi`, `RoundHttpContract` 구현
- [x] `docs/api/mobile/06-recommendation.yaml` 4개 연산 `x-status: develop` 갱신
- [x] `RoundHttpTest` 작성 및 `ArchitectureTest`, `PartyHttpTest` 통과 확인
- [x] 전체 `./gradlew build`, `scripts/check_docs.py`, `scripts/parallel/migrations.py`, 모바일 API 스키마/예시 대조 검증
- [ ] 독립 리뷰 및 초안 PR 게시

## 발견과 결정

- `POST /parties/{partyId}/rounds`의 `requestId` 멱등성 재시도는 `recommendation` 테이블에 `request_id`와 `previous_round_id`를 보관하는 `V9__recommendation_request.sql`로 처리했다. 기존 `V1`~`V8` SQL은 수정하지 않았다.
- OpenAPI 3.1(Draft 2020-12)에서 `RoundResponse.reason`이 `nullable`이면서 `enum`을 가질 때 `reason: null` 예시가 실패하는 문제를 확인해 `RoundHttpContract`의 `OpenApiCustomizer`로 `anyOf: [enum, null]` 스키마를 명시했다.
- `INVALID`(0표 마감) 회차는 계약 예시에 맞춰 후보별 0표 `totals`와 빈 `leaders`를 반환하고, 투표 없이 단독 확정한 회차는 `totals: null`, `voteProgress: null`로 구분했다.

## 검증 결과와 한계

- `./gradlew build` (`ktlintCheck`, `detektCheck`, 전체 테스트 및 패키징, Colima + Testcontainers PostgreSQL): 통과 (`BUILD SUCCESSFUL`, 34s).
- `python3 -B scripts/check_docs.py`, `python3 -B scripts/test_check_docs.py`: 통과.
- `python3 -B scripts/parallel/migrations.py origin/develop HEAD`, `python3 -B scripts/parallel/test_migrations.py`: 통과.
- `build/test-results/test/party-http-api.json` 대상 `scripts/check_mobile_api.py` 대조 로직(91 operations, 25 `develop` compared, 226 live examples): 통과.
- 미확인: `openapi_spec_validator` 기반 OpenAPI 3.1 문법 검사(로컬 미설치), `scripts/test_dev_db.sh`(로컬 실행 권한 타임아웃), GitHub Actions CI, 공유 DB 적용 및 배포.
