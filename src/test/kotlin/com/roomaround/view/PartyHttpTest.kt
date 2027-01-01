// 격리 DB와 실제 접근 토큰으로 파티 HTTP 계약 및 개인별 권한을 검증한다.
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
import com.roomaround.community.Community
import com.roomaround.community.PostDraft
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import com.roomaround.view.internal.PartyHttpApi
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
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
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest(
    properties = [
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

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var records: PlayRecords

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var profiles: TestPartyProfiles

    @Autowired private lateinit var transactions: PlatformTransactionManager

    @BeforeEach
    fun prepareCatalog() {
        verifiedCatalog(8)
    }

    private fun verifiedCatalog(capacity: Int) {
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.nameUUIDFromBytes("party-http-venue".toByteArray())), "검증 지점", "SEOUL-MAPO")
        val theme = Theme(ThemeId(UUID.nameUUIDFromBytes("party-http-theme".toByteArray())), venue.id, "검증 테마")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL-MAPO", "마포")),
                listOf(VenueInput(venue, "마포", source)),
                listOf(ThemeInput(theme, 1..capacity, source, setOf("추리"), "보통")),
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
        db.update(
            "update member_account set nickname=?,avatar=? where id=?",
            " 이전 이름 ",
            "https://example.org/avatar",
            actor.value,
        )
        val created = create(token, body)
        val id = created["party"]["id"].asString()
        assertEquals(actor.value.toString(), created["party"]["ownerId"].asString())
        assertEquals("READY", created["party"]["stage"].asString())
        assertEquals("OWNER", created["myRole"].asString())
        assertTrue(created["booking"].isNull)
        assertEquals(" 이전 이름 ", created["members"][0]["nickname"].asString())
        assertEquals("https://example.org/avatar", created["members"][0]["avatarUrl"].asString())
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
    fun `파티 입력의 문자열과 배열 원소 및 일정 형식을 강제로 변환하지 않는다`() {
        val token = sessions.accessToken(member().value)
        val body = input()
        val path = "$PARTIES/${create(token, body)["party"]["id"].asString()}"
        val invalid =
            listOf(
                body + ("name" to 123),
                body + ("intro" to false),
                body + ("expectedAt" to 4102444800L),
                body + ("expectedAt" to 4102444800.0),
                body + ("expectedAt" to "4102444800"),
            ) +
                listOf("regions", "genres", "difficulties").flatMap { key ->
                    val criteria =
                        mapOf(
                            "regions" to listOf("SEOUL-MAPO"),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        )
                    listOf(listOf(42), listOf(false), listOf(null), "추리").map { bad ->
                        body + ("criteria" to (criteria + (key to bad)))
                    }
                }
        invalid.forEach { request ->
            assertEquals("INVALID_REQUEST", call(HttpMethod.POST, PARTIES, token, 400, request)["code"].asString())
            assertEquals(
                "INVALID_REQUEST",
                call(HttpMethod.PUT, path, token, 400, editBody(request))["code"].asString(),
            )
        }
        val tooLate = body + ("expectedAt" to "+584556019-04-03T14:25:52Z")
        assertEquals(
            "INVALID_SCHEDULE",
            call(HttpMethod.POST, PARTIES, token, 400, tooLate + ("requestId" to UUID.randomUUID()))["code"].asString(),
        )
        assertEquals("INVALID_SCHEDULE", call(HttpMethod.PUT, path, token, 400, editBody(tooLate))["code"].asString())
        val offset = editBody(body) + ("expectedAt" to "2100-01-02T09:00:00+09:00")
        val edited = call(HttpMethod.PUT, path, token, 200, offset)
        assertEquals("2100-01-02T00:00:00Z", edited["party"]["expectedAt"].asString())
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
                "INVALID_CAPACITY" to (body + ("capacity" to 5)),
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
        val party = PartyId(UUID.fromString(create(token, input(capacity = 4))["party"]["id"].asString()))
        val path = "$PARTIES/${party.value}"
        assertEquals(
            "INVALID_CAPACITY",
            call(HttpMethod.PUT, path, token, 400, editBody(body) + ("capacity" to 5))["code"].asString(),
        )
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
        val guestToken = sessions.accessToken(guest.value)
        val guestView = call(HttpMethod.GET, path, guestToken, 200)
        assertTrue(!guestView["canReview"].asBoolean())
        community.publish(owner, PostDraft(UUID.randomUUID(), "후기", "본문", 9), booking.ref)
        records.record(owner, booking.ref, Performance(100, 50, 0))
        val reviewed = call(HttpMethod.GET, path, token, 200)
        assertTrue(reviewed["hasRecord"].asBoolean())
        assertTrue(!reviewed["needsReview"].asBoolean())
        val myCard = call(HttpMethod.GET, MINE, token, 200)["items"][0]
        assertEquals("NONE", myCard["nextAction"].asString())
        bookings.confirmCompletion(booking.ref, guest)
        val otherCard = call(HttpMethod.GET, MINE, guestToken, 200)["items"][0]
        assertEquals("REVIEW", otherCard["nextAction"].asString())
        assertTrue(!call(HttpMethod.GET, path, guestToken, 200)["hasRecord"].asBoolean())
    }

    @Test
    fun `쓰기 응답은 트랜잭션 시작 뒤 확정된 예약의 현재 행동을 계산한다`() {
        val owner = member()
        val token = sessions.accessToken(owner.value)
        val body = input(1)
        val id = PartyId(UUID.fromString(create(token, body)["party"]["id"].asString()))
        val venue = Venue(VenueId(UUID.randomUUID()), "지점", "SEOUL-MAPO")
        catalog.register(venue)
        val theme = ThemeId(UUID.randomUUID())
        catalog.register(Theme(theme, venue.id, "테마"))
        val round = parties.recommend(id, owner, listOf(theme)).roundId
        parties.selectOnly(id, owner, round)

        TransactionTemplate(transactions).execute {
            val began =
                checkNotNull(db.queryForObject("select transaction_timestamp()", Timestamp::class.java)).toInstant()
            val independent = TransactionTemplate(transactions)
            independent.propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
            independent.execute {
                val scheduled =
                    checkNotNull(db.queryForObject("select clock_timestamp()", Timestamp::class.java)).toInstant()
                assertTrue(scheduled > began)
                val booking =
                    bookings.confirm(id, owner, BookingRequest(round, venue.id, scheduled, 1, UUID.randomUUID()))
                bookings.confirmCompletion(booking.ref, owner)
            }
            val replayed = create(token, body)
            assertTrue(replayed["canReview"].asBoolean())
            assertEquals("REVIEW", replayed["party"]["nextAction"].asString())
        }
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
    fun `실제 검증 테마의 정원 상한 변경과 원본 재시도를 구분한다`() {
        val token = sessions.accessToken(member().value)
        val body = input(4)
        val created = create(token, body)
        val partyId = create(token, input(2))["party"]["id"].asString()
        verifiedCatalog(3)
        assertEquals("INVALID_CAPACITY", call(HttpMethod.POST, PARTIES, token, 400, input(4))["code"].asString())
        val editTooLarge = editBody(input(2)) + ("capacity" to 4)
        assertEquals(
            "INVALID_CAPACITY",
            call(HttpMethod.PUT, "$PARTIES/$partyId", token, 400, editTooLarge)["code"].asString(),
        )
        assertEquals(3, create(token, input(3))["party"]["capacity"].asInt())
        assertEquals(created, create(token, body))
        val themeId = UUID.nameUUIDFromBytes("party-http-theme".toByteArray())
        db.update("update theme set source_url=null,verified_at=null where id=?", themeId)
        assertEquals("INVALID_CAPACITY", call(HttpMethod.POST, PARTIES, token, 400, input(1))["code"].asString())
        assertEquals(created, create(token, body))
    }

    @Test
    fun `기존 5인 파티는 정원을 유지해 수정할 수 있고 정원 증원은 거부한다`() {
        val owner = member()
        val token = sessions.accessToken(owner.value)
        val body = input(4)
        val created = create(token, body)
        val partyId = UUID.fromString(created["party"]["id"].asString())
        val path = "$PARTIES/$partyId"
        db.update("update party set capacity=5 where id=?", partyId)
        val kept = editBody(body) + ("capacity" to 5) + ("name" to "기존 5인 파티")
        val edited = call(HttpMethod.PUT, path, token, 200, kept)
        assertEquals(5, edited["party"]["capacity"].asInt())
        assertEquals("기존 5인 파티", edited["party"]["name"].asString())
        assertEquals(
            "INVALID_CAPACITY",
            call(HttpMethod.PUT, path, token, 400, editBody(body) + ("capacity" to 6))["code"].asString(),
        )
    }

    @Test
    fun `비활성 참여자의 공개 프로필을 제외하고 실제 인원을 유지한다`() {
        val owner = member()
        val other = member()
        val ownerToken = sessions.accessToken(owner.value)
        val otherToken = sessions.accessToken(other.value)
        val created = create(ownerToken)
        val id = PartyId(UUID.fromString(created["party"]["id"].asString()))
        val path = "$PARTIES/${id.value}"
        invitations.answer(other, invitations.invite(id, owner, other).id, Reply.ACCEPTED)
        db.update("update member_account set auth_status='BLOCKED' where id=?", owner.value)
        val detail = call(HttpMethod.GET, path, otherToken, 200)
        assertEquals(2, detail["party"]["memberCount"].asInt())
        assertEquals(owner.value.toString(), detail["party"]["ownerId"].asString())
        assertEquals(1, detail["members"].size())
        assertEquals(other.value.toString(), detail["members"][0]["id"].asString())
        val card = call(HttpMethod.GET, MINE, otherToken, 200)["items"][0]
        assertEquals(2, card["memberCount"].asInt())
        assertEquals(1, card["memberPreview"].size())
        assertEquals(other.value.toString(), card["memberPreview"][0]["id"].asString())
    }

    @Test
    fun `HTTP 활성화 환경의 실제 OpenAPI를 추출한다`() {
        val response = mvc.perform(request(HttpMethod.GET, "/v3/api-docs")).andReturn().response
        assertEquals(200, response.status)
        val schemas = mapper.readTree(response.contentAsByteArray)["components"]["schemas"]
        assertEquals(4, schemas["PartyInput"]["properties"]["capacity"]["maximum"].asInt())
        assertTrue(schemas["PartyEdit"]["properties"]["capacity"].path("maximum").isMissingNode)
        assertTrue(schemas["PartyCard"]["properties"]["capacity"].path("maximum").isMissingNode)
        assertTrue(schemas["PartyPreview"]["properties"]["capacity"].path("maximum").isMissingNode)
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
    @Primary
    fun partyHttpTestProfiles(
        @Qualifier("postgresPublicMemberProfiles") provider: PublicMemberProfiles,
    ) = TestPartyProfiles(provider)
}

// 기본 요청은 실제 DB 제공자에게 위임하고 롤백·잠금 시험에서만 조회 직전 동작을 제어한다.
internal class TestPartyProfiles(
    private val provider: PublicMemberProfiles,
) : PublicMemberProfiles {
    var onRead: () -> Unit = {}

    override fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile> {
        onRead()
        return provider.findAll(ids)
    }
}

internal class PartyHttpActivationTest {
    @Test
    fun `자동 이행을 끈 환경에서는 명시 활성화 없이 HTTP 빈을 등록하지 않는다`() {
        ApplicationContextRunner()
            .withUserConfiguration(PartyHttpApi::class.java)
            .withPropertyValues("spring.flyway.enabled=false")
            .run { context ->
                assertNull(context.startupFailure)
                assertTrue(context.getBeansOfType(PartyHttpApi::class.java).isEmpty())
            }
    }
}
