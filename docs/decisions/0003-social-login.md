# ADR 0003 · 소셜 로그인 검증과 서비스 세션을 분리한다

2026-12-15 · 채택한 설계, 구현 전 · [이슈 #11](https://github.com/roomaround/roomaround-be/issues/11)

## 결정

구글, 카카오, 애플의 OpenID Connect ID 토큰을 서버가 검증한다. Spring Security가 이후 요청에서 방방곳곳의 불투명한 Bearer 접근 토큰을 검증한다. 세션은 PostgreSQL에 저장한다. Supabase는 PostgreSQL 호스팅에 사용한다. 앱은 DB에 직접 접속하지 않는다.

같은 이메일로 구글과 카카오에 로그인해도 두 신원을 자동으로 합치지 않는다. 제공자별로 검증된 `(provider, sub)`를 [회원 식별자](https://github.com/roomaround/roomaround-be/blob/develop/src/main/kotlin/com/roomaround/member/Members.kt)에 대응시킨다. 회원 간 참조는 내부 UUID를 유지한다. 이 선택은 [기존 회원 경계](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/6/design.md)와 일치한다.

## 비교한 대안

| 판단 기준 | Supabase Auth와 Spring 검증 | Spring에서 제공자 직접 연동 |
| --- | --- | --- |
| 앱 로그인 | [구글](https://supabase.com/docs/guides/auth/social-sign-in/auth-google), [카카오](https://supabase.com/docs/guides/auth/social-sign-in/auth-kakao), [애플](https://supabase.com/docs/guides/auth/social-sign-in/auth-apple)을 지원한다. | 세 제공자의 SDK와 토큰 검증을 각각 시험해야 한다. |
| 계정 연결 | [같은 이메일의 신원을 자동 연결](https://supabase.com/docs/guides/auth/auth-identity-linking)할 수 있다. 한 Auth 사용자 ID가 여러 소셜 신원을 대표할 수 있다. | 회원 모듈에서 연결 정책을 통제한다. 이메일이 없거나 릴레이 주소여도 같은 기준을 적용한다. |
| 세션과 운영 | 세션 발급·갱신을 위임한다. 앱 서버도 토큰과 업무 권한을 검사해야 한다. | 회전, 재사용 탐지, 로그아웃, 키 변경과 장애 대응까지 직접 운영한다. |

관리형 방식은 초기 구현량을 줄인다. 다만 서로 다른 신원을 하나의 Auth 사용자로 취급하면 본인 확인 없이 다른 제공자로 기존 회원 데이터를 열 수 있는지 별도로 입증해야 한다. 현재는 자동 병합 금지를 우선한다. 같은 사람이 여러 제공자로 가입해 별도 계정을 갖는 불편은 남는다. 명시적 연결과 해제는 두 계정의 소유 확인 및 충돌 정책을 정한 뒤 추가한다.

## 세션 선택과 대가

단일 서버에서 로그아웃과 탈퇴를 다음 요청에 반영하려고 매 요청마다 활성 세션을 조회한다. [Spring Security의 OpaqueTokenIntrospector](https://docs.spring.io/spring-security/reference/servlet/oauth2/resource-server/opaque-token.html)를 DB 조회 구현으로 교체한다. 요청마다 소셜 제공자에게 인증을 요청하지 않는다. 자체 완결형 JWT는 조회를 줄일 수 있지만 만료 전에 차단하려면 별도 상태가 필요하다.

DB 지연이 병목으로 관측되거나 여러 서비스가 독립적으로 검증해야 하면 수명 짧은 서명 토큰을 재검토한다. 자동 연결 정책이 바뀌거나 관리형 서비스로 동일한 경계를 보장할 수 있다면 Supabase Auth도 다시 평가한다.

[제공자별 검증과 세션 수명](https://github.com/roomaround/roomaround-be/blob/develop/docs/tasks/11/design.md) · [API 공통 규격](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/conventions.md)
