# 방방곳곳 모바일 API 연동 가이드

[Swagger UI에서 보기](https://petstore.swagger.io/?url=https%3A%2F%2Fraw.githubusercontent.com%2Froomaround%2Froomaround-be%2F7ada54bf1cd10bd4a331f8254a4582a1dd1fbf90%2Fdocs%2Fapi%2Fmobile.yaml&validatorUrl=none) · [OpenAPI 원본](mobile.yaml) · [다운로드 및 도구 가져오기](https://raw.githubusercontent.com/roomaround/roomaround-be/7ada54bf1cd10bd4a331f8254a4582a1dd1fbf90/docs/api/mobile.yaml)

**2026-12-22 기준**으로 12개 기능 그룹의 91개 작업을 정리했습니다. Swagger에서 기능을 펼친 뒤 요청과 응답의 **Examples** 메뉴로 화면 상태를 바꿔 보세요. **Schema**에는 필수값과 타입이 있습니다. 서버 주소는 모의 값입니다. 실제 토큰을 입력하거나 전송하지 마세요.

| 표시 | 범위 | FE 작업 |
| --- | --- | --- |
| 구현 21개 | 로그인 시도, 로그인, 닉네임 확인, 가입, 갱신, 로그아웃, 내 정보 조회, 현행 및 지정 버전 약관 조회, 프로필 변경, 프로필용 닉네임 확인, 공개 프로필 조회, 내 취향 조회와 전체 저장, 카탈로그 필터, 테마 검색, 테마 상세, 파티 생성·내 목록·상세·조건 수정 | 개발 서버가 열리면 호출할 수 있는 기존 소스입니다. |
| 설계 70개 | 그 외 모바일 경로 | 경로와 필드, 오류 코드는 구현 전 제안입니다. 화면과 모의 데이터에 사용하세요. |

모든 경로에 `/api/v1`이 포함되어 있습니다. 도구에 원본을 가져올 때 접두사를 중복해서 붙이지 마세요. `operationId`는 작업 식별자이고 `x-status`는 `develop` 또는 `design`입니다. 구현 표시는 배포 여부를 보장하지 않습니다.

## 이전 초안에서 바뀐 호출

이번 문서는 `1.0.0-draft.7`입니다. 파티 생성, 내 목록, 상세와 조건 수정을 구현했습니다. 카탈로그 필터, 테마 검색과 상세 조회를 구현했습니다. 토큰은 선택이며 잘못된 토큰은 401입니다. 테마 탐색은 개발 DB V7 이행 승인과 서버 배포가 완료된 환경에서 호출할 수 있습니다. 필터의 maxCapacity는 필수 nullable, 상세의 venue.sourceUrl과 venue.verifiedAt은 지점 출처입니다. 내 취향 조회와 전체 저장을 구현했습니다. 두 호출은 서비스 접근 토큰이 필요하고, 비활성 회원 및 무효 토큰은 401로 처리하고 두 호출의 기존 403 모의 응답을 제거합니다. 프로필 변경, 프로필용 닉네임 확인과 공개 조회를 구현했습니다. 세 호출 모두 서비스 접근 토큰이 필요합니다. 모의 응답에서 세 호출의 403을 제거하고 공개 대상에 접근할 수 없을 때는 404로 처리하세요. 아래 호출 변경은 이전 `1.0.0-draft.2`에서 반영된 미구현 API 변경입니다. 이전 초안으로 만든 클라이언트와 모의 응답을 함께 갱신하세요. 표에서 공통 접두사 `/api/v1`은 생략합니다.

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
| 테마 상세 | `recentReviews.items`에 활성 작성자의 작성일이 확인된 본문 없는 최신 공개 후기 최대 3건이 있습니다. 작성일 미확인 공개 후기는 별점과 후기 수에 포함되며 미리보기는 빈 배열일 수 있습니다. | `recentReviews.nextCursor`가 있으면 같은 테마의 `themeReviews`에 cursor로 넘겨 이어 붙이는 계약입니다. 더보기 API는 설계 상태이며 #54에서 연결합니다. null이면 종료하고 로그인 상태가 바뀌면 처음부터 읽습니다. |
| 예약 | `party.expectedAt`은 파티 예정 시각, `booking.scheduledAt`은 확정 예약 시각입니다. | `booking`이 없으면 예약 버전이 필요한 작업을 진행하지 않습니다. 소요 시간 미상 시 시작 이후 본인이 종료를 확인합니다. |

## 먼저 연결할 화면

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

## 프로필 편집

- `POST /members/me/nickname-check`에는 `{"nickname":"방탈첫날"}`처럼 닉네임만 보냅니다. 새 이름은 가입과 같은 규칙을 적용합니다. 본인 이름과 정확히 같으면 16자를 초과해도 허용하므로 기존 이름을 자르지 마세요. 다른 회원과 영문 대소문자만 다르면 200과 `available: false`가 옵니다. 가입용 확인과 합쳐 IP당 분당 60회까지이므로 입력이 끝난 뒤 요청하세요.
- `PATCH /members/me`에는 변경할 필드만 보냅니다. 빈 객체와 `nickname: null`은 400입니다. 사진을 유지하려면 `avatarUrl`을 생략하고 기본 이미지로 되돌리려면 `{"avatarUrl":null}`을 보냅니다. 호스트가 있고 사용자 정보가 없는 2,048자 이하의 절대 HTTPS URL만 저장하며 서버는 사진을 업로드하거나 내려받지 않습니다.
- 확인 결과가 true여도 저장 시 409 NICKNAME_TAKEN이 올 수 있습니다. 사진 변경도 적용되지 않으므로 입력을 보존하고 다른 이름을 받으세요. 성공하면 응답의 닉네임과 사진으로 화면을 갱신합니다. `avatarUrl`이 null이면 기본 이미지를 표시합니다.

## 앱 공통 처리

- 약관 조회에는 접근 토큰이 필요 없습니다. 현행 목록의 필수 약관 두 건을 가입 응답의 `termsVersion`, `privacyVersion`과 대조하고, 지정 버전의 `url`을 열어 사용자에게 표시합니다. 정확한 게시본을 조회할 수 없거나 버전이 다르면 가입을 중단하고 다시 로그인합니다. 게시본이 확정되기 전에는 합성 예시로 화면을 개발하세요.
- 인증이 필요한 호출은 `Authorization: Bearer {accessToken}`을 사용합니다. 가입과 갱신은 해당 토큰을 JSON 본문에만 넣습니다. 서비스 토큰은 보안 저장소에 보관합니다.
- Google과 Kakao는 Android 및 iOS, Apple은 iOS만 대상으로 합니다. 새 닉네임은 한글 2, 영문과 숫자, 밑줄, 하이픈 각 1로 합계 4~16이며 한글 또는 영문이 필요합니다. 이메일은 필수이며 별도 인증 메일은 없습니다.
- 날짜는 UTC로 주고받고 한국 시간으로 표시합니다. 목록의 기본 개수는 20개입니다. 같은 필터로 다음 cursor를 보내고 nextCursor가 null이면 중단합니다. 다중 값은 `?genres=추리&genres=모험`처럼 보냅니다.
- `getParty.canReschedule`이 true이면 방장이 `reschedulePoll`로 미래 일정을 지정할 수 있습니다. 화면에서 받은 `roundId`를 보내세요. 첫 추천 전에는 null입니다. 투표 개시 전 예정 시각이 지난 경우 기존 후보로 진행할 수 있습니다.
- 종료 확인, 파티 후기, 개인 기록은 화면을 열 때 읽은 `getParty`의 `booking.revision`을 경로에 포함합니다. `409 STALE_BOOKING`이면 `getParty`에서 예약을 다시 읽고, 취소됐다면 작성을 중단합니다. 변경됐다면 새 예약을 보여 주고 사용자의 의사를 다시 확인하세요. 이전 내용을 새 버전으로 자동 전송하지 마세요.
- 예약 확정과 수정은 매번 새로운 requestId를 만듭니다. 같은 확정 요청을 재시도할 때만 원래 키를 유지합니다. 수정과 취소에는 현재 revision이 필요합니다. 확정과 수정은 반환된 Booking을 사용하고 취소 성공 시에는 예약을 비웁니다. 응답이 없으면 `getParty`로 다시 읽고 확정이나 수정에 보낸 requestId와 booking.revision을 비교합니다. null 또는 다른 버전이면 자동 재전송하지 않습니다. 예시는 1월 3일 확정 후 1월 20일에 플레이하는 가상 일정입니다. 취소와 플레이 완료 예시는 서로 다른 분기입니다.
- 예약의 소요 시간이 있으면 예정 종료 후, 없으면 시작 이후 본인의 종료 확인을 거쳐 작성합니다. 공개 후기와 비공개 기록은 별개입니다. 개인 기록에서 실패 시간을 0으로 채우지 않습니다.

### 파티 생성과 조건 수정

- 생성마다 새로운 requestId를 발급하고 응답 유실 시 같은 원본 조건과 키로 재요청합니다. 같은 키의 정상 재시도는 기존 파티의 현재 상세와 Location을 반환합니다. 정원 1명은 READY입니다.
- 지역과 정원은 검증된 카탈로그 필터를 기준으로 확인합니다. maxCapacity가 null이면 신규 생성과 추천 조건 변경이 불가합니다. 목록과 상세는 현재 참여자만 조회할 수 있고 비참여자에게 404가 반환됩니다.
- 방장만 조건을 수정합니다. 후보 무효화가 필요할 때 상세의 roundId를 사용자에게 확인받아 제출합니다. 투표 진행 중, 동률 결정 전이나 예약 이후에는 추천 조건을 변경할 수 없습니다.
- 네 파티 API의 공유 환경 활성화는 V7과 V8 이행 및 별도 승인 후에 가능합니다. 로컬 자동 Flyway 환경에서 검증할 수 있습니다.

## 실패와 복구

오류 본문은 `application/problem+json`입니다. 인증 API의 406과 415에서는 본문을 파싱하지 말고 각각 Accept와 Content-Type이 application/json인지 확인합니다. 화면 분기에는 code를 사용하고 문의할 때 requestId를 남깁니다. 개인 정보, 예약 원문, 초대 토큰과 로그인 증빙은 로그에 남기지 않습니다.

| 응답 | 다음 행동 |
| --- | --- |
| 400 INVALID_SIGNUP, INVALID_LOGIN_PROOF | 새 로그인 시도부터 시작합니다. |
| 400 INVALID_REFRESH | 인증 정보를 지우고 로그인합니다. 갱신 응답을 잃어도 이전 갱신 토큰을 다시 보내지 않습니다. |
| 401 ACCESS_EXPIRED | 갱신 요청을 하나만 보내고 모든 대기 요청이 결과를 공유합니다. 두 토큰을 교체하고 재시도 가능한 요청만 한 번 재실행합니다. |
| 다른 401, 403, 404 | 자격 증명, 권한 또는 접근 가능한 대상인지 확인합니다. 자동 갱신하지 않습니다. |
| 409 NICKNAME_TAKEN, POLICY_CHANGED | 이름 중복은 다른 입력을 유지합니다. 약관 변경은 재로그인 후 현행 게시본과 버전을 다시 조회하고 사용자의 동의를 새로 받습니다. 이전 가입 토큰과 동의는 재사용하지 않습니다. |
| 400 INVALID_CURSOR | 내 파티 목록의 회원, 단계 필터 또는 정렬 경계가 달라졌거나 커서가 유효하지 않으면 첫 페이지부터 조회합니다. |
| 409 CONFIRM_INVALIDATION | `getParty`를 다시 읽고 후보 무효화를 확인한 회차의 ID를 `confirmedRoundId`로, `invalidateCandidates`를 true로 보냅니다. false이면 ID를 생략하거나 null로 보냅니다. 새 회차를 사용자 확인 없이 무효화하지 않습니다. |
| 409 POSSIBLE_DUPLICATE | 직접 입력 기록을 저장하거나 수정할 때 중복 가능성을 설명하고 확인 후에만 duplicateConfirmed를 true로 다시 제출합니다. |
| 409 STALE_ROUND, STALE_BOOKING, PARTY_FULL | 화면을 새로 조회합니다. 이전 투표, 예약, 수락 요청을 그대로 보내지 않습니다. |
| 429, 503 | 429는 Retry-After 초를 지킵니다. 약관 조회나 가입 중 503은 필수 게시본 설정이 없을 때도 발생합니다. 장애 해소 후 다시 조회하고 로그인 중 503은 새로운 시도부터 진행합니다. |

## 범위와 갱신

마케팅 채널 코드, 지역과 필터 예시값, 신규 URL과 오류명은 제안입니다. 계정 탈퇴 보존 정책과 외부 연동은 구현 전 확인합니다. 온보딩 표시, 설치 후 화면 복귀, 공유 이미지 생성은 앱에서 처리합니다. 실시간 채팅, 별도 모집 지원, 게시글 스크랩과 SMS는 포함하지 않습니다.

설계 원본은 이 브랜치의 [mobile.yaml](mobile.yaml)입니다. 위 Swagger와 다운로드 링크는 검증한 버전에 고정했습니다. 구현된 서버는 실행 환경의 `/v3/api-docs`를 우선합니다.

### 명세 변경과 공유 순서

1. 서버 경로를 구현할 때 HTTP 메서드, 경로, 인증, 입력과 응답, 오류를 모바일 명세와 대조합니다. 구현된 연산의 `x-status`를 `develop`으로 바꾸고 요약 표시, 구현 및 설계 개수를 함께 갱신합니다.
2. 아래 검증을 실행합니다. 실패한 계약 또는 서버 구현은 해당 기능의 담당자가 수정합니다.
3. 명세 버전과 이 가이드의 기준일, 구현 및 설계 개수, 화면별 호출 순서를 갱신합니다. 기존 클라이언트가 바꿔야 할 경로, 요청 필드, 인증과 오류 처리, 모의 응답은 이전 초안에서 바뀐 호출과 복구 안내에 기록합니다.
4. 검증한 `mobile.yaml`을 먼저 커밋합니다. `git log -1 --format=%H -- docs/api/mobile.yaml`로 해당 파일을 포함한 전체 커밋 SHA를 확인하고, 그 커밋의 YAML blob과 현재 HEAD의 YAML blob이 같은지 확인합니다.
5. 같은 SHA를 [README](../../README.md)의 Swagger 링크와 이 문서의 Swagger, 다운로드 링크에 넣고 후속 커밋합니다. 공유 시점에 고정된 원본 URL이 열리고 검증한 YAML과 일치하는지, Swagger에서 변경된 작업과 예시를 볼 수 있는지 확인합니다.

### 로컬 계약 검증

저장소 루트에서 JDK 21, [로컬 개발 도구](../../scripts/parallel/README.md), Docker와 Python 3.11 이상을 사용해 실행합니다.

```sh
scripts/parallel/ra-dev build
mobile_env=$(mktemp -d)
python3 -m venv "$mobile_env"
"$mobile_env/bin/python" -m pip install --only-binary=:all: openapi-spec-validator==0.8.5 PyYAML==6.0.3 jsonschema==4.25.1
"$mobile_env/bin/python" -B scripts/check_mobile_api.py --actual build/test-results/test/mobile-api.json
"$mobile_env/bin/python" -B scripts/test_mobile_api.py
```

빌드의 [서버 통합 테스트](../../src/test/kotlin/com/roomaround/RoomaroundApplicationTests.kt)가 전용 Testcontainers PostgreSQL과 MockMvc로 springdoc JSON을 출력합니다. Verify에서 같은 파일을 읽어 모바일 명세의 모든 예시와 화면 흐름을 검사하고, `develop` 경로는 실제 서버의 문서와 추가로 대조합니다. 실제 모바일 경로가 명세에서 누락됐거나 `design`으로 남아 있어도 실패합니다. 미구현 연산의 예시는 모바일 명세 자체에서 검증합니다.

springdoc 대조는 경로와 메서드, 작업 이름, 인증 선언, 응답 상태 및 오류 코드, 본문 형식과 예시, 헤더, 공통 모델 필드와 필수값을 검사합니다. 예시는 전체 가능한 입력을 대표하지 않으므로 권한 처리, 데이터 저장 및 실패 응답의 실제 동작은 해당 기능의 HTTP와 DB 통합 테스트로 추가 검증합니다.

[최초 검증 환경](../tasks/17/plan.md), [개편 검증 결과](../tasks/19/plan.md), [CI 검사 작업](../tasks/27/plan.md)을 참고하세요.
