# 출시 대상 모바일 흐름 통합 검증과 성능 점검 실행 계획

상태: 진행 중 · 갱신: 2026-12-31

## 검증 시나리오와 결과

| 시나리오 | 검증 수단 | 결과 |
| --- | --- | --- |
| 모듈 경계 검증 | `ArchitectureTest` | 통과 (1/1) |
| 전체 모바일 흐름 E2E (가입~탈퇴·즉시 재가입) | `ReleaseFlowE2eTest` | 통과 (1/1) |
| 권한 거부(401/403/404)·초대/링크 동시 수락 경합·중복 제출 멱등성·충돌·`STALE_BOOKING` | `ReleaseFlowE2eTest` | 통과 (1/1) |
| 홈·테마 탐색 응답 시간·SQL 수·HikariCP 풀 상태 측정 | `ReleaseFlowPerformanceTest` | 통과 (1/1) |
| 코드 스타일·정적 분석 | `ktlintCheck`, `detektCheck` | 통과 |
| 문서 검사 | `python3 -B scripts/check_docs.py` | 통과 |

## 실측 성능 지표

환경: 로컬 macOS Colima (`postgres:17-alpine`, Flyway `V1`~`V19`), 워밍업 3회 후 본 측정 20회.
대표 합성 데이터: 지역 3개, 지점 6개, 테마 30개, 활성 파티 8개, 모집글 15개, 후기 24개, 찜 5건.

| 엔드포인트 | 실행 수 | min (ms) | p50 (ms) | p95 (ms) | max (ms) | SQL 수 (min~max) | HikariCP (active/idle/total/waiting) |
| --- | ---: | ---: | ---: | ---: | ---: | :---: | :---: |
| `GET /api/v1/home` (인증) | 20 | 8.11 | 9.13 | 12.54 | 17.41 | 17~17 | 0 / 10 / 10 / 0 |
| `GET /api/v1/themes?limit=20` (인증) | 20 | 3.41 | 3.98 | 4.37 | 8.10 | 4~4 | 0 / 10 / 10 / 0 |
| `GET /api/v1/themes?regions={region}&limit=20` (게스트) | 20 | 2.35 | 2.71 | 3.56 | 3.89 | 2~2 | 0 / 10 / 10 / 0 |

### 성능 관찰 요약

- `GET /api/v1/home`은 파티·추천·모집글·미확인 알림을 합성해 요청당 일정한 17 SQL로 처리됐으며, 반복 실행 시 SQL 증가(N+1 확산)나 커넥션 대기가 없었다.
- `GET /api/v1/themes`는 인증 시 4 SQL(p95 4.37ms), 게스트 시 2 SQL(p95 3.56ms)로 안정적이었다.
- 본 수치는 로컬 Colima 단일 컨테이너 기준이므로 실제 운영 DB(네트워크 RTT, 동시 접속, 대용량 카탈로그) 기준과 구분해서 해석해야 한다.

## 진행 기록

1. 최신 `origin/develop`(`4fdb4e8`)에서 `chore/be-63` 분기.
2. `ReleaseFlowE2eTest.kt`, `ReleaseFlowPerformanceTest.kt` 작성 및 Colima Testcontainers PostgreSQL 실행·통과.
3. 실측 성능 지표 기록 및 `docs/tasks/63/{spec,design,plan}.md` 작성.
4. `scripts/check_docs.py` 통과 후 독립 리뷰 요청, 통과 시 푸시 및 Draft PR 생성 예정.

## 미확인 범위

- 원격 GitHub Actions CI 및 전체 `./gradlew build` (이번 검증은 `ArchitectureTest` 및 `*ReleaseFlow*` 대상).
- 실제 개발 서버/운영 환경에서의 네트워크 지연·부하 측정 및 실기기 SDK 연동.
