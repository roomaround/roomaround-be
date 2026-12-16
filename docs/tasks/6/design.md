# 함께 테마를 고르는 과정의 도메인 설계와 논리 ERD

> 이 문서는 초기 설계 기록이다. 후보 수, 알림, 채팅 제외, 예약과 후기 기준은 [#15 변경 사항](../15/design.md)을 따른다.

[이슈 #6](https://github.com/roomaround/roomaround-be/issues/6) · [인수 조건](spec.md) · [ADR 0002](../../decisions/0002-domain-ownership.md) · [검증 기록](plan.md)

**검토용 설계안** · 2026-12-13. 기능 ID는 추적용이다. 명세에서 읽은 동작과 설계자가 제안하는 저장 방식·권한·예외 정책을 구분했다. 전체 기능을 배정한 설계와 이번에 구현한 범위는 아래와 같이 구분한다.

### 구현한 범위

[첫 마이그레이션](../../../src/main/resources/db/migration/V1__roomaround_domains.sql)에 스키마를 정의했다. 모듈 루트가 Kotlin 호출 계약을 제공하고 각 모듈의 내부 구현이 Spring JDBC로 소유 테이블만 읽고 쓴다. DB 제약과 매핑은 [PostgreSQL 통합 테스트](../../../src/test/kotlin/com/roomaround/party/DomainPersistenceTest.kt)에서 확인한다. Hibernate 검증은 JDBC 쿼리를 검사하지 않는다.

- [Catalog](../../../src/main/kotlin/com/roomaround/catalog/Catalog.kt)와 [Members](../../../src/main/kotlin/com/roomaround/member/Members.kt)는 지점과 테마, 소셜 식별자와 회원, 약관 이력, 취향과 보관함을 저장한다. 지역은 지점을 등록할 때 코드를 추가한다. 인증 및 가입 완료 판정은 포함하지 않는다.
- [Parties](../../../src/main/kotlin/com/roomaround/party/Parties.kt)는 파티 생성, 지명 초대, 참여자 채팅, 추천 결과 저장, 투표와 수기 예약 확정을 제공한다. 파티장에게 초대·추천·투표 시작·동률 결정·예약 확정을 맡기는 가정으로 구현했다. 현재는 외부에서 후보 세 개를 전달받고, 재추천 시 직전 회차 ID를 확인한다. 링크 초대, 인원 변경, 재투표와 자동 추출은 후속 범위다.
- [Inbox](../../../src/main/kotlin/com/roomaround/notification/Inbox.kt)는 초대와 응답 알림의 읽음 상태를 관리한다. [Community](../../../src/main/kotlin/com/roomaround/community/Community.kt)는 일반 글, 예약에 연결된 후기, 댓글과 신고를 저장한다. [PlayRecords](../../../src/main/kotlin/com/roomaround/play/PlayRecords.kt)는 공개 글과 별개로 개인 기록을 관리한다.
- [PartyViews](../../../src/main/kotlin/com/roomaround/view/PartyView.kt)는 파티 하나의 진행 단계, 개인별 투표와 후기 필요 여부를 합친다. 예약 일시가 지난 시점을 후기 개방 기준으로 가정한다. 실제 참석 여부는 판정하지 않는다.

호출자는 검증된 회원 ID를 넘겨야 한다. 아직 HTTP 엔드포인트가 없으며 인증을 연결하기 전까지 외부 입력으로 호출자를 지정하지 않는다. 다음 절의 목록·검색·운영 정책은 후속 설계도 포함한다.

## 1. 어떤 코드부터 찾을까?

파티 세 명 중 두 명이 투표했다면 세 사람 모두 같은 투표를 보고 있다. 남은 한 명에게만 투표 요청을 표시한다. 이때 투표를 받는 곳은 `party`, 현재 사용자에게 보여 줄 행동을 조합하는 곳은 `view`다.

| 모듈 | 변경할 수 있는 데이터 | 공개 연산 예시와 기능 범위 |
| --- | --- | --- |
| `catalog` | 지점, 테마, 지역, 검색용 분류 | 테마 일괄 조회, 조건에 맞는 후보 검색 · EXP-01–EXP-02 |
| `member` | 계정, 소셜 식별자, 프로필, 동의 이력, 취향, 보관함 | 가입 재개, 사용자 찾기, 취향 변경, 테마 저장·해제, 로그아웃·탈퇴 · ENT, EXP-03, MY, SET |
| `party` | 파티 조건, 초대, 참여, 채팅, 추천 회차, 투표, 예약 정보 | 초대 응답, 투표 제출, 진행 단계 조회, 후기 자격 확인 · ALR-02, PTY-01–PTY-06 |
| `notification` | 수신자별 알림과 읽은 시각 | 초대와 응답 이벤트를 받아 알림 생성, 본인 목록 조회·읽음 · ALR-01, EXP-05 |
| `community` | 공개 게시글, 후기의 테마 연결, 댓글, 신고 | 모집글·테마 후기 조회, 파티 후기 등록, 신고 접수 · HOM-04, EXP-02·04, PTY-07, COM |
| `play` | 개인별 플레이 기록 | 본인 기록 저장·조회, 기록 프레임용 데이터 제공 · PTY-08, MY |
| `view` | 영속 데이터 없음 | 홈, 내 파티, 테마 상세, 마이페이지 조회 조합 · HOM, PTY-01, EXP, MY |

COM·MY·SET은 기능 개요와 다른 화면에서 연결되는 동작을 기준으로 배정했다. 상세 권한과 삭제 정책은 후속 검토 대상이다. SET의 공지와 정책 본문은 읽기 대상으로 둔다. 운영자가 직접 편집하는 기능과 저장 위치는 미정이다. 앱 온보딩 표시, 이미지 다운로드처럼 기기 안에서 끝나는 동작에는 서버 테이블을 만들지 않는다.

### 의존 방향

화살표는 호출자에서 공개 계약 제공자로 향한다. `notification`은 `party`가 정의한 이벤트 타입을 참조한다. 이벤트가 전달되는 방향은 반대다.

```mermaid
flowchart LR
    view --> party
    view --> community
    view --> play
    view --> member
    view --> catalog
    view --> notification
    notification --> party
    community --> party
    community --> member
    community --> catalog
    play --> party
    play --> catalog
    party --> member
    party --> catalog
    member --> catalog
```

- [개발 가이드](../../development.md)에 따라 모듈 루트에 ID, 명령, 조회 결과와 이벤트를 공개한다. 타 모듈의 엔티티, 저장소, 테이블에 직접 접근하지 않는다.
- 홈은 `member`에서 취향을 받고 `catalog`에서 추천 후보를 조회한다. 파티 추천은 `party`가 자기 조건을 기준으로 `catalog`의 결과를 검증한다. 추천 제공자와 점수 계산 방식은 열어 둔다.
- 테마 상세는 `view`가 `catalog`의 테마, `member`의 저장 여부, `community`의 공개 후기 요약을 합친다. 후기나 저장 수가 바뀔 때 테마 원본을 다시 쓰지 않는다.
- 알림에서 수락을 눌러도 명령은 `party`가 처리한다. 현재는 동기 이벤트로 수락과 앱 내부 알림을 같은 트랜잭션에 기록한다. 저장에 실패하면 둘 다 롤백한다. 외부 푸시를 추가할 때 커밋 이후 전달과 재시도를 별도로 설계한다.

## 2. 논리 ERD

선은 데이터 간 관계다. 모듈을 건너는 선은 상대 ID를 가리키며 실제 외래 키는 V1에서 확인한다. 채팅은 파티 행을 잠그지 않고 참여 여부를 확인한 뒤 메시지 ID 역순으로 최대 100건씩 조회한다. [V2](../../../src/main/resources/db/migration/V2__party_message_cursor.sql)는 이 조회에 쓰는 인덱스를 추가한다. 같은 이름은 같은 개체다. `o|`는 0 또는 1, `||`는 정확히 1, `o{`는 0개 이상을 뜻한다.

### 가입과 탐색

```mermaid
erDiagram
    MEMBER ||--o{ SOCIAL_IDENTITY : authenticates
    MEMBER ||--o{ CONSENT : records
    MEMBER ||--o| PREFERENCE : sets
    PREFERENCE ||--o{ PREFERRED_REGION : includes
    REGION ||--o{ PREFERRED_REGION : identifies
    REGION ||--o{ VENUE : contains
    VENUE ||--o{ THEME : offers
    MEMBER ||--o{ BOOKMARK : saves
    THEME ||--o{ BOOKMARK : appears_in
```

- `MEMBER(id, status, nickname, avatar)`에 소셜 계정을 연결한다. `SOCIAL_IDENTITY(provider, subject)`는 전체에서 유일하다. 이메일이나 닉네임만으로 다른 계정을 병합하지 않는다. 닉네임 중복은 저장 시점에도 검사한다.
- `CONSENT`는 회원, 약관 종류와 버전, 수신 채널, 동의 여부와 시각을 남긴다. `PREFERENCE`는 장르·난이도·공포도와 관심 지역을 관리한다. 미완료 회원은 취향이 없을 수 있다.
- `VENUE`는 실제 지점, `THEME`는 해당 지점에서 제공하는 플레이 단위로 제안한다. 동명 테마도 지점이 다르면 구분한다. `REGION`은 상위 지역 ID를 갖는다. 상권과 행정구역의 매핑은 미정이다.
- `BOOKMARK(member_id, theme_id)`를 유일하게 둔다. 개인 보관함 변경은 투표 중인 후보를 바꾸지 않는다.

### 참여와 테마 결정

```mermaid
erDiagram
    MEMBER ||--o{ PARTICIPANT : joins
    PARTY ||--|{ PARTICIPANT : has
    PARTY ||--o{ INVITATION : issues
    MEMBER o|--o{ INVITATION : receives
    PARTICIPANT ||--o{ MESSAGE : sends
    PARTY ||--o{ ROUND : recommends
    ROUND ||--|{ CANDIDATE : contains
    THEME ||--o{ CANDIDATE : represents
    ROUND ||--o| POLL : starts
    POLL ||--|{ ELECTOR : freezes
    PARTICIPANT ||--o{ ELECTOR : qualifies
    ELECTOR ||--o| BALLOT : casts
    CANDIDATE ||--o{ BALLOT : receives
    POLL ||--o| SELECTION : yields
    CANDIDATE ||--o| SELECTION : wins
    SELECTION ||--o| BOOKING : schedules
```

| 데이터 | 제안하는 키와 제약 |
| --- | --- |
| `PARTY` | ID, 정원, 예상 일정, 지역·취향 조건, 변경 버전을 갖는다. 생성자도 참여자이며 활성 파티장은 한 명이다. |
| `PARTICIPANT`, `MESSAGE` | 파티와 회원의 조합은 유일하다. 역할과 참여 상태를 보존한다. 채팅은 같은 파티의 활성 참여자만 읽고 쓴다. |
| `INVITATION` | 초대 ID로 상태를 관리한다. 지명 초대는 수신자를 고정한다. 링크 방식은 지명 대상이 없을 수 있다. 링크 재사용 정책은 미정이다. |
| `ROUND`, `CANDIDATE` | 파티 안에서 회차를 구분한다. 성공한 회차만 저장하며 `(round_id, theme_id)`가 서로 다른 세 후보를 갖는다. |
| `POLL`, `ELECTOR` | 투표는 회차 ID를 키로 공유한다. 시작 시각, 종료 기한과 상태를 저장한다. 시작 시 참여자 집합을 고정하며 `(round_id, member_id)`를 유일하게 둔다. |
| `BALLOT` | `(round_id, member_id)`가 기본 키이자 선거인 참조다. `(round_id, theme_id)`로 같은 회차의 후보만 참조한다. |
| `SELECTION`, `BOOKING` | 회차당 선정 결과는 최대 한 건이고 선정 후보도 같은 회차에 속한다. 파티당 최종 선정은 하나로 제한한다. 해당 결과에 매장명·일시·인원·확정자를 연결한다. |

`ELECTOR`에 `party_id`를 함께 두고 `(party_id, round_id)`로 회차를, `(party_id, member_id)`로 참여자를 검증한다. 참조 대상에도 해당 조합의 유일 키를 둔다. 다른 파티의 참여자나 이전 회차의 후보를 섞을 수 없다.

투표 시작 시 파티 행을 잠그고 요청한 회차가 현재 추천 결과인지, 활성 참여자가 정원을 채웠는지, 진행 중인 투표나 최종 선정이 없는지 확인한다. 투표와 투표권자 목록은 함께 저장한다. 최종 선정에는 파티 ID 유일 제약과 회차 소속 검사를 함께 적용한다.

### 공개 후기, 개인 기록과 알림

```mermaid
erDiagram
    MEMBER ||--o{ POST : writes
    POST ||--o{ COMMENT : contains
    MEMBER ||--o{ COMMENT : adds
    POST ||--o| REVIEW : describes
    THEME ||--o{ REVIEW : receives
    BOOKING o|--o{ REVIEW : enables
    MEMBER ||--o{ PLAY_RECORD : owns
    BOOKING o|--o{ PLAY_RECORD : supplies
    MEMBER ||--o{ REPORT : submits
    MEMBER ||--o{ NOTIFICATION : receives
```

- `POST`는 글 종류, 작성자, 제목, 본문과 노출 상태를 갖는다. `REVIEW(post_id, theme_id, booking_id?)`는 연결 정보만 갖는다. 모집글이나 댓글 자체는 파티 참여 권한을 주지 않는다.
- 파티 후기는 `party`가 사용자와 확정 일정을 검증해 돌려준 테마를 사용한다. `community`가 글과 후기 연결을 한 트랜잭션에 저장한다. 요청 키를 작성자별로 유일하게 보관해 재시도 때 같은 글을 돌려준다. 같은 키에 다른 내용은 거절한다.
- `PLAY_RECORD`는 본인만 접근하며 예약 없이 직접 입력할 수도 있다. 매장·일시·인원과 소요 시간, 남은 시간, 힌트 수로 프레임을 만든다. 기록을 저장해도 공개 글이 생기지 않는다.
- `REPORT`는 신고 대상 글 또는 회원 중 하나만 지정한다. `NOTIFICATION`은 수신자와 이벤트 ID의 조합으로 중복을 제거하고 읽은 시각과 대상 ID를 둔다. 조회 시 `Invitations.findForMember`가 발신자 또는 수신자인 초대의 현재 응답을 일괄 조회한다.

## 3. 파티가 어떻게 진행되는가?

명세의 동작에 맞춰 단계 이름을 제안한다. 화면마다 상태 컬럼을 두지 않고 참여자, 회차, 투표와 예약 정보에서 단계를 구한다.

| 단계 | 조건과 다음 행동 | 인수 조건 |
| --- | --- | --- |
| 모집 중 → 추천 가능 | 수락한 참여자와 생성자를 합쳐 정원에 도달한다. 초대 대기·거절은 제외한다. | A, B |
| 추천 완료 | 현재 조건에 맞는 세 후보를 받았다. 투표 전 재추천에 성공하면 새 회차로 교체한다. | C |
| 투표 중 | 현재 회차의 후보와 투표권자를 고정한다. 제출 여부는 개인별로 조회한다. | C, E |
| 집계 | 전원 제출 또는 시작 5일 경과 시 종료한다. 먼저 유효 표가 0개인지 확인하고, 그다음 최다 득표 후보 수를 비교한다. | D, E |
| 무효 / 동률 / 선정 | 무효는 후속 정책 대기, 동률은 파티장만 공동 최다 중 하나를 선택한다. 단독 최다는 즉시 선정한다. | D |
| 예약 정보 대기 → 등록 | 외부 링크 이동은 단계에 영향이 없다. 추출 실패 시 수기로 입력한다. 선정 테마의 지점 ID와 요청한 지점 ID가 일치해야 한다. 지점명은 카탈로그에서 읽어 확정 당시의 이름으로 보관한다. | F |
| 일정 경과 | 확정 일정이 지나면 참여자별로 후기 작성 가능 여부를 확인한다. 한 사람이 작성해도 다른 사람은 계속 작성할 수 있다. | F, G |

**구현한 경합 처리**

1. 초대 응답은 파티 행을 잠근 뒤 수신자와 기존 응답을 확인한다. 같은 수락의 재시도는 정원 검사보다 먼저 처리한다. 새 수락은 남은 자리 확인, 참여자 추가, 초대 변경과 이벤트 기록을 함께 커밋한다. 마지막 자리 경합에서 진 요청은 아무것도 추가하지 않는다.
2. 외부 추천 호출 중에는 잠금을 잡지 않는다. 응답이 도착하면 요청 당시 회차 ID와 현재 단계, 후보 수와 중복을 다시 확인한다. 뒤늦은 결과나 실패는 기존 유효 회차를 덮어쓰지 않는다.
3. 제출과 마감은 같은 파티 행을 잠근 뒤 PostgreSQL의 실제 시각을 읽는다. 시작 후 120시간 이상이면 새 표를 받지 않는다. 마지막 제출 시 또는 기한이 지난 뒤 상태 조회·동률 결정·예약 확정 시 집계한다. 별도 타이머는 없다. 마감 뒤 거절된 제출 자체로는 집계를 저장하지 않는다. 선정된 테마를 다시 쓰지 않는다.
4. 파티 후기는 공개 글 저장에 실패하면 연결 정보도 남기지 않는다. 이후 개인 기록이나 프레임 생성에 실패해도 저장된 글은 유지하고 실패한 단계만 재시도한다.

## 4. API 계약 전에 합의할 항목

아래 가정은 구현을 시작하기 위한 확정 정책이 아니다. 왼쪽 질문의 답이 달라지면 오른쪽 계약을 조정한다.

| 질문 | 설계 초안의 가정과 영향 |
| --- | --- |
| 가입은 언제 끝나며 소셜 계정을 합칠 수 있는가? | 취향 저장까지 가입 진행 상태를 두고 같은 제공자 식별자로 재개한다. 로그인 응답의 다음 단계와 탈퇴 후 재가입 규칙에 영향을 준다. |
| 지점별 테마를 누가 갱신하고 지역을 어떻게 맞출까? | 지점별 ID를 사용한다. 데이터 공급·갱신 주기, 상권 매핑과 개인 추천 우선순위를 정해야 필터와 검색 계약을 고정할 수 있다. |
| 모집글에서 즉시 참여할 수 있는가? | 일단 모집글은 정보 제공만 한다. 신청과 승인까지 포함하면 별도 신청 상태와 정원 검사 경로가 필요하다. |
| 누가 수정·초대·추천·예약 등록을 할 수 있는가? | 파티장 권한 범위, 링크 만료와 재사용, 거절·탈퇴·양도, 투표 중 인원 변경을 정해야 한다. 그전까지 변경 권한을 화면 노출만으로 허용하지 않는다. |
| 세 후보가 없거나 무효면 어떻게 재개할까? | 부족한 후보로 투표를 열지 않는다. 조건 완화, 재추천, 보관함 연동, 재투표, 표 변경과 5일의 시간 기준은 미정이다. |
| 투표 시작도 알릴까? | 초대·수락·거절을 기본으로 보고 투표 알림은 별도 결정한다. 읽음과 초대 응답은 독립적이다. |
| 어떤 시각부터 후기를 쓰고 어디까지 공개할까? | 예약 정보의 인원 누락, 일정 변경, 후기 개방 시각, 작성 횟수, 직접 쓴 후기의 테마 지정, 별점 입력과 스포일러 노출 기준을 정한다. 평점을 임의로 채우지 않는다. |

첫 API 검토는 회원 식별과 가입 재개, 지점·테마 식별을 먼저 다룬다. 이 ID를 사용해 초대 수락부터 투표 확정까지 한 흐름으로 검증한 뒤 예약과 후기 계약을 연결한다.
