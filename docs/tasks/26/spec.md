# develop 병합 시 개발 서버 자동 배포와 이전 이미지 복구

[이슈 #26](https://github.com/roomaround/roomaround-be/issues/26) · [설계](design.md) · [계획](plan.md)

검증한 develop 푸시만 ARM64 이미지를 게시한다. 게시와 DB 검사, 배포 역할을 나누고 동시에 두 버전을 배포하지 않는다. 외부 HTTPS, 내부 health, 이미지 버전을 확인하고 실패하면 같은 스키마에서 검증한 직전 이미지로만 복구한다. DB는 자동 복구하지 않는다.

실제 DB 쓰기, 계정 변경과 서버 배포는 승인 뒤 진행한다. 계정 정보와 사용자 데이터는 결과에 포함하지 않는다.
