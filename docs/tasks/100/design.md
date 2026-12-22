# 개발 이행과 배포 전환 설계

[명세](spec.md) · [계획](plan.md) · [V6 전환 기록](../94/plan.md)

## 개발 DB 이행

Landit처럼 API 기동과 이행을 분리한다. 검증된 develop 실행의 JAR에 포함된 SQL과 체크아웃 파일이 일치해야 한다. 최신 develop SHA를 확인하고 승인된 개발 자동 이행 설정에서만 실행한다. IaC의 고정된 runtime.py에서 migrate 역할의 STS, SSM 버전, 사용자 및 개발 DB TLS 검증을 재사용한다. 기존 V5 고정 실행 모드는 사용하지 않는다.

이행 프로세스는 Flyway의 원래 잠금 외에 PostgreSQL 세션 advisory lock으로 사전 검사, migrate, 사후 검사를 직렬화한다. 소스 번호와 적용 성공 이력은 V1부터 연속이어야 하며 실제 installed_rank와 체크섬을 확인한다. 기존 SQL의 변경은 CI Git 비교에서도 거부한다. 실제 개발 DB는 V6 이상 온라인 호환 기준을 충족해야 한다. V1~V5의 쓰기 중단 필요 이행과 신규 공유 DB 프로비저닝은 기존 [개발 DB 절차](../24/design.md)를 따른다.

V7의 기존 후기 작성 시각은 NULL로 남고 신규 INSERT에는 기본값이 적용된다. V8의 파티 컬럼 및 추천 invalidated에는 기본값이 있어 이전 코드의 명시적 컬럼 INSERT가 가능하다. V8 기능이 기록한 새 상태를 구버전이 해석하지 못할 수 있으므로 다른 스키마 버전의 자동 이미지 복구를 막는다. 비트랜잭션 SQL, 기존 열/제약/데이터의 비호환 변경은 자동 이행 대상으로 승인하지 않고 별도 전환 계획과 검사 후 적용한다. V7/V8 그룹 트랜잭션의 검증은 모든 미래 SQL의 원자성을 보장하지 않는다.

## 배포 및 인계

- 승인 전 실제 공유 DB와 API를 변경하지 않는다. 총괄이 V6 이상 실제 이력, 동일 DB와 사용자 역할, 복구 가능한 백업 및 복원 검증, 연결 여유, 기존 API의 V7/V8 호환성을 확인한다. 실제 이력이 V6 미만이면 기존 수동 단계의 승인을 별도로 적용한다.
- 기존 migrate 역할은 SSM migration config만, API 인스턴스 역할은 API config만 조회한다. migration 사용자가 소유한 history에 API 사용자의 SELECT만 별도 승인 후 부여한다. INSERT/UPDATE/DELETE/TRUNCATE/REFERENCES/TRIGGER 및 열 단위 쓰기, 소유권/역할 membership은 금지한다. 관리자 역할 및 실제 업무 테이블·뷰·sequence 권한과 신규 객체의 기본 권한을 대조한다. 기존 운영 환경은 변경하지 않는다.
- 호스트의 관리자 소유 /usr/local/sbin/roomaround-deploy를 검증된 scripts/release.py로 교체한다. /opt/roomaround/runtime.py는 기존 검증 버전으로 유지하며 그 fetch 계약을 사용한다. release.json의 고정 schema 값은 새 실행기가 읽지 않으며 last-good의 실제 과거 기록은 보존한다. IaC modules/dev-delivery/deploy.tf의 ImageDigest 단일 입력과 IAM 정책은 유지하고 SSM 실행 제한 timeoutSeconds를 600초에서 840초로 늘리는 연계 변경이 필요하다. 이미지 준비, 후보 검사, 최대 160초 Compose 기동, 동일 스키마 복구 검사 및 재기동을 합한 최악 경로가 600초를 넘을 수 있다. SSM 명령 전달 제한 60초도 포함해 BE HTTPS 대기 한도는 920초, deploy job은 20분으로 맞춘다. 미리 기존 실행 파일, 설정 및 공개 상태를 보존한다.
- 호스트의 기존 API와 동시에 최대 256MiB 한도 검사 컨테이너를 잠시 실행할 수 있는지 확인한다. API 역할로만 이행 이력과 업무 객체 권한을 읽으며 실제 스키마가 이미지 라벨과 같아야 기존 컨테이너를 교체한다. 기동 시 다시 검증하고 dev 프로필에서 파티 HTTP를 활성화한다. HTTPS 401, revision, schema, 완료 시각 및 Compose health 성공 뒤 last-good에 실제 버전을 기록한다. 다른 스키마 또는 실제 이력 불일치 시 자동 복구하지 않는다.
- 위 전제 및 설정 검증 뒤 DEV_AUTO_MIGRATE=approved와 DEV_DELIVERY=enabled를 적용한다. migrate-dev, publish-dev, deploy-dev의 순서와 실제 최신 SHA, 실제 이력, API 역할의 권한, 공개 건강 응답을 확인한다. 실행 중 승인 취소나 오류가 발생하면 후속 배포를 막고 이력·백업·기존 API 상태부터 확인한다. 자동 repair/clean/DB 역이행은 제공하지 않는다.
- 연계 작업은 BE 변경과 호스트 설치·권한·실제 적용을 함께 검토할 수 있는 IaC/개발 환경 이슈 하나로 총괄이 지정한다. #91의 협업 문서와 봇 설정은 그 PR에 맡기고, 새 Worktree 순번 정책과 자동 병합 정책을 같은 문서에 합의된 내용으로 반영한다.

## CI와 모바일 명세

기능별 정의를 통합하는 생성기를 사용하고 실제 API 검증을 통과한 동일 develop SHA의 명세만 전용 mobile-api-docs 브랜치에 게시한다. 고정 링크는 자동 게시 결과를 가리키며 첫 게시 성공 이전에는 새 URL 확인이 필요하다. PR 검사도 실제 merge ref의 Git 이행 검증을 수행한다. 제한된 Markdown 전용 변경만 코드 검사에서 제외하고 develop 및 main 통합 검증은 전체 수행한다.
