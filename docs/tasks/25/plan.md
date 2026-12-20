# 프록시 뒤의 로그인 요청 IP와 인증 설정 검증

상태: 완료 · 갱신: 2026-12-20

[명세](spec.md) · [설계](design.md)

- [x] 전달 주소 선택, 설정 누락과 IP별 HTTP 응답 검증
- [x] 독립 리뷰와 문서 검사


## 검증과 한계

- `./gradlew ktlintCheck detektCheck test --tests '*ClientAddressTest'`와 문서 검사를 실행했다.
- 격리한 사본에서 Testcontainers 설정만 로컬 PostgreSQL 15로 대체했다. 기존 인증 18건, 전달 주소 4건, 개발 프로필의 HTTP와 DB 검증 3건이 통과했다. 동일 IP의 61번째 요청은 429와 Retry-After 60을 반환하고 다른 IP는 성공했다.
- 실제 PostgreSQL 17 컨테이너를 포함한 전체 검증은 CI에서 실행한다. 개발 DB와 DNS는 변경하지 않았다. 프록시를 통한 실제 모바일 요청은 [인프라 #10](https://github.com/roomaround/roomaround-iac/issues/10)과 첫 배포 시 확인한다.

## 회고

독립 리뷰에서 Tomcat의 별도 자동 헤더 처리 설정, 상태 구성 요소 노출, 배열로 추가된 관리 경로를 발견했다. 개발 기동 시 모두 검사하고 각각 거부되는지 확인했다. 발급과 교환, 닉네임 조회까지 실제 HTTP 요청을 모의하고 DB 한도와 연결해 검사한다. 프록시와 애플리케이션이 주소의 출처를 다르게 해석하지 않도록 [ADR 0006](../../decisions/0006-trusted-proxy.md)의 단일 경로를 유지한다.
