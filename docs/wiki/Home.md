# 방방곳곳 백엔드

방방곳곳은 방탈출을 함께할 사람을 찾고 플레이할 테마를 고르는 과정을 돕습니다. 이 저장소는 API 서버를 담당합니다. AWS 구성은 [인프라 Wiki](https://github.com/roomaround/roomaround-iac/wiki)에서, 서비스 소개와 출시 알림은 [랜딩 페이지 저장소](https://github.com/roomaround/roomaround-landing)에서 볼 수 있습니다.

**처음 합류했다면** 서버를 한 번 띄운 뒤 아래의 테스트 두 개를 읽어 보세요. 이후 [설계 결정과 작업 기록](https://github.com/roomaround/roomaround-be/wiki/Records)에서 변경 배경을 확인할 수 있습니다.

이 Wiki는 [개발 브랜치](https://github.com/roomaround/roomaround-be/tree/develop) 기준입니다. 운영 반영 이력은 [릴리즈](https://github.com/roomaround/roomaround-be/releases)에서 확인하세요.

## 1. 로컬에서 서버 확인하기

[컨테이너 실행 가이드](https://github.com/roomaround/roomaround-be/blob/develop/docs/container.md)에서 일회용 DB로 이미지를 검증하거나 외부 DB로 실행하는 방법을 확인할 수 있습니다.

JDK 21과 Docker Compose를 준비합니다.

```sh
git clone https://github.com/roomaround/roomaround-be.git
cd roomaround-be
docker compose up -d --wait postgres
./gradlew bootRun --args='--spring.profiles.active=local'
```

다른 터미널에서 `curl -fsS http://localhost:8080/actuator/health`를 실행합니다. `status`가 `UP`이면 서버와 DB가 연결된 상태입니다. [Swagger UI](http://localhost:8080/swagger-ui/index.html)에서 API를 탐색할 수 있습니다. [로그인과 가입 안내](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/auth.md)에서 소셜 앱 설정, 이메일 입력, 기기별 세션 갱신을 확인하세요.

연결에 실패하면 `docker compose ps`에서 PostgreSQL의 상태와 포트 55432를 확인하세요. 종료할 때는 서버에서 Ctrl+C를 누르고 `docker compose down`을 실행합니다.

[개발 DB 이행과 앱 권한을 분리한다](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/24/design.md) · [ADR 0007](https://github.com/roomaround/roomaround-be/wiki/ADR-0007)

## 2. 코드 경계 이해하기

Kotlin과 Spring Boot MVC로 만든 하나의 서버가 PostgreSQL을 사용합니다. Flyway가 스키마를 변경하고 Hibernate가 매핑을 검증합니다. 기능은 `com.roomaround` 바로 아래의 패키지로 구분합니다.

| 궁금한 점 | 먼저 읽을 곳 |
| --- | --- |
| 어느 모듈까지 호출할 수 있나요? | [ADR 0001](https://github.com/roomaround/roomaround-be/wiki/ADR-0001)과 [모듈 경계 테스트](https://github.com/roomaround/roomaround-be/blob/develop/src/test/kotlin/com/roomaround/ArchitectureTest.kt) |
| 초대, 투표, 후기 데이터는 어디에서 관리하나요? | [도메인 설계와 논리 ERD](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/15/design.md)와 [ADR 0004](https://github.com/roomaround/roomaround-be/wiki/ADR-0004) |
| 앱의 API 규칙과 소셜 로그인은 어디에서 보나요? | [HTTP 계약](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/conventions.md)과 [인증 결정](https://github.com/roomaround/roomaround-be/wiki/ADR-0003)을 읽어 보세요. [가입과 닉네임 확인](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/auth.md)은 구현되어 있습니다. |
| HTTP 응답과 DB 연결을 어떻게 검증하나요? | [서버 통합 테스트](https://github.com/roomaround/roomaround-be/blob/develop/src/test/kotlin/com/roomaround/RoomaroundApplicationTests.kt) |
| 새 API나 마이그레이션은 어디에 작성하나요? | [기능 변경 가이드](https://github.com/roomaround/roomaround-be/blob/develop/docs/development.md) |

## 3. 첫 변경 제출하기

[기여 가이드](https://github.com/roomaround/roomaround-be/blob/develop/CONTRIBUTING.md)에서 작업 유형을 확인하고 이 저장소의 이슈 번호로 브랜치를 만듭니다. 예를 들어 이슈 #42의 새 기능은 `feat/be-42`에서 작업합니다. 복잡한 변경은 [인수 조건](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/4/spec.md)부터 정하고, 여러 단계로 진행한다면 [계획 예시](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/4/plan.md)를 참고하세요.

`./gradlew build`로 정적 분석, 테스트와 패키징을 실행합니다. Docker 없이 일부만 확인하는 방법은 [README](https://github.com/roomaround/roomaround-be#검증)에 있습니다. [작업 기록 작성법](https://github.com/roomaround/roomaround-be/tree/develop/docs/tasks)과 [Kotlin 검사 도구 충돌 사례](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/2026-12-12-kotlin-tools.md)를 참고해 변경 이유와 검증 결과를 남깁니다.

[Agent 작업 규칙](https://github.com/roomaround/roomaround-be/blob/develop/AGENTS.md) · [CI 결과](https://github.com/roomaround/roomaround-be/actions/workflows/verify.yml) · [이 페이지 수정](https://github.com/roomaround/roomaround-be/blob/develop/docs/wiki/Home.md)

[개발 배포는 검증한 이미지와 DB 버전을 함께 확인한다](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/26/design.md) · [ADR 0008](https://github.com/roomaround/roomaround-be/wiki/ADR-0008)

## 개발 서버 인증 경로

개발 API의 기본 주소는 [https://roomaround-dev.kro.kr](https://roomaround-dev.kro.kr)입니다. [Deploy dev](https://github.com/roomaround/roomaround-be/actions/workflows/manual-dev.yml)에서 배포할 브랜치(기본 develop)를 지정해 수동으로 배포합니다. [실행 방법](https://github.com/roomaround/roomaround-be/blob/develop/README.md#개발-서버-수동-배포)을 확인하세요. [첫 배포 실행](https://github.com/roomaround/roomaround-be/actions/runs/50652429360)과 [배포 기록](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/26/plan.md)을 참고하세요.

프록시 뒤에서 로그인 요청을 구분하려면 [개발 인증 설정](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/auth.md)과 [ADR 0006](https://github.com/roomaround/roomaround-be/wiki/ADR-0006)을 확인하세요.
