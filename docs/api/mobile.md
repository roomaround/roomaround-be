# 방방곳곳 모바일 API 연동 가이드

[Swagger UI에서 보기](https://petstore.swagger.io/?url=https%3A%2F%2Fraw.githubusercontent.com%2Froomaround%2Froomaround-be%2Fmobile-api-docs%2Fmobile.yaml&validatorUrl=none) · [기능별 OpenAPI 원본](mobile/) · [다운로드 및 도구 가져오기](https://raw.githubusercontent.com/roomaround/roomaround-be/mobile-api-docs/mobile.yaml)

이 문서는 FE 개발자와 AI Agent의 공통 연동 시작점입니다. 실제 요청 계약은 위 최신 공개 YAML에서 확인하고, 아래 화면 흐름과 오류 처리 규칙을 함께 적용하세요.

기능별 상세 안내는 [회원과 취향](mobile/02-member.md), [홈과 탐색](mobile/03-catalog.md), [파티와 멤버](mobile/04-party.md)를 참고하세요.

## API 연동 시작

- 개발 서버 기본 주소는 `https://roomaround-dev.kro.kr`입니다. YAML의 경로에는 이미 `/api/v1`이 포함되어 있으므로 주소 뒤에 경로를 그대로 붙입니다.
- [공개 YAML](https://raw.githubusercontent.com/roomaround/roomaround-be/mobile-api-docs/mobile.yaml)을 새로 내려받아 `x-source-revision`(검증한 develop 커밋 SHA)을 기록합니다. Swagger의 Examples와 Schema, 또는 YAML의 경로, 메서드, `operationId`, 인증, 필수값, 응답 및 오류 예시로 클라이언트와 모의 데이터를 구성합니다.
- YAML의 `servers`는 명세 확인용 모의 주소입니다. 실제 FE 환경 설정에는 개발 서버 주소를 사용하고 Swagger UI에 실제 토큰을 입력하거나 전송하지 마세요.

| YAML의 `x-status` | 의미 | FE 작업 |
| --- | --- | --- |
| `develop` (구현) | develop 소스에서 서버 계약 검증을 통과한 연산 | 아래 배포 확인 후 실제 개발 서버에 연결합니다. |
| `design` (설계) | 모바일 개발용 제안 | 실제 요청을 보내지 않고 YAML의 Schema와 Examples로 모의 응답을 만들어 화면을 개발합니다. |

연산 목록과 상태별 개수는 최신 공개 YAML에서 조회합니다. 화면 흐름에 나온 각 `operationId`의 상태를 확인하고, 한 화면에서 구현·설계 연산이 함께 필요하면 배포가 확인된 구현 연산은 실제 연결하고 나머지는 모의 응답으로 개발합니다.

### 개발 서버 배포 확인

명세 게시와 개발 서버 배포는 별도로 진행될 수 있습니다. 실제 연동 전 아래 인증 없는 GET 요청으로 배포 revision을 확인합니다.

```sh
curl -sS -D - -o /dev/null -H 'Cache-Control: no-cache' \
  https://roomaround-dev.kro.kr/api/v1/members/me
```

- HTTP 401은 인증 없는 요청의 정상 응답입니다. 응답의 `X-Roomaround-Revision`이 공개 YAML의 `x-source-revision`과 일치하는지, `X-Roomaround-Schema`가 해당 커밋의 이행 결과(최신 Flyway SQL 버전)와 일치하는지 확인합니다. `X-Roomaround-Completed`는 배포 완료 시각(밀리초)입니다.
- [Verify](https://github.com/roomaround/roomaround-be/actions/workflows/verify.yml)에서 develop의 명세 게시 결과를, [Deploy dev](https://github.com/roomaround/roomaround-be/actions/workflows/manual-dev.yml)에서 수동 배포의 대상 커밋과 성공 여부를 확인합니다. 다른 브랜치를 배포할 수 있으므로 실행 요약의 대상 커밋을 기준으로 확인하세요. 배포와 명세의 revision이 일치하지 않거나 헤더가 없으면 실제 연동을 보류하고 일치하는 계약을 확보하거나 모의 응답으로 진행하세요.
- 공개 개발 서버의 `/v3/api-docs`와 `/actuator/health`는 프록시에서 404입니다. 공개 YAML과 위 API 응답 헤더로 확인하세요. 로컬 서버를 구동한 경우에는 [README](../../README.md)의 springdoc 및 health 주소를 이용할 수 있습니다.

### 브라우저 연동과 CORS

환경별 CORS 구현은 #102에서 개발·로컬 환경에 `https://roomaround.kr`, `http://localhost:<port>`, `http://127.0.0.1:<port>`를 허용하고 운영 환경에는 서비스 도메인만 허용합니다. `Authorization`과 `Content-Type` 헤더를 허용하며 쿠키 자격 증명은 사용하지 않습니다. 실제 개발 서버에 적용됐는지는 다음 사전 요청으로 확인합니다.

```sh
curl -i -X OPTIONS https://roomaround-dev.kro.kr/api/v1/members/me \
  -H 'Origin: http://localhost:3000' \
  -H 'Access-Control-Request-Method: GET' \
  -H 'Access-Control-Request-Headers: authorization,content-type'
```

2026-12-22 개발 서버에서 이 사전 요청은 401과 CORS 허용 헤더 없는 응답을 반환했습니다. 브라우저 연동 전 해당 출처로 2xx 사전 응답을 받고 `Access-Control-Allow-Origin`, `Access-Control-Allow-Methods`, `Access-Control-Allow-Headers`에 요청 출처, 메서드, 헤더가 허용되는지 확인하세요. 브라우저 사전 요청에는 접근 토큰을 넣지 않습니다. 실제 인증 요청에는 Bearer 토큰을 사용합니다. 현재 CORS 구현은 별도 응답 헤더 노출을 설정하지 않으므로 브라우저의 교차 출처 JavaScript에서 `Retry-After`, `Location`, revision 등의 헤더를 읽을 수 없습니다. 배포 확인에는 위 curl을 사용하고 생성 후 화면 전환에는 반환된 PartyDetail을 사용하세요.

### 개발 데이터 확인 (2026-12-22)

개발 DB V8 이행과 개발 서버 배포가 완료된 환경에서 다음 읽기 전용 응답을 확인했습니다. 이후 데이터는 변경될 수 있으므로 같은 요청으로 확인하세요.

| operationId | 요청 | 확인 결과 |
| --- | --- | --- |
| `catalogFilters` | GET /api/v1/catalog/filters | 200, regions·genres·difficulties는 빈 배열, maxCapacity는 null |
| `themes` | GET /api/v1/themes | 200, 빈 목록 |
| `myParties` | GET /api/v1/members/me/parties (인증 없음) | 401 |

빈 필터나 빈 테마 목록은 정상 응답 상태입니다. 빈 화면과 null 처리를 구현하세요. 파티 생성을 실제 테스트하려면 로그인한 테스트 계정과 null이 아닌 정원 상한이 필요하며, 지역을 선택할 경우 필터가 제공한 코드만 사용합니다. `maxCapacity: null`이면 생성과 추천 조건 변경을 진행할 수 없으므로 [파티와 멤버](mobile/04-party.md)의 조건과 모의 응답으로 화면을 개발하세요.

### FE Agent에게 전달할 프롬프트

> [모바일 API 연동 가이드](https://github.com/roomaround/roomaround-be/blob/develop/docs/api/mobile.md)와 최신 공개 YAML을 읽어라. YAML의 x-source-revision과 개발 서버 응답의 X-Roomaround-Revision을 대조하고, operationId별 경로·메서드·인증·요청/응답·오류를 확인해 개발 서버에 연결하라. /api/v1 접두사를 중복하지 말고 x-status가 develop이고 배포가 확인된 연산만 실제 호출하라. design 또는 배포 미확인 연산은 YAML 예시 기반 모의 응답으로 구현하라. 화면 흐름, 토큰 갱신과 오류 처리, 빈 카탈로그와 CORS 제약을 이 가이드대로 적용하고 계약 revision, 실제 연결 여부와 검증 결과를 보고하라. 실제 토큰은 로그나 프롬프트에 남기지 마라.

## 이전 초안에서 바뀐 호출

아래 호출 변경은 이전 `1.0.0-draft.2`에서 반영된 미구현 API 변경입니다. 이전 초안으로 만든 클라이언트와 모의 응답을 함께 갱신하세요. 표에서 공통 접두사 `/api/v1`은 생략합니다.

| 이전 작업 | 새 요청 | 화면에서 확인할 동작 |
| --- | --- | --- |
| `myPosts` | `GET /posts?mine=true` | `listPosts`로 내 일반 글, 모집글, 후기를 최신순으로 받습니다. 마감글도 포함하고 `openOnly=true`이면 모집 중인 글만 받습니다. 작성자 ID는 보내지 않습니다. |
| `deleteReview` | `DELETE /posts/{postId}` | `deletePost`에 후기의 `review.postId`를 사용합니다. 204가 오면 목록과 별점 집계를 갱신합니다. 개인 기록은 유지합니다. 후기 수정은 `editReview`를 사용합니다. |
| `getBooking` | `GET /parties/{partyId}` | 참여자는 `getParty`의 `booking`을 읽습니다. 미확정 또는 취소 후에는 200과 null입니다. 비참여자는 404입니다. 확정, 수정과 취소 요청은 기존 경로를 유지합니다. |

- `mine`을 생략하거나 false로 보내면 전체 게시판입니다. mine, 분류, 모집 중 조건 또는 회원이 달라지면 첫 페이지부터 읽으세요. `myReviews`는 테마와 별점, 파티 연결 여부가 있는 별도 목록입니다.
- 찜은 최근 저장 순인 `bookmarks`를 사용합니다. 위임 상태는 당사자만 `currentTransfer`로 확인합니다.

## 목록과 상세를 연결하는 방법

| 화면 | 응답 | 다음 요청 |
| --- | --- | --- |
| 홈과 내 파티 | `home.parties[]`, `myParties.items[]`의 `memberPreview`는 활성 공개 프로필 최대 3명이며 활성 방장을 포함합니다. 실제 참여 인원은 `memberCount`, 상세에서 공개 가능한 참여자 명단은 `members`입니다. 비활성 회원이 있으면 명단 길이와 인원이 다를 수 있습니다. | 카드마다 파티 상세를 조회하지 않습니다. 배지도 홈에서는 `unreadCount`를 사용합니다. |
| 투표 | 카드와 `getParty.party`, 회차 응답의 `voteProgress`에서 `votedCount`와 `eligibleCount`를 읽습니다. 투표를 시작하지 않은 회차는 null이며 마감 후에는 수치를 유지합니다. | 정원으로 참여율을 계산하지 않습니다. 진행 중에는 내 표만 보이고 `totals`는 null, `leaders`는 빈 배열입니다. |
| 테마 상세 | `recentReviews.items`에 활성 작성자의 작성일이 확인된 본문 없는 최신 공개 후기 최대 3건이 있습니다. 작성일 미확인 공개 후기는 별점과 후기 수에 포함되며 미리보기는 빈 배열일 수 있습니다. | `recentReviews.nextCursor`가 있으면 같은 테마의 `themeReviews`에 cursor로 넘겨 이어 붙이는 계약입니다. 더보기 API의 구현 상태는 YAML에서 확인합니다(#54). null이면 종료하고 로그인 상태가 바뀌면 처음부터 읽습니다. |
| 예약 | `party.expectedAt`은 파티 예정 시각, `booking.scheduledAt`은 확정 예약 시각입니다. | `booking`이 없으면 예약 버전이 필요한 작업을 진행하지 않습니다. 소요 시간 미상 시 시작 이후 본인이 종료를 확인합니다. |

## 먼저 연결할 화면

각 작업 이름은 YAML의 `operationId`입니다. 실제 호출과 모의 응답의 선택은 [API 연동 시작](#api-연동-시작)의 규칙을 따릅니다.

| 화면 | 호출 순서 또는 시작점 | 분기 |
| --- | --- | --- |
| 소셜 로그인 | `start` → 모바일 SDK → `exchange` | `AUTHENTICATED`는 session 저장, `COMPLETE_SIGNUP`은 가입 화면으로 이동합니다. |
| 회원가입 | `latestPolicies` → `policyVersion` → `nickname` → `complete` | 로그인 결과의 두 버전과 현행 목록의 버전이 일치하는지 확인하고 지정 버전의 URL로 약관을 표시합니다. 기존 닉네임은 그대로 제출합니다. 기존 값이 없을 때만 이름을 검사합니다. |
| 프로필 편집 | `me` → `publicProfile` → `checkMyNickname` → `editMyProfile` | 내 사진은 `me.id`로 공개 프로필을 조회합니다. 닉네임을 바꿀 때만 확인합니다. |
| 공개 프로필 | `publicProfile` | ID, 닉네임과 사진 URL만 표시합니다. 404이면 탈퇴 여부를 추측하지 않고 조회할 수 없다고 안내합니다. |
| 취향 | `myPreferences` → `savePreferences` | 취향이 없으면 preferences는 null입니다. PUT은 네 필드를 전부 보내고 응답으로 화면을 갱신합니다. 지역 상관없음은 빈 배열로 돌아옵니다. 기존 비표준 공포도는 조회된 그대로 보낼 수 있습니다. 400 INVALID_REGION이면 지역을 다시 선택합니다. 열린 추천 후보와 투표는 유지됩니다. |
| 홈과 테마 | `home` 또는 `catalogFilters` → `themes` → `themeDetail` | 게스트의 찜 상태는 null입니다. 검증된 최대 인원이 없으면 maxCapacity는 null이며, 지역·장르 배열은 반복 키로 전달합니다. 로그인 후 중단했던 행동을 이어갑니다. |
| 파티와 초대 | `createParty` → 필요 시 `inviteMember` 또는 `issueInviteLink` | 생성과 링크 참여 성공 시 반환된 PartyDetail로 진입합니다. 지명 초대는 `invitation`에서 파티명과 일정을 확인합니다. 링크는 미리보기 후 사용자가 직접 수락합니다. 로그인이 필요하면 먼저 링크를 보존합니다. |
| 추천과 투표 | `recommendThemes` → `selectTheme` 또는 `startPoll` → `castVote` | 제출 성공 시 반환된 Round를 표시합니다. 응답 유실 시 roundDetail에서 myVote를 먼저 확인합니다. 후보 0개면 조건 변경, 1개면 방장 확정, 2~3개면 투표합니다. 동률은 방장이 결정하고 0표면 일정을 조정한 뒤 새 추천을 요청합니다. |
| 예약 | `getParty` → `themeDetail` → 필요 시 `parseBooking` → `confirmBooking` | `selectedThemeId`로 테마를 조회해 `venue.id`를 `venueId`로 제출합니다. 실제 예약과 취소는 예약처에서 합니다. |
| 후기와 기록 | `getParty` → 필요 시 `confirmCompletion` → `writePartyReview` 또는 `writePartyRecord` | 종료 후 공개 후기와 개인 기록을 따로 저장합니다. 별점 표시는 halfStars를 2로 나눕니다. |
| 모집과 커뮤니티 | `listPosts` → `getPost` → `listComments` → `writeComment` | 댓글은 참여 의사 표현입니다. 실제 참여는 초대 수락으로 결정합니다. |
| 알림 | `notifications` → `readNotification` → `invitation` 또는 `roundDetail` | 읽음과 수락은 별개입니다. 만료 사유와 최신 파티 상태를 확인합니다. |
| 신고와 차단 | `report`, `blockMember`, `blockedMembers` | 신고 사유와 차단 목록을 외부에 노출하지 않습니다. |
| 설정과 탈퇴 | `consents`, `updateMarketing`, `withdrawalPlan` → `withdraw` | 방장 권한 위임이나 해산이 필요하면 먼저 안내합니다. 탈퇴는 최종 확인 후 요청합니다. |

## 앱 공통 처리

- 약관 조회에는 접근 토큰이 필요 없습니다. 현행 목록의 필수 약관 두 건을 가입 응답의 `termsVersion`, `privacyVersion`과 대조하고, 지정 버전의 `url`을 열어 사용자에게 표시합니다. 정확한 게시본을 조회할 수 없거나 버전이 다르면 가입을 중단하고 다시 로그인합니다. 게시본이 확정되기 전에는 합성 예시로 화면을 개발하세요.
- 인증이 필요한 호출은 `Authorization: Bearer {accessToken}`을 사용합니다. YAML의 security 선언(연산별 선언이 없으면 최상위 선언)을 따릅니다. 선택 인증은 게스트일 때 헤더를 생략합니다. 가입과 갱신은 해당 토큰을 JSON 본문에만 넣습니다. 서비스 토큰은 보안 저장소에 보관하고 JSON 요청에는 `Content-Type: application/json`을 사용합니다.
- Google과 Kakao는 Android 및 iOS, Apple은 iOS만 대상으로 합니다. 새 닉네임은 한글 2, 영문과 숫자, 밑줄, 하이픈 각 1로 합계 4~16이며 한글 또는 영문이 필요합니다. 이메일은 필수이며 별도 인증 메일은 없습니다.
- 날짜는 UTC로 주고받고 한국 시간으로 표시합니다. 목록의 기본 개수는 20개입니다. 같은 필터로 다음 cursor를 보내고 nextCursor가 null이면 중단합니다. 다중 값은 `?genres=추리&genres=모험`처럼 보냅니다.
- `getParty.canReschedule`이 true이면 방장이 `reschedulePoll`로 미래 일정을 지정할 수 있습니다. 화면에서 받은 `roundId`를 보내세요. 첫 추천 전에는 null입니다. 투표 개시 전 예정 시각이 지난 경우 기존 후보로 진행할 수 있습니다.
- 종료 확인, 파티 후기, 개인 기록은 화면을 열 때 읽은 `getParty`의 `booking.revision`을 경로에 포함합니다. `409 STALE_BOOKING`이면 `getParty`에서 예약을 다시 읽고, 취소됐다면 작성을 중단합니다. 변경됐다면 새 예약을 보여 주고 사용자의 의사를 다시 확인하세요. 이전 내용을 새 버전으로 자동 전송하지 마세요.
- 예약 확정과 수정은 매번 새로운 requestId를 만듭니다. 같은 확정 요청을 재시도할 때만 원래 키를 유지합니다. 수정과 취소에는 현재 revision이 필요합니다. 확정과 수정은 반환된 Booking을 사용하고 취소 성공 시에는 예약을 비웁니다. 응답이 없으면 `getParty`로 다시 읽고 확정이나 수정에 보낸 requestId와 booking.revision을 비교합니다. null 또는 다른 버전이면 자동 재전송하지 않습니다. 예시는 1월 3일 확정 후 1월 20일에 플레이하는 가상 일정입니다. 취소와 플레이 완료 예시는 서로 다른 분기입니다.
- 예약의 소요 시간이 있으면 예정 종료 후, 없으면 시작 이후 본인의 종료 확인을 거쳐 작성합니다. 공개 후기와 비공개 기록은 별개입니다. 개인 기록에서 실패 시간을 0으로 채우지 않습니다.

## 실패와 복구

오류 본문은 `application/problem+json`입니다. 인증 API의 406과 415에서는 본문을 파싱하지 말고 각각 Accept와 Content-Type이 application/json인지 확인합니다. 화면 분기에는 code를 사용하고 문의할 때 requestId를 남깁니다. 개인 정보, 예약 원문, 초대 토큰과 로그인 증빙은 로그에 남기지 않습니다.

| 응답 | 다음 행동 |
| --- | --- |
| 400 INVALID_SIGNUP, INVALID_LOGIN_PROOF | 새 로그인 시도부터 시작합니다. |
| 400 INVALID_REFRESH | 인증 정보를 지우고 로그인합니다. 갱신 응답을 잃어도 이전 갱신 토큰을 다시 보내지 않습니다. |
| 401 ACCESS_EXPIRED | `refresh`(POST /api/v1/auth/refresh)에 `{"refreshToken":"..."}`을 보내는 갱신 요청을 하나만 실행하고 모든 대기 요청이 결과를 공유합니다. 두 토큰을 함께 교체하고 재시도 가능한 요청만 한 번 재실행합니다. |
| 다른 401, 403, 404 | 자격 증명, 권한 또는 접근 가능한 대상인지 확인합니다. 자동 갱신하지 않습니다. |
| 409 NICKNAME_TAKEN, POLICY_CHANGED | 이름 중복은 다른 입력을 유지합니다. 약관 변경은 재로그인 후 현행 게시본과 버전을 다시 조회하고 사용자의 동의를 새로 받습니다. 이전 가입 토큰과 동의는 재사용하지 않습니다. |
| 400 INVALID_CURSOR | 내 파티 목록의 회원, 단계 필터 또는 정렬 경계가 달라졌거나 커서가 유효하지 않으면 첫 페이지부터 조회합니다. |
| 409 CONFIRM_INVALIDATION | `getParty`를 다시 읽고 후보 무효화를 확인한 회차의 ID를 `confirmedRoundId`로, `invalidateCandidates`를 true로 보냅니다. false이면 ID를 생략하거나 null로 보냅니다. 새 회차를 사용자 확인 없이 무효화하지 않습니다. |
| 409 POSSIBLE_DUPLICATE | 직접 입력 기록을 저장하거나 수정할 때 중복 가능성을 설명하고 확인 후에만 duplicateConfirmed를 true로 다시 제출합니다. |
| 409 STALE_ROUND, STALE_BOOKING, PARTY_FULL | 화면을 새로 조회합니다. 이전 투표, 예약, 수락 요청을 그대로 보내지 않습니다. |
| 429, 503 | 429는 Retry-After 초를 지킵니다. 브라우저에서 해당 헤더를 읽을 수 없으면 자동 재시도하지 않고 사용자에게 잠시 후 다시 시도하도록 안내합니다. 약관 조회나 가입 중 503은 필수 게시본 설정이 없을 때도 발생합니다. 장애 해소 후 다시 조회하고 로그인 중 503은 새로운 시도부터 진행합니다. |

## 범위와 갱신

마케팅 채널 코드, 지역과 필터 예시값, 신규 URL과 오류명은 제안입니다. 계정 탈퇴 보존 정책과 외부 연동은 구현 전 확인합니다. 온보딩 표시, 설치 후 화면 복귀, 공유 이미지 생성은 앱에서 처리합니다. 실시간 채팅, 별도 모집 지원, 게시글 스크랩과 SMS는 포함하지 않습니다.

기능별 원본은 [mobile 디렉터리](mobile/)에 있습니다. 모델과 응답은 담당 기능 YAML에 정의하고 공통 오류 형식과 여러 기능이 공유하는 오류 응답은 [common.yaml](mobile/common.yaml)에 정의합니다. 다른 기능의 모델은 기존 `#/components/...` 참조로 사용합니다.

기능별 변경 이력과 추가 연동 안내는 [회원과 취향](mobile/02-member.md), [홈과 탐색](mobile/03-catalog.md), [파티와 멤버](mobile/04-party.md)에서 관리합니다. 새로운 안내도 해당 기능의 문서에 추가합니다. FE 연동은 최신 공개 YAML과 서버 revision을 기준으로 판단합니다. 로컬 서버 계약 확인에는 `/v3/api-docs`를 사용합니다.

### 명세 변경과 공유 순서

1. 담당 기능 YAML에서 HTTP 메서드, 경로, 인증, 입력과 응답, 오류 및 예시를 갱신합니다. 구현한 연산은 `x-status: develop`으로 표시합니다. 요약의 구현 표시와 전체 연산 개수는 생성기가 계산합니다.
2. 기능의 변경된 화면 흐름, 요청 필드, 인증, 오류 및 모의 응답은 같은 디렉터리의 기능 문서에 기록합니다.
3. 아래 검증을 실행합니다. 통합 YAML은 자동 생성되며 중복 경로, 태그, 작업 이름, 모델 및 오류 응답을 거부합니다. 생성 파일은 Git에 추가하지 않습니다.
4. develop 검증을 통과하면 CI가 검증한 YAML을 전용 `mobile-api-docs` 브랜치에 자동 게시합니다. Swagger와 다운로드 링크는 최신 게시본을 가리킵니다. 고정 버전이 필요하면 게시 브랜치의 커밋 SHA로 원본 URL을 바꿔 사용합니다.

### 로컬 계약 검증

저장소 루트에서 JDK 21, [로컬 개발 도구](../../scripts/parallel/README.md), Docker와 Python 3.11 이상을 사용해 실행합니다.

```sh
scripts/parallel/ra-dev build
mobile_env=$(mktemp -d)
python3 -m venv "$mobile_env"
"$mobile_env/bin/python" -m pip install --only-binary=:all: openapi-spec-validator==0.8.5 PyYAML==6.0.3 jsonschema==4.25.1
"$mobile_env/bin/python" -B scripts/generate_mobile_api.py
"$mobile_env/bin/python" -B scripts/check_mobile_api.py docs/api/mobile.yaml --actual build/test-results/test/mobile-api.json
"$mobile_env/bin/python" -B scripts/test_mobile_api.py
```

빌드의 [서버 통합 테스트](../../src/test/kotlin/com/roomaround/RoomaroundApplicationTests.kt)가 전용 Testcontainers PostgreSQL과 MockMvc로 springdoc JSON을 출력합니다. Verify에서 같은 파일을 읽어 모바일 명세의 모든 예시와 화면 흐름을 검사하고, `develop` 경로는 실제 서버의 문서와 추가로 대조합니다. 실제 모바일 경로가 명세에서 누락됐거나 `design`으로 남아 있어도 실패합니다. 미구현 연산의 예시는 모바일 명세 자체에서 검증합니다.

springdoc 대조는 경로와 메서드, 작업 이름, 인증 선언, 응답 상태 및 오류 코드, 본문 형식과 예시, 헤더, 공통 모델 필드와 필수값을 검사합니다. 예시는 전체 가능한 입력을 대표하지 않으므로 권한 처리, 데이터 저장 및 실패 응답의 실제 동작은 해당 기능의 HTTP와 DB 통합 테스트로 추가 검증합니다.

[최초 검증 환경](../tasks/17/plan.md), [개편 검증 결과](../tasks/19/plan.md), [CI 검사 작업](../tasks/27/plan.md)을 참고하세요.
