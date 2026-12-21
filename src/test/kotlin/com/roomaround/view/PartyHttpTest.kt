// 격리 DB와 실제 접근 토큰으로 파티 HTTP 계약 및 개인별 권한을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyFilters
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.dao.DataAccessException
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.sql.SQLException
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest(
    properties = [
        "roomaround.party.http-enabled=true",
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
    ],
)
@AutoConfigureMockMvc
internal class PartyHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var profiles: TestPartyProfiles

    @Autowired private lateinit var transactions: PlatformTransactionManager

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

    private fun input(capacity: Int = 2): Map<String, Any> =
        mapOf(
            "name" to "모임",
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
        )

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
        if (status == 201) {
            assertEquals("/api/v1/parties/" + result["party"]["id"].asString(), response.getHeader("Location"))
        }
        if (status >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
            assertTrue(result["requestId"].isString)
        }
        return result
    }

    private fun create(
        token: String,
        body: Map<String, Any> = input(),
    ) = call(HttpMethod.POST, PARTIES, token, 201, body)

    private fun editBody(body: Map<String, Any>) = body - "requestId" + ("invalidateCandidates" to false)

    @Test
    fun `생성 응답과 재요청 수정 상세 및 개인 목록이 일치한다`() {
        val actor = member()
        val token = sessions.accessToken(actor.value)
        val body = input(1)
        val created = create(token, body)
        val id = created["party"]["id"].asString()
        assertEquals(actor.value.toString(), created["party"]["ownerId"].asString())
        assertEquals("READY", created["party"]["stage"].asString())
        assertEquals("OWNER", created["myRole"].asString())
        assertTrue(created["booking"].isNull)
        assertTrue(created["members"][0]["avatarUrl"].isNull)
        val path = "$PARTIES/$id"
        val invalidEdits =
            listOf(
                editBody(body) + ("invalidateCandidates" to "false"),
                editBody(body) - "invalidateCandidates",
                editBody(body) + ("invalidateCandidates" to null),
            )
        invalidEdits.forEach {
            assertEquals("INVALID_REQUEST", call(HttpMethod.PUT, path, token, 400, it)["code"].asString())
        }
        val edited = call(HttpMethod.PUT, path, token, 200, editBody(body) + ("name" to "새 이름"))
        assertEquals("새 이름", edited["party"]["name"].asString())
        assertEquals(edited, create(token, body))
        assertEquals(edited, call(HttpMethod.GET, path, token, 200))
        val card = call(HttpMethod.GET, MINE, token, 200)["items"][0]
        assertEquals(id, card["id"].asString())
        assertEquals(actor.value.toString(), card["memberPreview"][0]["id"].asString())
        assertTrue(card["voteProgress"].isNull)
        assertEquals(
            "STATE_CONFLICT",
            call(HttpMethod.POST, PARTIES, token, 409, body + ("capacity" to 2))["code"].asString(),
        )
    }

    @Test
    fun `잘못된 입력과 인증 및 참여 여부를 구분한다`() {
        val actor = member()
        val guest = member()
        val other = member()
        val token = sessions.accessToken(actor.value)
        val guestToken = sessions.accessToken(guest.value)
        val otherToken = sessions.accessToken(other.value)
        val body = input()
        val invalid =
            listOf(
                "INVALID_SCHEDULE" to (body + ("expectedAt" to "2000-01-01T00:00:00Z")),
                "INVALID_CAPACITY" to (body + ("capacity" to 9)),
                "INVALID_REGION" to
                    (
                        body +
                            (
                                "criteria" to
                                    mapOf(
                                        "regions" to listOf("UNKNOWN"),
                                        "genres" to emptyList<String>(),
                                        "difficulties" to emptyList<String>(),
                                    )
                            )
                    ),
                "INVALID_REQUEST" to (body - "name"),
                "INVALID_REQUEST" to (body + ("capacity" to 2.5)),
                "INVALID_REQUEST" to (body + ("capacity" to "2")),
                "INVALID_REQUEST" to (body - "capacity"),
                "INVALID_REQUEST" to (body + ("capacity" to null)),
                "INVALID_REQUEST" to (body + ("name" to "A\u0000")),
                "INVALID_REQUEST" to (body + ("intro" to "A\u0000")),
            )
        invalid.forEach { (code, request) ->
            assertEquals(code, call(HttpMethod.POST, PARTIES, token, 400, request)["code"].asString())
        }
        val party = PartyId(UUID.fromString(create(token, body)["party"]["id"].asString()))
        val path = "$PARTIES/${party.value}"
        invitations.answer(guest, invitations.invite(party, actor, guest).id, Reply.ACCEPTED)
        assertEquals("MEMBER", call(HttpMethod.GET, path, guestToken, 200)["myRole"].asString())
        assertEquals("FORBIDDEN", call(HttpMethod.PUT, path, guestToken, 403, editBody(body))["code"].asString())
        assertEquals("NOT_FOUND", call(HttpMethod.GET, path, otherToken, 404)["code"].asString())
        assertEquals("NOT_FOUND", call(HttpMethod.PUT, path, otherToken, 404, editBody(body))["code"].asString())
        assertEquals("NOT_FOUND", call(HttpMethod.GET, "$PARTIES/${UUID.randomUUID()}", token, 404)["code"].asString())
        assertEquals("AUTH_REQUIRED", call(HttpMethod.GET, path, null, 401)["code"].asString())
        assertEquals("INVALID_TOKEN", call(HttpMethod.GET, MINE, "invalid", 401)["code"].asString())
        db.update("update login_session set access_until=clock_timestamp() where member_id=?", actor.value)
        assertEquals("ACCESS_EXPIRED", call(HttpMethod.GET, MINE, token, 401)["code"].asString())
    }

    @Test
    fun `서명 커서는 회원 단계와 저장 정렬 위치를 확인한다`() {
        val token = sessions.accessToken(member().value)
        val other = sessions.accessToken(member().value)
        val body = input(1)
        val first = create(token, body)["party"]["id"].asString()
        create(token, input(1) + ("expectedAt" to "2100-01-02T00:00:00Z"))
        val page = call(HttpMethod.GET, MINE, token, 200, params = mapOf("stage" to "READY", "limit" to "1"))
        val cursor = page["nextCursor"].asString()
        assertEquals(first, page["items"][0]["id"].asString())
        val next = call(HttpMethod.GET, MINE, token, 200, params = mapOf("stage" to "READY", "cursor" to cursor))
        assertEquals(1, next["items"].size())
        assertTrue(next["nextCursor"].isNull)
        val invalid =
            listOf(
                other to mapOf("stage" to "READY", "cursor" to cursor),
                token to mapOf("stage" to "RECRUITING", "cursor" to cursor),
                token to mapOf("stage" to "READY", "cursor" to "$cursor!"),
            )
        invalid.forEach { (bearer, params) ->
            assertEquals("INVALID_CURSOR", call(HttpMethod.GET, MINE, bearer, 400, params = params)["code"].asString())
        }
        call(HttpMethod.PUT, "$PARTIES/$first", token, 200, editBody(body) + ("capacity" to 2))
        assertEquals(
            "INVALID_CURSOR",
            call(
                HttpMethod.GET,
                MINE,
                token,
                400,
                params = mapOf("stage" to "READY", "cursor" to cursor),
            )["code"].asString(),
        )
        assertEquals(
            "INVALID_REQUEST",
            call(
                HttpMethod.GET,
                MINE,
                token,
                400,
                params = mapOf("limit" to "51"),
            )["code"].asString(),
        )
    }

    @Test
    fun `후보 무효화는 확인 회차와 일치해야 하고 투표 중에는 거부한다`() {
        val owner = member()
        val guest = member()
        val token = sessions.accessToken(owner.value)
        val body = input()
        val id = PartyId(UUID.fromString(create(token, body)["party"]["id"].asString()))
        val path = "$PARTIES/${id.value}"
        invitations.answer(guest, invitations.invite(id, owner, guest).id, Reply.ACCEPTED)
        val venue = Venue(VenueId(UUID.randomUUID()), "지점", "SEOUL-MAPO")
        catalog.register(venue)
        val themes = List(2) { ThemeId(UUID.randomUUID()).also { catalog.register(Theme(it, venue.id, "테마$it")) } }
        val round = parties.recommend(id, owner, themes).roundId
        val changed = editBody(body) + ("expectedAt" to "2100-01-02T00:00:00Z")
        val confirmed = changed + ("invalidateCandidates" to true)
        assertEquals("CONFIRM_INVALIDATION", call(HttpMethod.PUT, path, token, 409, changed)["code"].asString())
        assertEquals("INVALID_REQUEST", call(HttpMethod.PUT, path, token, 400, confirmed)["code"].asString())
        val stale = confirmed + ("confirmedRoundId" to UUID.randomUUID())
        assertEquals("CONFIRM_INVALIDATION", call(HttpMethod.PUT, path, token, 409, stale)["code"].asString())
        val edited = call(HttpMethod.PUT, path, token, 200, confirmed + ("confirmedRoundId" to round))
        assertTrue(edited["roundId"].isNull)
        val next = parties.recommend(id, owner, themes).roundId
        parties.startVote(id, owner, next)
        val votingEdit = confirmed + ("confirmedRoundId" to next) + ("expectedAt" to "2100-01-03T00:00:00Z")
        assertEquals(
            "STATE_CONFLICT",
            call(HttpMethod.PUT, path, token, 409, votingEdit)["code"].asString(),
        )
        parties.vote(id, guest, next, themes.first())
        val voting = call(HttpMethod.GET, path, token, 200)
        assertTrue(voting["needsVote"].asBoolean())
        assertEquals(1, voting["party"]["voteProgress"]["votedCount"].asInt())
        parties.vote(id, owner, next, themes.first())
        val booking = bookings.confirm(id, owner, BookingRequest(next, venue.id, Instant.EPOCH, 2, UUID.randomUUID()))
        val booked = call(HttpMethod.GET, path, token, 200)
        assertEquals("BOOKED", booked["party"]["stage"].asString())
        assertEquals("CONFIRM_COMPLETION", booked["party"]["nextAction"].asString())
        assertEquals(booking.revision.toString(), booked["booking"]["revision"].asString())
        assertEquals(themes.first().value.toString(), booked["selectedThemeId"].asString())
        assertTrue(booked["booking"]["endsAt"].isNull)
        bookings.confirmCompletion(booking.ref, owner)
        val completed = call(HttpMethod.GET, path, token, 200)
        assertTrue(completed["canReview"].asBoolean())
        assertTrue(completed["needsReview"].asBoolean())
        val guestView = call(HttpMethod.GET, path, sessions.accessToken(guest.value), 200)
        assertTrue(!guestView["canReview"].asBoolean())
    }

    @Test
    fun `응답 구성 실패는 생성과 수정을 롤백하고 재시도 조회는 파티 잠금을 유지한다`() {
        val actor = member()
        val token = sessions.accessToken(actor.value)
        val body = input(1)
        try {
            profiles.onRead = { error("test provider failure") }
            assertEquals("INTERNAL_ERROR", call(HttpMethod.POST, PARTIES, token, 500, body)["code"].asString())
        } finally {
            profiles.onRead = {}
        }
        assertEquals(0, db.queryForObject("select count(*) from party where owner_id=?", Int::class.java, actor.value))
        val created = create(token, body)
        val id = UUID.fromString(created["party"]["id"].asString())
        val path = "$PARTIES/$id"
        try {
            profiles.onRead = { error("test provider failure") }
            call(HttpMethod.PUT, path, token, 500, editBody(body) + ("name" to "롤백"))
        } finally {
            profiles.onRead = {}
        }
        assertEquals(created, call(HttpMethod.GET, path, token, 200))

        try {
            profiles.onRead = {
                val independent = TransactionTemplate(transactions)
                independent.propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
                val failure =
                    assertThrows<DataAccessException> {
                        independent.execute {
                            db.queryForObject("select id from party where id=? for update nowait", UUID::class.java, id)
                        }
                    }
                assertEquals("55P03", (failure.mostSpecificCause as SQLException).sqlState)
            }
            assertEquals(created, create(token, body))
        } finally {
            profiles.onRead = {}
        }
    }

    @Test
    fun `HTTP 활성화 환경의 실제 OpenAPI를 추출한다`() {
        val response = mvc.perform(request(HttpMethod.GET, "/v3/api-docs")).andReturn().response
        assertEquals(200, response.status)
        val output = Path.of("build", "test-results", "test", "party-http-api.json")
        Files.createDirectories(output.parent)
        Files.write(output, response.contentAsByteArray)
        val swagger = mvc.perform(request(HttpMethod.GET, "/swagger-ui/index.html")).andReturn().response
        assertEquals(200, swagger.status)
        val config = mvc.perform(request(HttpMethod.GET, "/v3/api-docs/swagger-config")).andReturn().response
        assertEquals(200, config.status)
        assertEquals("/v3/api-docs", mapper.readTree(config.contentAsByteArray)["url"].asString())
    }

    private companion object {
        const val PARTIES = "/api/v1/parties"
        const val MINE = "/api/v1/members/me/parties"
    }
}

@TestConfiguration(proxyBeanMethods = false)
internal class PartyHttpProviders {
    @Bean
    fun partyHttpTestFilters() = PartyFilterSource { PartyFilters(8, setOf("SEOUL-MAPO")) }

    @Bean
    fun partyHttpTestProfiles() = TestPartyProfiles()
}

internal class TestPartyProfiles : PartyProfiles {
    var onRead: () -> Unit = {}

    override fun find(ids: Set<MemberId>): Map<MemberId, Member> {
        onRead()
        return ids.associateWith { Member(it, "참여자") }
    }
}
