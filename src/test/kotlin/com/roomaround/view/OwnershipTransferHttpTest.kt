// 방장 위임 HTTP API의 권한, 상태 전이, 제삼자 비노출과 OpenAPI 계약을 검증한다.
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
import com.roomaround.party.Invitations
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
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
internal class OwnershipTransferHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var ingestion: CatalogIngestion

    @BeforeEach
    fun prepareCatalog() {
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.nameUUIDFromBytes("transfer-http-venue".toByteArray())), "검증 지점", "SEOUL-MAPO")
        val theme = Theme(ThemeId(UUID.nameUUIDFromBytes("transfer-http-theme".toByteArray())), venue.id, "검증 테마")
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
    ): PartyId {
        val ownerToken = sessions.accessToken(owner.value)
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                ownerToken,
                201,
                mapOf(
                    "name" to "위임 테스트 모임",
                    "intro" to "소개",
                    "capacity" to guests.size + 1,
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
        body?.let {
            val bytes = if (it is String) it.toByteArray() else mapper.writeValueAsBytes(it)
            req.contentType("application/json").content(bytes)
        }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        if (status == 204) {
            assertEquals("", response.contentAsString)
            return mapper.nullNode()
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
    fun `방장 위임 요청의 권한 검증과 제삼자 비노출을 확인한다`() {
        val owner = member()
        val recipient = member()
        val third = member()
        val outsider = member()
        val partyId = createParty(owner, listOf(recipient, third))
        val ownerToken = sessions.accessToken(owner.value)
        val recipientToken = sessions.accessToken(recipient.value)
        val thirdToken = sessions.accessToken(third.value)
        val outsiderToken = sessions.accessToken(outsider.value)
        val base = "/api/v1/parties/${partyId.value}/ownership-transfers"

        // 미인증 요청은 401, 요청 전 조회는 404
        assertError(HttpMethod.GET, "$base/current", null, 401 to "AUTH_REQUIRED")
        assertError(HttpMethod.GET, "$base/current", ownerToken, 404 to "NOT_FOUND")

        // 비참여자는 404, 일반 참여자는 403
        assertError(HttpMethod.POST, base, outsiderToken, 404 to "NOT_FOUND", mapOf("memberId" to recipient.value))
        assertError(HttpMethod.POST, base, thirdToken, 403 to "FORBIDDEN", mapOf("memberId" to recipient.value))

        // 자기 자신 지정 400, 비참여자 지정 409, 잘못된 본문 400
        assertError(HttpMethod.POST, base, ownerToken, 400 to "INVALID_REQUEST", mapOf("memberId" to owner.value))
        assertError(HttpMethod.POST, base, ownerToken, 409 to "STATE_CONFLICT", mapOf("memberId" to outsider.value))
        val badBody = """{"memberId":"${recipient.value}","extra":1}"""
        assertError(HttpMethod.POST, base, ownerToken, 400 to "INVALID_REQUEST", badBody)

        // 방장이 위임 요청 -> 수락 전까지 권한은 유지됨
        val created = call(HttpMethod.POST, base, ownerToken, 200, mapOf("memberId" to recipient.value))
        val transferId = created["id"].asString()
        assertEquals(partyId.value.toString(), created["partyId"].asString())
        assertEquals(owner.value.toString(), created["fromMemberId"].asString())
        assertEquals(recipient.value.toString(), created["toMemberId"].asString())
        assertEquals("PENDING", created["status"].asString())
        assertError(HttpMethod.POST, base, ownerToken, 409 to "STATE_CONFLICT", mapOf("memberId" to third.value))

        val beforeDetail = call(HttpMethod.GET, "/api/v1/parties/${partyId.value}", ownerToken, 200)
        assertEquals(owner.value.toString(), beforeDetail["party"]["ownerId"].asString())
        assertEquals("OWNER", beforeDetail["myRole"].asString())

        // 당사자(방장·수신자)는 조회 가능, 제삼자·비참여자는 404로 비노출
        assertEquals(transferId, call(HttpMethod.GET, "$base/current", ownerToken, 200)["id"].asString())
        assertEquals(transferId, call(HttpMethod.GET, "$base/current", recipientToken, 200)["id"].asString())
        assertError(HttpMethod.GET, "$base/current", thirdToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.GET, "$base/current", outsiderToken, 404 to "NOT_FOUND")

        // 수신자 외 응답과 잘못된 응답 본문 거부
        val replyUrl = "$base/$transferId/reply"
        val acceptBody = mapOf("reply" to "ACCEPTED")
        assertError(HttpMethod.PUT, replyUrl, ownerToken, 403 to "FORBIDDEN", acceptBody)
        assertError(HttpMethod.PUT, replyUrl, thirdToken, 403 to "FORBIDDEN", acceptBody)
        assertError(HttpMethod.PUT, replyUrl, outsiderToken, 404 to "NOT_FOUND", acceptBody)
        assertError(HttpMethod.PUT, replyUrl, recipientToken, 400 to "INVALID_REQUEST", mapOf("reply" to "PENDING"))
    }

    @Test
    fun `수락 시 방장 권한이 이전되고 기존 방장 권한이 회수된다`() {
        val owner = member()
        val recipient = member()
        val third = member()
        val partyId = createParty(owner, listOf(recipient, third))
        val ownerToken = sessions.accessToken(owner.value)
        val recipientToken = sessions.accessToken(recipient.value)
        val base = "/api/v1/parties/${partyId.value}/ownership-transfers"

        val created = call(HttpMethod.POST, base, ownerToken, 200, mapOf("memberId" to recipient.value))
        val transferId = created["id"].asString()
        val replyUrl = "$base/$transferId/reply"
        val accepted = call(HttpMethod.PUT, replyUrl, recipientToken, 200, mapOf("reply" to "ACCEPTED"))
        assertEquals("ACCEPTED", accepted["status"].asString())

        // 수락 후에는 진행 중 요청 없음(404)
        assertError(HttpMethod.GET, "$base/current", ownerToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.GET, "$base/current", recipientToken, 404 to "NOT_FOUND")

        // 이미 끝난 요청에 대한 재응답 409, 기존 방장 철회 403, 새 방장 철회 409
        assertError(HttpMethod.PUT, replyUrl, recipientToken, 409 to "STATE_CONFLICT", mapOf("reply" to "ACCEPTED"))
        assertError(HttpMethod.PUT, replyUrl, recipientToken, 409 to "STATE_CONFLICT", mapOf("reply" to "DECLINED"))
        assertError(HttpMethod.DELETE, "$base/$transferId", ownerToken, 403 to "FORBIDDEN")
        assertError(HttpMethod.DELETE, "$base/$transferId", recipientToken, 409 to "STATE_CONFLICT")

        // 파티 상세에서 새 방장 권한과 기존 방장의 일반 참여자 전환 확인
        val newOwnerDetail = call(HttpMethod.GET, "/api/v1/parties/${partyId.value}", recipientToken, 200)
        assertEquals(recipient.value.toString(), newOwnerDetail["party"]["ownerId"].asString())
        assertEquals("OWNER", newOwnerDetail["myRole"].asString())
        val oldOwnerDetail = call(HttpMethod.GET, "/api/v1/parties/${partyId.value}", ownerToken, 200)
        assertEquals("MEMBER", oldOwnerDetail["myRole"].asString())

        // 기존 방장은 조건 수정·위임 요청 불가, 새 방장은 가능
        val editBody =
            mapOf(
                "name" to "새 방장 모임",
                "intro" to "변경됨",
                "capacity" to 3,
                "expectedAt" to "2100-01-01T00:00:00Z",
                "criteria" to
                    mapOf(
                        "regions" to listOf("SEOUL-MAPO"),
                        "genres" to listOf("추리"),
                        "difficulties" to emptyList<String>(),
                    ),
                "invalidateCandidates" to false,
            )
        assertError(HttpMethod.PUT, "/api/v1/parties/${partyId.value}", ownerToken, 403 to "FORBIDDEN", editBody)
        val edited = call(HttpMethod.PUT, "/api/v1/parties/${partyId.value}", recipientToken, 200, editBody)
        assertEquals("새 방장 모임", edited["party"]["name"].asString())
        assertError(HttpMethod.POST, base, ownerToken, 403 to "FORBIDDEN", mapOf("memberId" to third.value))
        val next = call(HttpMethod.POST, base, recipientToken, 200, mapOf("memberId" to third.value))
        assertEquals("PENDING", next["status"].asString())
    }

    @Test
    fun `거절과 철회는 기존 방장을 유지하고 이미 끝난 요청을 거부한다`() {
        val owner = member()
        val recipient = member()
        val third = member()
        val partyId = createParty(owner, listOf(recipient, third))
        val ownerToken = sessions.accessToken(owner.value)
        val recipientToken = sessions.accessToken(recipient.value)
        val thirdToken = sessions.accessToken(third.value)
        val base = "/api/v1/parties/${partyId.value}/ownership-transfers"

        // 1) 거절 흐름
        val first = call(HttpMethod.POST, base, ownerToken, 200, mapOf("memberId" to recipient.value))
        val firstId = first["id"].asString()
        val firstReply = "$base/$firstId/reply"
        val declined = call(HttpMethod.PUT, firstReply, recipientToken, 200, mapOf("reply" to "DECLINED"))
        assertEquals("DECLINED", declined["status"].asString())
        assertError(HttpMethod.GET, "$base/current", ownerToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.PUT, firstReply, recipientToken, 409 to "STATE_CONFLICT", mapOf("reply" to "ACCEPTED"))
        assertError(HttpMethod.DELETE, "$base/$firstId", ownerToken, 409 to "STATE_CONFLICT")

        // 기존 방장 유지 -> 새 위임 요청 가능
        val secondId = call(HttpMethod.POST, base, ownerToken, 200, mapOf("memberId" to third.value))["id"].asString()

        // 2) 철회 흐름: 수신자·제삼자는 403, 없는 요청은 404, 방장은 204
        assertError(HttpMethod.DELETE, "$base/$secondId", thirdToken, 403 to "FORBIDDEN")
        assertError(HttpMethod.DELETE, "$base/$secondId", recipientToken, 403 to "FORBIDDEN")
        assertError(HttpMethod.DELETE, "$base/${UUID.randomUUID()}", ownerToken, 404 to "NOT_FOUND")
        call(HttpMethod.DELETE, "$base/$secondId", ownerToken, 204)

        // 철회 후 조회 404, 재철회 409, 수신자 응답 409
        assertError(HttpMethod.GET, "$base/current", ownerToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.GET, "$base/current", thirdToken, 404 to "NOT_FOUND")
        assertError(HttpMethod.DELETE, "$base/$secondId", ownerToken, 409 to "STATE_CONFLICT")
        val secondReply = "$base/$secondId/reply"
        assertError(HttpMethod.PUT, secondReply, thirdToken, 409 to "STATE_CONFLICT", mapOf("reply" to "ACCEPTED"))

        // 다른 파티의 transferId로 접근하면 404
        val otherPartyId = createParty(owner, listOf(recipient))
        assertError(
            HttpMethod.PUT,
            "/api/v1/parties/${otherPartyId.value}/ownership-transfers/$secondId/reply",
            recipientToken,
            404 to "NOT_FOUND",
            mapOf("reply" to "ACCEPTED"),
        )
    }

    @Test
    fun `방장 위임 OpenAPI 문서는 계약된 경로, 응답 코드와 스키마를 노출한다`() {
        val docs = call(HttpMethod.GET, "/v3/api-docs", null, 200)
        val paths = docs["paths"]
        val requestOp = paths["/api/v1/parties/{partyId}/ownership-transfers"]["post"]
        val currentOp = paths["/api/v1/parties/{partyId}/ownership-transfers/current"]["get"]
        val answerOp = paths["/api/v1/parties/{partyId}/ownership-transfers/{transferId}/reply"]["put"]
        val cancelOp = paths["/api/v1/parties/{partyId}/ownership-transfers/{transferId}"]["delete"]

        assertEquals("requestTransfer", requestOp["operationId"].asString())
        assertEquals("currentTransfer", currentOp["operationId"].asString())
        assertEquals("answerTransfer", answerOp["operationId"].asString())
        assertEquals("cancelTransfer", cancelOp["operationId"].asString())

        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), requestOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "500"), currentOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), answerOp["responses"].propertyNames())
        assertEquals(setOf("204", "400", "401", "403", "404", "409", "500"), cancelOp["responses"].propertyNames())
        assertNull(cancelOp["responses"]["204"]["content"])
        assertTrue(requestOp["responses"]["401"]["headers"].has("WWW-Authenticate"))

        val schemas = docs["components"]["schemas"]
        assertEquals(setOf("memberId"), schemas["MemberTarget"]["properties"].propertyNames())
        assertEquals(setOf("reply"), schemas["ReplyInput"]["properties"].propertyNames())
        val transferFields = setOf("id", "partyId", "fromMemberId", "toMemberId", "status")
        assertEquals(transferFields, schemas["Transfer"]["properties"].propertyNames())
    }
}
