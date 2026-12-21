// 격리된 PostgreSQL에서 탐색 조건과 공개 조회 경계를 검증한다.
package com.roomaround.catalog

import com.roomaround.api.ApiFailure
import com.roomaround.community.Community
import com.roomaround.community.PostDraft
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID

@SpringBootTest
@Transactional
class ThemeDiscoveryTest {
    @TestConfiguration(proxyBeanMethods = false)
    class Database {
        @Bean
        @ServiceConnection
        fun postgres() =
            PostgreSQLContainer("postgres:17-alpine").apply {
                System.getenv("AO_SESSION_ID")?.let { withLabel("ao.session", it) }
            }
    }

    @Autowired private lateinit var reviews: PublicThemeReviews

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var discovery: ThemeDiscovery

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var community: Community

    private val source = VerifiedSource("https://example.org/theme", Instant.EPOCH)
    private val venue =
        VenueInput(
            Venue(VenueId(UUID.randomUUID()), "ABC\u00a0홍대점", "MAPO"),
            "서울 마포구",
            source.copy(url = "https://example.org/venue"),
            "https://example.org/book",
        )
    private val first =
        ThemeInput(
            Theme(ThemeId(UUID(0, 1)), venue.venue.id, "Room A"),
            2..4,
            source,
            setOf("추리"),
            "보통",
            FearLevel.MEDIUM,
        )
    private val second =
        ThemeInput(
            Theme(ThemeId(UUID(0, 2)), venue.venue.id, "Room A"),
            1..6,
            source,
        )

