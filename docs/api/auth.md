# 모바일 앱에서 로그인하고 가입하기

[이슈 #13](https://github.com/roomaround/roomaround-be/issues/13)과 [이슈 #15](https://github.com/roomaround/roomaround-be/issues/15)에서 구현한 인증 계약과 [이슈 #28](https://github.com/roomaround/roomaround-be/issues/28)의 약관 조회 계약이다. [로컬 실행](../../README.md#로컬-실행) 후 [OpenAPI](http://localhost:8080/v3/api-docs)와 [Swagger UI](http://localhost:8080/swagger-ui/index.html)로 필드와 오류 응답을 확인한다. 실제 계정 없이 전체 흐름을 보려면 [HTTP 통합 테스트](../../src/test/kotlin/com/roomaround/member/internal/auth/AuthApiTest.kt)를 읽는다.

## 로그인 시도와 다음 화면

모든 경로 앞에 `/api/v1`을 붙인다. 본문은 JSON이다. 접근 토큰은 내 정보와 로그아웃에만 `Authorization: Bearer <accessToken>`으로 보낸다. 가입 토큰과 갱신 토큰은 각각 정해진 요청 본문에만 넣는다.

| 요청 | 입력 | 성공 |
| --- | --- | --- |
| POST `/auth/attempts` | `provider`는 GOOGLE, KAKAO, APPLE 중 하나, `platform`은 ANDROID 또는 IOS. APPLE은 IOS만 허용 | 200, `attemptId`, `nonce`, `expiresAt` |
| POST `/auth/login` | `attemptId`, `idToken`, 애플은 `authorizationCode`도 필수 | 200, `nextStep`과 `signup` 또는 `session` |
| GET `/policies` | 토큰 불필요 | 200, `items`에 현행 필수 게시본 두 건 |
| GET `/policies/{policy}/versions/{version}` | 정책 코드와 정확한 버전, 토큰 불필요 | 200, 해당 게시본의 `policy`, `version`, `effectiveAt`, `url`, `required` |
| POST `/auth/signup/nickname` | `signupToken`, `nickname` | 200, `available` 불리언. 이름을 예약하지 않는다. |
| POST `/auth/signup` | 아래 가입 예시 | 200, 새 기기의 토큰 쌍 |
| POST `/auth/refresh` | `refreshToken` | 200, 교체된 토큰 쌍 |
| GET `/members/me` | 접근 토큰 | 200, `id`, `nickname`, `email` |
| POST `/auth/logout` | 접근 토큰 | 204, 현재 기기 세션 폐기 |

1. 앱은 서버가 발급한 nonce를 그대로 SDK에 전달한다. 서버는 이 값과 ID 토큰의 nonce가 일치하는지 검사한다. 시도는 5분간 한 번만 쓴다. 애플은 서버가 코드를 교환한 결과의 서명과 주체도 확인한다. 앱이 받은 애플 ID 토큰에 유효한 주소가 없으면 같은 신원의 코드 교환 결과에서 이메일을 가져온다.
2. `AUTHENTICATED`면 기존 회원이다. `session`을 보안 저장소에 보관한다. `COMPLETE_SIGNUP`이면 15분짜리 `signup.signupToken`으로 가입을 진행한다. 재로그인하면 이전 가입 토큰은 무효다.
3. `signup.email`이 있으면 앱이 가입 요청의 `email`에 그 값을 그대로 채운다. 소셜 계정에서 주소를 받지 못했거나 형식이 잘못된 경우에는 사용자가 직접 입력한다. 두 경우 모두 이메일은 필수이며 최대 254자다.
4. 이메일은 연락처로만 저장하며 형식만 검사한다. 주소 소유권은 확인하지 않는다. 로그인과 계정 식별에는 검증한 제공자와 `sub`를 사용한다. 같은 이메일로 가입해도 계정을 합치지 않는다.

## 가입 요청 예시

가입 화면에서 `GET /policies`를 호출해 필수 게시본 두 건을 조회한다. `TERMS`와 `PRIVACY`의 `version`이 각각 `signup.termsVersion`, `signup.privacyVersion`과 같은지 확인한다. 정확한 버전의 `GET /policies/{policy}/versions/{version}`에서 받은 `url`로 게시본을 표시하고, 사용자가 두 항목에 동의하면 그 버전을 제출한다. 등록된 과거 버전도 읽을 수 있다. 잘못된 정책 코드와 버전 형식은 400 `INVALID_REQUEST`, 등록되지 않은 게시본은 404 `NOT_FOUND`다. 유효한 필수 현행 게시본을 모두 설정하기 전에는 현행 조회와 신규 가입이 503 `PROVIDER_UNAVAILABLE`로 실패한다. 아래 버전은 합성 예시다. `signup.nickname`이 null이 아니면 신규 형식 검사와 중복 조회를 모두 생략하고 받은 값을 그대로 제출한다. 다른 값은 409 `STATE_CONFLICT`로 거절한다.

- 신규 닉네임은 완성형 한글 음절(2), 영문자, 숫자, `_`, `-`(각 1)로 합계 4~16이다. 한글 또는 영문자가 하나 이상 필요하다. 예를 들어 `방탈`은 4로 허용하고 `1234`는 거부한다. 공백은 사용할 수 없다.
- `signup.nickname`이 null일 때만 `POST /api/v1/auth/signup/nickname`에 `{"signupToken":"<가입 토큰>","nickname":"방탈"}`을 보낸다. `{"available":false}`면 다른 이름을 입력받는다. 대소문자를 구별하지 않는다. 조회 후 다른 사용자가 먼저 등록하면 최종 가입에서 409 `NICKNAME_TAKEN`이 온다. 토큰과 다른 입력값은 유지한다.
- 조회는 IP당 분당 60회까지다. 형식 오류는 400 `INVALID_REQUEST`, 만료되거나 사용한 가입 토큰은 400 `INVALID_SIGNUP`, 한도 초과는 429 `RATE_LIMITED`다. Apple과 Android 조합은 400 `INVALID_REQUEST`로 거절한다.
- 취향은 가입 조건에서 제외한다. 같은 분류에서 `상관없음`과 구체 항목을 함께 보내지 않는다.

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
| 400 | `INVALID_REQUEST`는 입력값을 고친다. `EMAIL_MISMATCH`는 가입 요청에 `signup.email`을 그대로 넣는다. `INVALID_LOGIN_PROOF`, `INVALID_SIGNUP`, `INVALID_REFRESH`는 로그인부터 다시 시작한다. |
| 401, 403 | `ACCESS_EXPIRED`만 한 번 갱신한다. 다른 401은 로그인부터, 403은 접근 중단으로 처리한다. |
| 409 | `NICKNAME_TAKEN`은 이름을 바꾼다. `POLICY_CHANGED`는 기존 동의를 폐기하고 재로그인하여 새로운 가입 토큰과 최신 약관을 받은 뒤 동의를 다시 확인한다. `STATE_CONFLICT`는 재로그인 후 최신 정보로 진행한다. |
| 429 | `Retry-After`를 따른다. 로그인 시도 발급은 같은 IP에서 제공자와 플랫폼 조합별로 분당 60회까지 허용한다. 같은 네트워크에서 같은 앱을 쓰면 이 한도를 공유한다. 유효한 시도의 증빙 교환은 시도별 분당 10회, 없는 시도나 만료된 시도는 별도로 IP별 분당 60회, 갱신은 세션별 분당 5회로 제한한다. |
| 500, 503 | 문의 시 요청 ID만 전달한다. 로그인 중 503이 발생하면 기존 증빙을 폐기하고 장애 해소 후 새 시도와 nonce로 다시 로그인한다. |

## 서버 설정과 배포

인증 정보와 운영 게시본 설정은 저장소 밖에서 주입한다. 개발 프로필은 [개발 테스트용 게시본](../policies/README.md)을 기본값으로 제공한다. 미등록 앱과 정책이 없는 가입은 허용하지 않는다.

- `roomaround.auth.clients.<제공자>-<플랫폼>`에 해당 토큰의 수신자를 매핑한다. 키는 `google-android`, `kakao-ios`, `apple-ios`처럼 소문자를 사용한다. 구글에서 별도 앱 ID가 있으면 `roomaround.auth.google-presenters.android`와 `.ios`에 각각 허용할 azp 목록을 설정한다. 카카오는 OIDC를 사용한다.
- 애플은 iOS에서만 지원한다. `roomaround.auth.apple.team-id`, `roomaround.auth.apple.key-id`, `roomaround.auth.apple.private-key`(PEM 헤더·줄바꿈 없는 단일 행 Base64 PKCS#8 DER)를 공급해 요청마다 ES256 `client_secret` JWT를 동적으로 생성한다. [인가 코드 교환](https://developer.apple.com/documentation/SigninwithAppleRESTAPI/Generate-and-validate-tokens) 후 받은 갱신 토큰은 별도 32바이트 키를 Base64로 주입한 `roomaround.auth.apple.key`로 암호화한다. 기존 데이터를 복호화할 수 있도록 키를 보관한다.
- `roomaround.auth.terms-version`, `roomaround.auth.privacy-version`에 현행 게시본의 버전을 지정한다. `roomaround.auth.policy-publications` 목록에 정책별 게시본을 구성한다. 각 항목에는 `policy`(TERMS, PRIVACY 또는 MARKETING), `version`(1~64자의 영문, 숫자, `.`, `_`, `~`, `-`, 단독 `.` 및 `..` 제외), `effective-at`(UTC 시각), `url`(공개 HTTPS 주소)을 지정한다. 예를 들어 합성 게시본을 외부 YAML 설정에 다음과 같이 구성할 수 있다. 실제 게시 전에는 아래 값을 사용하지 않는다.

```yaml
roomaround:
  auth:
    terms-version: v1
    privacy-version: v2
    policy-publications:
      - policy: TERMS
        version: v1
        effective-at: "2026-12-01T00:00:00Z"
        url: https://example.org/terms/v1
      - policy: PRIVACY
        version: v2
        effective-at: "2026-12-02T00:00:00Z"
        url: https://example.org/privacy/v2
```

- 개발 서버에서는 외부 인증 설정의 두 현행 버전을 `dev-v1`로 지정하면 개발용 게시본을 사용한다. 새 게시본의 URL은 `develop`에 반영 후 실제 접근 가능 여부를 확인한다. 운영에는 확정한 별도 버전을 등록한다.
- 버전별 게시본을 보존하고 문서 내용이나 URL이 달라지면 새 버전을 등록한다. 현행 버전 설정을 변경하면 가입 응답과 현행 목록이 함께 변경된다. 적용 시각은 게시본 정보이며 현행 버전은 설정으로 명시한다. 가입에 필요한 두 정책을 각각 등록해야 한다. 마케팅의 현행 정책과 별도 동의 기능은 추후 확정한다. 기존 버전만 설정된 환경은 게시본을 추가할 때까지 신규 가입과 현행 조회를 503으로 처리하며 활성 회원의 로그인은 계속 가능하다.
- V1과 V2 다음에 [V3](../../src/main/resources/db/migration/V3__member_auth.sql)를 적용한다. [V4 적용 전 확인 사항](../tasks/15/design.md)을 확인한다. 기존 계정은 PENDING으로 시작하고 소셜 재인증과 필수 정보 확인 후 활성화한다. 구버전으로 복원할 때는 인증 경로를 닫고 데이터와 암호화 키는 유지한다. 이미 적용한 SQL은 고치지 않는다.
- 앱을 공개하기 전에 실제 SDK별 nonce, 수신자와 요청자, 애플 재로그인, 이메일 제공 여부에 따른 가입 화면, 프록시 뒤의 IP 구분을 확인한다. 외부 연결 해제와 탈퇴 처리는 별도 작업이다.

### 개발 서버의 요청 주소

배포 시 `SPRING_PROFILES_ACTIVE=dev`와 `ROOMAROUND_PROXY_ADDRESS`에 해당하는 Caddy 전용 고정 IPv4 주소를 지정한다. 서버 포트를 호스트에 공개하지 않고 두 컨테이너만 해당 네트워크를 사용한다. Docker가 임의로 부여한 주소나 게이트웨이를 신뢰하지 않는다. DNS 전용으로 연결하며 [Caddy의 기본 전달 정책](https://caddyserver.com/docs/caddyfile/directives/reverse_proxy#defaults)을 유지한다.

- 인증 시도, 증빙 교환과 닉네임 확인에서는 실제 상대가 Caddy일 때만 단일 `X-Forwarded-For` 주소를 사용한다. 값이 없거나 여러 개이면 400으로 거절한다. 직접 접속 시 전달 헤더를 무시한다.
- 개발 환경은 최소 한 개의 유효한 앱 ID 설정과 두 정책 버전이 필요하다. Apple iOS를 설정할 때는 코드 교환용 비밀값과 Base64로 인코딩한 32바이트 저장 키도 필요하다. 설정 형식만 검사하므로 실제 SDK 로그인은 별도로 확인한다.
- Spring의 전달 헤더 자동 처리와 상태 상세 노출은 끈다. Caddy는 관리 경로를 외부에 공개하지 않는다. 다단 프록시가 필요해지면 전달 규칙과 테스트를 함께 변경한다.
