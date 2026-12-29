// 마이페이지 요약 조회의 인증, 단일 집계, 중복 방지, 삭제·탈퇴·차단 후 본인 수치 유지를 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.community.ManualReviewInput
import com.roomaround.community.PostPublishInput
import com.roomaround.community.Posts
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.Members
import com.roomaround.party.BookingDetails
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMembership
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecordManagement
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
internal class MySummaryHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var tx: TransactionTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var memberBlocks: MemberBlocks

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var partyMembership: PartyMembership

    @Autowired private lateinit var playRecords: PlayRecords

    @Autowired private lateinit var playRecordManagement: PlayRecordManagement

    @Autowired private lateinit var themeReviews: ThemeReviews

    @Autowired private lateinit var posts: Posts

    @Test
    fun `인증 토큰 없이 마이페이지 요약을 조회하면 401 AUTH_REQUIRED를 반환한다`() {
        mvc.get("/api/v1/members/me/summary").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
    }

    @Test
    fun `활동이 없는 활성 회원은 공개 프로필과 모두 0인 통계를 반환한다`() {
        val alice = activeMember(nickname = "요약신규", avatar = "https://example.org/alice.png")
        val body = getSummary(bearer(alice))

        val profile = body["profile"]
        assertEquals(alice.value.toString(), profile["id"].asString())
        assertTrue(profile["nickname"].asString().startsWith("요약신규"))
        assertEquals("https://example.org/alice.png", profile["avatarUrl"].asString())
        assertFalse(profile.has("email"))
        assertEquals(0L, body["plays"].asLong())
        assertEquals(0L, body["escaped"].asLong())
        assertEquals(0L, body["reviews"].asLong())
        assertEquals(0L, body["bookmarks"].asLong())
        assertEquals(0L, body["activeParties"].asLong())
    }

    @Test
    fun `여러 활동을 동시에 집계해도 중복되지 않고 삭제와 차단 뒤에도 본인 수치만 반환한다`() {
        val region = "R-" + UUID.randomUUID().toString().substringBefore('-')
        val themes = seedThreeThemes(region)
        val alice = activeMember(nickname = "요약주인공", avatar = "https://example.org/alice.png")
        val bob = activeMember(nickname = "요약타인", avatar = null)
        val token = bearer(alice)

        val partyForRecord = createActiveParty(alice)
        val manualEscapedId = seedPlayRecords(alice, bob, partyForRecord, themes.first)
        val review1Id = seedReviewsAndPost(alice, bob, themes)
        val activeParty2 = seedBookmarksAndParties(alice, bob, themes)

        memberBlocks.block(alice, bob)
        memberBlocks.block(bob, alice)

        getSummary(token).assertCounts(
            plays = 4L,
            escaped = 2L,
            reviews = 2L,
            bookmarks = 3L,
            activeParties = 2L,
        )

        playRecordManagement.delete(alice, manualEscapedId)
        db.update("update post set deleted_at = clock_timestamp() where id = ?", review1Id)
        members.bookmark(alice, themes.third, saved = false)
        partyMembership.disband(activeParty2, alice)

        getSummary(token).assertCounts(
            plays = 3L,
            escaped = 1L,
            reviews = 1L,
            bookmarks = 2L,
            activeParties = 1L,
        )
    }

    private fun seedPlayRecords(
        alice: MemberId,
        bob: MemberId,
        partyForRecord: PartyId,
        theme1: ThemeId,
    ): UUID {
        val past = Instant.now().minus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val manualEscapedId =
            playRecords.recordManual(
                alice,
                BookingDetails("매장A", past, headcount = 2, durationSeconds = 3600),
                Performance(elapsedSeconds = 2400, remainingSeconds = 1200, hints = 1, escaped = true),
            )
        playRecords.recordManual(
            alice,
            BookingDetails("매장B", past.minusSeconds(3600), headcount = 3, durationSeconds = 3600),
            Performance(elapsedSeconds = null, remainingSeconds = null, hints = 3, escaped = false),
        )
        val revision = insertCompletedBooking(partyForRecord, alice, theme1, past.minusSeconds(7200))
        assertTrue(revision.toString().isNotEmpty())
        insertRawPlayRecord(alice, partyForRecord, past.minusSeconds(7200), escaped = true, themeId = theme1)
        insertRawPlayRecord(alice, partyId = null, past.minusSeconds(10800), escaped = null, themeId = null)
        playRecords.recordManual(
            bob,
            BookingDetails("타인매장", past, headcount = 2, durationSeconds = 3600),
            Performance(elapsedSeconds = 1800, remainingSeconds = 1800, hints = 0, escaped = true),
        )
        return manualEscapedId
    }

    private fun insertRawPlayRecord(
        member: MemberId,
        partyId: PartyId?,
        playedAt: Instant,
        escaped: Boolean?,
        themeId: ThemeId?,
    ) {
        db.update(
            """
            insert into play_record(
                id, member_id, party_id, venue_name, played_at, headcount,
                elapsed_seconds, remaining_seconds, hints, escaped, theme_id, theme_name
            ) values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
            """.trimIndent(),
            UUID.randomUUID(),
            member.value,
            partyId?.value,
            if (partyId != null) "파티매장" else "과거매장",
            Timestamp.from(playedAt),
            2,
            2100,
            1500,
            0,
            escaped,
            themeId?.value,
            themeId?.let { "테마1" },
        )
    }

    private fun seedReviewsAndPost(
        alice: MemberId,
        bob: MemberId,
        themes: Triple<ThemeId, ThemeId, ThemeId>,
    ): UUID {
        val review1 =
            themeReviews.writeManual(
                alice,
                themes.first,
                ManualReviewInput(UUID.randomUUID(), "후기1", "좋았습니다.", halfStars = 9),
            )
        themeReviews.writeManual(
            alice,
            themes.second,
            ManualReviewInput(UUID.randomUUID(), "후기2", "재밌었습니다.", halfStars = 8),
        )
        val deletedReview =
            themeReviews.writeManual(
                alice,
                themes.third,
                ManualReviewInput(UUID.randomUUID(), "삭제후기", "삭제 예정", halfStars = 5),
            )
        db.update("update post set deleted_at = clock_timestamp() where id = ?", deletedReview.postId)
        posts.publish(
            alice,
            PostPublishInput(
                requestId = UUID.randomUUID(),
                title = "일반글",
                body = "후기가 아닌 일반 글입니다.",
            ),
        )
        themeReviews.writeManual(
            bob,
            themes.first,
            ManualReviewInput(UUID.randomUUID(), "타인후기", "타인 글입니다.", halfStars = 7),
        )
        return review1.postId
    }

    private fun seedBookmarksAndParties(
        alice: MemberId,
        bob: MemberId,
        themes: Triple<ThemeId, ThemeId, ThemeId>,
    ): PartyId {
        members.bookmark(alice, themes.first, saved = true)
        members.bookmark(alice, themes.second, saved = true)
        members.bookmark(alice, themes.third, saved = true)
        members.bookmark(bob, themes.first, saved = true)

        val activeParty2 = createActiveParty(alice)
        val disbandedParty = createActiveParty(alice)
        partyMembership.disband(disbandedParty, alice)
        val leftParty = createActiveParty(bob)
        db.update(
            "insert into participant(party_id, member_id, left_at) values (?, ?, clock_timestamp())",
            leftParty.value,
            alice.value,
        )
        return activeParty2
    }

    private fun JsonNode.assertCounts(
        plays: Long,
        escaped: Long,
        reviews: Long,
        bookmarks: Long,
        activeParties: Long,
    ) {
        assertEquals(plays, get("plays").asLong())
        assertEquals(escaped, get("escaped").asLong())
        assertEquals(reviews, get("reviews").asLong())
        assertEquals(bookmarks, get("bookmarks").asLong())
        assertEquals(activeParties, get("activeParties").asLong())
    }

    @Test
    fun `비활성 계정의 토큰으로 조회하면 401을 반환한다`() {
        val alice = activeMember(nickname = "비활성검증", avatar = null)
        val token = bearer(alice)
        db.update("update member_account set auth_status = 'WITHDRAWN' where id = ?", alice.value)

        mvc
            .get("/api/v1/members/me/summary") {
                header("Authorization", "Bearer $token")
            }.andExpect {
                status { isUnauthorized() }
                header { exists("WWW-Authenticate") }
            }
    }

    private fun getSummary(token: String): JsonNode {
        val text =
            mvc
                .get("/api/v1/members/me/summary") {
                    header("Authorization", "Bearer $token")
                }.andExpect { status { isOk() } }
                .andReturn()
                .response
                .contentAsString
        return mapper.readTree(text)
    }

    private fun activeMember(
        nickname: String,
        avatar: String?,
    ): MemberId {
        val id = UUID.randomUUID()
        val uniqueNick = "$nickname${id.toString().take(4)}"
        db.update(
            "insert into member_account(id, nickname, avatar, email, auth_status) values (?, ?, ?, ?, 'ACTIVE')",
            id,
            uniqueNick,
            avatar,
            "$id@example.org",
        )
        return MemberId(id)
    }

    private fun bearer(member: MemberId): String = sessions.accessToken(member.value)

    private fun createActiveParty(owner: MemberId): PartyId {
        val expected = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val id =
            tx.execute {
                parties.create(
                    owner = owner,
                    capacity = 4,
                    expectedAt = expected,
                )
            }
        return checkNotNull(id)
    }

    private fun insertCompletedBooking(
        partyId: PartyId,
        confirmedBy: MemberId,
        themeId: ThemeId,
        scheduledAt: Instant,
    ): UUID {
        val revision = UUID.randomUUID()
        val roundId = UUID.randomUUID()
        db.update(
            "insert into recommendation(id, party_id) values (?, ?)",
            roundId,
            partyId.value,
        )
        db.update(
            "insert into candidate(round_id, theme_id, position) values (?, ?, 1)",
            roundId,
            themeId.value,
        )
        db.update(
            "insert into poll(round_id, party_id, started_at, status, selected_theme_id) values (?, ?, ?, ?, ?)",
            roundId,
            partyId.value,
            Timestamp.from(scheduledAt),
            "SELECTED",
            themeId.value,
        )
        db.update(
            "insert into selection(party_id, round_id, theme_id) values (?, ?, ?)",
            partyId.value,
            roundId,
            themeId.value,
        )
        db.update(
            "insert into booking_request(party_id, revision) values (?, ?)",
            partyId.value,
            revision,
        )
        db.update(
            """
            insert into booking(party_id, confirmed_by, venue_name, scheduled_at, headcount, duration_seconds, revision)
            values (?, ?, '파티매장', ?, 2, 3600, ?)
            """.trimIndent(),
            partyId.value,
            confirmedBy.value,
            Timestamp.from(scheduledAt),
            revision,
        )
        return revision
    }

    private fun seedThreeThemes(region: String): Triple<ThemeId, ThemeId, ThemeId> {
        val venueId = VenueId(UUID.randomUUID())
        val t1 = ThemeId(UUID.randomUUID())
        val t2 = ThemeId(UUID.randomUUID())
        val t3 = ThemeId(UUID.randomUUID())
        val source = VerifiedSource("https://example.org/source", Instant.parse("2026-01-01T00:00:00Z"))
        ingestion.upsert(
            CatalogBatch(
                regions = listOf(RegionInput(region, "요약테스트지역")),
                venues = listOf(VenueInput(Venue(venueId, "요약매장", region), "서울시 테스트구", source)),
                themes =
                    listOf(t1, t2, t3).mapIndexed { index, id ->
                        ThemeInput(
                            theme = Theme(id, venueId, "요약테마${index + 1}", 3600),
                            players = 2..4,
                            source = source,
                            genres = setOf("추리"),
                            difficulty = "보통",
                            fear = FearLevel.LOW,
                            description = "테스트 테마",
                            imageUrl = "https://example.org/t$index.png",
                        )
                    },
            ),
        )
        return Triple(t1, t2, t3)
    }
}
