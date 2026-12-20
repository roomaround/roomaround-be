# 프록시 뒤의 로그인 요청 IP와 인증 설정 검증

[이슈 #25](https://github.com/roomaround/roomaround-be/issues/25) · [상위 이슈](https://github.com/roomaround/roomaround-be/issues/66)

## 인수 조건

- 신뢰하는 프록시 경로에서만 실제 클라이언트 주소를 반영한다. 직접 전달한 위조 헤더와 다단 프록시를 테스트한다.
- 같은 IP의 반복 요청은 429와 Retry-After를 받고 다른 IP의 정상 요청은 영향을 받지 않는지 확인한다.
- 개발 프로필의 필수 설정 누락과 health 노출 범위를 검사하고 토큰이나 이메일을 기록하지 않는다.

실제 계정 변경과 유료 리소스 생성, 외부 배포는 이번 사전 검증에 포함하지 않는다.
