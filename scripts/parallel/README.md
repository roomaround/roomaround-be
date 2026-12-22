# 병렬 로컬 실행

각 Worktree의 루트에서 실행한다. 기본 Compose의 고정 포트가 필요한 단일 실행은 기존 [로컬 안내](../../README.md)를 따른다. 도구를 쓸 때에는 로컬 Docker, Bash를 실행할 수 있는 환경, Python 3.11 이상과 JDK 21이 필요하다. 원격 Docker 호스트를 사용하지 않는다.

```sh
git fetch origin develop
scripts/parallel/ra-dev init
scripts/parallel/ra-dev build
scripts/parallel/ra-dev run
# 서버를 Ctrl+C로 종료한 다음 이 작업의 테스트 DB를 삭제한다.
scripts/parallel/ra-dev down
```

- `init`은 최신 로컬 추적 브랜치의 이행 파일을 대조한다. 추적 브랜치를 갱신하거나 컨테이너를 만들지 않는다.
- `build`는 해당 작업의 Gradle 검증에서 Testcontainers를 사용한다. Colima의 기본 소켓이 있으면 이 명령에서만 우선한다.
- `db`는 작업 경로에 귀속된 PostgreSQL 17을 실행하고 루프백 주소를 출력한다. `run`은 같은 DB에 연결해 서버를 실행한다. 실제 API 포트는 기동 로그의 `Tomcat started on port`에서 확인한다. 로컬 시험용 데이터만 사용한다.
- `down`은 해당 경로의 식별자와 컨테이너 ID가 모두 일치할 때만 중지한다. DB는 일회용이다. 서버를 먼저 중지하고 Worktree를 지우기 전에 실행한다. 세션 관리 도구가 있다면 생성 직후 `init`, 제거 직전 `down`을 연결한다.

## 새 마이그레이션

최신 대상 브랜치와 열린 PR의 신규 이행을 먼저 확인한다. 독립적인 이행은 서로 다른 번호를 사용해 병렬로 개발할 수 있다.

```sh
scripts/parallel/ra-dev new add_example
scripts/parallel/ra-dev check
# 게시 전: 최신 develop을 가져와 선행 이행을 모두 반영한 뒤 검사한다.
scripts/parallel/ra-dev ready
python3 -B scripts/parallel/migrations.py origin/develop HEAD
python3 -B scripts/parallel/test_migrations.py
```

`new`는 공통 Git 디렉터리에서 잠금을 잡고, 해당 저장소의 다른 Worktree에 있는 미병합 SQL의 번호(작업 파일, 인덱스, HEAD)를 예약으로 간주하여 아직 사용되지 않은 가장 작은 정수 버전 파일 하나를 만든다. 생성된 설명 주석을 실제 역할로 교체한다. `check`는 현재 파일, `staged`는 커밋할 인덱스를 기준으로 검사한다. 두 검사는 이름과 실제 번호의 중복, 기존 파일 변경, 예약되지 않은 하위 번호의 누락을 거절한다. 다른 Worktree가 예약한 하위 번호는 로컬 검사를 통과할 수 있지만, 먼저 병합해야 한다. `ready`는 최신 로컬 추적 브랜치의 SQL을 모두 포함하고 실제 파일의 번호가 연속일 때만 통과한다. CI는 기준과 실제 검증 대상 Git 트리에서 기존 SQL 불변성과 연속 번호를 재검사한다. 선행 번호를 빼고 실행한 일회용 로컬 DB는 선행 이행을 반영한 뒤 필요한 경우 해당 Worktree의 DB만 재생성한다. 옵션으로 개인 설치한 `~/.local/bin/ra-dev`가 있다면 [커밋 훅 예시](pre-commit)를 기존 훅과 통합할 수 있다.

다른 복제본과 원격 PR은 로컬 잠금에 포함되지 않는다. 게시 직전에 원격 대상 브랜치를 갱신하고 열린 PR의 실제 신규 번호를 다시 대조한다. 중복 번호는 적용되기 전에만 조정할 수 있으며 이미 적용된 SQL은 고치지 않는다. 공유 DB 이행의 실제 성공 여부와 준비 상태는 배포 도구가 별도로 검증한다.
