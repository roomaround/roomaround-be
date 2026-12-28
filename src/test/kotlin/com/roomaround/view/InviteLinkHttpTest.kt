// 초대 링크 HTTP API의 발급, 게스트 미리보기, 수락 확정, 동시성 경쟁과 OpenAPI 계약을 검증한다.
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
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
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
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        "roomaround.invitation.link-base-url=https://example.org/join",
        "roomaround.invitation.preview-limit-per-minute=10",
    ],
)
@AutoConfigureMockMvc
internal class InviteLinkHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var blocks: MemberBlocks

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var ingestion: CatalogIngestion

    private val themeId = ThemeId(UUID.nameUUIDFromBytes("invite-link-http-theme".toByteArray()))

    @BeforeEach
    fun prepareCatalog() {
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue =
            Venue(
                VenueId(UUID.nameUUIDFromBytes("invite-link-http-venue".toByteArray())),
                "링크 지점",
                "SEOUL-MAPO",
            )
        val theme = Theme(themeId, venue.id, "링크 테마")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL-MAPO", "마포")),
                listOf(VenueInput(venue, "마포", source)),
                listOf(ThemeInput(theme, 1..8, source, setOf("추리"), "보통")),
            ),
        )
    }

    private fun member(
        nickname: String = "L" + UUID.randomUUID().toString().substringBefore('-'),
        status: String = "ACTIVE",
    ): MemberId {
        val id = UUID.randomUUID()
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            "https://example.org/avatar.png",
            "$id@example.org",
            status,
        )
        return MemberId(id)
    }

    private fun createParty(
        owner: MemberId,
        capacity: Int = 3,
        name: String = "평일 추리 모임",
        expectedAt: String = "2100-01-01T00:00:00Z",
    ): PartyId {
        val ownerToken = sessions.accessToken(owner.value)
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                ownerToken,
                201,
                mapOf(
                    "name" to name,
                    "intro" to "함께 추리해요",
                    "capacity" to capacity,
                    "expectedAt" to expectedAt,
                    "criteria" to
                        mapOf(
                            "regions" to listOf("SEOUL-MAPO"),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        ),
                    "requestId" to UUID.randomUUID(),
                ),
            )
        return PartyId(UUID.fromString(created["party"]["id"].asString()))
    }

    private fun issueLink(
        partyId: PartyId,
        token: String,
    ): Pair<UUID, String> {
        val issued = call(HttpMethod.POST, "/api/v1/parties/${partyId.value}/invite-links", token, 200)
        val url = issued["url"].asString()
        assertTrue(url.startsWith("https://example.org/join/"))
        val linkToken = url.substringAfterLast('/')
        assertTrue(linkToken.isNotBlank())
        return UUID.fromString(issued["id"].asString()) to linkToken
    }

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Any? = null,
    ): JsonNode {
        val req = request(method, path)
        token?.let { req.header("Authorization", "Bearer $it") }
        body?.let {
            val bytes = if (it is String) it.toByteArray() else mapper.writeValueAsBytes(it)
            req.contentType("application/json").content(bytes)
        }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun assertError(
        method: HttpMethod,
        path: String,
        token: String?,
        expected: Pair<Int, String>,
        body: Any? = null,
    ): JsonNode {
        val response = call(method, path, token, expected.first, body)
        assertEquals(expected.second, response["code"].asString())
        return response
    }

    @Test
    fun `모집 중 참여자는 링크를 발급할 수 있고 토큰 원문은 DB에 저장되지 않는다`() {
        val owner = member()
        val participant = member()
        val outsider = member()
        val partyId = createParty(owner, capacity = 3)
        val ownerToken = sessions.accessToken(owner.value)
        val participantToken = sessions.accessToken(participant.value)
        val outsiderToken = sessions.accessToken(outsider.value)

        assertError(HttpMethod.POST, "/api/v1/parties/${partyId.value}/invite-links", null, 401 to "AUTH_REQUIRED")
        assertError(
            HttpMethod.POST,
            "/api/v1/parties/${partyId.value}/invite-links",
            outsiderToken,
            404 to "NOT_FOUND",
        )

        val (linkId, rawToken) = issueLink(partyId, ownerToken)
        val storedHash =
            db.queryForObject(
                "select token_hash from party_invite_link where id = ?",
                String::class.java,
                linkId,
            )
        assertNotNull(storedHash)
        assertNotEquals(rawToken, storedHash)

        // 참여 후 일반 참여자도 링크를 발급할 수 있다.
        call(HttpMethod.POST, "/api/v1/invite-links/accept", participantToken, 200, mapOf("token" to rawToken))
        val (_, secondToken) = issueLink(partyId, participantToken)
        assertNotEquals(rawToken, secondToken)
    }

    @Test
    fun `게스트 미리보기는 공개 정보만 반환하고 참여자 조회 시 ALREADY_JOINED를 반환한다`() {
        val owner = member()
        val partyId = createParty(owner, capacity = 2, name = "주말 추리 모임")
        val ownerToken = sessions.accessToken(owner.value)
        val (_, rawToken) = issueLink(partyId, ownerToken)

        val preview =
            call(
                HttpMethod.POST,
                "/api/v1/invite-links/preview",
                null,
                200,
                mapOf("token" to rawToken),
            )
        assertEquals(setOf("name", "expectedAt", "vacancies", "availability"), preview.propertyNames())
        assertEquals("주말 추리 모임", preview["name"].asString())
        assertEquals(1, preview["vacancies"].asInt())
        assertEquals("OPEN", preview["availability"].asString())

        val ownerPreview =
            call(
                HttpMethod.POST,
                "/api/v1/invite-links/preview",
                ownerToken,
                200,
                mapOf("token" to rawToken),
            )
        assertEquals("ALREADY_JOINED", ownerPreview["availability"].asString())

        assertError(
            HttpMethod.POST,
            "/api/v1/invite-links/preview",
            null,
            404 to "NOT_FOUND",
            mapOf("token" to "unknown-token"),
        )
        assertError(
            HttpMethod.POST,
            "/api/v1/invite-links/preview",
            null,
            400 to "INVALID_REQUEST",
            """{"token":"$rawToken","extra":1}""",
        )
    }

    @Test
    fun `정원 도달과 링크 만료 시 미리보기는 FULL과 EXPIRED를 반환한다`() {
        val owner = member()
        val guest = member()
        val partyId = createParty(owner, capacity = 2, name = "주말 추리 모임")
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val (linkId, rawToken) = issueLink(partyId, ownerToken)

        val joined =
            call(
                HttpMethod.POST,
                "/api/v1/invite-links/accept",
                guestToken,
                200,
                mapOf("token" to rawToken),
            )
        assertEquals("READY", joined["party"]["stage"].asString())
        assertEquals(2, joined["party"]["memberCount"].asInt())
        assertEquals("MEMBER", joined["myRole"].asString())

        val fullPreview =
            call(HttpMethod.POST, "/api/v1/invite-links/preview", null, 200, mapOf("token" to rawToken))
        assertEquals("FULL", fullPreview["availability"].asString())
        assertEquals(0, fullPreview["vacancies"].asInt())

        db.update(
            "update party_invite_link set expires_at = clock_timestamp() - interval '1 minute' where id = ?",
            linkId,
        )
        val expiredPreview =
            call(HttpMethod.POST, "/api/v1/invite-links/preview", null, 200, mapOf("token" to rawToken))
        assertEquals("EXPIRED", expiredPreview["availability"].asString())
    }

    @Test
    fun `마지막 자리 동시 수락 경쟁에서 한 명만 성공하고 재요청은 멱등하게 PartyDetail을 반환한다`() {
        val owner = member()
        val first = member()
        val second = member()
        val partyId = createParty(owner, capacity = 2)
        val ownerToken = sessions.accessToken(owner.value)
        val firstToken = sessions.accessToken(first.value)
        val secondToken = sessions.accessToken(second.value)
        val (_, rawToken) = issueLink(partyId, ownerToken)

        val outcomes = raceAccept(rawToken, listOf(first to firstToken, second to secondToken))
        val winner = outcomes.single { it.second.first == 200 }
        val loser = outcomes.single { it.second.first == 409 }

        assertEquals("READY", winner.second.second["party"]["stage"].asString())
        assertEquals(2, winner.second.second["party"]["memberCount"].asInt())
        assertEquals("PARTY_FULL", loser.second.second["code"].asString())

        val winnerToken = if (winner.first == first) firstToken else secondToken
        val retry =
            call(
                HttpMethod.POST,
                "/api/v1/invite-links/accept",
                winnerToken,
                200,
                mapOf("token" to rawToken),
            )
        assertEquals(partyId.value.toString(), retry["party"]["id"].asString())
        assertEquals(2, retry["party"]["memberCount"].asInt())
        assertError(
            HttpMethod.POST,
            "/api/v1/parties/${partyId.value}/invite-links",
            ownerToken,
            409 to "STATE_CONFLICT",
        )
    }

    @Test
    fun `차단 관계는 수락을 거부하고 이탈자는 모집 중 재참여할 수 있다`() {
        val owner = member()
        val blocked = member()
        val leaver = member()
        val ownerToken = sessions.accessToken(owner.value)
        val blockedToken = sessions.accessToken(blocked.value)
        val leaverToken = sessions.accessToken(leaver.value)

        val blockParty = createParty(owner, capacity = 3)
        val (_, blockToken) = issueLink(blockParty, ownerToken)
        blocks.block(owner, blocked)
        assertError(
            HttpMethod.POST,
            "/api/v1/invite-links/accept",
            blockedToken,
            409 to "STATE_CONFLICT",
            mapOf("token" to blockToken),
        )

        val rejoinParty = createParty(owner, capacity = 2)
        val (_, rejoinToken) = issueLink(rejoinParty, ownerToken)
        call(HttpMethod.POST, "/api/v1/invite-links/accept", leaverToken, 200, mapOf("token" to rejoinToken))
        db.update(
            "update participant set left_at = clock_timestamp() where party_id = ? and member_id = ?",
            rejoinParty.value,
            leaver.value,
        )
        val rejoined =
            call(HttpMethod.POST, "/api/v1/invite-links/accept", leaverToken, 200, mapOf("token" to rejoinToken))
        assertEquals(2, rejoined["party"]["memberCount"].asInt())
    }

    @Test
    fun `해산 또는 모집 종료된 파티는 미리보기 상태를 노출하고 수락을 거부한다`() {
        val owner = member()
        val guest = member()
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)

        val disbandedParty = createParty(owner, capacity = 3)
        val (_, disbandedToken) = issueLink(disbandedParty, ownerToken)
        db.update("update party set disbanded_at = clock_timestamp() where id = ?", disbandedParty.value)
        val disbandedPreview =
            call(HttpMethod.POST, "/api/v1/invite-links/preview", null, 200, mapOf("token" to disbandedToken))
        assertEquals("DISBANDED", disbandedPreview["availability"].asString())
        assertError(
            HttpMethod.POST,
            "/api/v1/invite-links/accept",
            guestToken,
            409 to "INVITE_EXPIRED",
            mapOf("token" to disbandedToken),
        )

        val startedParty = createParty(owner, capacity = 2)
        val (_, startedToken) = issueLink(startedParty, ownerToken)
        val starter = member()
        val starterToken = sessions.accessToken(starter.value)
        call(HttpMethod.POST, "/api/v1/invite-links/accept", starterToken, 200, mapOf("token" to startedToken))
        val round = parties.recommend(startedParty, owner, listOf(themeId))
        parties.selectOnly(startedParty, owner, round.roundId)
        val startedPreview =
            call(HttpMethod.POST, "/api/v1/invite-links/preview", null, 200, mapOf("token" to startedToken))
        assertEquals("STARTED", startedPreview["availability"].asString())
        assertError(
            HttpMethod.POST,
            "/api/v1/invite-links/accept",
            guestToken,
            409 to "INVITE_EXPIRED",
            mapOf("token" to startedToken),
        )
    }

    @Test
    fun `초대 링크 OpenAPI 문서는 계약된 경로, 응답 코드와 스키마를 노출한다`() {
        val docs = call(HttpMethod.GET, "/v3/api-docs", null, 200)
        val paths = docs["paths"]
        val issueOp = paths["/api/v1/parties/{partyId}/invite-links"]["post"]
        val previewOp = paths["/api/v1/invite-links/preview"]["post"]
        val acceptOp = paths["/api/v1/invite-links/accept"]["post"]

        assertEquals("issueInviteLink", issueOp["operationId"].asString())
        assertEquals("previewInvite", previewOp["operationId"].asString())
        assertEquals("joinWithLink", acceptOp["operationId"].asString())

        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), issueOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "404", "429", "500"), previewOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), acceptOp["responses"].propertyNames())
        assertTrue(previewOp["responses"]["429"]["headers"].has("Retry-After"))
        assertEquals(2, previewOp["security"].size())
        assertTrue(previewOp["security"][0].isEmpty)
        assertTrue(previewOp["security"][1].has("serviceToken"))

        val schemas = docs["components"]["schemas"]
        assertEquals(setOf("id", "url", "expiresAt"), schemas["Link"]["properties"].propertyNames())
        assertEquals(setOf("token"), schemas["InviteCode"]["properties"].propertyNames())
        assertEquals(
            setOf("name", "expectedAt", "vacancies", "availability"),
            schemas["InvitePreview"]["properties"].propertyNames(),
        )
    }

    private fun raceAccept(
        rawToken: String,
        targets: List<Pair<MemberId, String>>,
    ): List<Pair<MemberId, Pair<Int, JsonNode>>> {
        val barrier = CyclicBarrier(targets.size)
        val pool = Executors.newFixedThreadPool(targets.size)
        try {
            val futures =
                targets.map { (memberId, authToken) ->
                    pool.submit<Pair<MemberId, Pair<Int, JsonNode>>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        val res =
                            mvc
                                .perform(
                                    request(HttpMethod.POST, "/api/v1/invite-links/accept")
                                        .header("Authorization", "Bearer $authToken")
                                        .contentType("application/json")
                                        .content(mapper.writeValueAsBytes(mapOf("token" to rawToken))),
                                ).andReturn()
                                .response
                        memberId to (res.status to mapper.readTree(res.contentAsByteArray))
                    }
                }
            return futures.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}
