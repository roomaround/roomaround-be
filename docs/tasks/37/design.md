# 테마 탐색 조회 설계

[명세](spec.md) · [계획](plan.md)

## 검색과 필터

V6 적재 기준에 따라 지점과 테마의 출처와 확인일, 주소, 인원, 설명이 있는 행만 공개 대상으로 삼았다. 기존 등록 경로의 미확인 행은 기존 Catalog로 계속 조회한다. 장르는 빈 목록, 난이도, 공포, 시간, 이미지와 예약 링크는 null을 유지한다. 검증된 최대 인원이 없으면 maxCapacity는 null이다. 빈 인원 상한은 필수 nullable 필드로 응답한다. 공동 모바일 명세의 타입 갱신은 후속 통합에서 수행한다.

테마와 지점 이름에서 공백과 영문 대소문자를 무시하고 부분 일치로 찾는다. 별도 매장명 컬럼은 없다. 지역은 자손까지 포함한다. 알 수 없는 분류는 일치하지 않으며 공포 상한이 있으면 미확인은 제외한다. 양수 인원이 범위를 벗어나면 빈 결과다. 정렬 파라미터가 없어 길이 제한이 없는 이름을 커서에 넣지 않고 UUID 오름차순으로 조회한다. 공통 커서에 조회자, 정규화한 조건과 정렬을 묶는다. 이름 검색과 분류 집계는 전체 스캔 가능성이 있어 실제 규모에서 실행 계획을 확인해야 한다.

## 모듈과 후속 계약

회원과 커뮤니티는 이미 catalog를 참조한다. 외부 조합 계층은 인증 주체에 한해 ThemeViewer(member.value, members.bookmarks(member))를 한 번 만들고 게스트에는 null을 전달한다. 찜 목록 크기는 회원의 전체 찜 수에 비례한다. community가 PublicThemeReviews를 구현한다. 현재 Community.reviews처럼 등록 테마의 review 행을 공개로 취급한다. 전체 후기 수에는 별점 없는 행도 포함하고 평균은 평가만 반점 단위로 반올림한다.

post.body는 이미 존재하며 조회하지 않는다. post에는 작성 시각이 없다. 후기가 없으면 빈 페이지, 있으면 최신순을 알 수 없어 내부 recentReviews를 null로 둔다. 이 상태를 필수 ReviewPreview로 직렬화하지 않는다. 후속 이행에서 실제 생성 시각을 보존하는 timestamptz와 기존 행 처리 방침이 필요하다. UUID, 이행 시각으로 대체하지 않는다. 공개 여부, 삭제와 차단 조건이 생기면 집계와 목록에 같은 기준을 적용한다.

community의 latest는 확인된 작성 시각과 postId 내림차순으로 해당 테마 공개 후기 최대 4건을 읽도록 연결한다. 앞 3건과 이어보기 커서는 themeReviews의 reviewScope를 공유한다. 다음 조회는 (createdAt, postId)가 마지막 키보다 작은 행부터 읽는다. 작성자 ID는 공개 Person으로 일괄 변환하고 본문과 파티 ID는 반환하지 않는다. HTTP 등록, 게스트 보안, 실패 응답 매핑, 공통 테스트, OpenAPI와 FE 안내, README 변경은 후속 통합 범위다.

## HTTP 통합 결과

view의 ThemeDiscoveryApi는 세 GET을 등록했다. 기존 서비스 토큰 introspection을 사용하며, 게스트는 viewer가 null이고 회원은 principal의 UUID로 Members.bookmarks를 호출한다. 쿼리 배열은 반복 키를 그대로 읽는다. 단일 키 중복, 빈 값, 잘못된 공포도·인원·limit·커서를 거절한다. 등록되지 않았거나 공개 조건을 만족하지 못하는 테마는 404다. 선택 인증의 오류는 INVALID_TOKEN 또는 ACCESS_EXPIRED이며 해당 경로에서도 Bearer 인증 실패가 거절된다.

