# 마이페이지 프로필과 활동 통계 조회 설계

## 모듈 경계와 재사용

`view` 모듈의 `MySummaryHttpApi`가 `REPEATABLE READ` 읽기 전용 트랜잭션 안에서 아래 공개 인터페이스를 각각 분리 조회한다.

- `member.PublicMemberProfiles.findAll(setOf(actor))`: 공개 프로필(`id`, `nickname`, `avatarUrl`)
- `member.Members.bookmarks(actor)`: 테마 찜 집합(`bookmark` PK `(member_id, theme_id)` 기준 중복 없음)
- `play.PlayRecords.summary(actor)`: `play_record` 단일 집계 쿼리 (`count(*)`, `count(*) filter (where escaped = true)`)
- `community.ThemeReviews.myReviewCount(actor)`: `review` + `post` + `public_member_profile` 단일 집계 쿼리 (`p.author_id = :actor and p.deleted_at is null and p.created_at is not null`)
- `party.PartySnapshots.participating(actor)`: 참여 중(`left_at is null`)이며 해산되지 않은(`stage != PartyStage.DISBANDED`) 파티 수

## 주요 판단

1. **조인 곱셈 방지**: 모든 수치를 도메인별 단일/분리 집계 쿼리로 계산하므로 후기·기록·찜·파티가 동시에 늘어도 값이 중복되지 않는다.
2. **최소 인터페이스 확장**: `PlayRecords.list`로 전체 행을 메모리에 적재하지 않도록 `PlayRecords.summary(actor)`를, `ThemeReviews.myReviews` 커서를 순회하지 않도록 `ThemeReviews.myReviewCount(actor)`만 추가했다. `member`와 `party` 인터페이스는 기존 공개 메서드를 그대로 재사용한다.
3. **`activeParties` 기준**: `participant.left_at is null`이고 `party.disbanded_at is null`인 파티(`stage != DISBANDED`)를 활동 중 파티로 센다. `PLAYED` 단계도 해산·탈퇴 전에는 후기·기록 작성 대상이므로 포함한다.
4. **차단 및 삭제 영향**: 모든 집계는 `actor` 본인 소유 행만 대상으로 하며 타인과의 차단 여부로 본인의 통계를 숨기지 않는다. 소프트 삭제된 후기(`post.deleted_at is not null`)는 제외하고, 삭제된 기록·해제된 찜·탈퇴/해산된 파티는 제외한다.
5. **오류 응답**: OpenAPI 계약(`02-member.yaml`)에 맞춰 활성 프로필이 없는 인증 주체는 `403 FORBIDDEN`을 반환한다.
6. **Flyway 미변경**: 기존 V1~V18 스키마만으로 구현한다. `#61` 탈퇴/삭제 경로는 건드리지 않는다.
