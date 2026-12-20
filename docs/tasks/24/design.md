# 개발 DB 이행과 앱 권한을 분리한다

[명세](spec.md) · [계획](plan.md) · [ADR 0007](https://github.com/roomaround/roomaround-be/wiki/ADR-0007)

## 사전 검증

1. 승인한 서울 프로젝트, 별도 이행 사용자와 앱 사용자, DB와 스키마를 비공개 운영 기록과 대조한다. [Supabase 세션 풀러](https://supabase.com/docs/guides/database/connecting-to-postgres) 5432를 사용하고 트랜잭션 풀러는 제외한다. [설정 주입](https://github.com/roomaround/roomaround-iac/blob/develop/docs/tasks/9/design.md)의 전용 CA와 verify-full을 유지한다. API 풀 상한은 3개다. 기존 연결과 Flyway의 추가 연결 여유를 먼저 확인한다.
2. 같은 커밋에서 `./gradlew bootJar`를 실행한다. JDK 21, unzip과 timeout이 필요하다. /opt/roomaround에 scripts/dev_db.sh와 scripts/db/DevDatabase.java, build/libs/roomaround.jar 및 src/main/resources/db/migration을 함께 배치한다. DB 잠금 대기는 15초, 이행 SQL은 문장별 180초, JVM은 510초 뒤 종료를 요청하고 10초 후 강제 종료한다. 시간 초과 시 서버의 트랜잭션과 이력부터 대조한다. 이행 작업에서만 FLYWAY_URL, FLYWAY_USER, FLYWAY_PASSWORD를 주입해 `scripts/dev_db.sh check`를 실행한다. 배포 도구는 같은 세 변수를 자식 프로세스에만 전달한다. 앱 컨테이너에서 Flyway를 실행하지 않는다.
3. 이력의 순서와 [체크섬](https://documentation.red-gate.com/flyway/reference/commands/validate), [세 중복 조건과 구버전 제약](../15/design.md)을 확인한다. 이력이 없거나 V1과 V2가 누락된 환경, 미래 버전이나 실패 이력은 거부한다. 버전이나 체크섬을 임의로 덮어쓰지 않는다.

## 승인 뒤 이행

1. 대상 스키마에 쓰는 앱과 배치, 수동 작업을 멈추고 새 쓰기가 시작되지 않도록 한다. 진행 중이던 쓰기 트랜잭션이 모두 종료됐는지 확인한다. 이행과 검증이 끝날 때까지 이행 작업 외의 쓰기를 허용하지 않는다.
2. 쓰기 중단을 확인한 뒤 같은 대상의 최종 백업을 새로 만든다. 중단 시각과 백업 시각, 대상과 범위를 비공개 기록에 남긴다. 격리 환경에 복원해 이력과 체크섬, 마지막으로 커밋한 변경이 포함됐는지 원본과 대조한다. 행 수가 같아도 갱신이 누락될 수 있다.
3. 이행 직전에 쓰기 중단이 유지됐는지 확인하고 사전 검사를 다시 실행한다. 백업 이후 쓰기가 있었거나 중단을 보장할 수 없으면 승인을 무효화하고 1단계부터 다시 시작한다. 이 조건을 충족한 백업에만 RESTORE_POINT=confirmed를 지정한다.

V4 이후 알림 쓰기와 V5 이후 예약 수정은 구버전과 호환되지 않는다. 구버전 쓰기를 재개하지 않는다.

- 기본 권한이 신규 테이블에도 적용되는지 확인한다. 앱 계정은 별도 역할 멤버십 없이 직접 권한만 사용하며 Flyway 이력에 열 단위로도 쓸 수 없어야 한다.
- 별도로 승인한 실행기에서 APPROVED_TARGET=V5, RESTORE_POINT=confirmed, LEGACY_WRITERS=stopped를 확인하고 `scripts/dev_db.sh migrate`를 한 번 실행한다. 플래그는 작업자가 전제 조건을 확인했다는 표시다. 도구가 백업을 생성하거나 쓰기를 차단하지 않는다. [이행 도구](../../../scripts/db/DevDatabase.java)는 앱과 같은 JDBC 및 Flyway를 사용하고 PostgreSQL 이행분을 한 트랜잭션으로 묶는다.
- 이행 역할로 `scripts/dev_db.sh ready`가 통과해야 한다. 별도 앱 검증 프로세스에서만 동일한 변수 이름으로 앱 자격을 제공해 `scripts/dev_db.sh app`을 실행한다. API와 이행 작업에 서로의 자격을 전달하지 않는다. 실제 권한 변경이 필요하면 별도 검토한다.
- 오류가 나면 배포를 멈추고 트랜잭션, 이력과 잠금 상태를 확인한다. 이행 전이면 쓰기 정지와 데이터 충돌을 해소한 뒤 재검사한다. 커밋 후에는 호환되는 코드 수정이나 별도 승인한 복원 절차를 선택한다. 자동 repair, clean, DB 역이행은 제공하지 않는다.

## 격리 검증

PostgreSQL 15 이상에서 pg_config가 설치된 비관리자 계정으로 `scripts/test_dev_db.sh`를 실행한다. 별도 임시 클러스터에서만 테스트용 V2 생성과 데이터 변경을 수행한다. 실제 대상에 테스트 SQL을 실행하지 않는다.