초기 HTTP 통합에서는 maxCapacity가 확인되지 않는 필터와 후기 작성일을 확인하지 못하는 상세를 500 INTERNAL_ERROR로 처리했다. 후기 없는 상세는 기존 ThemeDetail 예시 형태로 반환한다. 후기 있는 테마도 검색 카드의 실제 별점과 후기 수를 확인할 수 있다. 초기 상세의 sourceUrl과 verifiedAt은 테마 출처였다. 지점 출처는 다음 통합 단계에서 별도 필드로 추가했다.

최소 후속 작업은 post의 실제 작성 시각 저장(신규 작성부터 필수, 기존 시각의 검증 가능한 보충 정책), 작성일과 postId 기준 공개 후기 페이지 조회, 회원 모듈의 공개 Person 일괄 읽기(회원 ID·닉네임·공개 avatarUrl 및 탈퇴/차단 처리 방침)다. 이 읽기는 이메일 등 내 프로필의 비공개 필드를 포함하지 않는다. 기존 작성 시각을 증명할 수 없다면 별도 정책 확정이 필요하다. 필터의 빈 인원 상한은 후속 승인에 따라 필수 nullable로 제공한다.

공동 모바일 명세는 임시 디렉터리에 복사해 세 연산을 비교용 develop으로 변경했다. 선택 인증과 401 오류 예시를 추가하고 상세의 후기 있는 성공 예시를 제외했으며 필수 데이터 부재의 500을 설명했다. 전체 91개 연산, 구현 12개, 명세 예시 263개와 실제 스키마 비교 예시 79개가 검증됐다. 이 비교용 develop은 제한된 로컬 구현을 대조하기 위한 상태다. 공동 적용 시 상세 완성 조건 및 필터의 빈 상태 정책을 확정하고 FE 현황을 반영한다. README와 FE 안내의 임시 사본에는 공유 적용 후 검증한 YAML 커밋 SHA로 Swagger와 다운로드 링크를 갱신할 것을 기록했다. 실제 링크 게시 검증은 해당 공동 커밋이 존재한 뒤 수행한다.


## 공유 조회 계약 및 빈 필터

#35가 병합된 develop 17fb804 기준으로 공용 공개 조회 신규 파일 5개만 커밋 2919793f910c59cce63b32022aad9d5b446d06e9에 분리했다. #39는 이 커밋만 가져올 수 있다. PublicMemberProfiles.findAll(Set<MemberId>)는 ACTIVE 회원만 한 번에 읽고 Map<MemberId, PublicMemberProfile>을 반환한다. 공개 모델은 #35의 Person과 같은 id(UUID), nickname, avatarUrl(nullable) 필드를 제공한다. 기존 저장 이름을 그대로 읽고 이메일을 조회하지 않는다. 없는 ID와 비활성 회원은 결과에 없다. 빈 입력은 빈 맵이며 순서는 보장하지 않는다.

CatalogFilterProvider.filters()는 검증된 카탈로그 기준의 CatalogFilterOptions를 제공한다. regions는 RegionInput 목록, genres/difficulties/fearLevels는 문자열 목록, maxCapacity는 nullable Int다. 기존 ThemeDiscovery의 필터 집계를 제공자로 연결하고 동일한 검증 조건을 검색·상세와 공유한다. 빈 카탈로그는 HTTP 200, maxCapacity null 및 빈 지역·분류 목록이다. 상세의 venue.sourceUrl과 venue.verifiedAt은 V6에 실제 저장된 지점 출처와 확인일이다. 테마의 기존 최상위 출처와 확인일은 테마 값을 유지한다. 공동 명세에는 Filters.maxCapacity의 필수 nullable 타입과 Venue의 두 필수 필드 및 예시를 반영해야 한다.

공용 커밋은 최신 develop 임시 사본 위에 해당 파일만 추가하여 SharedPublicReadsTest 2건, ArchitectureTest 1건, ktlintCheck 및 detektCheck로 독립 적용을 검증했다. 후속 작성 시각 및 실제 공개 후기 필터는 Flyway 인계 후 같은 공개 작성자 기준으로 집계·목록을 완성한다.
