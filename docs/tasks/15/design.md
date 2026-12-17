# MVP 도메인과 결정 사항 대조

[인수 조건](spec.md) · [초기 모델](../6/design.md) · [ADR 0004](../../decisions/0004-party-rounds.md) · [인증 계약](../../api/auth.md)

## 적용 경계

검토한 150건 중 P0 47건, P1 74건, P2 26건, P3 3건이다. 결정이 기입된 146건을 기준으로 묶었다. P0 공란은 없다. 아래 번호는 검토 순서이며 우선순위나 완료 건수가 아니다. 모바일 화면, 신규 서버 기능, 기존 구현 수정을 구분한다.

| 검토 범위 | 현재 동작과 이번 변경 | 남은 작업 |
| --- | --- | --- |
| 1–15 진입과 가입 | 제공자와 주체로 계정을 구분한다. 이메일, 닉네임과 두 필수 동의로 가입한다. 닉네임 조회와 최종 중복 검사를 분리했다. 취향은 생략 가능하다. | 앱 첫 실행과 재진입, 게스트 탐색 후 행동 복귀, 초대 우선 복귀, 회원별 임시 입력, 지역 분류 데이터, 채널별 동의 변경. |
| 16–25 홈과 모집 | 파티 진행 단계와 개인별 투표, 후기 필요 여부를 따로 계산한다. 홈 추천은 개인 정렬 결과의 앞 두 개를 사용한다. | 할 일과 가까운 일정 우선 정렬, 등록 테마와 예정 시각이 있는 모집글, 마감 처리와 댓글을 통한 초대. |
| 26–33 알림 | 초대와 수락, 거절, 투표 시작을 앱 안에서 확인한다. 수신자별 읽음과 전체 읽음을 제공한다. | 만료 사유와 이동 대상의 HTTP 응답, 상대 시각 표시. 외부 푸시는 제외한다. |
| 34–49 테마 | 지역과 공포 한도, 플레이 이력으로 개인 후보를 거른다. 장르와 난이도는 같은 비중으로 계산한다. 찜과 공개 후기 별점은 별개다. | 운영자가 확인한 출처와 확인일, 지점별 분류, 검색어 정규화, 필터, 찜과 상세 조회 API. |
| 50–62 파티 | 한 파티에 현재 예약 한 건을 둔다. 신규 파티는 정원과 미래 예정 시각을 받는다. 채팅 읽기와 쓰기를 제거했다. | 파티명과 소개, 정원 상한 검증, 조건 변경 시 회차 무효화, 위임과 해산, 탈퇴자 투표 집계. 외부 예약은 변경하지 않는다. |
| 63–70 초대 | 지명 초대, 동일 응답 재시도와 마지막 자리 경합을 처리한다. 예정 시각이 지나면 새 초대와 참여를 막는다. | 닉네임 일치 검색, 링크 미리보기와 로그인 후 명시적 수락, 설치 후 재진입. |
| 71–85 추천과 투표 | 후보 순서를 보존한다. 단일 후보는 방장 확인, 복수 후보는 비공개 단일 투표다. 전원 제출, 5일, 예정 시각 중 먼저 온 조건으로 마감한다. 개시 전 일정 경과 또는 무효 시 일정 재설정, 동률은 방장 결정, 예약 전에는 새 회차를 허용한다. | 카탈로그와 회원 이력에서 추천 입력을 구성하고 재추천 시 이전 후보를 제외하는 조회 서비스, 종료 후 집계 공개 API. |
| 86–97 예약 | 인원 차이는 방장이 다시 확인한다. 같은 확정 요청은 같은 예약을 돌려준다. 시작 전 수정과 취소에는 직전 예약 버전을 대조한다. | 예약 문자에서 입력값 추출, 초안과 수기 수정 UI. 실제 예약처와 동기화하지 않는다. |
| 98–106 후기와 기록 | 종료 확인과 작성 시 예약 버전을 검증한다. 예정 종료 또는 개인 종료 확인 뒤 참여자마다 후기와 기록을 각각 한 건 저장한다. 직접 작성한 등록 테마 후기도 평균에 넣는다. 실패는 시간이 없고 성공은 총시간에서 나머지를 구한다. | 후기 프레임과 노출 범위 변경, 후기 수정과 삭제, 직접 입력 기록 중복 경고. |
| 107–122 커뮤니티 | 일반 글과 후기를 구분한다. 제목 1~80자, 본문 1~3000자, 댓글 1~500자를 검사한다. | 목록과 작성자 편집, 모집 상태, 차단, 신고 대상 확장과 중복 처리, 운영자 통지 재시도. 게시글 스크랩은 제외한다. |
| 123–138 마이 | 본인의 비공개 기록에 성공과 실패를 모두 포함한다. 미래 직접 입력을 거절한다. 저장된 투표는 취향 변경과 무관하다. | 프로필 변경과 취향 편집 API, 내 기록 수정과 삭제, 횟수 집계. 성향 유형 추론과 캘린더는 제외한다. |
| 139–150 설정과 탈퇴 | 기기별 로그아웃과 차단 시 세션 폐기를 유지한다. 탈퇴 데이터는 이번 이행으로 삭제하지 않는다. | 공지와 약관, 기존 계정의 연락처 표시, 탈퇴 시 소셜 해제와 재가입, 가명 처리와 게시물 정리, 파티 위임과 재집계. 보존 기간 확정이 필요하다. |

