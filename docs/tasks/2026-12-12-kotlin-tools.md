# 앱은 컴파일되는데 ktlint와 detekt가 함께 실패한 이유

2026-12-12 · 해결 · 백엔드 초기 빌드

## 문제와 완료 조건

JDK 21과 Kotlin 2.4.21로 프로젝트를 구성했다. 첫 빌드에서 애플리케이션은 컴파일됐지만 ktlint와 detekt는 Kotlin 분석 환경을 초기화하다 중단됐다. ktlint에선 `Extensions storage is not registered`가 나타났다. 초기 목표는 두 도구가 실제 소스를 검사하고 그 결과를 Gradle의 `check`에 반영하는 것이었다.

## 판단과 변경

두 도구는 별도 CLI지만 각각 Kotlin 컴파일러 라이브러리를 사용한다. 앱의 의존성 관리가 도구용 구성에도 영향을 주는 점을 의심했다. 개별 라이브러리 버전을 강제로 맞추면 도구를 갱신할 때마다 조합을 다시 찾아야 한다.

[Gradle 설정](../../build.gradle.kts)에서 Spring Boot와 Modulith의 BOM을 앱의 `implementation`에 적용하고, 두 CLI는 독립된 구성에서 실행했다. 변경 후 ktlint가 완료되고 detekt가 실제 코드의 `SpreadOperator` 경고를 보고했다. 서버 시작 인수를 한 번 전달하는 진입점에만 예외를 적용했다.

## 검증과 한계

```sh
./gradlew ktlintCheck detektCheck bootJar test --tests '*ArchitectureTest'
```

로컬에서 위 검사가 통과했고 [초기 CI](https://github.com/roomaround/roomaround-be/actions/runs/48983133462)에서 PostgreSQL 통합 테스트를 포함한 전체 빌드도 통과했다. 의존성 범위를 좁혀 두 도구가 정상 작동하는 것까지 확인했다. 충돌을 일으킨 개별 라이브러리 버전은 따로 격리하지 않았다.

[초기 구현](https://github.com/roomaround/roomaround-be/commit/13b404e) · [ADR 0001](../decisions/0001-modular-monolith.md)
