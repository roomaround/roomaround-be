# 모바일 화면과 출시 범위 대조표

## 대조 기준

- 2026-12-21, 개발 기준 [c3a8b173](https://github.com/roomaround/roomaround-be/tree/c3a8b173561bd50aea784de489c972a0ef1a9dd2)의 [모바일 계약](https://github.com/roomaround/roomaround-be/blob/c3a8b173561bd50aea784de489c972a0ef1a9dd2/docs/api/mobile.yaml)(1.0.0-draft.2), [FE 연동 가이드](../../api/mobile.md), [공통 규격](../../api/conventions.md)과 [인증 계약](../../api/auth.md)을 기준으로 한다. 구현 7개, 설계 84개로 총 91개 연산이다.
- [#15의 기획 결정 대조](../15/design.md)는 당시 확인한 도메인 정책과 공란의 근거다. P0~P3는 기획 검토 우선순위다. [#17의 명세](../17/spec.md)는 개발용 전체 계약, [#19의 설계](../19/design.md)는 화면 조회 통합의 근거다. [ADR 0001](../../decisions/0001-modular-monolith.md), [ADR 0002](../../decisions/0002-domain-ownership.md)(제안), [ADR 0003](../../decisions/0003-social-login.md), [ADR 0004](../../decisions/0004-party-rounds.md)는 모듈, 소셜 신원, 파티 단계와 개인 행동, 회차와 예약의 기술적 경계를 설명한다.
- 공개 [로드맵 #22](https://github.com/roomaround/roomaround-be/issues/22)와 하위 영역 #66~#72, 개별 이슈의 본문, 열림·닫힘과 작업 상태를 2026-12-21에 대조했다. #62에는 확인 당시 댓글이 없었다. 연결된 Notion과 Drive에서 프로젝트와 기획 결정 자료를 검색했으나 출시 차수와 화면 이동을 승인한 원본을 확인할 수 없었다. 확인 가능한 Figma 원본 식별자도 확보하지 못했다.
- 출시 분류는 기획의 기능별 출시 차수 승인과 FE의 화면 순서 확인을 근거로 갱신한다. 구현 여부(`x-status`), 이슈 상태, 기획 결정, 출시 차수와 실기기 연동 결과는 각각 관리한다. 출시 승인 근거가 없거나 일부만 확인되면 미확정으로 유지한다.

## 출시 분류 현황

| 분류 | 계약 연산 수 | 확인 결과 |
| --- | ---: | --- |
| 1차 출시 확정 | 0 | 기능별 1차 출시 승인 근거 미확인. |
| 후속 출시 확정 | 0 | 기능별 후속 출시 승인 근거 미확인. |
| 미확정 | 91 | 다음 표로 화면 및 기술 연동 순서를 대조한다. |

현재 명세에서 제외한 실시간 채팅, 별도 모집 지원, 게시글 스크랩, SMS와 외부 푸시는 계약 밖이다. 후속 출시 승인도 확인되지 않았다. iOS Apple은 개발자 팀 준비 전까지 검증 보류(#32)이며 Android는 지원 대상에서 제외한다. Apple의 출시 차수는 미확정이다.

## 미확정 연산 대응표

각 행의 연산은 동일한 담당 작업과 출시 분류를 공유한다. #번호는 모두 이 저장소의 이슈다. 선행은 개별 이슈 본문의 직접 선행을 옮겼고, 인증 행은 실제 FE 검증 조건을 별도로 표시했다. `develop`은 병합된 소스 기준, `design`은 화면 모의 연동이 가능한 초안이다. 열린 작업의 대기·진행·보류는 해당 시점 GitHub 작업 라벨이며, 배포나 제품 승인 근거가 아니다.

| 화면 또는 기능 | operationId | 담당 작업 | 직접 선행 또는 연동 조건 | 개발 상태 |
| --- | --- | --- | --- | --- |
| ENT 로그인, 기존 회원 분기 | `start`, `exchange` | [#13](https://github.com/roomaround/roomaround-be/issues/13) | 실기기 #26, #30, #31, Android #29, Apple #32 | develop / #13 종료 |
| ENT 닉네임 확인과 가입 | `nickname`, `complete` | [#15](https://github.com/roomaround/roomaround-be/issues/15), #13 | 실기기 #28, #31 / 취향 입력 지역 데이터 #34 | develop / #13, #15 종료 |
| ENT 세션 갱신·로그아웃, MY 내 계정 | `refresh`, `logout`, `me` | #13 | 실기기 #31 | develop / #13 종료 |
| ENT·SET 필수 약관 | `latestPolicies`, `policyVersion` | [#28](https://github.com/roomaround/roomaround-be/issues/28) | 없음 / 실제 게시본 확정 | design / 열림·진행 |
| MY 프로필 편집·타인 프로필 | `editMyProfile`, `checkMyNickname`, `publicProfile` | [#35](https://github.com/roomaround/roomaround-be/issues/35) | 없음 | design / 열림·대기 |
| ENT·MY 취향 확인 및 편집 | `myPreferences`, `savePreferences` | [#36](https://github.com/roomaround/roomaround-be/issues/36) | #34 | design / 열림·보류 |
| EXP 검색·필터·상세·후기 미리보기 | `catalogFilters`, `themes`, `themeDetail` | [#37](https://github.com/roomaround/roomaround-be/issues/37) | #34, #33 | design / 열림·보류 |
| EXP·MY 찜과 찜 목록 | `bookmarks`, `addBookmark`, `removeBookmark` | [#38](https://github.com/roomaround/roomaround-be/issues/38) | #37 | design / 열림·보류 |
| PTY 파티 생성·내 목록·상세·조건 수정 | `createParty`, `myParties`, `getParty`, `editParty` | [#39](https://github.com/roomaround/roomaround-be/issues/39) | #33, #34 | design / 열림·보류 |
| PTY 방장 위임 | `requestTransfer`, `currentTransfer`, `answerTransfer`, `cancelTransfer` | [#40](https://github.com/roomaround/roomaround-be/issues/40) | #39 | design / 열림·보류 |
| PTY 나가기·해산 | `leaveParty`, `disbandParty` | [#41](https://github.com/roomaround/roomaround-be/issues/41) | #40 | design / 열림·보류 |
| COM·SET 차단과 내 목록 | `blockedMembers`, `blockMember`, `unblockMember` | [#42](https://github.com/roomaround/roomaround-be/issues/42) | #33, #35 | design / 열림·보류 |
| PTY·ALR 닉네임 검색·지명 초대·응답 | `findInvitee`, `inviteMember`, `partyInvitations`, `invitation`, `replyInvitation` | [#43](https://github.com/roomaround/roomaround-be/issues/43) | #39, #42 | design / 열림·보류 |
| PTY 게스트 링크 미리보기·참여 | `issueInviteLink`, `previewInvite`, `joinWithLink` | [#44](https://github.com/roomaround/roomaround-be/issues/44) | #39 | design / 열림·보류 |
| PTY 추천·회차 이력·후보 확정 | `recommendThemes`, `roundHistory`, `roundDetail`, `selectTheme` | [#45](https://github.com/roomaround/roomaround-be/issues/45) | #39, #36, #37 | design / 열림·보류 |
| PTY 투표·일정 복구 | `startPoll`, `castVote`, `reschedulePoll` | [#46](https://github.com/roomaround/roomaround-be/issues/46) | #45 | design / 열림·보류 |
| ALR 알림 목록·배지·읽음 | `notifications`, `unreadCount`, `readNotification`, `readAll` | [#47](https://github.com/roomaround/roomaround-be/issues/47) | #43, #46 | design / 열림·보류 |
| PTY 예약 안내문 초안 | `parseBooking` | [#48](https://github.com/roomaround/roomaround-be/issues/48) | #39 | design / 열림·보류 |
| PTY 예약 확정·변경·취소·개인 종료 확인 | `confirmBooking`, `reviseBooking`, `cancelBooking`, `confirmCompletion` | [#49](https://github.com/roomaround/roomaround-be/issues/49) | #45 | design / 열림·보류 |
| PTY·MY 파티/직접 입력 기록 및 관리 | `writePartyRecord`, `recordManual`, `myRecords`, `getRecord`, `editRecord`, `deleteRecord` | [#50](https://github.com/roomaround/roomaround-be/issues/50) | #49, #33 | design / 열림·보류 |
| HOM·EXP 개인 추천 목록 | `personalPicks` | [#51](https://github.com/roomaround/roomaround-be/issues/51) | #36, #37 | design / 열림·보류 |
| COM·HOM·MY 게시판·내 글·모집 관리·공통 삭제 | `listPosts`, `publishPost`, `getPost`, `editPost`, `deletePost`, `closeRecruitment` | [#52](https://github.com/roomaround/roomaround-be/issues/52) | #33, #42, #37 | design / 열림·보류 |
| COM·MY 댓글·내 댓글 | `listComments`, `writeComment`, `editComment`, `deleteComment`, `myComments` | [#53](https://github.com/roomaround/roomaround-be/issues/53) | #52 | design / 열림·보류 |
| EXP·COM·MY 공개 후기·직접 작성·수정·내 후기 | `themeReviews`, `writeManualReview`, `review`, `editReview`, `myReviews` | [#54](https://github.com/roomaround/roomaround-be/issues/54) | #52 / 미리보기 연동 #37 | design / 열림·보류 |
| PTY·MY 파티 후기·공유 이미지 정보 | `writePartyReview`, `reviewFrame` | [#55](https://github.com/roomaround/roomaround-be/issues/55) | #49, #54 | design / 열림·보류 |
| COM·PTY 신고 접수 | `report` | [#56](https://github.com/roomaround/roomaround-be/issues/56) | #53, #39 | design / 열림·보류 |
| HOM 홈의 할 일·추천·모집·미확인 수 | `home` | [#57](https://github.com/roomaround/roomaround-be/issues/57) | #39, #51, #52, #47 | design / 열림·보류 |
| MY 내 활동 통계 | `mySummary` | [#58](https://github.com/roomaround/roomaround-be/issues/58) | #35, #50, #55, #38 | design / 열림·보류 |
| SET 공지 목록·상세 | `serviceNotices`, `noticeDetail` | [#59](https://github.com/roomaround/roomaround-be/issues/59) | #33 | design / 열림·대기 |
| SET 동의 이력·채널별 선택 동의 | `consents`, `updateMarketing` | [#60](https://github.com/roomaround/roomaround-be/issues/60) | #28, #33 | design / 열림·보류 |
| SET 탈퇴 전 확인·최종 탈퇴 | `withdrawalPlan`, `withdraw` | [#61](https://github.com/roomaround/roomaround-be/issues/61) | #41, #60, #50, #52 | design / 열림·보류 |

ENT는 진입·가입, EXP는 테마 탐색, PTY는 파티, ALR은 알림, HOM은 홈, COM은 커뮤니티, MY는 마이페이지, SET은 설정이다. 공통 작업 [#27](https://github.com/roomaround/roomaround-be/issues/27)(계약 검사), [#33](https://github.com/roomaround/roomaround-be/issues/33)(커서·오류)은 종료됐고 [#34](https://github.com/roomaround/roomaround-be/issues/34)(기준 데이터)는 진행 중이다. 이 세 작업은 전용 모바일 연산이 없으나 표의 기능이 사용하는 개발 조건이다. #17과 #19는 명세 작업 종료 근거다. 예전 `myPosts`, `deleteReview`, `getBooking`은 각각 `listPosts`의 `mine=true` 조건, `deletePost`, `getParty.booking`으로 통합됐다.

## 첫 연동에 필요한 기술 순서

아래는 [모바일 연동 가이드](../../api/mobile.md#먼저-연결할-화면)와 등록 이슈를 바탕으로 구성한 개발·인수 확인 순서다. 실제 첫 화면과 탭 이동, 출시 대상은 기획 및 FE 확인을 기다린다. 설계 상태 연산은 모의 응답에서만 연결하고, 담당 PR 병합·배포 버전·계약 검사 및 실제 기기 검증을 확인한 후 서버 연동으로 전환한다.

| 순서 | 화면 흐름과 확인할 분기 | 연동 조건 |
| --- | --- | --- |
| 1. 진입과 세션 | 앱 첫 실행, 재방문과 게스트 진입의 진입 조건을 확인한다. 로그인은 `start` → SDK → `exchange`. 기존 회원은 `AUTHENTICATED`의 session을 저장하고 `me`로 확인한다. 만료 시 `refresh`는 단일 요청으로 갱신하고 `logout`은 현재 기기를 종료한다. | [#26](https://github.com/roomaround/roomaround-be/issues/26), [#30](https://github.com/roomaround/roomaround-be/issues/30), [#31](https://github.com/roomaround/roomaround-be/issues/31). iOS Google·Kakao부터, Android는 [#29](https://github.com/roomaround/roomaround-be/issues/29) 개발 서명 등록 뒤. [#32](https://github.com/roomaround/roomaround-be/issues/32)는 Apple 팀 준비 후. |
| 2. 신규 가입 | `COMPLETE_SIGNUP`이면 가입 토큰과 지정된 약관 버전을 받는다. `latestPolicies`로 현행을 확인하고 `policyVersion`으로 두 필수 약관의 해당 버전을 표시한다. 이메일 누락 시 직접 입력, 기존 닉네임은 그대로 제출, 신규 이름만 `nickname` 검사 후 `complete`. 취향은 생략 가능하다. `POLICY_CHANGED`는 새 로그인 결과의 버전부터 확인하고 다시 동의받는다. | #28의 실제 게시본과 경로 구현 전 약관은 모의 표시만 가능. 실제 가입 흐름 검증은 #31의 #26, #30, #28 선행 충족 후. 지역 입력은 #34와 대조한다. |
| 3. 홈·탐색과 회원 행동 | 게스트 탐색은 `catalogFilters` → `themes` → `themeDetail`. 후기 더보기는 같은 테마의 `themeReviews`. 찜과 파티 등 인증 필요 행동은 로그인 후 명시적 행동 재개. 회원은 `me`와 취향, 찜을 연결하며 `home`은 하위 데이터의 합성 화면으로 마지막에 실제 연결한다. | #34 → #36·#37 → #38·#51. #35는 독립 가능. #57은 #39·#51·#52·#47 후. #54 후기 더보기는 #52 선행 및 #37 연동. |
| 4. 파티·초대 | `myParties` / `createParty` → 반환 상세 또는 `getParty`. 지명 초대는 검색 후 초대, `invitation`에서 검토 후 `replyInvitation`. `replyInvitation`은 수락과 거절 모두 Invite를 반환한다. 수락(ACCEPTED) 후 현재 참여 상태에서 `getParty`를 읽을 수 있고, 거절(DECLINED) 시 반환된 초대 상태를 표시한다. 경합·만료는 초대 최신 상태를 다시 확인한다. 링크는 `previewInvite` → 필요 시 로그인·가입 → 명시적 `joinWithLink`로 반환된 PartyDetail을 확인한다. 실제 화면 이동·문구는 추가 확인한다. | #39 → #40·#44, #35 → #42, #39·#42 → #43. 방장 이탈 #40 → #41. 설치 전후 복귀와 진입 순서는 #44 및 #62. |
| 5. 추천·투표·알림 | `recommendThemes` 결과 0개는 조건 변경(새 회차 없음), 1개는 방장 `selectTheme`, 2~3개는 `startPoll` → `castVote`. 투표 중 득표는 숨기고 마감 후 결과 확인. 동률 방장 선택, 0표 일정 조정 후 재추천, 일정 경과 시 `reschedulePoll` 가능 조건 확인. 응답 유실 시 `roundDetail`에서 내 표부터 확인한다. 알림 읽음과 수락/투표는 분리한다. | #39·#36·#37 → #45 → #46, #43·#46 → #47. 전환 시점은 #62에서 확인한다. |
| 6. 예약·완료·기록·후기 | `getParty`의 선택 테마 → `themeDetail`의 지점 ID 확인 → 필요 시 `parseBooking` → `confirmBooking`. 실제 예약은 예약처에서 한다. 예약 수정·취소 시 최신 버전 검증, 종료 시간이 알려지면 예정 종료 후, 미상이면 개인 `confirmCompletion` 후 작성한다. 종료 확인, 공개 `writePartyReview`와 비공개 `writePartyRecord`에는 화면 진입 시 읽은 예약 revision을 전달한다. `STALE_BOOKING`이면 상세를 다시 읽고 취소됐을 때 작성을 중단하며 새 예약이면 사용자 의사를 다시 확인한다. 공개 후기와 개인 기록은 따로 저장한다. | #39 → #48, #45 → #49 → #50. 파티 후기 #49·#54 → #55. #54는 #52 후. |
| 7. 커뮤니티·마이·설정 | 모집과 게시판은 `listPosts` → `getPost` → `listComments`, 댓글은 참여 의사 표시이며 초대 응답으로 참여 확정. 내 활동은 원래 목록을 사용하고 통계는 실제 데이터와 대조한다. 공지와 동의 이력, 탈퇴 전 위임·해산 필요 여부를 확인한다. 탈퇴는 사전 조회와 명시적 실행을 구별한다. | #33·#42·#37 → #52 → #53, #53·#39 → #56. #35·#50·#55·#38 → #58. #33 → #59, #28·#33 → #60, #41·#60·#50·#52 → #61. |

개발 서버 첫 배포는 [#26 작업 기록](../26/plan.md)에 성공 근거가 있으나 실제 실패 복구는 남아 있다. 이슈 #26은 닫힘·보류 라벨 상태였으며 #31은 열림·보류였다. 배포 검증과 실제 SDK 연동을 별도로 확인한다. [ADR 0005](../../decisions/0005-api-container.md), [ADR 0006](../../decisions/0006-trusted-proxy.md), [ADR 0007](../../decisions/0007-dev-database.md), [ADR 0008](../../decisions/0008-dev-deploy.md)은 개발 환경의 기술 조건이다. 이 작업에서 서버 또는 DB를 실제로 호출하지 않았다.

## 기획 및 FE 확인이 필요한 결정

아래 공란 식별자는 [#15 설계의 공개 요약](../15/design.md)에 기재된 항목이다. 현재 문서·등록 이슈로 확인할 수 있는 계약과 추가 결정이 필요한 화면을 연결한다. 담당 작업은 확인 결과를 반영할 개발 이슈이며, 정책 확정은 기획·FE 확인 사항으로 남긴다.

| 확인 사항 | 확인된 계약과 남은 결정 | 반영할 작업 |
| --- | --- | --- |
| ENT-01-02 재방문 분기 | 세션 복구와 인증 결과, 취향 생략 가능, 게스트 탐색과 로그인 후 행동 복귀는 계약에 있다. 앱 재실행 시 첫 화면, 재방문 온보딩/회원별 임시 입력, 초대 복귀와 일반 홈의 우선순위, 탈퇴 후 초기 진입 경로를 확인한다. | #62, #31, #36, #44, #61 |
| ALR-02-02 초대 응답 문구 | 지명 초대의 만료 사유와 현재 상태를 조회한다. 읽음은 참여가 아니다. 수락·거절·만료·정원 초과·응답 재시도의 표시 문구와 이동 대상을 확인한다. | #43, #44, #47 |
| PTY-01-01/03-01 파티 상세 진입 | `createParty`와 링크 수락 성공은 PartyDetail을 제공하고 `getParty`는 참여자만 읽는다. 홈, 내 파티, 지명 초대 수락, 링크 진입 및 실패 복귀에서 어느 화면으로 이동할지 확인한다. | #39, #43, #44, #57 |
| PTY-04-03/05-04 화면 전환 | 후보 수별 분기, 마감 시점, 동률 결정, 무효 회차, 예약 전 재추천은 [ADR 0004](../../decisions/0004-party-rounds.md)와 계약을 따르는 개발 규칙이다. 화면 자동 이동, 알림 진입, 이전 버튼, 갱신 및 오류 후 복귀 시점을 확인한다. | #39, #45, #46, #47, #49 |
| 실제 약관 게시본 | 이용약관·개인정보 처리방침의 실제 게시본, 버전, 효력일, 공개 URL 및 갱신 책임을 확정하고 가입 토큰 버전과 대조한다. 선택 동의는 별도다. | #28, #31, #60, #65 |
| 탈퇴와 보존 | 보관 대상·기간, 가명 처리, 글·댓글·후기·기록의 보존/삭제, 재가입과 제공자별 연결 해제, 방장 이탈, 투표 집계 및 통계 기준을 확인한다. | #61, #40, #41, #50, #52, #54, #32, #65 |
| 마케팅 채널 | 실제 허용 채널 코드, 문구, 버전, 변경과 철회 단위, 수집 및 이력 정책을 확인한다. 현 명세 채널 예시와 메시지 발송 여부는 출시 승인 근거가 없다. SMS 발송은 계약 제외다. | #28, #60, #65 |
| 지역·테마 데이터 수급 | 수급 및 갱신 책임 주체, 사용 권한, 출처·확인일, 지역 계층·분류코드와 미상값, 테마/지점 ID 유지, 실제 데이터 공급 및 공개 범위를 확인한다. 합성 데이터 검증과 실제 수급을 구분한다. | #34, #36, #37, #45, #48, #49, #51 |
| 제공자 및 링크 연동 | 기기별 Google·Kakao 준비, Apple 팀 및 해제 절차, 딥링크와 설치 후 재진입, 로그인·가입 이후 수락의 명시적 의사 확인을 포함한 플랫폼 범위를 확인한다. | #29, #30, #31, #32, #44, #65 |
| 그 외 기능의 인수 전 결정 | 사진 URL 처리 범위(#35), 차단 적용 범위(#42), 공지 작성·공개 주체(#59), 운영자 신고 통지 채널(#56), 홈 목록 상한(#57), 공유 프레임 앱 표시(#55)에 대해 구현 조건을 확인한다. 해당 기능의 출시 차수는 미확정이다. | #35, #42, #55, #56, #57, #59 |

## 출시 전 인수인계

- 이 표에는 출시 차수 승인 및 FE 화면 순서 확인이 남아 있다. 승인 시 기능·화면별 대상으로 분류를 변경하고 확인일, 승인된 범위와 공개 가능한 근거를 남긴다. 원본이 다루는 제외·보류 사항도 확인한다. 기획 검토 우선순위로 차수를 채우지 않는다.
- #63의 통합 검증은 확정 범위와 #26, #31, #27을 선행으로 삼는다. 해당 범위의 실제 앱과 개발 서버 버전, 권한 실패, 초대 경합, 중복 제출, 예약 버전, 탈퇴·세션 만료, 성능과 데이터 정리를 확인한 결과를 [#63](https://github.com/roomaround/roomaround-be/issues/63)에 연결한다.
- [#64](https://github.com/roomaround/roomaround-be/issues/64)는 운영 전환·복구 리허설, [#65](https://github.com/roomaround/roomaround-be/issues/65)는 확정된 범위의 별도 출시 승인과 QA 결과 확인이다. #62의 대조표와 초안 PR은 기획 범위 결정 및 실제 출시 승인 근거가 될 수 없다.