결정 공란은 P1 `ENT-01-02` 재방문 분기, P2 `ALR-02-02` 응답 문구, `PTY-01-01/03-01` 상세 진입, `PTY-04-03/05-04` 화면 전환이다. 기획 원문이나 내부 접근 링크는 저장하지 않는다.

## 변경된 관계

```mermaid
erDiagram
    PARTY ||--o{ RECOMMENDATION : revises
    RECOMMENDATION ||--|{ CANDIDATE : ranks
    THEME ||--o{ CANDIDATE : appears
    RECOMMENDATION ||--o| POLL : opens
    POLL ||--o{ ELECTOR : freezes
    ELECTOR ||--o| BALLOT : submits
    ELECTOR ||--o| NOTIFICATION : starts
    INVITATION ||--o{ NOTIFICATION : informs
    PARTY ||--o| SELECTION : current
    POLL ||--o| SELECTION : decides
    SELECTION ||--o| BOOKING : reserves
    PARTY ||--o{ BOOKING_REQUEST : remembers
    BOOKING_REQUEST ||--o| BOOKING : identifies
    BOOKING ||--o{ PLAY_COMPLETION : confirms
    MEMBER_ACCOUNT ||--o{ PLAY_COMPLETION : finishes
    BOOKING o|--o{ PLAY_RECORD : links
    MEMBER_ACCOUNT ||--o{ PLAY_RECORD : owns
    BOOKING o|--o{ REVIEW : links
    THEME ||--o{ REVIEW : rated
    POST ||--o| REVIEW : publishes
```

- [추천 규칙](../../../src/main/kotlin/com/roomaround/catalog/ThemeRanking.kt)은 준비된 후보를 정렬한다. 지역은 하위 지역 코드로 풀어 전달하며 공포 상한이 있을 때 미상 테마는 개인 추천에서 제외한다. 파티는 인원과 지역에 맞는 후보 중 미경험, 파티 조건 일치, 참여자별 유효 항목 평균, 테마 ID 순이다. 미입력 항목은 분모에서 뺀다. 빈 결과는 저장하지 않는다.
- [파티](../../../src/main/kotlin/com/roomaround/party/Parties.kt)의 선택과 예약은 파티 잠금 안에서 변경한다. 투표 시작과 알림은 함께 커밋한다. 예약 시 초 단위 소요 시간을 복사한다. 시간이 없으면 시작 후 본인이 종료를 확인할 때까지 개인 후기와 기록을 닫는다. 이 확인으로 다른 회원의 상태를 바꾸지 않는다.
- [후기](../../../src/main/kotlin/com/roomaround/community/Community.kt)는 `halfStars` 1~10을 받아 0.5~5점으로 표시한다. 평균은 반점 단위로 반올림한다. 개인 기록은 집계에 포함하지 않는다. 평가가 없으면 평균은 null이다.
- 모바일에서 직접 호출하는 신규 경로는 `POST /api/v1/auth/signup/nickname`이다. 파티, 알림, 커뮤니티와 플레이 계약은 서버 모듈 안에서 호출한다.

## V4와 V5 적용 전 확인 사항

[V5](../../../src/main/resources/db/migration/V5__booking_revision.sql)는 기존 예약에도 고유 버전을 부여한다. 확정과 수정은 매번 새 `requestId`를 사용하고 같은 요청을 재전송할 때만 키를 재사용한다. 이 키가 예약의 `revision`이 된다. 수정과 취소는 반드시 현재 `revision`을 지정한다. 취소한 뒤에도 파티별로 사용한 키를 보존하므로 지연된 확정 요청이 예약을 되살리지 못한다.

이전 회원이 `상관없음`과 구체 항목을 함께 선택한 경우 원본을 유지하고 조회 시 구체 항목을 우선한다. 신규 혼합 입력은 거절한다.

[V4](../../../src/main/resources/db/migration/V4__mvp_rules.sql)는 기존 닉네임을 변경하거나 후기와 플레이 기록을 병합하지 않는다. 아래 쿼리로 중복 그룹 수를 확인한다. 하나라도 있으면 이행을 중단하고 정리 기준을 합의한다.

```sql
select count(*) from (
  select lower(nickname collate "C") from member_account
  group by 1 having count(*) > 1
) collisions;
select count(*) from (
  select author_id, party_id from review where party_id is not null
  group by 1,2 having count(*) > 1
) collisions;
select count(*) from (
  select member_id, party_id from play_record where party_id is not null
  group by 1,2 having count(*) > 1
) collisions;
```

기존 예정 시각 미상 파티는 5일 기준을 유지한다. 과거 별점과 성공 여부는 null로 두고 채팅 데이터는 보존한다. 생성 시각이 없던 과거 알림은 이행 시각을 사용한다. V4부터 구버전은 알림의 필수 파티 ID를, V5부터는 예약 버전을 쓰지 못한다. 새 알림과 플레이 기록은 구버전에서 읽을 수 없는 값이 있으므로 쓰기를 멈추고 버전을 함께 전환한다. 장애 시 구버전을 즉시 재가동하지 않고 호환성 보정 또는 이행 전 백업 복구를 검토한다.
