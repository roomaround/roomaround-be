# ADR 0005 · API 서버는 검증한 실행 JAR로 만든 비루트 이미지를 사용한다

2026-12-20 · 채택 · [백엔드 #23](https://github.com/roomaround/roomaround-be/issues/23)

## 결정

[개발 서버](https://github.com/roomaround/roomaround-iac/wiki/ADR-0002)는 1 GiB ARM64로 시작한다. 서버에서 Gradle을 실행하면 배포 중 메모리를 더 쓰고 실행할 파일이 CI 결과와 달라질 수 있다. JDK 21에서 만든 실행 JAR만 빌드에 전달하고 플랫폼별 JRE 21로 실행한다. 이미지는 다이제스트로 고정하고 업데이트 PR에서 두 플랫폼을 검증한다.

## 대가와 재검토

앱 한도는 512 MiB, 힙 상한은 256 MiB로 시작한다. 동시 요청 수, 네이티브 메모리와 GC 지연은 실제 서버에서 다시 측정한다. 배포 중에는 단일 서버의 일시 중단을 허용한다. 네이티브 의존성에서 문제가 생기면 베이스 이미지와 아키텍처를 다시 검토한다. [실행 가이드](https://github.com/roomaround/roomaround-be/blob/develop/docs/container.md)를 따른다.
