# ADR 0008 · 개발 배포는 검증한 이미지와 DB 버전을 함께 확인한다

2026-12-21 · 설계 채택, 적용 전 · [이슈 #26](https://github.com/roomaround/roomaround-be/issues/26)

프로젝트의 단일 EC2에서는 새 이미지를 적용할 때 일시 중단을 허용한다. 서버에서 소스를 빌드하지 않는다. 검증한 JAR을 [ARM64 실행기](https://docs.github.com/en/actions/reference/runners/github-hosted-runners)에서 이미지로 만들고 ECR의 불변 태그와 다이제스트로 식별한다. [재사용 워크플로](https://docs.github.com/en/actions/how-tos/reuse-automations/reuse-workflows)마다 이행, 게시와 SSM 권한을 분리한다.

SSM 명령 수락만으로는 새 서버가 기동했는지 알 수 없다. 보호된 경로의 미인증 응답에 공개 커밋을 표시해 실제 HTTPS에서 판별한다. 내부 health와 외부 확인을 모두 통과해야 호스트가 정상 버전을 교체한다. 스키마 버전이 바뀌면 복구 가능 범위를 다시 검토한다.

[실행 조건과 복구 방법](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/26/design.md)을 따른다.
