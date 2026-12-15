# 기능 하나를 변경하는 방법

## 구현 범위 정하기

기능 ID가 있으면 변경 설명에 남긴다. 먼저 사용자가 어떤 상태에서 무엇을 요청하고, 성공과 실패 시 각각 무엇이 저장되는지 적는다. 팀이 결정하지 않은 정책을 예시 화면만 보고 구현하지 않는다.

예를 들어 정원 제한이 있는 참여 기능에서 마지막 한 자리에 두 요청이 동시에 도착할 수 있다. 정원 초과를 막는다는 요구가 확정됐다면 두 요청이 끝난 뒤 저장된 인원까지 검증한다. 대기자 우선순위나 실패 응답 코드는 해당 결정이 있을 때 계약에 포함한다.

## 코드 위치

첫 기능을 만들 때 아래 경로 중 필요한 것만 추가한다. 예시는 `com.roomaround.party` 모듈이다.

| 경로 | 책임 |
| --- | --- |
| `party/` | 다른 모듈이 사용할 연산과 반환 타입 |
| `party/internal/api/` | HTTP 입력 검증과 응답 변환 |
| `party/internal/application/` | 유스케이스 순서와 트랜잭션 경계 |
| `party/internal/domain/` | 상태 전이와 업무 규칙 |
| `party/internal/infrastructure/` | 영속성, 외부 서비스 연결 |

Kotlin의 `internal` 가시성은 Gradle 컴파일 모듈 단위다. 여기서 업무 모듈 간 참조를 검사하는 기준은 패키지다. [ArchitectureTest](../src/test/kotlin/com/roomaround/ArchitectureTest.kt)가 Spring Modulith를 통해 이를 확인한다.

## 계약과 데이터 변경

업무 API는 [공통 규격](api/conventions.md)과 [인증 결정](decisions/0003-social-login.md)을 먼저 확인한다. [OpenAPI 예제](api/reference.yaml)는 구현 전 검토용이다.

1. 요청 주체, 필수 필드, 누락과 null의 의미, 응답 코드와 재시도 동작을 합의한다.
2. 구현된 API의 계약은 springdoc이 생성한다. 로컬 서버에서 `curl -fsS http://localhost:8080/v3/api-docs`로 경로와 스키마를 확인한다. 문서와 실제 응답이 다르면 DTO와 매핑, 테스트를 같이 고친다.
3. 스키마 변경은 `src/main/resources/db/migration/V<번호>__<설명>.sql`에 추가한다. 중복 버전, 기존 데이터와의 호환성, 이전 앱 버전의 읽기·쓰기 가능 여부를 확인한다.
4. 상태 전이는 단위 테스트로, DB 제약과 경합은 실제 PostgreSQL로 검증한다. HTTP 응답 검증은 [서버 통합 테스트](../src/test/kotlin/com/roomaround/RoomaroundApplicationTests.kt)를 참고한다.

## 문서 관리

여러 기능에 영향을 주는 선택은 `docs/decisions/`에 배경, 결정, 대가와 재검토 조건을 남긴다. 반복되는 확인은 가능한 경우 테스트나 빌드 규칙으로 옮긴다.

작업 규칙은 [Codex의 AGENTS.md 탐색 방식](https://developers.openai.com/codex/guides/agents-md/), [GitHub의 공개 저장소 분석](https://github.blog/ai-and-ml/github-copilot/how-to-write-a-great-agents-md-lessons-from-over-2500-repositories/), [OpenAI의 Agent 기반 개발 사례](https://openai.com/index/harness-engineering/)를 참고했다.
