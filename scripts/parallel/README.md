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

최신 대상 브랜치와 열린 PR의 신규 이행을 먼저 확인한다. 순번을 변경하는 작업은 하나만 배정한다.

```sh
scripts/parallel/ra-dev new add_example
scripts/parallel/ra-dev check
python3 -B scripts/parallel/test_migrations.py
```

`new`는 공통 Git 디렉터리에서 잠금을 잡고, 해당 저장소의 다른 Worktree에 미병합 SQL이 없으면 다음 정수 버전 파일 하나를 만든다. 생성된 설명 주석을 실제 역할로 교체한다. `check`는 현재 파일, `staged`는 커밋할 인덱스를 기준으로 검사한다. 옵션으로 개인 설치한 `~/.local/bin/ra-dev`가 있다면 [커밋 훅 예시](pre-commit)를 기존 훅과 통합할 수 있다.

다른 복제본과 원격 PR은 로컬 잠금에 포함되지 않는다. 게시 직전에도 다시 대조하고 적용한 SQL을 고치지 않는다. 공유 DB 배포 도구의 승인 대상과 검증은 별도로 갱신한다. 현재 로컬에서 V6을 만들더라도 공유 DB 도구는 V5까지만 허용한다.