    private fun seed(head: ThemeInput = first) {
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL", "서울"), RegionInput("MAPO", "마포", "SEOUL")),
                listOf(venue),
                listOf(head, second),
            ),
        )
    }

    @Test
    fun `미검증 행은 탐색과 인원 상한에서 제외한다`() {
        catalog.register(venue.venue)
        catalog.register(first.theme)
        assertNull(discovery.filters().maxCapacity)
        assertNull(discovery.detail(first.theme.id))
        assertEquals(emptyList<ThemeCard>(), discovery.search(ThemeSearch()).items)
    }

    @Test
    fun `같은 조건은 합집합이고 인원과 공포 상한은 경계를 포함한다`() {
        seed()
        val filters = discovery.filters()
        assertEquals(6, filters.maxCapacity)
        assertEquals(listOf("추리"), filters.genres)
        assertEquals(listOf("보통"), filters.difficulties)
        assertEquals("SEOUL", filters.regions.single { it.code == "MAPO" }.parentCode)
        val query =
            ThemeSearch(
                " a Bc\t홍대 ",
                listOf("SEOUL", "OTHER"),
                listOf("모험", "추리"),
                listOf("쉬움", "보통"),
                FearLevel.MEDIUM,
            )
        for (players in 1..5) {
            val expected = if (players in 2..4) listOf(first) else emptyList()
            assertEquals(expected, discovery.search(query.copy(players = players)).items.map { it.data })
        }
        listOf(
            query.copy(regions = listOf("OTHER")),
            query.copy(fearMax = FearLevel.LOW),
            query.copy(q = "%"),
            query.copy(genres = listOf("모험")),
            query.copy(difficulties = listOf("쉬움")),
        ).forEach { assertEquals(0, discovery.search(it).items.size) }
        assertEquals(1, discovery.search(ThemeSearch(fearMax = FearLevel.HIGH)).items.size)
    }

    @Test
    fun `동명 테마는 정규화한 동일 조건의 커서로만 이어진다`() {
        seed()
        val query = ThemeSearch("ro omA", listOf("MAPO", "OTHER"))
        val page = discovery.search(query, limit = 1)
        assertEquals(first, page.items.single().data)
        assertNull(page.items.single().bookmarked)
        val cursor = requireNotNull(page.nextCursor)
        val next = discovery.search(query.copy(q = "ROOM A", regions = query.regions.reversed()), cursor = cursor)
        assertEquals(second, next.items.single().data)
        assertNull(next.nextCursor)
        assertThrows<ApiFailure> { discovery.search(query.copy(players = 2), cursor = cursor) }
        assertThrows<ApiFailure> { discovery.search(query, ThemeViewer(UUID.randomUUID(), emptySet()), cursor) }
        assertThrows<ApiFailure> { discovery.search(query, limit = 51) }
        assertThrows<IllegalArgumentException> { ThemeSearch(players = 0) }
        assertThrows<IllegalArgumentException> { ThemeSearch(q = " ") }
        assertThrows<IllegalArgumentException> { ThemeSearch(q = "a".repeat(101)) }
        assertThrows<IllegalArgumentException> { ThemeSearch(regions = listOf("A", "A")) }
    }

    @Test
    fun `출처와 찜, 공개 후기 평균을 구분하고 작성일을 추측하지 않는다`() {
        seed()
        val id = first.theme.id
        val empty = requireNotNull(discovery.detail(id))
        assertEquals(venue, empty.venue)
        assertEquals(first, empty.card.data)
        assertNull(empty.card.bookmarked)
        assertEquals(ReviewStats(), empty.card.stats)
        assertEquals(0, empty.recentReviews.items.size)
        assertNull(empty.recentReviews.nextCursor)

        val actor = MemberId(UUID.randomUUID())
        activate(actor, "탐색회원")
        members.bookmark(actor, id, true)
        val viewer = ThemeViewer(actor.value, members.bookmarks(actor))
        for (score in listOf(8, 9)) {
            community.publish(actor, PostDraft(UUID.randomUUID(), "제목", "본문", score, id))
        }
        val cards = discovery.search(ThemeSearch(), viewer).items
        assertEquals(listOf(true, false), cards.map { it.bookmarked })
        assertEquals(listOf(ReviewStats(2, 4.5), ReviewStats()), cards.map { it.stats })
        val detail = requireNotNull(discovery.detail(id, viewer))
        assertEquals(cards.first(), detail.card)
        assertEquals(2, detail.recentReviews.items.size)
        assertNull(detail.recentReviews.nextCursor)
    }

    private fun activate(
        actor: MemberId,
        nickname: String,
    ) {
        members.register(Identity("test", actor.value.toString()), Member(actor, nickname))
        db.update(
            "update member_account set auth_status='ACTIVE',email=? where id=?",
            "${actor.value}@example.org",
            actor.value,
        )
    }

    @Test
    fun `작성일이 있는 공개 후기만 같은 시각과 주체의 커서로 이어진다`() {
        seed()
        val id = first.theme.id
        val actor = MemberId(UUID.randomUUID())
        activate(actor, "후기회원")
        val sameTime = Instant.parse("2020-01-01T00:00:00Z")
        val dated =
            (1..4)
                .map {
                    community.publish(actor, PostDraft(UUID.randomUUID(), "후기 $it", "본문", 8, id)).id.also { post ->
                        db.update("update post set created_at=? where id=?", java.sql.Timestamp.from(sameTime), post)
                    }
                }.sortedByDescending { it.toString() }
        val newer = community.publish(actor, PostDraft(UUID.randomUUID(), "최신", "본문", 10, id)).id
        val legacy = community.publish(actor, PostDraft(UUID.randomUUID(), "미확인", "본문", 6, id)).id
        db.update("update post set created_at=null where id=?", legacy)
        val hidden = MemberId(UUID.randomUUID())
        activate(hidden, "비활성회원")
        community.publish(hidden, PostDraft(UUID.randomUUID(), "비활성 후기", "본문", 2, id))
        db.update("update member_account set auth_status='BLOCKED' where id=?", hidden.value)
        community.publish(actor, PostDraft(UUID.randomUUID(), "다른 테마", "본문", 1, second.theme.id))

        val detail = requireNotNull(discovery.detail(id))
        val expected = listOf(newer) + dated
        assertEquals(ReviewStats(6, 4.0), detail.card.stats)
        assertEquals(expected.take(3), detail.recentReviews.items.map { it.postId })
        assertEquals(
            "후기회원",
            detail.recentReviews.items
                .first()
                .authorNickname,
        )
        val cursor = requireNotNull(detail.recentReviews.nextCursor)
        val next = reviews.page(id, null, cursor)
        assertEquals(expected.drop(3), next.items.map { it.postId })
        assertNull(next.nextCursor)
        assertThrows<ApiFailure> { reviews.page(second.theme.id, null, cursor) }
        assertThrows<ApiFailure> { reviews.page(id, actor.value, cursor) }
        assertThrows<ApiFailure> { reviews.page(id, null, limit = 0) }
        val member = reviews.page(id, actor.value, limit = 3)
        assertThrows<ApiFailure> { reviews.page(id, null, member.nextCursor) }
        assertEquals(expected.drop(3), reviews.page(id, actor.value, member.nextCursor).items.map { it.postId })
    }

    @Test
    fun `긴 테마명과 특수 공백은 검색과 커서 발급을 방해하지 않는다`() {
        val longName = "Room\u00a0A" + "가".repeat(2100)
        val head = first.copy(theme = first.theme.copy(name = longName))
        seed(head)
        val query = ThemeSearch("room a")
        val page = discovery.search(query, limit = 1)
        assertEquals(head, page.items.single().data)
        val next = discovery.search(query, cursor = requireNotNull(page.nextCursor))
        assertEquals(second, next.items.single().data)
        assertNull(next.nextCursor)
    }
}
