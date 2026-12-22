# 기여 가이드

## 이슈에서 브랜치까지

1. [GitHub Issues](https://github.com/roomaround/roomaround-be/issues)에서 같은 작업을 찾는다. 없다면 문제, 범위와 완료 조건을 적어 등록한다. 저장소가 다르면 각각 이슈를 만들고 서로 연결한다.
2. 일반 작업은 최신 `develop`에서 `{타입}/be-{GitHub 이슈 번호}` 브랜치를 만든다. 예를 들어 이 저장소의 이슈 #42는 `feat/be-42`로 작업한다. 번호는 양의 정수만 쓰고 `#`, 앞자리 0, 제목을 붙이지 않는다. 이미 진행 중인 작업은 기존 브랜치 이름을 유지한다.
3. [작업 문서 기준](docs/tasks/README.md)에 따라 필요한 명세·설계·계획을 작성한다. 단순한 수정은 이슈와 PR에 기록한다.
4. 변경 목적별로 `{타입}: 한국어 설명` 형식으로 커밋한다. 예를 들어 `docs: 이슈별 검증 결과를 Wiki에서 찾을 수 있도록 안내`처럼 쓴다.

| 브랜치 타입 | 용도 | PR 라벨 |
| --- | --- | --- |
| `feat` | 기능 추가 | `feat` |
| `fix`, `hotfix` | 버그 수정, 운영 긴급 수정 | `bug` |
| `refactor` | 동작을 유지하는 구조 변경 | `refactor` |
| `docs` | 문서 변경 | `docs` |
| `test`, `chore`, `ci` | 테스트, 도구·의존성, CI | `chore` |
| `deploy`, `release` | 배포 구성, 릴리즈 준비 | `deploy` |

## 브랜치 흐름

기본 브랜치는 `develop`이다. Wiki와 새 작업은 개발 기준을 따른다. `main`은 운영 반영 후보를 관리하며 실제 배포 이력은 릴리즈에서 확인한다.

| 작업 | 분기 기준 | PR 대상 |
| --- | --- | --- |
| 일반 개발·문서·버그 수정 | `develop` | `develop` |
| 릴리즈 준비 `release/be-42` | 검증할 `develop` 커밋 | `main` |
| 릴리즈 QA 수정 `fix/be-43` | 대상 `release/be-42` | 같은 `release/be-42` |
| 운영 긴급 수정 `hotfix/be-44` | `main` | `main` |

릴리즈와 긴급 수정이 병합되면 `main`의 변경을 `develop`에 다시 반영한다. 진행 중인 다른 릴리즈에도 필요한 수정이 빠지지 않았는지 확인한다. 끝난 릴리즈 브랜치는 재사용하지 않는다.

Wiki 게시 토큰은 저장소 콘텐츠 쓰기 권한을 가진다. 게시 워크플로를 변경할 때는 실행 브랜치와 토큰을 전달하는 단계를 확인한다.

첫 릴리즈를 병합하기 전에 `main`의 이전 Publish Wiki 실행이 모두 끝났는지 확인한다. 첫 릴리즈 전까지 `main`에는 이전 Wiki 게시 설정이 남는다. 과거 게시 실행을 다시 돌리지 않는다. 긴급 수정으로 Wiki가 덮이거나 `develop` 게시가 취소·누락됐다면 이전 작업이 끝난 뒤 다음 순서로 복구한다.

1. `develop`의 문서 검사 오류가 있으면 먼저 PR로 수정한다. Publish Wiki가 성공해야 기존 게시물이 바뀐다. `develop`에서 Publish Wiki를 실행하고 Home, Records, ADR 본문과 링크를 해당 커밋의 생성 결과와 비교한다.
2. Wiki는 원본에서 사라진 페이지를 자동으로 삭제하지 않는다. Wiki 변경 이력에서 예전 작업이 추가한 ADR을 찾아 개발 목록과 대조한다. 목록에 없는 페이지는 보존해야 할 이력인지 확인하고 필요하면 이전 버전으로 복구한다.

## PR과 리뷰

- 작업 이슈별로 PR을 만들고 이슈 제목을 그대로 쓴다. [일반 PR](.github/pull_request_template.md)과 [릴리즈 PR](.github/PULL_REQUEST_TEMPLATE/release.md) 중 해당 양식을 사용한다.
- `develop` 대상 PR 본문에는 `Closes #42`를 쓴다. [GitHub 자동 종료](https://docs.github.com/en/issues/tracking-your-work-with-issues/using-issues/linking-a-pull-request-to-an-issue)는 기본 브랜치 대상일 때만 동작한다. 다른 대상은 `Refs #42`로 연결하고 이슈 완료 조건을 확인한 뒤 수동으로 닫는다.
- [CodeRabbit](.coderabbit.yaml)은 기본 브랜치와 `main`, `release/be-{번호}`, 기존 `release/{번호}` 대상 PR을 검토한다. 초안 검토 생략은 사용량 제한으로 보지 않는다. 최신 커밋에 대해 공식 CodeRabbit 봇이 사용량 제한을 명시한 경우에만 해당 자동 리뷰를 생략한다. 필수 CI, 독립 리뷰와 기존 미해결 지적 사항 확인은 유지한다.
- 작업자를 담당자로 지정하고 표에서 라벨을 하나 이상 선택한다. [릴리즈 노트](.github/release.yml)에서 제외할 때만 `skip-changelog`를 추가한다.
- 리뷰어가 5~10분 안에 이해할 수 있게 변경을 나눈다. 추가 500줄을 넘으면 분리할 수 없는 이유와 검토 순서를 적는다.
- 변경 이유와 범위, 검토할 판단, [검증 명령](AGENTS.md)과 결과, 미확인 항목을 적는다. 흐름이 복잡하면 Mermaid로 설명한다.
- PR 전 구현자와 다른 리뷰어가 API 계약, 인증 실패, 기존 앱과 DB의 읽기·쓰기 호환성 및 마이그레이션 순서를 검토한다. 본문에 검토 주체, 범위, 근거와 조치 결과를 적는다. 영향이 없으면 이유를 적는다. 자동 리뷰와 사람의 최종 확인을 구분한다.

## 버전과 릴리즈

- 릴리즈 준비도 이슈를 만들고 `release/be-42`처럼 작업한다. 버전은 PR 본문과 태그에 기록한다. 운영 긴급 수정은 `hotfix/be-44`처럼 작업하고 마지막 성공 버전의 다음 PATCH를 제안한다.
- 호환성이 깨지면 MAJOR, 호환되는 기능 추가는 MINOR, 버그 수정은 PATCH를 올린다. 첫 버전과 MAJOR·MINOR 변경은 담당자와 확정한다.
- 운영 배포와 상태 확인이 끝나면 실제 반영한 `main` 커밋에 주석 태그(annotated tag) `be-v{MAJOR}.{MINOR}.{PATCH}`와 GitHub Release를 게시한다. 이미 발행한 태그는 이동하거나 삭제하지 않는다.
- 현재 CI는 배포나 태그 발행을 수행하지 않는다. PR 병합과 운영 반영은 별도 단계다.
