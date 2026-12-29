// 홈 통합 조회의 인증, 빈 상태, 원본 API 대조, 목록 상한과 배치 테마 조회를 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.ThemeViewer
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
internal class HomeHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var discovery: ThemeDiscovery

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

    @Test
    fun `인증 토큰 없이 홈을 조회하면 401 AUTH_REQUIRED를 반환한다`() {
        mvc.get("/api/v1/home").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
    }

    @Test
    fun `첫 방문 사용자는 빈 목록과 미확인 수 0을 받는다`() {
        val alice = activeMember(avatar = "https://example.org/alice.png")
        val token = bearer(alice)
        val body = getJson("/api/v1/home", token)
        val recs = getJson("/api/v1/members/me/recommendations?limit=2", token)
        val openPosts = getJson("/api/v1/posts?category=RECRUITMENT&openOnly=true&limit=10", token)

        assertTrue(body["parties"].isEmpty)
        assertEquals(0, body["unreadCount"].asInt())
        assertEquals(
            recs["items"].values().map { it["theme"]["id"].asString() },
            body["recommendations"].values().map { it["theme"]["id"].asString() },
        )
        assertEquals(
            openPosts["items"].values().map { it["id"].asString() },
            body["recruitments"].values().map { it["id"].asString() },
        )
    }

    @Test
    fun `홈 응답은 파티 우선순위, 추천 상위 2건, 모집글 상한, 미확인 수를 원본 목록과 일치시킨다`() {
        val region = "R-" + UUID.randomUUID().toString().substringBefore('-')
        val alice = activeMember(avatar = "https://example.org/alice.png")
        val token = bearer(alice)
        val themes = seedThreeThemes(region)
        val (_, partyNear) = seedTwoParties(alice, themes.first, themes.second)
        val (openIds, closedId) = seedRecruitments(token, themes)

        val themeSet = setOf(themes.first, themes.second, themes.third)
        val batchCards = discovery.cards(themeSet, ThemeViewer(alice, emptySet()))
        assertEquals(themeSet, batchCards.keys)
        assertTrue(discovery.cards(emptySet(), ThemeViewer(alice, emptySet())).isEmpty())

        val home = getJson("/api/v1/home", token)
        assertHomeMatches(token, home, partyNear, openIds.last(), closedId)
    }

    private fun seedThreeThemes(region: String): Triple<ThemeId, ThemeId, ThemeId> =
        Triple(
            verifiedTheme(region, "테마1", setOf("추리"), "보통"),
            verifiedTheme(region, "테마2", setOf("추리"), "보통"),
            verifiedTheme(region, "테마3", setOf("공포"), "어려움"),
        )

    private fun seedTwoParties(
        alice: UUID,
        t1: ThemeId,
        t2: ThemeId,
    ): Pair<PartyId, PartyId> {
        val partyFar = parties.create(MemberId(alice), 4, future(72))
        listOf("bob", "carol", "dave").forEach { name ->
            joinParty(partyFar, alice, activeMember(avatar = "https://example.org/$name.png"))
        }
        val partyNear = parties.create(MemberId(alice), 2, future(24))
        joinParty(partyNear, alice, activeMember(avatar = "https://example.org/near.png"))
        val rec = parties.recommend(partyNear, MemberId(alice), listOf(t1, t2))
        parties.startVote(partyNear, MemberId(alice), rec.roundId)
        return partyFar to partyNear
    }

    private fun seedRecruitments(
        token: String,
        themes: Triple<ThemeId, ThemeId, ThemeId>,
    ): Pair<List<UUID>, UUID> {
        val list = listOf(themes.first, themes.second, themes.third)
        val openIds = (1..12).map { idx -> createRecruitment(token, list[idx % 3], "모집 $idx") }
        val closedId = createRecruitment(token, themes.first, "마감된 모집")
        mvc.put("/api/v1/posts/$closedId/closure") { header("Authorization", token) }.andExpect {
            status { isNoContent() }
        }
        createGeneral(token, "일반 글")
        return openIds to closedId
    }

    private fun assertHomeMatches(
        token: String,
        home: JsonNode,
        partyNear: PartyId,
        newestOpenId: UUID,
        closedId: UUID,
    ) {
        val myParties = getJson("/api/v1/members/me/parties", token)
        val recs = getJson("/api/v1/members/me/recommendations?limit=2", token)
        val openPosts = getJson("/api/v1/posts?category=RECRUITMENT&openOnly=true&limit=10", token)
        val unread = getJson("/api/v1/notifications/unread-count", token)
        val homePartyIds = home["parties"].values().map { it["id"].asString() }
        assertEquals(myParties["items"].values().map { it["id"].asString() }, homePartyIds)
        assertEquals(partyNear.value.toString(), homePartyIds.first())
        assertEquals(2, home["parties"][0]["voteProgress"]["eligibleCount"].asInt())
        assertEquals(0, home["parties"][0]["voteProgress"]["votedCount"].asInt())
        assertEquals(3, home["parties"][1]["memberPreview"].size())
        assertEquals(2, home["recommendations"].size())
        assertEquals(
            recs["items"].values().map { it["theme"]["id"].asString() },
            home["recommendations"].values().map { it["theme"]["id"].asString() },
        )
        assertEquals(10, home["recruitments"].size())
        assertEquals(
            openPosts["items"].values().map { it["id"].asString() },
            home["recruitments"].values().map { it["id"].asString() },
        )
        assertTrue(home["recruitments"].values().all { it["category"].asString() == "RECRUITMENT" })
        assertTrue(home["recruitments"].values().all { it["id"].asString() != closedId.toString() })
        assertEquals(newestOpenId.toString(), home["recruitments"][0]["id"].asString())
        assertEquals(unread["count"].asLong(), home["unreadCount"].asLong())
        assertTrue(home["unreadCount"].asLong() >= 1L)
    }

    @Test
    fun `투표 마감 후 동률 상태에서도 voteProgress 수치를 반환한다`() {
        val region = "R-" + UUID.randomUUID().toString().substringBefore('-')
        val alice = activeMember()
        val bob = activeMember()
        val t1 = verifiedTheme(region, "후보A", setOf("추리"), "보통")
        val t2 = verifiedTheme(region, "후보B", setOf("추리"), "보통")
        val party = parties.create(MemberId(alice), 2, future(24))
        joinParty(party, alice, bob)
        val rec = parties.recommend(party, MemberId(alice), listOf(t1, t2))
        parties.startVote(party, MemberId(alice), rec.roundId)
        parties.vote(party, MemberId(alice), rec.roundId, t1)
        parties.vote(party, MemberId(bob), rec.roundId, t2)

        val home = getJson("/api/v1/home", bearer(alice))
        val card = home["parties"].values().single { it["id"].asString() == party.value.toString() }
        assertEquals("TIED", card["stage"].asString())
        assertEquals("BREAK_TIE", card["nextAction"].asString())
        assertEquals(2, card["voteProgress"]["votedCount"].asInt())
        assertEquals(2, card["voteProgress"]["eligibleCount"].asInt())
    }

    private fun getJson(
        path: String,
        token: String,
    ): JsonNode {
        val res =
            mvc
                .get(path) { header("Authorization", token) }
                .andExpect { status { isOk() } }
                .andReturn()
        return mapper.readTree(res.response.contentAsByteArray)
    }

    private fun activeMember(avatar: String? = null): UUID {
        val id = UUID.randomUUID()
        val suffix = id.toString().substring(0, 8)
        db.update(
            "insert into member_account(id, nickname, avatar, email, auth_status) values (?, ?, ?, ?, 'ACTIVE')",
            id,
            "유저$suffix",
            avatar,
            "user-$suffix@example.org",
        )
        return id
    }

    private fun bearer(id: UUID) = "Bearer " + sessions.accessToken(id)

    private fun joinParty(
        party: PartyId,
        owner: UUID,
        member: UUID,
    ) {
        val inv = invitations.invite(party, MemberId(owner), MemberId(member))
        invitations.answer(MemberId(member), inv.id, Reply.ACCEPTED)
    }

    private fun verifiedTheme(
        regionCode: String,
        name: String,
        genres: Set<String>,
        difficulty: String,
    ): ThemeId {
        val venueId = VenueId(UUID.randomUUID())
        val themeId = ThemeId(UUID.randomUUID())
        val source = VerifiedSource("https://example.org/source", Instant.parse("2026-01-01T00:00:00Z"))
        ingestion.upsert(
            CatalogBatch(
                regions = listOf(RegionInput(regionCode, "테스트지역")),
                venues = listOf(VenueInput(Venue(venueId, "지점-$name", regionCode), "서울시 테스트구", source)),
                themes =
                    listOf(
                        ThemeInput(
                            theme = Theme(themeId, venueId, name, 3600),
                            players = 2..4,
                            source = source,
                            genres = genres,
                            difficulty = difficulty,
                            fear = FearLevel.LOW,
                            description = "테스트 테마",
                            imageUrl = "https://example.org/$name.png",
                        ),
                    ),
            ),
        )
        return themeId
    }

    private fun createRecruitment(
        token: String,
        themeId: ThemeId,
        title: String,
    ): UUID {
        val payload =
            mapOf(
                "title" to title,
                "body" to "함께 가실 분 구해요.",
                "requestId" to UUID.randomUUID().toString(),
                "recruitment" to
                    mapOf(
                        "themeId" to themeId.value.toString(),
                        "expectedAt" to future(48).toString(),
                        "additionalPlayers" to 1,
                    ),
            )
        val res =
            mvc
                .post("/api/v1/posts") {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(payload)
                }.andExpect { status { isCreated() } }
                .andReturn()
        return UUID.fromString(mapper.readTree(res.response.contentAsByteArray)["post"]["id"].asString())
    }

    private fun createGeneral(
        token: String,
        title: String,
    ): UUID {
        val payload =
            mapOf(
                "title" to title,
                "body" to "일반 본문입니다.",
                "requestId" to UUID.randomUUID().toString(),
            )
        val res =
            mvc
                .post("/api/v1/posts") {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(payload)
                }.andExpect { status { isCreated() } }
                .andReturn()
        return UUID.fromString(mapper.readTree(res.response.contentAsByteArray)["post"]["id"].asString())
    }

    private fun future(hours: Long) = Instant.now().plus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
}
