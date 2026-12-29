// 홈 통합 조회가 모집글 수와 무관하게 배치 호출로 N+1을 방지하는지 검증한다.
package com.roomaround.view

import com.roomaround.api.CursorPage
import com.roomaround.catalog.CatalogFilterOptions
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.ReviewStats
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeDetail
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.ThemeSearch
import com.roomaround.catalog.ThemeViewer
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VerifiedSource
import com.roomaround.community.PostArticle
import com.roomaround.community.PostCategory
import com.roomaround.community.PostEditInput
import com.roomaround.community.PostPublishInput
import com.roomaround.community.PostQuery
import com.roomaround.community.PostRecruitment
import com.roomaround.community.PostSummary
import com.roomaround.community.Posts
import com.roomaround.community.RecruitmentStatus
import com.roomaround.member.BookmarkEntry
import com.roomaround.member.Consent
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.view.internal.HomeRecruitments
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

internal class HomeHttpApiTest {
    @Test
    fun `모집글이 여러 건이어도 테마와 작성자를 각각 1회 배치 조회하고 detail은 호출하지 않는다`() {
        val actor = MemberId(UUID.randomUUID())
        val now = Instant.parse("2027-01-01T00:00:00Z")
        val themeIds = (1..5).map { ThemeId(UUID.randomUUID()) }
        val authorIds = (1..5).map { MemberId(UUID.randomUUID()) }
        val summaries = recruitmentSummaries(now, themeIds, authorIds)

        val profiles = FakeProfiles(authorIds.associateWith { PublicMemberProfile(it.value, "유저", null) })
        val discovery = FakeDiscovery(themeIds.associateWith(::themeCard))
        val members = FakeMembers()
        val result = HomeRecruitments(FakePosts(summaries), profiles, discovery, members).list(actor)

        assertEquals(5, result.size)
        assertEquals(1, profiles.calls)
        assertEquals(1, discovery.cardsCalls)
        assertEquals(0, discovery.detailCalls)
        assertEquals(1, members.bookmarkCalls)
    }

    @Test
    fun `모집글이 비어 있으면 작성자와 테마 조회를 생략한다`() {
        val actor = MemberId(UUID.randomUUID())
        val profiles = FakeProfiles(emptyMap())
        val discovery = FakeDiscovery(emptyMap())
        val members = FakeMembers()
        val result = HomeRecruitments(FakePosts(emptyList()), profiles, discovery, members).list(actor)

        assertEquals(0, result.size)
        assertEquals(0, profiles.calls)
        assertEquals(0, discovery.cardsCalls)
        assertEquals(0, discovery.detailCalls)
        assertEquals(0, members.bookmarkCalls)
    }

    private fun recruitmentSummaries(
        now: Instant,
        themeIds: List<ThemeId>,
        authorIds: List<MemberId>,
    ): List<PostSummary> =
        themeIds.mapIndexed { idx, tid ->
            PostSummary(
                id = UUID.randomUUID(),
                author = authorIds[idx],
                category = PostCategory.RECRUITMENT,
                title = "모집 $idx",
                createdAt = now.plusSeconds(idx.toLong()),
                commentCount = 0,
                recruitment = PostRecruitment(tid, now.plusSeconds(86400), 1, null, RecruitmentStatus.OPEN),
            )
        }

    private fun themeCard(id: ThemeId): ThemeCard {
        val venueId = VenueId(UUID.randomUUID())
        val source = VerifiedSource("https://example.org/source", Instant.parse("2026-01-01T00:00:00Z"))
        return ThemeCard(
            data =
                ThemeInput(
                    theme = Theme(id, venueId, "테마", 3600),
                    players = 2..4,
                    source = source,
                    genres = setOf("추리"),
                    difficulty = "보통",
                    fear = FearLevel.LOW,
                    description = "설명",
                    imageUrl = "https://example.org/theme.png",
                ),
            venue = Venue(venueId, "지점", "SEOUL-MAPO"),
            stats = ReviewStats(0, null),
            bookmarked = false,
        )
    }
}

private class FakePosts(
    private val items: List<PostSummary>,
) : Posts {
    override fun list(
        actor: MemberId,
        query: PostQuery,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PostSummary> {
        check(query == PostQuery(mine = false, category = PostCategory.RECRUITMENT, openOnly = true))
        check(limit == 10)
        return CursorPage(items, null)
    }

    override fun publish(
        actor: MemberId,
        input: PostPublishInput,
    ): PostArticle = error("unused")

    override fun get(
        actor: MemberId,
        postId: UUID,
    ): PostArticle = error("unused")

    override fun edit(
        actor: MemberId,
        postId: UUID,
        input: PostEditInput,
    ): PostArticle = error("unused")

    override fun delete(
        actor: MemberId,
        postId: UUID,
    ) = error("unused")

    override fun closeRecruitment(
        actor: MemberId,
        postId: UUID,
    ) = error("unused")
}

private class FakeProfiles(
    private val data: Map<MemberId, PublicMemberProfile>,
) : PublicMemberProfiles {
    var calls = 0

    override fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile> {
        calls++
        return data.filterKeys(ids::contains)
    }
}

private class FakeDiscovery(
    private val data: Map<ThemeId, ThemeCard>,
) : ThemeDiscovery {
    var cardsCalls = 0
    var detailCalls = 0

    override fun filters(): CatalogFilterOptions = error("unused")

    override fun search(
        search: ThemeSearch,
        viewer: ThemeViewer?,
        cursor: String?,
        limit: Int?,
    ): CursorPage<ThemeCard> = error("unused")

    override fun cards(
        ids: Set<ThemeId>,
        viewer: ThemeViewer?,
    ): Map<ThemeId, ThemeCard> {
        cardsCalls++
        return data.filterKeys(ids::contains)
    }

    override fun detail(
        id: ThemeId,
        viewer: ThemeViewer?,
    ): ThemeDetail? {
        detailCalls++
        return null
    }
}

private class FakeMembers : Members {
    var bookmarkCalls = 0

    override fun register(
        identity: Identity,
        profile: Member,
    ) = error("unused")

    override fun find(identity: Identity): Member? = error("unused")

    override fun recordConsent(
        member: MemberId,
        consent: Consent,
    ) = error("unused")

    override fun setPreferences(
        member: MemberId,
        preferences: Preferences,
    ) = error("unused")

    override fun preferences(member: MemberId): Preferences? = error("unused")

    override fun bookmark(
        member: MemberId,
        theme: ThemeId,
        saved: Boolean,
    ) = error("unused")

    override fun bookmarks(member: MemberId): Set<ThemeId> {
        bookmarkCalls++
        return emptySet()
    }

    override fun bookmarkPage(
        member: MemberId,
        cursor: String?,
        limit: Int?,
    ): CursorPage<BookmarkEntry> = error("unused")
}
