# 방방곳곳 백엔드

[모바일 전체 API와 화면별 연동 순서](docs/api/mobile.md) · [Swagger UI에서 모바일 명세 보기](https://petstore.swagger.io/?url=https%3A%2F%2Fraw.githubusercontent.com%2Froomaround%2Froomaround-be%2F5b1e89e7473896ce07f19c5ee58b6275aaeb8032%2Fdocs%2Fapi%2Fmobile.yaml&validatorUrl=none)

[처음 합류했다면 Wiki부터 읽기](https://github.com/roomaround/roomaround-be/wiki) · [설계 결정과 작업 이력](https://github.com/roomaround/roomaround-be/wiki/Records) · [기여 가이드](CONTRIBUTING.md) · [작업 기록 작성법](docs/tasks/README.md)

[![Verify](https://github.com/roomaround/roomaround-be/actions/workflows/verify.yml/badge.svg)](https://github.com/roomaround/roomaround-be/actions/workflows/verify.yml)

방탈출 동행과 테마 선택을 돕는 방방곳곳의 API 서버입니다. Kotlin과 Spring Boot MVC를 사용하고 PostgreSQL에 데이터를 저장합니다. [소셜 로그인과 가입 API](docs/api/auth.md)에서 이메일 입력, 필수 동의, 기기별 세션의 사용법과 서버 설정을 확인하세요.

[API 컨테이너 실행과 진단](docs/container.md)에서 ARM64와 x86-64의 검증 절차를 확인하세요.

## 로컬 실행

JDK 21과 Docker Compose v2 이상이 필요합니다. 프로젝트의 Gradle Wrapper를 사용합니다.

```sh
docker compose up -d --wait postgres
./gradlew bootRun --args='--spring.profiles.active=local'
```

| 확인할 항목 | 로컬 주소 | 기대 결과 |
| --- | --- | --- |
| 서버와 DB 연결 | [Health](http://localhost:8080/actuator/health) | `status`가 `UP` |
| API 탐색 | [Swagger UI](http://localhost:8080/swagger-ui/index.html) | 문서 화면 |
| API 계약 | [OpenAPI](http://localhost:8080/v3/api-docs) | OpenAPI 3 JSON |

로컬 DB 포트는 `127.0.0.1:55432`입니다. 서버는 Ctrl+C로 종료하고 `docker compose down`으로 DB를 중지합니다. 데이터는 볼륨에 남습니다. Flyway가 실행 시 적용하지 않은 마이그레이션을 순서대로 실행합니다.

로컬 프로필 외에는 데이터베이스 주소와 인증 정보를 실행 환경에서 주입합니다. Swagger UI와 API 문서는 기본적으로 꺼져 있습니다.

## 검증

```sh
# Docker 없이 정적 분석과 모듈 경계만 검사
./gradlew ktlintCheck detektCheck test --tests '*ArchitectureTest'

# Docker가 실행 중이면 별도 DB 준비 없이 전체 검증과 패키징
./gradlew build
```

전체 테스트는 Testcontainers로 PostgreSQL 17을 띄웁니다. 실패하면 `build/reports/tests/test/index.html`에서 실패한 테스트를 확인하세요.

## 개발 안내

- [Agent 작업 규칙](AGENTS.md)과 [기능 변경 가이드](docs/development.md)
- [단일 배포와 모듈 경계를 선택한 이유](docs/decisions/0001-modular-monolith.md)
- [인프라 저장소](https://github.com/roomaround/roomaround-iac)
