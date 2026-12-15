# 앱과 서버의 HTTP 계약

**설계 기준** · [OpenAPI 예제](reference.yaml) · [인증 결정](../decisions/0003-social-login.md)

화면에서 다음 행동을 고르는 기준은 HTTP 상태와 기계가 읽는 `code`다. 아래 파티 채팅 조회는 공통 규칙을 검증하는 예시다. 아직 배포된 업무 API는 없다. 구현 후에는 로컬 `/v3/api-docs`의 springdoc 결과를 실제 계약으로 사용하고, 공통 예시와 다른 부분은 테스트로 확인한다.

## 요청과 성공 응답

- 업무 경로는 `/api/v1` 아래 복수 명사로 쓴다. 운영 확인 경로와 OpenAPI 문서는 버전에서 제외한다. 필수 입력 추가, 타입·의미·정렬 변경, 필드 삭제는 새 버전에서 제공한다. 선택 응답 필드를 추가할 때 앱은 모르는 필드를 무시한다. 새 enum 값은 기존 앱의 처리 가능 여부를 확인한다.
- JSON은 UTF-8, 필드는 lowerCamelCase다. UUID와 64비트 정수 ID는 문자열로 준다. 시각은 UTC RFC 3339(`2026-12-15T09:00:00Z`), 지역 달력 날짜는 `YYYY-MM-DD`로 구분한다. 부분 수정에서 누락은 유지, 명시적인 null은 비울 수 있는 필드의 삭제다.
- 조회·수정은 200과 리소스, 생성은 201과 리소스 및 `Location`, 반환할 내용이 없으면 204와 빈 본문을 준다. 성공 객체를 공통 래퍼로 감싸지 않는다. 생성 응답이 유실되면 무조건 재전송하지 않는다. 기능별 중복 방지 계약이나 결과 조회를 먼저 사용한다.
- 업무 API는 기본적으로 서비스 접근 토큰을 `Authorization: Bearer …`로 받는다. 공개 경로만 OpenAPI에서 `security: []`로 명시한다. 회원 ID는 서버가 세션에서 얻는다. 매 요청마다 대상 리소스 권한을 확인한다. 인증 응답과 비공개 목록은 `Cache-Control: no-store`다.

## 목록을 이어 읽기

첫 요청은 `GET /api/v1/parties/{partyId}/messages?limit=2`다. 이후 같은 경로와 필터에 서버가 준 `cursor`를 그대로 보낸다. `limit`은 생략하면 20, 허용 범위는 1~50이다. `nextCursor`는 항상 존재하며 마지막 페이지와 빈 결과에서 null이다. 전체 개수는 기본 제공하지 않는다.

예를 들어 ID가 45, 44, 43이면 첫 페이지는 45와 44를 반환한다. 46이 추가된 뒤에도 다음 페이지는 44 미만인 43부터 읽는다. 새 메시지는 첫 페이지를 새로 읽어 받는다. 이 조회는 전체 시점의 스냅샷을 보장하지 않는다.

- 정렬의 마지막 키는 고유 ID다. [채팅 저장소](../../src/main/kotlin/com/roomaround/party/internal/PostgresChat.kt)는 ID 내림차순과 배타적 상한을 쓴다. `limit + 1`개를 조회해 더 있으면 **반환한 마지막 항목**으로 커서를 만든다. 최대 조회 51건은 저장소 상한 100건 이내다.
- 서버는 버전, 대상, 필터, 정렬과 마지막 키를 묶고 변조를 검증한다. 앱은 내부 형식을 해석하지 않는다. 커서는 권한 증명이 아니다. 다른 대상, 변조, 빈 값은 400 `INVALID_CURSOR`로 거절하고 첫 페이지부터 다시 받는다.

## 실패와 복구

[RFC 9457](https://www.rfc-editor.org/rfc/rfc9457.html)을 따라 `application/problem+json`을 사용한다. `type`은 기본 `about:blank`, `title`은 상태의 표준 명칭, `status`는 HTTP 상태와 같다. `code`와 서버가 발급한 `requestId`를 추가한다. `detail`은 표시용이고 필드 오류는 `errors[].field`와 `errors[].code`로 준다. 원문 입력값, 토큰, SQL과 스택은 반환하지 않는다.

| HTTP | 대표 code | 앱의 처리 |
| --- | --- | --- |
| 400 | INVALID_REQUEST, INVALID_CURSOR | 필드나 페이지 조건을 고친다. |
| 400 | INVALID_LOGIN_PROOF, INVALID_SIGNUP | 로그인 증빙이나 가입 토큰을 폐기한다. 새 시도와 nonce를 발급받아 소셜 로그인부터 다시 진행한다. |
| 401 | AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN | Bearer 보호 경로는 `WWW-Authenticate`를 준다. 만료만 한 번 갱신하고 실패하면 다시 로그인한다. |
| 403 | ONBOARDING_REQUIRED, FORBIDDEN | 가입을 재개하거나 동작을 비활성화한다. 갱신하지 않는다. |
| 404 | NOT_FOUND | 존재를 숨길 비공개 파티는 비참여자와 없는 대상에 같은 결과를 준다. |
| 409 | NICKNAME_TAKEN, STATE_CONFLICT | 다른 이름을 선택하거나 최신 상태를 다시 읽는다. |
| 429 | RATE_LIMITED | `Retry-After` 초 이후에 재시도 가능한 요청만 보낸다. |
| 503 | PROVIDER_UNAVAILABLE | 로그인 중 모든 503은 기존 증빙을 폐기한다. 장애가 해소되면 새 시도와 nonce로 소셜 로그인을 다시 시작한다. |
| 500 | INTERNAL_ERROR | 요청 ID로 문의한다. |

인증 필터와 MVC 모두 같은 오류 형식을 사용한다. 모르는 코드는 HTTP 상태별 기본 안내로 처리한다. 401 후 원 요청의 자동 재실행은 읽기 또는 멱등성이 보장된 요청에 한정한다.

## 구현할 때 확인할 것

[OpenAPI 3.1](https://spec.openapis.org/oas/v3.1.1.html) 예제는 `openapi-spec-validator docs/api/reference.yaml`로 검사한다. 실제 컨트롤러가 생기면 MockMvc로 성공·경계·거부 응답의 본문, 헤더와 상태를 검증하고 [OpenAPI 통합 테스트](../../src/test/kotlin/com/roomaround/RoomaroundApplicationTests.kt)에 노출된 보안 요건과 스키마를 대조한다.
