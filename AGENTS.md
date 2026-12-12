# 방방곳곳 백엔드 작업 규칙

## 시작점

- 실행 환경은 [README](README.md), 기능 추가와 계약 변경은 [개발 가이드](docs/development.md), 모듈 경계는 [ADR 0001](docs/decisions/0001-modular-monolith.md)을 참고한다.
- 요청과 연결된 기능 ID, 확정 조건, 기존 테스트를 확인한다. 기획 제안과 확정 사항을 구분한다. 결과를 바꾸는 미결정 정책은 별도로 표시하고 독립적인 작업을 계속한다.
- 공개 저장소다. 내부 기획 원문, 비공개 링크, 사용자 데이터와 인증 정보를 코드·테스트·로그·PR에 넣지 않는다.

## 변경 범위

- `src/main/kotlin/com/roomaround` 바로 아래에 기능을 소유한 패키지를 둔다. 다른 모듈의 내부 클래스나 저장소를 직접 호출하지 않는다.
- 새 소스 파일의 첫 줄에 역할을 한국어 주석으로 작성한다. 설정과 생성 파일은 제외한다.
- API 변경 시 요청·응답과 실패 조건을 함께 테스트한다. 적용한 Flyway SQL은 보존하고 후속 버전을 추가한다.
- [협업 규칙](CONTRIBUTING.md)을 따른다. 해당 저장소의 GitHub 이슈를 확인하고 일반 작업은 최신 `develop`에서 `{타입}/{이슈 번호}`로 분기한다. 예시는 `feat/42`, `fix/43`, `release/44`다. 번호를 임의로 정하지 않는다.

## 검증

- 단일 테스트는 `./gradlew test --tests '*ArchitectureTest'`처럼 해당 클래스 이름으로 좁힌다.
- Kotlin 변경은 `./gradlew ktlintCheck detektCheck`, 전체 검증은 Docker 환경에서 `./gradlew build`를 사용한다.
- 완료 보고에는 실행한 검사와 미확인 범위를 구분한다. 로컬 결과와 CI, 배포 상태를 따로 알린다.

## 태스크 기록과 Wiki

- [작업 문서 기준](docs/tasks/README.md)에 따라 복잡한 변경은 구현 전에 `docs/tasks/{번호}/spec.md`에 인수 조건을 적는다. 설계 판단은 `design.md`, 다단계 구현과 인수인계는 `plan.md`에 남긴다. 단계마다 진행과 발견, 결정, 검증 결과를 갱신하고 마지막에 회고한다. 단순 변경은 이슈와 PR에만 기록한다.
- PR 전 독립 리뷰 결과를 확인한다. 제목은 이슈 제목과 같게 쓰고 담당자·라벨·검증 근거를 확인한다. 일반 PR은 `develop`에 `Closes #번호`로 보낸다. QA 수정은 해당 릴리즈 브랜치에, 릴리즈·긴급 수정은 `main`에 `Refs #번호`로 보낸다. 릴리즈에는 [릴리즈 PR 양식](.github/PULL_REQUEST_TEMPLATE/release.md)을 쓴다.
- 장기 설계 결정은 `docs/decisions/NNNN-주제.md`, 첫 실행이나 프로젝트 구조 변경은 `docs/wiki/Home.md`에도 반영한다. Wiki의 자동 생성 페이지를 직접 편집하지 않는다.
- [문서 검사](docs/tasks/README.md#문서-검사) 절차로 문서와 Wiki 생성을 검증한다. 게시를 요청받은 경우 `develop` 반영 뒤 Publish Wiki 실행 결과와 게시 페이지를 확인한다.

## Code Review Rules

- 접근 주체의 권한, 중복 요청, 동시 쓰기, 실패 시 롤백을 바꾸는 코드에서 재현 가능한 문제를 먼저 찾는다.
- 수정 전후의 API 호환성과 DB 제약을 확인한다. 지적할 때는 관련 코드 위치와 실패 조건을 함께 제시한다.
