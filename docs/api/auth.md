# 모바일 앱에서 로그인하고 가입하기

[이슈 #13](https://github.com/roomaround/roomaround-be/issues/13)에서 구현한 계약이다. [로컬 실행](../../README.md#로컬-실행) 후 [OpenAPI](http://localhost:8080/v3/api-docs)와 [Swagger UI](http://localhost:8080/swagger-ui/index.html)로 필드와 오류 응답을 확인한다. 실제 계정 없이 전체 흐름을 보려면 [HTTP 통합 테스트](../../src/test/kotlin/com/roomaround/member/internal/auth/AuthApiTest.kt)를 읽는다.

## 로그인 시도와 다음 화면

모든 경로 앞에 `/api/v1`을 붙인다. 본문은 JSON이다. 접근 토큰은 내 정보와 로그아웃에만 `Authorization: Bearer <accessToken>`으로 보낸다. 가입 토큰과 갱신 토큰은 각각 정해진 요청 본문에만 넣는다.

| 요청 | 입력 | 성공 |
| --- | --- | --- |
| POST `/auth/attempts` | `provider`는 GOOGLE, KAKAO, APPLE 중 하나, `platform`은 ANDROID 또는 IOS | 200, `attemptId`, `nonce`, `expiresAt` |
| POST `/auth/login` | `attemptId`, `idToken`, 애플은 `authorizationCode`도 필수 | 200, `nextStep`과 `signup` 또는 `session` |
| POST `/auth/email/send` | `signupToken`, `email` | 204, 인증 코드 전송 |
| POST `/auth/email/verify` | `signupToken`, 앞자리 0을 보존한 8자리 문자열 `code` | 204, 해당 주소 확인 |
| POST `/auth/signup` | 아래 가입 예시 | 200, 새 기기의 토큰 쌍 |
| POST `/auth/refresh` | `refreshToken` | 200, 교체된 토큰 쌍 |
| GET `/members/me` | 접근 토큰 | 200, `id`, `nickname`, `email` |
| POST `/auth/logout` | 접근 토큰 | 204, 현재 기기 세션 폐기 |

1. 앱은 서버가 발급한 nonce를 그대로 SDK에 전달한다. 서버는 이 값과 ID 토큰의 nonce가 일치하는지 검사한다. 시도는 5분간 한 번만 쓴다. 애플은 서버가 코드를 교환한 결과의 서명과 주체도 확인한다.
2. `AUTHENTICATED`면 기존 회원이다. `session`을 보안 저장소에 보관한다. 나머지 두 경우에는 15분짜리 `signup.signupToken`으로만 가입을 진행한다. 재로그인하면 이전 가입 토큰은 무효다.
3. `VERIFY_EMAIL`이면 이메일을 입력받아 전송과 확인을 차례로 호출한다. 코드는 5분간 최대 5회 시도할 수 있다. 같은 신원은 60초 후 다시 보낼 수 있다. `COMPLETE_SIGNUP`이면 이미 확인된 `signup.verifiedEmail`을 사용할 수 있다. 다른 주소를 쓰려면 새 주소를 인증한다.
4. 제공자가 인증한 이메일을 사용할 때도 가입 요청에 해당 주소를 명시한다. [구글](https://developers.google.com/identity/sign-in/android/backend-auth)은 Gmail 또는 조직 도메인을 확인할 수 있는 주소만 자동 인정한다. [카카오](https://developers.kakao.com/docs/ko/kakaologin/rest-api)와 [애플](https://developer.apple.com/documentation/signinwithapple/receiving-a-users-identity-token)도 검증한 ID 토큰에 이메일과 인증 표시가 있어야 한다. 같은 이메일이라도 제공자와 `sub`가 다르면 별도 회원이다.

## 가입 요청 예시

예시의 버전은 실제 약관 버전으로 사용하지 않는다. 앱이 보여 준 약관 버전과 `signup.termsVersion`, `signup.privacyVersion`이 같은지 확인한 뒤 사용자가 두 항목에 동의해야 한다. 신규 닉네임은 공백만 있거나 앞뒤 공백이 있으면 거부하며 길이는 40자 이하다. 기존 닉네임이 내려오면 그 값을 유지한다.

```json
{
  "signupToken": "<가입 단계에서 받은 값>",
  "email": "player@example.org",
  "nickname": "방탈출첫날",
  "consents": {
    "termsVersion": "v1",
    "privacyVersion": "v2",
    "acceptTerms": true,
    "acceptPrivacy": true
  }
}
```

취향 입력을 건너뛰면 `preferences`를 생략한다. 입력할 때는 `{"genres":["추리"],"difficulties":[],"fear":"낮음","regions":[]}`처럼 보낸다. 알 수 없는 지역, 닉네임 중복 등으로 실패하면 회원 생성과 동의도 함께 취소된다.

## 재시도와 오류

토큰 쌍에는 `accessToken`, `refreshToken`, `expiresAt`, `refreshExpiresAt`이 있다. 접근은 최대 15분, 기기 세션은 최초 로그인부터 30일이다. 갱신은 기기마다 동시에 하나만 실행한다. 성공하면 두 토큰을 모두 교체한다. 사용한 갱신 토큰을 재전송하면 그 기기의 새 토큰까지 폐기되므로 응답을 잃으면 재로그인한다. [갱신 토큰 회전 원칙](https://www.rfc-editor.org/rfc/rfc9700.html#section-4.14)을 따른다.

지원하지 않는 Accept와 Content-Type은 각각 406과 415로 거부한다. 이때는 오류 본문에 의존하지 않는다. 인증 오류는 `application/problem+json`의 `status`, `code`, `title`, `requestId`, `errors`로 구분한다. 인증 정보와 이메일을 로그나 URL에 남기지 않는다.

| HTTP | 앱이 취할 행동 |
| --- | --- |
| 400 | `EMAIL_VERIFICATION_REQUIRED`는 주소를 확인하고 `INVALID_EMAIL_CODE`는 새 코드가 필요한지 확인한다. `INVALID_LOGIN_PROOF`, `INVALID_SIGNUP`, `INVALID_REFRESH`는 로그인부터 다시 시작한다. |
| 401, 403 | `ACCESS_EXPIRED`만 한 번 갱신한다. 다른 401은 로그인부터, 403은 접근 중단으로 처리한다. |
| 409 | `NICKNAME_TAKEN`은 이름을 바꾼다. `POLICY_CHANGED`와 `STATE_CONFLICT`는 재로그인 후 최신 정보로 진행한다. |
| 429 | `Retry-After`를 따른다. 로그인 시도와 교환은 IP별 각각 분당 60회, 발송은 IP별 10회와 주소별 3회, 갱신은 세션별 5회로 제한한다. |
| 500, 503 | 문의 시 요청 ID만 전달한다. 제공자 장애와 설정 누락은 `PROVIDER_UNAVAILABLE`로 처리한다. |

## 서버 설정과 배포

서버 설정은 저장소 밖에서 주입한다. 미등록 앱과 정책이 없는 가입은 허용하지 않는다.

- `roomaround.auth.clients.<제공자>-<플랫폼>`에 해당 토큰의 수신자를 매핑한다. 키는 `google-android`, `kakao-ios`, `apple-ios`처럼 소문자를 사용한다. 구글에서 별도 앱 ID가 있으면 `roomaround.auth.google-presenters.android`와 `.ios`에 각각 허용할 azp 목록을 설정한다. 카카오는 OIDC를 사용한다.
- 애플은 `roomaround.auth.apple.secrets.ios`와 `.android`에 각각 해당 앱의 유효한 클라이언트 시크릿을 공급한다. Android는 `roomaround.auth.apple.redirect`도 필요하다. [인가 코드 교환](https://developer.apple.com/documentation/SigninwithAppleRESTAPI/Generate-and-validate-tokens) 후 받은 갱신 토큰은 별도 32바이트 키를 Base64로 주입한 `roomaround.auth.apple.key`로 암호화한다. 기존 데이터를 복호화할 수 있도록 키를 보관한다.
- `roomaround.auth.terms-version`, `roomaround.auth.privacy-version`에 게시한 약관 버전을 지정한다. 직접 입력한 주소 확인에는 `roomaround.auth.sender`, `spring.mail.host`, 포트, 인증과 TLS 설정이 필요하다. 메일 장애는 전체 서버 상태 확인에서 제외한다.
- V1과 V2 다음에 [V3](../../src/main/resources/db/migration/V3__member_auth.sql)를 적용한다. 기존 계정은 PENDING으로 시작하고 소셜 재인증과 필수 정보 확인 후 활성화한다. 구버전으로 복원할 때는 인증 경로를 닫고 데이터와 암호화 키는 유지한다. 이미 적용한 SQL은 고치지 않는다.
- 앱을 공개하기 전에 실제 SDK별 nonce, 수신자와 요청자, 애플 재로그인, SMTP 수신, 프록시 뒤의 IP 구분을 확인한다. 외부 연결 해제와 탈퇴 처리는 별도 작업이다.
