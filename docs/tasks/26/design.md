# 개발 배포는 검증한 이미지와 DB 버전을 함께 확인한다

[명세](spec.md) · [계획](plan.md) · [ADR 0008](https://github.com/roomaround/roomaround-be/wiki/ADR-0008)

## 기본 상태와 활성화 조건

2026-12-21 첫 개발 배포를 완료했다. 새 환경에서는 배포 기능이 기본적으로 꺼져 있다. 실제 배포 실행과 확인 시각은 [진행 기록](plan.md)을 참고한다. 개발 DNS, [Caddy](https://github.com/roomaround/roomaround-iac/blob/develop/docs/tasks/10/design.md), [배포 역할](https://github.com/roomaround/roomaround-iac/blob/develop/docs/tasks/8/design.md), [설정 주입](https://github.com/roomaround/roomaround-iac/blob/develop/docs/tasks/9/design.md)과 [DB 이행](https://github.com/roomaround/roomaround-be/issues/24)을 먼저 완료한다. 실제 역할과 GitHub 설정, 활성화는 별도 승인 대상이다.

1. #24와 이 변경을 develop에 반영하고 이행 후 앱 권한을 검증한다. GitHub OIDC의 저장소 고유 ID 형식과 역할별 job_workflow_ref를 확인한다. PR과 다른 브랜치에서 역할 전환이 거부되는지 검사한다.
2. 서버에서 /opt/roomaround에 관리자 소유 release.json을 두고 account, user, host, version, schema를 문자열로 지정한다. 값은 순서대로 승인 계정, 앱 DB 사용자, 개발 API 호스트명, SSM 설정 버전, 실제 이행 검증을 완료한 DB 버전이다. 최초 배포는 V5를 사용했으며, [V6 전환 절차](../94/plan.md)에서 승인 대상과 서버 도구를 함께 V6으로 전환한다. 배포 중 설정 버전을 함께 교체하지 않는다. 파일은 0600, 디렉터리는 관리자만 쓰게 한다. [워크플로와 같은 IaC 버전의 runtime.py](https://github.com/roomaround/roomaround-iac/blob/33e3f57960a6486bd09f05302b0bcb601281b25e/scripts/runtime.py)와 세 Compose 파일, 인증서와 Caddy 설정을 준비한다. [호스트 도구](../../../scripts/release.py)를 /usr/local/sbin/roomaround-deploy에 관리자 소유 0755로 설치한다. SSM Agent와 Docker, AWS CLI 및 ECR 읽기 권한을 확인한다.
3. GitHub Actions의 저장소 비밀값 DEV_AWS_ACCOUNT, DEV_INSTANCE_ID, DEV_API_HOST, DEV_MIGRATION_USER와 DEV_DB_CA_BASE64를 각각 계정, 대상 인스턴스, 호스트명, 이행 사용자와 공개 CA의 Base64로 설정한다. DB 암호는 SSM만 사용한다. 변수 DEV_MIGRATION_VERSION은 이행 설정의 버전이다. DEV_DELIVERY가 enabled이고 DEV_AUTO_MIGRATE가 approved일 때만 수동 배포를 실행한다.

## 배포 흐름

- [Deploy dev](../../../.github/workflows/manual-dev.yml)는 [실행 방법](../../../README.md#개발-서버-수동-배포)에 따라 develop에서 수동으로 시작한다. 배포는 한 번에 하나씩 진행한다. [Verify](../../../.github/workflows/verify.yml)는 대상 브랜치의 커밋을 고정해 검증하고 JAR을 하루 보존한다. DB 이행과 SSM 명령 전에는 develop과 대상 브랜치가 같은 커밋을 유지하는지 각각 확인한다.
- [이행 검사](../../../.github/workflows/migrate-dev.yml)는 대상 JAR의 이행 파일을 develop 소스와 대조한다. 다른 커밋을 배포할 때는 develop에서 이행용 JAR을 별도로 빌드한다. 공유 DB에는 develop 기준으로 migrate와 ready를 실행한다. 브랜치에만 있는 SQL은 먼저 검토와 병합을 거쳐야 한다. [게시](../../../.github/workflows/publish-dev.yml)는 ARM64 실행기에서 해당 커밋 태그가 없을 때만 이미지를 만들고 다이제스트를 반환한다.
- [배포](../../../.github/workflows/deploy-dev.yml)는 고정 SSM 문서에 다이제스트만 전달한다. 호스트는 잠금 안에서 Compose가 내부 health를 통과한 뒤 공개 HTTPS를 확인한다. 외부 실행기도 인증 없는 /api/v1/members/me의 401과 X-Roomaround-Revision 헤더가 목표 커밋과 같은지 대조한다. 호스트의 정상 상태 파일 교체 시각을 밀리초로 반환하는 X-Roomaround-Completed도 SSM 발송 직전 시각 이상이어야 한다. 실행기와 EC2의 시간 동기화가 전제다. 상태 디렉터리를 읽기 전용으로 마운트하고 관리자만 파일 내용을 읽는다. 서버와 실행기의 시간이 다르면 배포를 멈추고 시각과 실제 상태를 대조한다.

## 복구와 검증

호스트의 /opt/roomaround/deploy-status/last-good.json은 확인된 커밋과 다이제스트, 스키마를 기록한다. 이전 정상 이미지도 로컬에 보존한다. 매 배포 전 루트 여유 공간과 이미지 목록을 확인한다. 보존 대상은 실행 중 이미지와 직전 정상 이미지, 진행 중 배포 대상이다. 디스크 경보 시 세 대상을 제외하고 이 서비스의 사용하지 않는 이미지 다이제스트만 개별 확인해 제거한다. 일괄 prune은 금지한다. 기동이나 호스트의 HTTPS 확인 실패 시 같은 DB 버전의 직전 이미지만 다시 기동하고 배포는 실패로 남긴다. 최초 배포, 이전 이미지 유실과 스키마 불일치는 수동 대응한다. DB를 자동으로 되돌리지 않는다. 외부 실행기에서만 오류가 나면 SSM에서 내부 health, 실제 이미지와 상태 파일을 대조한 뒤 재시도한다.

합성 검증은 `python3 -B scripts/test_release.py`로 실행한다. 실제 첫 배포 시 검증된 커밋과 외부 응답을 대조하고 승인된 점검 시간에 실패 이미지로 복구를 확인한다. Wiki의 배포 기록에는 공개 가능한 커밋과 확인 시각만 남긴다.
