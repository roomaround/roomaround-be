# 공개 테마 후기 작성과 조회, 별점 변경 및 내 후기 설계

## Flyway 스키마 변경 생략 판단

기존 `post`·`review` 테이블(V1, V4, V7, V15)이 필요한 모든 컬럼과 제약을 이미 갖추고 있다.

- `post`: `id`, `author_id`, `request_id`, `title`, `body`, `created_at`, `deleted_at`, `unique (author_id, request_id)`
- `review`: `post_id`, `author_id`, `party_id`(nullable), `theme_id`, `half_stars`(1..10)
- `public_member_profile` 뷰: 활성(`ACTIVE`) 회원의 공개 프로필(`id`, `nickname`, `avatar_url`)

따라서 새 Flyway 버전을 추가하지 않고 기존 스키마를 재사용한다.

## 모듈 경계

- `com.roomaround.community.ThemeReviews`에 `ManualReviewInput`, `ReviewEditInput`, `ReviewEntry`, `writeManual`, `get`, `edit`, `myReviews`를 공개한다.
- 테마별 공개 후기 목록(`GET /themes/{themeId}/reviews`)은 기존 `com.roomaround.catalog.PublicThemeReviews.page`를 그대로 호출해 테마 상세 미리보기와 동일한 정렬 및 서명 커서 범위(`reviewScope`)를 공유한다.
- HTTP 계층(`ReviewHttpApi`, `ReviewHttpModels`, `ReviewHttpContract`)은 `com.roomaround.community.internal`에 둔다.
- `ApiSecurity`는 `GET /api/v1/themes/{themeId}/reviews`와 `GET /api/v1/reviews/{postId}` 두 경로만 게스트 접근을 허용한다.

## OpenAPI 보안 및 비공개 파티 ID 보호

- 게스트+회원 선택 인증 경로(`themeReviews`, `review`)는 `ReviewHttpContract`에서 `operation.security = listOf(SecurityRequirement(), SecurityRequirement().addList("serviceToken"))`를 명시한다.
- 인증 필수 경로(`writeManualReview`, `editReview`, `myReviews`)는 `serviceToken` 단일 보안 요구사항을 명시한다.
- 파티 연결 후기 상세 조회 시 작성자 본인이거나 `PartySnapshots.participating(viewer, partyId)`로 현재 참여자임이 확인된 경우에만 `partyId`를 반환하고, 그 외(게스트·비참여자·탈퇴자)에는 `partyId = null`을 반환한다. `partyLinked`는 마스킹하지 않는다.
