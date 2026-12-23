// 파티 나가기와 해산 HTTP API의 권한, 상태 전이, 투표 재평가와 OpenAPI 계약을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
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
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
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

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
    ],
)
@AutoConfigureMockMvc
internal class PartyMembershipHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var records: PlayRecords

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var ingestion: CatalogIngestion

    @BeforeEach
    fun prepareCatalog() {
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.nameUUIDFromBytes("membership-http-venue".toByteArray())), "검증 지점", "SEOUL-MAPO")
        val theme = Theme(ThemeId(UUID.nameUUIDFromBytes("membership-http-theme".toByteArray())), venue.id, "검증 테마")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL-MAPO", "마포")),
                listOf(VenueInput(venue, "마포", source)),
                listOf(ThemeInput(theme, 1..8, source, setOf("추리"), "보통")),
            ),
        )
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

    private fun createParty(
        owner: MemberId,
        guests: List<MemberId>,
        capacity: Int = guests.size + 1,
    ): PartyId {
        val ownerToken = sessions.accessToken(owner.value)
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                ownerToken,
                201,
                mapOf(
                    "name" to "이탈 해산 모임",
                    "intro" to "소개",
                    "capacity" to capacity,
                    "expectedAt" to "2100-01-01T00:00:00Z",
                    "criteria" to
                        mapOf(
                            "regions" to listOf("SEOUL-MAPO"),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        ),
                    "requestId" to UUID.randomUUID(),
                ),
            )
        val partyId = PartyId(UUID.fromString(created["party"]["id"].asString()))
        guests.forEach { guest ->
            invitations.answer(guest, invitations.invite(partyId, owner, guest).id, Reply.ACCEPTED)
        }
        return partyId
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
        body?.let { req.contentType("application/json").content(mapper.writeValueAsBytes(it)) }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        if (status == 204) {
            assertEquals("", response.contentAsString)
            return mapper.nullNode()
        }
        if (status >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        }
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun assertError(
        method: HttpMethod,
        path: String,
        token: String?,
        expected: Pair<Int, String>,
        body: Any? = null,
    ) {
        val response = call(method, path, token, expected.first, body)
        assertEquals(expected.second, response["code"].asString())
    }

    @Test
    fun `파티 나가기의 권한 검증, 방장 거부, 위임 후 이탈 및 투표 조기 마감을 확인한다`() {
        val owner = member()
        val guest = member()
        val outsider = member()
        val partyId = createParty(owner, listOf(guest))
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val outsiderToken = sessions.accessToken(outsider.value)
        val leavePath = "/api/v1/parties/${partyId.value}/members/me"
        val partyPath = "/api/v1/parties/${partyId.value}"

        // 미인증 401, 잘못된 UUID 400, 비참여자·없는 파티 404
        assertError(HttpMethod.DELETE, leavePath, null, 401 to "AUTH_REQUIRED")
        assertError(HttpMethod.DELETE, "/api/v1/parties/not-a-uuid/members/me", ownerToken, 400 to "INVALID_REQUEST")
        assertError(HttpMethod.DELETE, leavePath, outsiderToken, 404 to "NOT_FOUND")
        assertError(
            HttpMethod.DELETE,
            "/api/v1/parties/${UUID.randomUUID()}/members/me",
            ownerToken,
            404 to "NOT_FOUND",
        )

        // 방장은 위임 또는 해산 전 나가기 불가 (409 OWNER_ACTION_REQUIRED)
        assertError(HttpMethod.DELETE, leavePath, ownerToken, 409 to "OWNER_ACTION_REQUIRED")

        // 투표 시작 후 방장만 투표한 상태에서 guest가 나가면 즉시 SELECTED로 마감된다.
        val venue = Venue(VenueId(UUID.randomUUID()), "투표 지점", "SEOUL-MAPO")
        catalog.register(venue)
        val themes = List(2) { ThemeId(UUID.randomUUID()).also { catalog.register(Theme(it, venue.id, "테마$it")) } }
        val round = parties.recommend(partyId, owner, themes).roundId
        parties.startVote(partyId, owner, round)
        parties.vote(partyId, owner, round, themes.first())

        call(HttpMethod.DELETE, leavePath, guestToken, 204)

        // 이탈한 참여자는 상세 404, 재이탈 404, 내 파티 목록에서 제외된다.
        assertError(HttpMethod.GET, partyPath, guestToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.DELETE, leavePath, guestToken, 404 to "NOT_FOUND")
        assertEquals(0, call(HttpMethod.GET, "/api/v1/members/me/parties", guestToken, 200)["items"].size())

        // 남은 방장 화면에서는 인원 감소와 조기 마감 결과가 반영된다.
        val detail = call(HttpMethod.GET, partyPath, ownerToken, 200)
        assertEquals(1, detail["party"]["memberCount"].asInt())
        assertEquals("SELECTED", detail["party"]["stage"].asString())
        assertEquals(themes.first().value.toString(), detail["selectedThemeId"].asString())
        assertEquals(1, detail["party"]["voteProgress"]["votedCount"].asInt())
        assertEquals(1, detail["party"]["voteProgress"]["eligibleCount"].asInt())
    }

    @Test
    fun `방장 위임 수락 후 기존 방장이 정상적으로 파티를 나갈 수 있다`() {
        val owner = member()
        val nextOwner = member()
        val partyId = createParty(owner, listOf(nextOwner))
        val ownerToken = sessions.accessToken(owner.value)
        val nextOwnerToken = sessions.accessToken(nextOwner.value)
        val transferBase = "/api/v1/parties/${partyId.value}/ownership-transfers"

        val created = call(HttpMethod.POST, transferBase, ownerToken, 200, mapOf("memberId" to nextOwner.value))
        val transferId = created["id"].asString()
        call(HttpMethod.PUT, "$transferBase/$transferId/reply", nextOwnerToken, 200, mapOf("reply" to "ACCEPTED"))

        call(HttpMethod.DELETE, "/api/v1/parties/${partyId.value}/members/me", ownerToken, 204)
        assertError(HttpMethod.GET, "/api/v1/parties/${partyId.value}", ownerToken, 404 to "NOT_FOUND")
        val remaining = call(HttpMethod.GET, "/api/v1/parties/${partyId.value}", nextOwnerToken, 200)
        assertEquals(1, remaining["party"]["memberCount"].asInt())
    }

    @Test
    fun `파티 해산의 권한 검증, 초대·위임 정리, 해산 후 차단과 기록 보존을 확인한다`() {
        val owner = member()
        val guest = member()
        val outsider = member()
        val partyId = createParty(owner, listOf(guest))
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val outsiderToken = sessions.accessToken(outsider.value)
        val partyPath = "/api/v1/parties/${partyId.value}"
        val transferBase = "$partyPath/ownership-transfers"

        // 미인증 401, 잘못된 UUID 400, 비참여자·없는 파티 404, 일반 참여자 403
        assertError(HttpMethod.DELETE, partyPath, null, 401 to "AUTH_REQUIRED")
        assertError(HttpMethod.DELETE, "/api/v1/parties/not-a-uuid", ownerToken, 400 to "INVALID_REQUEST")
        assertError(HttpMethod.DELETE, partyPath, outsiderToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.DELETE, "/api/v1/parties/${UUID.randomUUID()}", ownerToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.DELETE, partyPath, guestToken, 403 to "FORBIDDEN")

        // 대기 중 방장 위임 요청과 확정 예약 및 개인 기록 준비
        call(HttpMethod.POST, transferBase, ownerToken, 200, mapOf("memberId" to guest.value))
        val venue = Venue(VenueId(UUID.randomUUID()), "보존 지점", "SEOUL-MAPO")
        catalog.register(venue)
        val theme = ThemeId(UUID.randomUUID()).also { catalog.register(Theme(it, venue.id, "보존 테마")) }
        val round = parties.recommend(partyId, owner, listOf(theme)).roundId
        parties.selectOnly(partyId, owner, round)
        val booking =
            bookings.confirm(partyId, owner, BookingRequest(round, venue.id, Instant.EPOCH, 2, UUID.randomUUID()))
        bookings.confirmCompletion(booking.ref, owner)
        records.record(owner, booking.ref, Performance(100, 50, 0))

        // 방장 해산 성공 (204)
        call(HttpMethod.DELETE, partyPath, ownerToken, 204)

        // 재해산·이탈·조건 수정은 모두 409 STATE_CONFLICT, 대기 위임 조회는 404
        assertError(HttpMethod.DELETE, partyPath, ownerToken, 409 to "STATE_CONFLICT")
        assertError(HttpMethod.DELETE, "$partyPath/members/me", guestToken, 409 to "STATE_CONFLICT")
        assertError(HttpMethod.GET, "$transferBase/current", ownerToken, 404 to "NOT_FOUND")
        val criteria =
            mapOf("regions" to listOf("SEOUL-MAPO"), "genres" to listOf("추리"), "difficulties" to emptyList<String>())
        val editBody =
            mapOf(
                "name" to "변경 시도",
                "intro" to "소개",
                "capacity" to 2,
                "expectedAt" to "2100-01-02T00:00:00Z",
                "criteria" to criteria,
                "invalidateCandidates" to false,
            )
        assertError(HttpMethod.PUT, partyPath, ownerToken, 409 to "STATE_CONFLICT", editBody)

        // 상세 및 목록에서 DISBANDED 단계, nextAction=NONE, 예약 및 기록 보존 확인
        val detail = call(HttpMethod.GET, partyPath, ownerToken, 200)
        assertEquals("DISBANDED", detail["party"]["stage"].asString())
        assertEquals("NONE", detail["party"]["nextAction"].asString())
        assertFalse(detail["needsVote"].asBoolean())
        assertFalse(detail["canReschedule"].asBoolean())
        assertTrue(detail["hasRecord"].asBoolean())
        assertEquals(booking.revision.toString(), detail["booking"]["revision"].asString())

        val disbandedList = call(HttpMethod.GET, "/api/v1/members/me/parties?stage=DISBANDED", guestToken, 200)
        assertEquals(1, disbandedList["items"].size())
        assertEquals(partyId.value.toString(), disbandedList["items"][0]["id"].asString())
        assertEquals("DISBANDED", disbandedList["items"][0]["stage"].asString())
    }

    @Test
    fun `파티 나가기와 해산 OpenAPI 문서는 계약된 경로와 응답 코드를 노출한다`() {
        val docs = call(HttpMethod.GET, "/v3/api-docs", null, 200)
        val paths = docs["paths"]
        val leaveOp = paths["/api/v1/parties/{partyId}/members/me"]["delete"]
        val disbandOp = paths["/api/v1/parties/{partyId}"]["delete"]

        assertEquals("leaveParty", leaveOp["operationId"].asString())
        assertEquals("disbandParty", disbandOp["operationId"].asString())

        assertEquals(setOf("204", "400", "401", "403", "404", "409", "500"), leaveOp["responses"].propertyNames())
        assertEquals(setOf("204", "400", "401", "403", "404", "409", "500"), disbandOp["responses"].propertyNames())
        assertEquals("OWNER_ACTION_REQUIRED, STATE_CONFLICT", leaveOp["responses"]["409"]["description"].asString())
        assertEquals("STATE_CONFLICT", disbandOp["responses"]["409"]["description"].asString())
        assertNull(leaveOp["responses"]["204"]["content"])
        assertNull(disbandOp["responses"]["204"]["content"])
        assertTrue(leaveOp["responses"]["401"]["headers"].has("WWW-Authenticate"))
        assertTrue(disbandOp["responses"]["401"]["headers"].has("WWW-Authenticate"))
    }
}
