# 소셜 인증 개발 환경 준비 상태 대조

상태: 보류 · 갱신: 2026-12-21

[명세](spec.md), [이슈 #30](https://github.com/roomaround/roomaround-be/issues/30)

## 진행 상황

- [x] 원격 `develop`과 시작 커밋의 일치를 확인하고 BE 소스 및 기존 FE 안내를 대조했다.
- [x] 제공자 공식 문서와 SDK의 nonce 지원 조건, 콘솔 조회 접근 여부를 확인했다.
- [ ] 실제 제공자 콘솔의 클라이언트 등록, 동의 상태와 개발 환경 설정을 대조한다.
- [ ] FE 개발 앱의 복귀 경로, 실제 ID 토큰 클레임과 회원가입 동선을 확인한다.
- [x] 문서 검사 테스트 및 문서·Wiki 생성 검사를 완료했다. 독립 리뷰 결과는 연결된 PR에서 확인한다.

## 확인 기준과 증빙

2026-12-21 기준 원격 `develop`은 [c3a8b173561bd50aea784de489c972a0ef1a9dd2](https://github.com/roomaround/roomaround-be/commit/c3a8b173561bd50aea784de489c972a0ef1a9dd2)였다. 아래 BE 판단은 그 소스의 정적 확인 결과다. 제공자 공식 자료도 같은 날 조회했다.

기존 팀용 FE 안내는 2026-12-17 작성본을 읽었다. 여기에는 Google Web/iOS 및 카카오 iOS 등록, 카카오 Android 패키지 등록과 Google Android 등록/카카오 Android 키 해시 작업 대기가 기재되어 있다. 또한 모의 토큰을 사용한 iOS 확인이 기재되어 있다. 과거 안내의 기록이며 이번 작업에서 다시 확인한 콘솔 또는 테스트 결과는 아니다. 실제 FE 프로젝트의 SDK 버전과 실행 결과는 확보하지 못했다.

Google Auth Platform의 Clients 화면과 카카오디벨로퍼스 앱 관리 화면에 접근했으나 각각 계정 로그인 화면으로 이동했다. 현재 조회 세션에서 두 앱의 콘솔 설정을 확인할 수 없었다. 계정 인증이나 설정 변경은 수행하지 않았다. 개발 서버에 주입된 설정과 실제 사용자 로그인도 미확인이다.

## BE와 FE 설정 계약

[AuthSettings.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/AuthSettings.kt)는 제공자·플랫폼 조합에 수신자를 매핑한다. [SocialProofs.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/SocialProofs.kt)는 Google 및 카카오의 공개키를 사용해 RS256 서명을 검증하고 발급자, `sub`, 만료 시각, 발급 시각과 유효 시작 시각, nonce, `aud`를 검사한다. 발급 시각은 필수이며 미래 60초 이내만 허용한다. Google 발급자는 `accounts.google.com` 또는 `https://accounts.google.com`, 카카오는 `https://kauth.kakao.com`이다.

| 설정 키 | FE 안내에서 확인한 값의 종류와 BE 기대 조건 | 현재 상태 |
| --- | --- | --- |
| `roomaround.auth.clients.google-android` | Credential Manager의 `setServerClientId`에 설정하는 Web OAuth 클라이언트 ID와 토큰 `aud`가 일치해야 한다. Android 앱 등록은 패키지와 서명 인증서 SHA-1 기준이다. | 설정 방향 일치, Android 클라이언트 등록과 서버 값 미확인 |
| `roomaround.auth.clients.google-ios` | `GIDServerClientID`에 사용하는 Web OAuth 클라이언트 ID가 수신자다. `GIDClientID`는 iOS OAuth 클라이언트 ID이며 별도 역할이다. | 설정 방향 일치, 콘솔과 서버 값 미확인 |
| `roomaround.auth.google-presenters.android`, `.ios` | 플랫폼별 허용 Google 요청자 목록. 앱별 OAuth 클라이언트 ID로 `azp`가 발급되는 경우 해당 플랫폼의 목록에 정확히 등록되어야 한다. | FE 안내에 서버 요청자 목록과 검증 분기가 명시되지 않음, 실제 `azp`와 서버 목록 미확인 |
| `roomaround.auth.clients.kakao-android`, `.kakao-ios` | Kakao SDK 초기화에 사용하는 네이티브 앱 키가 `aud`다. 앱이 실제 선택한 키를 각 플랫폼 키에 대응시킨다. | FE 안내의 SDK 초기화 방향 일치, 실제 OIDC 활성화 및 서버 값 미확인 |
| `roomaround.auth.terms-version`, `roomaround.auth.privacy-version` | 가입 화면에 표시한 두 정책 버전과 서버 응답의 버전이 일치해야 한다. | 개발 서버 주입 값 미확인 |

Google의 `azp`는 ID 토큰 요청 주체를 뜻한다. BE는 `aud`가 로그인 시도에 저장된 단일 수신자와 정확히 일치하고 현재 설정도 같은지 확인한다. Google의 플랫폼별 요청자 목록이 비어 있으면 `azp` 없음 또는 `aud`와 동일한 값만 허용하며, 목록이 있으면 `azp`가 반드시 목록에 포함되어야 한다. 목록을 비워 둔 채 별도 앱의 `azp`가 발급되거나 잘못된 플랫폼 목록을 사용하면 로그인은 400 `INVALID_LOGIN_PROOF`로 실패한다. 카카오에는 별도 `azp` 분기가 없다. 실제 앱에 발급되는 `azp`의 존재와 값 종류를 확인한 뒤 목록을 결정해야 한다. [Google OIDC 클레임](https://developers.google.com/identity/openid-connect/openid-connect), [카카오 ID 토큰 페이로드](https://developers.kakao.com/docs/ko/kakaologin/rest-api#request-token)

[AuthSettings.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/AuthSettings.kt)의 기본 클라이언트 및 요청자 맵은 비어 있다. 등록되지 않은 플랫폼 시도는 503 `PROVIDER_UNAVAILABLE`이다. [개발 환경 설정 검사](../../../src/main/kotlin/com/roomaround/member/internal/auth/ClientAddress.kt)는 허용된 앱 설정 중 하나 이상의 비공백 값과 정책 버전 등을 확인한다. 따라서 개발 프로필 기동 성공만으로 두 제공자의 모든 플랫폼 등록이나 실제 토큰 검증 성공을 판단할 수 없다.

### 복귀 경로와 nonce

[Login.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/Login.kt)와 [인증 계약](../../api/auth.md)의 흐름은 `POST /api/v1/auth/attempts`에서 `provider`, `platform`을 보내고 5분짜리 `attemptId`, `nonce`를 받는 방식이다. FE는 인증을 시작하기 전에 발급받은 nonce 원문을 SDK 요청에 전달한다. BE는 토큰 속 nonce 문자열의 SHA-256 해시를 저장한 해시와 비교한다. 앱에서 따로 생성하거나 변환한 nonce, 누락된 nonce, 다른 시도에 속한 nonce는 400 `INVALID_LOGIN_PROOF`로 거절된다. 검증에 성공한 시도는 한 번만 소비된다. `POST /api/v1/auth/login`에는 같은 `attemptId`와 새로 받은 OIDC `idToken`을 전송한다.

| 제공자·플랫폼 | 공식 조건 및 기존 FE 안내 대비 필요한 확인 |
| --- | --- |
| Google Android | `GetGoogleIdOption`의 `setServerClientId`와 `setNonce`를 함께 사용한다. 기존 안내는 서버 ID 및 nonce 전달을 요구한다. 사용하는 SDK에서 실제로 서버 nonce를 넣는지 확인한다. [Credential Manager](https://developer.android.com/identity/sign-in/credential-manager-siwg-implementation) |
| Google iOS | iOS OAuth 클라이언트 ID를 역순으로 구성한 URL scheme을 등록하고 앱 복귀 URL을 `GIDSignIn.sharedInstance.handle`로 전달한다. 기존 안내는 scheme 등록을 설명하지만 실제 핸들러와 SDK 버전 증빙은 없다. 공식 GoogleSignIn-iOS 9.0.0부터 사용자 지정 nonce를 전달할 수 있으므로 앱이 네이티브 SDK 및 래퍼에서 이를 지원하는 버전과 메서드를 사용하는지 확인한다. [iOS 설정](https://developers.google.com/identity/sign-in/ios/start-integrating), [복귀 처리](https://developers.google.com/identity/sign-in/ios/sign-in), [SDK 9.0.0 릴리스](https://github.com/google/GoogleSignIn-iOS/releases/tag/9.0.0) |
| 카카오 Android | 네이티브 앱 키로 초기화하고 해당 scheme과 호스트 `oauth`를 `AuthCodeHandlerActivity`에 등록한다. 카카오톡 및 카카오계정 로그인에 서버 nonce를 전달하는 경로를 확인한다. [Android 로그인](https://developers.kakao.com/docs/ko/kakaologin/android) |
| 카카오 iOS | 네이티브 앱 키에 대응하는 scheme만 URL Types에 등록한다. 기본 로그인 복귀 URI의 호스트는 `oauth`다. 카카오톡 복귀 시 `AuthApi.isKakaoTalkLoginUrl`로 확인해 `AuthController.handleOpenUrl`로 전달한다(SceneDelegate 또는 SwiftUI `onOpenURL`). 기존 안내의 scheme 방향은 공식 조건과 일치하며 실제 핸들러, 두 로그인 방식의 nonce 전달 및 ID 토큰 반환은 미확인이다. [iOS 시작하기](https://developers.kakao.com/docs/ko/ios/getting-started), [iOS 로그인](https://developers.kakao.com/docs/ko/kakaologin/ios) |

카카오 OIDC가 활성화되어 있어야 SDK가 ID 토큰을 발급한다. 추가 동의 요청처럼 scope를 명시하는 경우 `openid`도 포함해야 한다. 유효한 ID 토큰이 없으면 현재 BE의 로그인 증빙 교환을 완료할 수 없다. [카카오 로그인 설정](https://developers.kakao.com/docs/ko/kakaologin/prerequisite), [OIDC 활용](https://developers.kakao.com/docs/ko/kakaologin/utilize)

### 이메일이 없는 가입

[SocialProofs.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/SocialProofs.kt)는 문자열 이메일을 [SignupInput](../../../src/main/kotlin/com/roomaround/member/internal/auth/AuthTypes.kt)의 규칙(필수, 최대 254자, 이메일 형식)으로 검사한다. 없거나 규칙에 맞지 않으면 null을 반환한다. `email_verified`는 주소 채택의 조건이 아니다. [Signup.kt](../../../src/main/kotlin/com/roomaround/member/internal/auth/Signup.kt)는 검증된 제공자와 `sub`를 기준으로 회원을 식별하고 ACTIVE 회원은 곧바로 세션을 발급한다. 신규 및 PENDING 회원은 가입 토큰과 nullable `signup.email`을 받는다.

- `signup.email`이 있으면 가입 요청에 그대로 제출해야 한다. 임의로 다른 주소를 제출하면 400 `EMAIL_MISMATCH`다.
- 이메일이 null이면 직접 입력하고, 가입 요청 이메일 누락이나 형식 오류는 거절된다. 두 필수 정책 동의와 필수 닉네임도 필요하다. 가입 성공 시 주소는 연락처로 저장하며 같은 주소로 계정을 합치지 않는다.
- 현재 FE 안내는 위 분기와 인증 메일 발송 제외에 부합한다. Google OIDC의 이메일은 요청한 scope에 따라 제공되며 카카오도 이메일 동의 및 유효한 주소가 있어야 ID 토큰에 제공된다. 카카오의 필수 동의 설정만으로 주소 제공을 모든 사용자에게 보장할 수 없다. [Google OIDC](https://developers.google.com/identity/openid-connect/openid-connect), [카카오 로그인 FAQ](https://developers.kakao.com/docs/ko/kakaologin/faq)

## 실제 설정 확인과 재개 조건

각 항목은 실제 확인 결과가 없어 미확인이다. 이슈 담당자가 권한 보유자와 FE/BE 개발 담당자를 지정해 검증 증빙을 받을 필요가 있다. 아래 역할은 필요한 권한과 검증 책임이며 개인별 배정은 확인되지 않았다.

| 완료 확인 | 콘솔 또는 검증 위치 | 필요한 권한 및 담당 역할 | 완료 증빙 |
| --- | --- | --- | --- |
| [ ] Google 개발 클라이언트 | Auth Platform > Clients | 개발 프로젝트 OAuth Config Viewer(`roles/oauthconfig.viewer`) 등 조회 권한을 가진 Google 프로젝트 담당자 | Web/iOS/Android 클라이언트의 등록 여부, 동일 프로젝트 및 대상 앱 식별자·SHA-1·iOS URL scheme 일치 여부 |
| [ ] Google 사용자 및 동의 | Auth Platform > Audience, Data Access, Branding | Google 프로젝트 조회 담당자, FE | 내부/외부 사용자 유형과 테스트/게시 상태, 실제 요청 scope와 테스트 사용자 등록 필요 및 등록 여부. 테스트 상태라도 기본 프로필·이메일·openid만 요청하는 경우 공식 테스트 사용자 제한 예외가 적용될 수 있다. [Audience](https://support.google.com/cloud/answer/15549945), [OAuthConfig 권한](https://docs.cloud.google.com/iam/docs/roles-permissions/oauthconfig) |
| [ ] 카카오 개발 앱 | 앱 > 플랫폼 키 > 네이티브 앱 키, 카카오 로그인 > 사용 설정, OpenID Connect | 카카오 앱 Viewer 이상의 조회 담당자 | 키 활성 상태와 패키지명·Android 키 해시·iOS 번들 ID·scheme 일치 여부, 로그인 및 OIDC 활성 여부, 테스트 앱 사용 시 원본 앱과 구분 및 테스트 멤버 조건 확인 |
| [ ] 카카오 비즈 앱과 아이콘 | 앱 > 일반 > 비즈니스 정보 및 기본 정보 | 카카오 앱 Viewer 이상의 조회 담당자, 필요 시 승인된 전환은 앱 Owner 및 서비스 담당자 | 비즈 앱 상태, 실제 서비스와 일치하는 아이콘 등록 확인. 사업자 정보 등록은 Owner와 아이콘이 필요하고 사업자번호 미보유 시 개인 개발자 전환은 앱 소유자 본인인증 및 약관 동의 조건을 확인한다. [앱 설정](https://developers.kakao.com/docs/ko/app-setting/app) |
| [ ] 카카오 이메일 필수 동의 | 카카오 로그인 > 동의항목 > 개인정보 및 동의 화면 미리보기 | 카카오 앱 Viewer 이상의 조회 담당자, 변경이 필요하면 별도 승인 후 앱 Owner/Editor와 개인정보 담당자 | `account_email`의 필수 동의 선택 가능 여부 및 현재 단계, 목적, 수집 후 제공 옵션 상태와 동의 화면 확인. 비즈 앱은 이메일 필수 동의를 설정할 수 있다. 실제 이메일이 누락될 수 있으므로 수기 가입을 유지한다. [동의항목 설정](https://developers.kakao.com/docs/ko/kakaologin/prerequisite), [앱 설정](https://developers.kakao.com/docs/ko/app-setting/app) |
| [ ] 개발 서버 수신자 및 Google 요청자 | 위 BE 설정 키와 각 앱의 실제 설정을 폐쇄된 환경에서 비교 | 개발 서버 설정 조회 권한을 가진 BE 담당자 | 클라이언트별 `aud`, Google `azp` 분기, 서버의 정책 버전 일치 여부를 값 없이 기록 |
| [ ] SDK·복귀·로그인 및 가입 | Android/iOS 개발 앱과 해당 개발용 서버 | FE 및 BE 담당자, 승인된 테스트 접근 | 아래 실기기 검증 표의 제공자별 성공·실패 결과 |

Android의 Google 등록에 필요한 인증서 지문과 카카오에 필요한 키 해시는 별개 형식이다. 정확한 개발 서명으로 두 플랫폼 설정을 확인한다. 역할별 조회 시 현재 설정이 미완료라면 이슈 담당자가 수정 범위와 책임자를 확정하고 별도 승인을 받은 후 다시 검증해야 한다. 이번 문서에서는 콘솔 변경 및 계정/권한 변경을 수행하지 않았다.

### 실기기 인수 검증 (미실행)

Google Android/iOS, 카카오 Android/iOS마다 아래 결과를 남긴다. 카카오는 카카오톡과 카카오계정 경로 모두 확인한다. 실제 서비스 사용자를 동원하거나 공개 로그에 토큰과 사용자 정보를 남기지 않는다.

- [ ] 개발 앱에서 새 로그인 시도 발급, SDK 호출, 복귀가 이어지고 동일 시도의 ID 토큰으로 서버 로그인에 성공한다. `iss`, `aud` 단일 값, Google `azp` 목록 조건, nonce 원문 일치 여부만 기록한다. 누락 또는 불일치한 nonce/수신자/요청자는 현재 BE 규칙에 따라 거절되는지 격리된 검증 환경에서 확인한다.
- [ ] 기존 회원은 세션을 받고 신규 회원은 가입 화면으로 진입한다. 이메일이 제공되면 그대로 제출하고 없거나 유효하지 않으면 수기 입력으로 필수 가입 정보를 완성한다. 제공자 주소 변경 제출과 빈 주소, 형식 오류가 거절되는지 확인한다. 메일 발송 또는 메일 인증 단계 없이 가입된다.
- [ ] 개발용 클라이언트와 테스트 사용자 제한, 카카오 동의 화면 및 ID 토큰 실제 발급 여부를 각 콘솔 상태와 대조한다.

## 검증 결과와 한계

[AuthApiTest.kt](../../../src/test/kotlin/com/roomaround/member/internal/auth/AuthApiTest.kt)에는 다른 발급자·수신자·Google 요청자·nonce와 만료 토큰 거절, 미등록 Google iOS의 503, 카카오 이메일 누락 및 수기 입력, 잘못된 제공자 이메일, `email_verified=false`, 이메일 불일치와 이메일 인증 API 부재에 대한 사례가 있다. [TestProviders.kt](../../../src/test/kotlin/com/roomaround/member/internal/auth/TestProviders.kt)는 합성 RSA 키로 서명한 토큰을 사용한다. 이번 작업에서는 테스트 소스를 읽어 계약을 대조했다. 실제 제공자의 SDK 발급 토큰, 등록된 요청자 목록 분기 또는 설정의 유효성을 해당 테스트의 존재만으로 확정할 수 없다.

- 해시 고정 의존성을 설치한 별도 Python 가상환경에서 `python -B scripts/test_check_docs.py`의 테스트 5개와 `python -B scripts/check_docs.py`를 통과했다. 문서 링크, 제목, Wiki 생성 규칙을 확인했다.
- 문서만 변경했으므로 Kotlin 및 PostgreSQL 통합 테스트와 서버 빌드는 로컬에서 실행하지 않았다. 콘솔·개발 서버 조회와 FE 실기기 확인이 남아 있으므로 이슈 완료 및 병합 판단은 보류한다.

## 회고

과거 연동 안내는 설정 방향과 당시 준비 상황을 대조하는 자료로 활용할 수 있다. 제공자 화면과 개발 서버에서 일치 여부를 확인하고 SDK에서 발급한 토큰의 검증 결과를 확보해야 현재 준비 상태를 확정할 수 있다.
