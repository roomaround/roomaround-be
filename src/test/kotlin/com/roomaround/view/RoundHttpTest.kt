// 격리 DB와 실제 접근 토큰으로 추천과 재추천, 이력, 단일·동률 후보 확정의 HTTP 계약을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class RoundHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Suppress("LongParameterList")
    private class Fixture(
        val region: String,
        val themes: Map<String, ThemeId>,
        val owner: MemberId,
        val guest: MemberId,
        val ownerToken: String,
        val guestToken: String,
        val party: PartyId,
    ) {
        val path get() = "/api/v1/parties/${party.value}/rounds"

        fun idOf(name: String): String = "${themes.getValue(name).value}"
    }

    private fun member(): MemberId =
        MemberId(
            UUID.randomUUID().also {
                db.update(
                    "insert into member_account(id,nickname,email,auth_status) values (?,?,?,'ACTIVE')",
                    it,
                    "$it",
                    "$it@example.org",
                )
            },
        )

    // 테마 이름과 장르를 받아 이 시험만의 지역에 등록하고 정원이 찬 파티를 만든다.
    private fun fixture(
        themes: Map<String, String>,
        partyGenres: List<String> = emptyList(),
        full: Boolean = true,
    ): Fixture {
        val region = "ROUND-${UUID.randomUUID()}".take(REGION_LENGTH)
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.randomUUID()), "추천 지점", region)
        val ids = themes.keys.associateWith { ThemeId(UUID.randomUUID()) }
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput(region, "추천 지역")),
                listOf(VenueInput(venue, "주소", source)),
                themes.map { (name, genre) ->
                    ThemeInput(Theme(ids.getValue(name), venue.id, name), 1..CAPACITY, source, setOf(genre), "보통")
                },
            ),
        )
        val owner = member()
        val guest = member()
        val ownerToken = sessions.accessToken(owner.value)
        val body =
            mapOf(
                "name" to "추천 모임",
                "intro" to "",
                "capacity" to CAPACITY,
                "expectedAt" to "2100-01-01T00:00:00Z",
                "criteria" to
                    mapOf(
                        "regions" to listOf(region),
                        "genres" to partyGenres,
                        "difficulties" to emptyList<String>(),
                    ),
                "requestId" to UUID.randomUUID(),
            )
        val created = call(HttpMethod.POST, "/api/v1/parties", ownerToken, 201, body)
        val party = PartyId(UUID.fromString(created["party"]["id"].asString()))
        if (full) invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        return Fixture(region, ids, owner, guest, ownerToken, sessions.accessToken(guest.value), party)
    }

    @Suppress("LongParameterList")
    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Map<String, Any?>? = null,
        params: Map<String, String> = emptyMap(),
    ): JsonNode {
        val request = request(method, path)
        token?.let { request.header("Authorization", "Bearer $it") }
        body?.let { request.contentType("application/json").content(mapper.writeValueAsBytes(it)) }
        params.forEach { (key, value) -> request.param(key, value) }
        val response = mvc.perform(request).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        val result = mapper.readTree(response.contentAsByteArray)
        if (status >= 400) assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        return result
    }

    private fun recommend(
        fixture: Fixture,
        previous: String?,
        status: Int = 200,
        token: String = fixture.ownerToken,
        requestId: UUID = UUID.randomUUID(),
    ) = call(
        HttpMethod.POST,
        fixture.path,
        token,
        status,
        mapOf("requestId" to requestId, "previousRoundId" to previous),
    )

    private fun select(
        fixture: Fixture,
        round: String,
        theme: UUID,
        status: Int = 200,
        token: String = fixture.ownerToken,
    ) = call(HttpMethod.POST, "${fixture.path}/$round/selection", token, status, mapOf("themeId" to theme))

    private fun JsonNode.candidateIds(): List<String> {
        val picks = this["candidates"].values()
        return picks.map { it["theme"]["id"].asString() }
    }

    private fun JsonNode.ids(): List<String> = values().map { it["id"].asString() }

    private fun error(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        params: Map<String, String> = emptyMap(),
    ): String = call(method, path, token, status, params = params)["code"].asString()

    @Test
    fun `정원이 찬 파티는 조건에 맞는 후보를 최대 세 개 받고 같은 요청은 같은 회차를 돌려준다`() {
        val f = fixture(mapOf("가" to "코미디", "나" to "추리", "다" to "추리", "라" to "코미디"), listOf("추리"))
        val requestId = UUID.randomUUID()
        val first = recommend(f, null, requestId = requestId)
        val round = first["round"]
        assertTrue(first["reason"].isNull)
        assertEquals("RECOMMENDED", round["status"].asString())
        assertEquals(3, round["candidates"].size())
        val names = listOf("나", "다")
        val preferred = names.map { f.idOf(it) }
        assertEquals(preferred.toSet(), round.candidateIds().take(2).toSet())
        assertTrue(round["myVote"].isNull && round["totals"].isNull && round["voteProgress"].isNull)
        assertEquals(0, round["leaders"].size())
        assertTrue(round["candidates"][0]["reasons"].size() > 0)
        assertEquals(first, recommend(f, null, requestId = requestId))
        assertEquals(1, call(HttpMethod.GET, f.path, f.ownerToken, 200)["items"].size())
    }

    @Test
    fun `권한과 정원 및 최신 회차가 맞지 않는 추천을 거부한다`() {
        val notFull = fixture(mapOf("가" to "추리"), full = false)
        assertEquals("STATE_CONFLICT", recommend(notFull, null, 409)["code"].asString())
        val f = fixture(mapOf("가" to "추리", "나" to "추리"))
        assertEquals("FORBIDDEN", recommend(f, null, 403, f.guestToken)["code"].asString())
        assertEquals("NOT_FOUND", recommend(f, null, 404, sessions.accessToken(member().value))["code"].asString())
        val anonymous = mapOf("requestId" to UUID.randomUUID(), "previousRoundId" to null)
        assertEquals("AUTH_REQUIRED", call(HttpMethod.POST, f.path, null, 401, anonymous)["code"].asString())
        assertEquals("STALE_ROUND", recommend(f, UUID.randomUUID().toString(), 409)["code"].asString())
        val round = recommend(f, null)["round"]["id"].asString()
        assertEquals("STALE_ROUND", recommend(f, null, 409)["code"].asString())
        call(HttpMethod.POST, f.path, f.ownerToken, 400, mapOf("requestId" to "x", "previousRoundId" to null))
        call(HttpMethod.POST, f.path, f.ownerToken, 400, mapOf("previousRoundId" to round))
        call(HttpMethod.POST, f.path, f.ownerToken, 400, mapOf("requestId" to UUID.randomUUID()))
    }

    @Test
    fun `재추천은 이전 후보를 제외하고 남은 후보가 없으면 기존 회차를 유지한다`() {
        val f = fixture(mapOf("가" to "추리", "나" to "추리", "다" to "추리", "라" to "추리"))
        val first = recommend(f, null)["round"]
        val firstIds = first.candidateIds().toSet()
        val second = recommend(f, first["id"].asString())["round"]
        assertEquals(1, second["candidates"].size())
        assertFalse(second.candidateIds().first() in firstIds)
        val empty = recommend(f, second["id"].asString())
        assertTrue(empty["round"].isNull)
        assertEquals("EXHAUSTED", empty["reason"].asString())
        val history = call(HttpMethod.GET, f.path, f.guestToken, 200)
        assertEquals(listOf(second["id"].asString(), first["id"].asString()), history["items"].ids())
        assertEquals("EXHAUSTED", recommend(f, second["id"].asString())["reason"].asString())
        val none = fixture(emptyMap())
        val noMatch = recommend(none, null)
        assertTrue(noMatch["round"].isNull)
        assertEquals("NO_MATCH", noMatch["reason"].asString())
        assertEquals(0, call(HttpMethod.GET, none.path, none.ownerToken, 200)["items"].size())
    }

    @Test
    fun `단일 후보는 투표 없이 방장이 확정하고 잘못된 후보와 오래된 회차를 거부한다`() {
        val f = fixture(mapOf("가" to "추리"))
        val round = recommend(f, null)["round"]
        val id = round["id"].asString()
        val theme = f.themes.getValue("가").value
        assertEquals("FORBIDDEN", select(f, id, theme, 403, f.guestToken)["code"].asString())
        assertEquals("INVALID_CANDIDATE", select(f, id, UUID.randomUUID(), 400)["code"].asString())
        assertEquals("STALE_ROUND", select(f, UUID.randomUUID().toString(), theme, 409)["code"].asString())
        val selected = select(f, id, theme)
        assertEquals("SELECTED", selected["status"].asString())
        assertEquals(theme.toString(), selected["selectedThemeId"].asString())
        assertTrue(selected["voteProgress"].isNull && selected["totals"].isNull)
        assertEquals(selected, select(f, id, theme))
        val sql = "select count(*) from elector where round_id=?"
        val electors = db.queryForObject(sql, Int::class.java, UUID.fromString(id))
        assertEquals(0, electors)
        assertEquals(selected, call(HttpMethod.GET, "${f.path}/$id", f.guestToken, 200))
        assertEquals("NOT_FOUND", error(HttpMethod.GET, "${f.path}/${UUID.randomUUID()}", f.guestToken, 404))
    }

    @Test
    fun `여러 후보는 투표 없이 확정할 수 없고 새 회차가 생기면 이전 회차는 오래된 것으로 거부한다`() {
        val f = fixture(mapOf("가" to "추리", "나" to "추리", "다" to "추리", "라" to "추리"))
        val first = recommend(f, null)["round"]
        val firstId = first["id"].asString()
        val theme = UUID.fromString(first.candidateIds().first())
        assertEquals("STATE_CONFLICT", select(f, firstId, theme, 409)["code"].asString())
        val second = recommend(f, firstId)["round"]["id"].asString()
        assertEquals("STALE_ROUND", select(f, firstId, theme, 409)["code"].asString())
        assertEquals("STALE_ROUND", select(f, UUID.randomUUID().toString(), theme, 409)["code"].asString())
        assertEquals("RECOMMENDED", call(HttpMethod.GET, "${f.path}/$firstId", f.ownerToken, 200)["status"].asString())
        assertEquals(second, call(HttpMethod.GET, f.path, f.ownerToken, 200)["items"][0]["id"].asString())
    }

    @Test
    fun `동률은 공동 1위 후보만 확정하고 본인 표 외의 집계는 마감 전에 보이지 않는다`() {
        val f = fixture(mapOf("가" to "추리", "나" to "추리", "다" to "추리"))
        val round = recommend(f, null)["round"]
        val id = round["id"].asString()
        val themes = round.candidateIds().map { UUID.fromString(it) }
        parties.startVote(f.party, f.owner, UUID.fromString(id))
        parties.vote(f.party, f.owner, UUID.fromString(id), ThemeId(themes[0]))
        val ownerView = call(HttpMethod.GET, "${f.path}/$id", f.ownerToken, 200)
        assertEquals("VOTING", ownerView["status"].asString())
        assertEquals(themes[0].toString(), ownerView["myVote"].asString())
        assertTrue(ownerView["totals"].isNull)
        assertEquals(0, ownerView["leaders"].size())
        assertEquals(1, ownerView["voteProgress"]["votedCount"].asInt())
        assertEquals(2, ownerView["voteProgress"]["eligibleCount"].asInt())
        assertTrue(ownerView["deadline"].isString)
        val guestView = call(HttpMethod.GET, "${f.path}/$id", f.guestToken, 200)
        assertTrue(guestView["myVote"].isNull && guestView["totals"].isNull)
        val listed = call(HttpMethod.GET, f.path, f.guestToken, 200)["items"][0]
        assertTrue(listed["myVote"].isNull && listed["totals"].isNull && listed["leaders"].isEmpty)
        assertEquals("STATE_CONFLICT", select(f, id, themes[0], 409)["code"].asString())
        parties.vote(f.party, f.guest, UUID.fromString(id), ThemeId(themes[1]))
        val tied = call(HttpMethod.GET, "${f.path}/$id", f.guestToken, 200)
        assertEquals("TIED", tied["status"].asString())
        assertEquals(themes[1].toString(), tied["myVote"].asString())
        assertEquals(listOf(1, 1, 0), tied["totals"].values().map { it["votes"].asInt() })
        val leaders = tied["leaders"].values().map { it.asString() }
        assertEquals(setOf(themes[0].toString(), themes[1].toString()), leaders.toSet())
        assertEquals("INVALID_CANDIDATE", select(f, id, themes[2], 400)["code"].asString())
        assertEquals("INVALID_CANDIDATE", select(f, id, UUID.randomUUID(), 400)["code"].asString())
        assertEquals("FORBIDDEN", select(f, id, themes[0], 403, f.guestToken)["code"].asString())
        val selected = select(f, id, themes[1])
        assertEquals("SELECTED", selected["status"].asString())
        assertEquals(themes[1].toString(), selected["selectedThemeId"].asString())
        assertEquals(2, selected["voteProgress"]["votedCount"].asInt())
        assertFalse(selected.toString().contains(f.owner.value.toString()))
    }

    @Test
    fun `회차 이력은 커서로 나누고 참여자만 조회한다`() {
        val f = fixture(mapOf("가" to "추리", "나" to "추리", "다" to "추리", "라" to "추리", "마" to "추리", "바" to "추리"))
        val first = recommend(f, null)["round"]["id"].asString()
        val second = recommend(f, first)["round"]["id"].asString()
        val page = call(HttpMethod.GET, f.path, f.guestToken, 200, params = mapOf("limit" to "1"))
        assertEquals(listOf(second), page["items"].ids())
        val next =
            call(HttpMethod.GET, f.path, f.guestToken, 200, params = mapOf("cursor" to page["nextCursor"].asString()))
        assertEquals(listOf(first), next["items"].ids())
        assertTrue(next["nextCursor"].isNull)
        val outsider = sessions.accessToken(member().value)
        assertEquals("NOT_FOUND", call(HttpMethod.GET, f.path, outsider, 404)["code"].asString())
        assertEquals("NOT_FOUND", error(HttpMethod.GET, f.path, outsider, 404, mapOf("limit" to "0")))
        assertEquals("NOT_FOUND", error(HttpMethod.GET, f.path, outsider, 404, mapOf("cursor" to "bad")))
        assertEquals("NOT_FOUND", call(HttpMethod.GET, "${f.path}/$first", outsider, 404)["code"].asString())
        val cursor = mapOf("cursor" to "x")
        assertEquals("INVALID_CURSOR", error(HttpMethod.GET, f.path, f.guestToken, 400, cursor))
        val limit = mapOf("limit" to "0")
        assertEquals("INVALID_REQUEST", error(HttpMethod.GET, f.path, f.guestToken, 400, limit))
        assertEquals("AUTH_REQUIRED", call(HttpMethod.GET, f.path, null, 401)["code"].asString())
    }

    @Test
    fun `경험 테마와 참여자 취향 및 상위 지역과 인원 범위를 반영한다`() {
        val parent = "PARENT-${UUID.randomUUID()}".take(REGION_LENGTH)
        val child = "CHILD-${UUID.randomUUID()}".take(REGION_LENGTH)
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.randomUUID()), "하위 지역 지점", child)
        val playedId = ThemeId(UUID.randomUUID())
        val tasteId = ThemeId(UUID.randomUUID())
        val plainId = ThemeId(UUID.randomUUID())
        val wrongSizeId = ThemeId(UUID.randomUUID())
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput(parent, "상위 지역"), RegionInput(child, "하위 지역", parent)),
                listOf(VenueInput(venue, "주소", source)),
                listOf(
                    ThemeInput(Theme(playedId, venue.id, "경험 테마", 3600), 1..CAPACITY, source, setOf("추리"), "보통"),
                    ThemeInput(Theme(tasteId, venue.id, "취향 테마"), 1..CAPACITY, source, setOf("공포"), "어려움"),
                    ThemeInput(Theme(plainId, venue.id, "일반 테마"), 1..CAPACITY, source, setOf("코미디"), "쉬움"),
                    ThemeInput(Theme(wrongSizeId, venue.id, "인원 초과"), 4..6, source, setOf("추리"), "보통"),
                ),
            ),
        )
        val owner = member()
        val guest = member()
        val ownerToken = sessions.accessToken(owner.value)
        members.setPreferences(guest, Preferences(setOf("공포"), setOf("어려움"), "보통", setOf(child)))
        val pastParty = parties.create(owner, 1, Instant.now().plusSeconds(3600))
        val pastRound = parties.recommend(pastParty, owner, listOf(playedId))
        parties.selectOnly(pastParty, owner, pastRound.roundId)
        bookings.confirm(
            pastParty,
            owner,
            BookingRequest(pastRound.roundId, venue.id, Instant.now().minusSeconds(7200), 1, UUID.randomUUID()),
        )
        val body =
            mapOf(
                "name" to "상위 지역 모임",
                "intro" to "",
                "capacity" to CAPACITY,
                "expectedAt" to "2100-01-01T00:00:00Z",
                "criteria" to
                    mapOf(
                        "regions" to listOf(parent),
                        "genres" to emptyList<String>(),
                        "difficulties" to emptyList<String>(),
                    ),
                "requestId" to UUID.randomUUID(),
            )
        val created = call(HttpMethod.POST, "/api/v1/parties", ownerToken, 201, body)
        val party = PartyId(UUID.fromString(created["party"]["id"].asString()))
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        val req = mapOf("requestId" to UUID.randomUUID(), "previousRoundId" to null)
        val round = call(HttpMethod.POST, "/api/v1/parties/${party.value}/rounds", ownerToken, 200, req)["round"]
        val ids = round.candidateIds()
        assertEquals(listOf(tasteId.value.toString(), plainId.value.toString(), playedId.value.toString()), ids)
        assertFalse(wrongSizeId.value.toString() in ids)
    }

    @Test
    fun `진행 중이나 동률 및 예약 뒤에는 재추천을 거부하고 무효 회차는 0표 집계를 반환한다`() {
        val f = fixture(mapOf("가" to "추리", "나" to "추리", "다" to "추리", "라" to "추리"))
        val reqId = UUID.randomUUID()
        val first = recommend(f, null, requestId = reqId)["round"]
        val firstId = first["id"].asString()
        assertEquals("STATE_CONFLICT", recommend(f, firstId, 409, requestId = reqId)["code"].asString())
        parties.startVote(f.party, f.owner, UUID.fromString(firstId))
        assertEquals("STATE_CONFLICT", recommend(f, firstId, 409)["code"].asString())
        val expireSql = "update poll set started_at=clock_timestamp()-interval '6 days' where round_id=?"
        db.update(expireSql, UUID.fromString(firstId))
        val invalid = call(HttpMethod.GET, "${f.path}/$firstId", f.guestToken, 200)
        assertEquals("INVALID", invalid["status"].asString())
        assertEquals(listOf(0, 0, 0), invalid["totals"].values().map { it["votes"].asInt() })
        assertTrue(invalid["leaders"].isEmpty)
        assertEquals(0, invalid["voteProgress"]["votedCount"].asInt())
        val second = recommend(f, firstId)["round"]
        val secondId = second["id"].asString()
        val soleTheme = UUID.fromString(second.candidateIds().single())
        select(f, secondId, soleTheme)
        val venueId =
            db.queryForObject("select venue_id from theme where id=?", UUID::class.java, soleTheme)!!
        val booking =
            BookingRequest(
                UUID.fromString(secondId),
                VenueId(venueId),
                Instant.parse("2100-01-01T00:00:00Z"),
                2,
                UUID.randomUUID(),
            )
        bookings.confirm(f.party, f.owner, booking)
        assertEquals("STATE_CONFLICT", recommend(f, secondId, 409)["code"].asString())
    }

    @Test
    fun `상관없음과 구체 조건이 함께 있으면 구체 조건을 우선 적용한다`() {
        val f = fixture(mapOf("가" to "코미디", "나" to "추리", "다" to "추리", "라" to "코미디"), listOf("상관없음", "추리"))
        val round = recommend(f, null)["round"]
        val preferred = listOf("나", "다").map { f.idOf(it) }
        assertEquals(preferred.toSet(), round.candidateIds().take(2).toSet())
    }

    private companion object {
        const val CAPACITY = 2
        const val REGION_LENGTH = 40
    }
}
