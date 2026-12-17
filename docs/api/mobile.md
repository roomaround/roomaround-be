# 방방곳곳 모바일 API 연동 가이드

[Swagger UI에서 보기](https://petstore.swagger.io/?url=https%3A%2F%2Fraw.githubusercontent.com%2Froomaround%2Froomaround-be%2F551a28855952d6e3bb4a0929ec7927bfc1501d7b%2Fdocs%2Fapi%2Fmobile.yaml&validatorUrl=none) · [OpenAPI 원본](mobile.yaml) · [다운로드 및 도구 가져오기](https://raw.githubusercontent.com/roomaround/roomaround-be/551a28855952d6e3bb4a0929ec7927bfc1501d7b/docs/api/mobile.yaml)

**2026-12-17 기준**으로 12개 기능 그룹의 94개 작업을 정리했습니다. Swagger에서 기능을 펼친 뒤 요청과 응답의 **Examples** 메뉴로 화면 상태를 바꿔 보세요. **Schema**에는 필수값과 타입이 있습니다. 서버 주소는 모의 값입니다. 실제 토큰을 입력하거나 전송하지 마세요.

| 표시 | 범위 | FE 작업 |
| --- | --- | --- |
| 구현 7개 | 로그인 시도, 로그인, 닉네임 확인, 가입, 갱신, 로그아웃, 내 정보 조회 | 개발 서버가 열리면 호출할 수 있는 기존 소스입니다. |
| 설계 87개 | 그 외 모바일 경로 | 경로와 필드, 오류 코드는 구현 전 제안입니다. 화면과 모의 데이터에 사용하세요. |

모든 경로에 `/api/v1`이 포함되어 있습니다. 도구에 원본을 가져올 때 접두사를 중복해서 붙이지 마세요. `operationId`는 작업 식별자이고 `x-status`는 `develop` 또는 `design`입니다. 구현 표시는 배포 여부를 보장하지 않습니다.

## 먼저 연결할 화면

| 화면 | 호출 순서 또는 시작점 | 분기 |
| --- | --- | --- |
| 소셜 로그인 | `start` → 모바일 SDK → `exchange` | `AUTHENTICATED`는 session 저장, `COMPLETE_SIGNUP`은 가입 화면으로 이동합니다. |
| 회원가입 | `policyVersion` → `nickname` → `complete` | 기존 닉네임은 그대로 제출합니다. 기존 값이 없을 때만 이름을 검사합니다. 약관 조회는 설계 단계라 모의 본문을 사용하세요. |
| 프로필과 취향 | `me` → `myPreferences` → `savePreferences` | 취향은 건너뛸 수 있습니다. 내 계정 정보와 공개 프로필을 구분합니다. |
| 홈과 테마 | `home` 또는 `catalogFilters` → `themes` → `themeDetail` | 게스트의 찜 상태는 null입니다. 로그인 후 중단했던 행동을 이어갑니다. |
| 파티와 초대 | `createParty` → `inviteMember` 또는 `issueInviteLink` → `getParty` | 지명 초대는 `invitation`에서 파티명과 일정을 확인합니다. 링크는 미리보기 후 사용자가 직접 수락합니다. 로그인이 필요하면 먼저 링크를 보존합니다. |
| 추천과 투표 | `recommendThemes` → `selectTheme` 또는 `startPoll` → `castVote` → `roundDetail` | 후보 0개면 조건 변경, 1개면 방장 확정, 2~3개면 투표합니다. 동률은 방장이 결정하고 0표면 일정을 조정한 뒤 새 추천을 요청합니다. |
| 예약 | `getParty` → `themeDetail` → 필요 시 `parseBooking` → `confirmBooking` → `getBooking` | `selectedThemeId`로 테마를 조회해 `venue.id`를 `venueId`로 제출합니다. 실제 예약과 취소는 예약처에서 합니다. |
| 후기와 기록 | `getParty` → `getBooking` → 필요 시 `confirmCompletion` → `writePartyReview` 또는 `writePartyRecord` | 종료 후 공개 후기와 개인 기록을 따로 저장합니다. 별점 표시는 halfStars를 2로 나눕니다. |
| 모집과 커뮤니티 | `listPosts` → `getPost` → `listComments` → `writeComment` | 댓글은 참여 의사 표현입니다. 실제 참여는 초대 수락으로 결정합니다. |
| 알림 | `notifications` → `readNotification` → `invitation` 또는 `roundDetail` | 읽음과 수락은 별개입니다. 만료 사유와 최신 파티 상태를 확인합니다. |
| 신고와 차단 | `report`, `blockMember`, `blockedMembers` | 신고 사유와 차단 목록을 외부에 노출하지 않습니다. |
| 설정과 탈퇴 | `consents`, `updateMarketing`, `withdrawalPlan` → `withdraw` | 방장 권한 위임이나 해산이 필요하면 먼저 안내합니다. 탈퇴는 최종 확인 후 요청합니다. |

## 앱 공통 처리

- 인증이 필요한 호출은 `Authorization: Bearer {accessToken}`을 사용합니다. 가입과 갱신은 해당 토큰을 JSON 본문에만 넣습니다. 서비스 토큰은 보안 저장소에 보관합니다.
- Google과 Kakao는 Android 및 iOS, Apple은 iOS만 대상으로 합니다. 새 닉네임은 한글 2, 영문과 숫자, 밑줄, 하이픈 각 1로 합계 4~16이며 한글 또는 영문이 필요합니다. 이메일은 필수이며 별도 인증 메일은 없습니다.
- 날짜는 UTC로 주고받고 한국 시간으로 표시합니다. 목록의 기본 개수는 20개입니다. 같은 필터로 다음 cursor를 보내고 nextCursor가 null이면 중단합니다. 다중 값은 `?genres=추리&genres=모험`처럼 보냅니다.
- `getParty.canReschedule`이 true이면 방장이 `reschedulePoll`로 미래 일정을 지정할 수 있습니다. 화면에서 받은 `roundId`를 보내세요. 첫 추천 전에는 null입니다. 투표 개시 전 예정 시각이 지난 경우 기존 후보로 진행할 수 있습니다.
- 종료 확인, 파티 후기, 개인 기록은 화면을 열 때 읽은 `getBooking.revision`을 경로에 포함합니다. `409 STALE_BOOKING`이면 새 예약을 보여 주고 사용자의 의사를 다시 확인하세요. 이전 내용을 새 버전으로 자동 전송하지 마세요.
- 예약 확정과 수정은 매번 새로운 requestId를 만듭니다. 같은 확정 요청을 재시도할 때만 원래 키를 유지합니다. 수정과 취소에는 현재 revision이 필요합니다. 수정 응답을 잃으면 예약을 다시 읽습니다. 예시는 1월 3일 확정 후 1월 20일에 플레이하는 가상 일정입니다. 취소와 플레이 완료 예시는 서로 다른 분기입니다.
- 예약의 소요 시간이 있으면 예정 종료 후, 없으면 시작 이후 본인의 종료 확인을 거쳐 작성합니다. 공개 후기와 비공개 기록은 별개입니다. 개인 기록에서 실패 시간을 0으로 채우지 않습니다.

## 실패와 복구

오류 본문은 `application/problem+json`입니다. 인증 API의 406과 415에서는 본문을 파싱하지 말고 각각 Accept와 Content-Type이 application/json인지 확인합니다. 화면 분기에는 code를 사용하고 문의할 때 requestId를 남깁니다. 개인 정보, 예약 원문, 초대 토큰과 로그인 증빙은 로그에 남기지 않습니다.

| 응답 | 다음 행동 |
| --- | --- |
| 400 INVALID_SIGNUP, INVALID_LOGIN_PROOF | 새 로그인 시도부터 시작합니다. |
| 400 INVALID_REFRESH | 인증 정보를 지우고 로그인합니다. 갱신 응답을 잃어도 이전 갱신 토큰을 다시 보내지 않습니다. |
| 401 ACCESS_EXPIRED | 갱신 요청을 하나만 보내고 모든 대기 요청이 결과를 공유합니다. 두 토큰을 교체하고 재시도 가능한 요청만 한 번 재실행합니다. |
| 다른 401, 403, 404 | 자격 증명, 권한 또는 접근 가능한 대상인지 확인합니다. 자동 갱신하지 않습니다. |
| 409 NICKNAME_TAKEN, POLICY_CHANGED | 이름 중복은 다른 입력을 유지합니다. 약관 변경은 로그인 후 최신 버전을 다시 받습니다. |
| 409 POSSIBLE_DUPLICATE | 직접 입력 기록을 저장하거나 수정할 때 중복 가능성을 설명하고 확인 후에만 duplicateConfirmed를 true로 다시 제출합니다. |
| 409 STALE_ROUND, STALE_BOOKING, PARTY_FULL | 화면을 새로 조회합니다. 이전 투표, 예약, 수락 요청을 그대로 보내지 않습니다. |
| 429, 503 | 429는 Retry-After 초를 지킵니다. 로그인 중 503은 장애 해소 후 새로운 시도부터 진행합니다. |

## 범위와 갱신

마케팅 채널 코드, 지역과 필터 예시값, 신규 URL과 오류명은 제안입니다. 계정 탈퇴 보존 정책과 외부 연동은 구현 전 확인합니다. 온보딩 표시, 설치 후 화면 복귀, 공유 이미지 생성은 앱에서 처리합니다. 실시간 채팅, 별도 모집 지원, 게시글 스크랩과 SMS는 포함하지 않습니다.

설계 원본은 이 브랜치의 mobile.yaml입니다. 위 Swagger와 다운로드 링크는 검증한 버전에 고정했습니다. 명세를 변경하면 검증 후 README와 이 문서의 링크를 새 커밋으로 갱신합니다. 구현된 서버는 실행 환경의 `/v3/api-docs`를 우선합니다. 서버 경로를 구현할 때 두 문서의 입력, 응답과 오류를 대조한 뒤 상태를 변경합니다. 자세한 검증 방법은 [작업 기록](../tasks/17/plan.md)을 참고하세요.
