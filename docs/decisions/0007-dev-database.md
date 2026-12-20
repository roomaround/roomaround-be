# ADR 0007 · 개발 DB 이행과 앱 권한을 분리한다

2026-12-21 · 설계 채택, 적용 전 · [이슈 #24](https://github.com/roomaround/roomaround-be/issues/24)

개발 DB의 기존 V2 데이터와 제한된 앱 계정을 유지한다. 서버가 시작할 때마다 DDL을 실행하면 서버 프로세스에 이행 자격을 보관해야 한다. 이행 실행기를 분리하고 배포는 적용된 이력이 검증됐을 때만 허용한다.

V4와 V5에 구버전 쓰기 호환성이 없어 자동 DB 복구를 제공하지 않는다. 첫 이행에는 쓰기 중단과 복원 지점이 필요하다. 무중단 요구나 다음 이행이 생기면 버전 고정과 이전 이미지 호환 조건을 재검토한다.

[실행 조건과 복구 방법](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/24/design.md)을 따른다.
