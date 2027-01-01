# 통합 검증 및 성능 점검 설계

## 검증 구조

| 테스트 클래스 | 역할 | 격리 방식 |
| --- | --- | --- |
| `src/test/kotlin/com/roomaround/view/ReleaseFlowE2eTest.kt` | 전체 출시 대상 모바일 흐름(가입~탈퇴·즉시 재가입)과 권한·경합·멱등성·버전 충돌 검증 | 전용 `postgres:17-alpine` Testcontainers (테스트 종료 시 자동 파기) |
| `src/test/kotlin/com/roomaround/view/ReleaseFlowPerformanceTest.kt` | 대표 합성 데이터 환경에서 홈·테마 탐색 응답 시간, SQL 실행 수, HikariCP 풀 상태 실측 | 전용 `postgres:17-alpine` Testcontainers (테스트 종료 시 자동 파기) |

## SQL 실행 수 및 풀 계측 방식

- 별도 외부 의존성을 추가하지 않기 위해 테스트 전용 `@TestConfiguration`(`SqlCountingDataSourceConfig`)에서 `BeanPostProcessor`로 `dataSource` 빈을 `java.lang.reflect.Proxy`로 감싸 `Statement`/`PreparedStatement`의 `execute`, `executeQuery`, `executeUpdate` 호출 횟수를 스레드별 `ThreadLocal` 카운터로 집계한다.
- 이 방식은 `JdbcTemplate`과 JPA/Hibernate 실행 쿼리를 모두 동일하게 계측한다.
- 커넥션 풀 상태는 `HikariDataSource.hikariPoolMXBean`에서 `activeConnections`, `idleConnections`, `totalConnections`, `threadsAwaitingConnection`을 조회하며, 대기 스레드(`poolWaiting == 0`)를 검증한다.

## 데이터 정리(롤백) 및 재현 절차

- 두 테스트 모두 `TestcontainersConfiguration`으로 전용 PostgreSQL 17 컨테이너를 기동하므로 공유 개발 DB나 다른 작업의 볼륨에 영향을 주지 않으며, 컨텍스트 종료 시 컨테이너가 자동 제거된다.
- 합성 계정과 이메일은 모두 `example.org` 도메인과 무작위 접미사를 사용하며 실제 계정 정보, 토큰, 비공개 링크를 포함하지 않는다.
- 로컬 재현 명령:

```sh
./gradlew ktlintCheck detektCheck
DOCKER_HOST=unix://${HOME}/.colima/default/docker.sock \
  TESTCONTAINERS_DOCKER_SOCKET_OVERRIDE=/var/run/docker.sock \
  ./gradlew test --tests '*ArchitectureTest' --tests '*ReleaseFlow*'
python3 -B scripts/check_docs.py
```

## 발견 사항과 출시 보류 조건 구분

- **프로덕션 코드 결함**: 발견되지 않음 (운영 코드, Flyway SQL, OpenAPI YAML 변경 없음).
- **테스트 작성 과정에서 확인한 계약 사항**:
  - `POST /api/v1/auth/signup`은 `consents` 중첩 객체를 요구하며 `Tokens`(`accessToken`, `refreshToken`)를 직접 반환한다.
  - `PUT /api/v1/members/me/preferences`의 공포도 허용값은 한국어 문자열(`"낮음"` 등)이다.
  - `POST /api/v1/parties/{partyId}/invite-links`는 `url` 필드를 반환하며, 참여 토큰은 마지막 경로 세그먼트다.
  - `GET /api/v1/members/me/bookmarks`의 `items`는 `DiscoveryCard` 배열(`id`)이다.
  - `PUT /api/v1/parties/{partyId}/booking/{revision}/completion/me`는 소요 시간(`duration_seconds`)이 알려진 예약에서 `409 STATE_CONFLICT`를 반환하고, 미상(`null`)인 경우에만 개인 종료 확인 `204`를 허용한다.
  - `POST /api/v1/reports`는 `202 Accepted`와 `{"id", "status": "RECEIVED"}`를 반환한다.
- **출시 보류 조건(별도 확인 필요, #63 범위 밖)**:
  - 실기기 Google/Kakao OAuth 및 Apple 개발자 팀 검증(`#29`, `#30`, `#31`, `#32`).
  - 기획 기능별 1차 출시 차수 확정 및 실제 약관 게시본·마케팅 채널 확정(`#62`, `#65`).
  - 실제 지역·테마 데이터 수급 및 운영 전환·복구 리허설(`#34`, `#64`).
