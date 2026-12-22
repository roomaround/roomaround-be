// 격리 DB와 접근 토큰으로 예약 안내문 초안 추출 API의 권한, 검증, 무저장, 비로깅을 검증한다.
package com.roomaround.view

import ch.qos.logback.classic.Logger
import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.slf4j.LoggerFactory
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
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class BookingPreviewHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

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

    private data class Fixture(
        val party: PartyId,
        val ownerToken: String,
        val guestToken: String,
        val outsiderToken: String,
    ) {
        val path get() = "/api/v1/parties/${party.value}/booking/preview"
    }

    private fun fixture(): Fixture {
        val owner = member()
        val guest = member()
        val outsider = member()
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        return Fixture(
            party,
            sessions.accessToken(owner.value),
            sessions.accessToken(guest.value),
            sessions.accessToken(outsider.value),
        )
    }

    private fun callRaw(
        path: String,
        token: String?,
        status: Int,
        rawJson: String,
    ): Pair<JsonNode, String?> {
        val req =
            request(HttpMethod.POST, path)
                .contentType("application/json")
                .content(rawJson)
        token?.let { req.header("Authorization", "Bearer $it") }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        if (status >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        }
        return mapper.readTree(response.contentAsByteArray) to response.getHeader("WWW-Authenticate")
    }

    private fun call(
        path: String,
        token: String?,
        status: Int,
        body: Map<String, Any?>,
    ): Pair<JsonNode, String?> = callRaw(path, token, status, mapper.writeValueAsString(body))

    @Test
    fun `방장은 안내문에서 초안을 추출하고 예약을 저장하거나 원문을 로그에 남기지 않는다`() {
        val f = fixture()
        val bookingCountBefore = db.queryForObject("select count(*) from booking", Int::class.java)
        val rootLogger = LoggerFactory.getLogger(org.slf4j.Logger.ROOT_LOGGER_NAME) as Logger
        val appender = ListAppender<ILoggingEvent>().apply { start() }
        rootLogger.addAppender(appender)
        try {
            val marker = "SYNTHETIC-PREVIEW-NO-LOG"
            val (full, _) = call(f.path, f.ownerToken, 200, mapOf("text" to "열쇠방 홍대점 2027년 1월 20일 18시 2명 $marker"))
            assertEquals("열쇠방 홍대점", full["venueName"].asString())
            assertEquals("2027-01-20T09:00:00Z", full["scheduledAt"].asString())
            assertEquals(2, full["headcount"].asInt())
            assertEquals(0, full["missing"].size())

            val (partial, _) = call(f.path, f.ownerToken, 200, mapOf("text" to "열쇠방 홍대점 2027년 1월 20일 18시"))
            assertEquals("열쇠방 홍대점", partial["venueName"].asString())
            assertEquals("2027-01-20T09:00:00Z", partial["scheduledAt"].asString())
            assertTrue(partial["headcount"].isNull)
            assertEquals(listOf("HEADCOUNT"), partial["missing"].values().map { it.asString() })

            val bookingCountAfter = db.queryForObject("select count(*) from booking", Int::class.java)
            assertEquals(bookingCountBefore, bookingCountAfter)
            assertFalse(appender.list.any { it.formattedMessage.contains(marker) })
        } finally {
            rootLogger.detachAppender(appender)
            appender.stop()
        }
    }

    @Test
    fun `방장이 아닌 참여자, 비참여자, 미인증 요청과 잘못된 입력을 거부한다`() {
        val f = fixture()
        val valid = mapOf("text" to "열쇠방 홍대점 2027년 1월 20일 18시 2명")

        val (unauth, challenge) = call(f.path, null, 401, valid)
        assertEquals("AUTH_REQUIRED", unauth["code"].asString())
        assertEquals("Bearer", challenge)

        assertEquals("FORBIDDEN", call(f.path, f.guestToken, 403, valid).first["code"].asString())
        assertEquals("NOT_FOUND", call(f.path, f.outsiderToken, 404, valid).first["code"].asString())
        assertEquals("NOT_FOUND", call(f.path, f.outsiderToken, 404, mapOf("text" to "   ")).first["code"].asString())
        val missingParty = "/api/v1/parties/${UUID.randomUUID()}/booking/preview"
        assertEquals("NOT_FOUND", call(missingParty, f.ownerToken, 404, valid).first["code"].asString())

        assertEquals(
            "INVALID_REQUEST",
            call(f.path, f.ownerToken, 400, mapOf("text" to "   ")).first["code"].asString(),
        )
        assertEquals(
            "INVALID_REQUEST",
            call(f.path, f.ownerToken, 400, mapOf("text" to "가".repeat(3001))).first["code"].asString(),
        )
        assertEquals("INVALID_REQUEST", callRaw(f.path, f.ownerToken, 400, "{}").first["code"].asString())
        assertEquals(
            "INVALID_REQUEST",
            callRaw(f.path, f.ownerToken, 400, """{"text":"x","extra":1}""").first["code"].asString(),
        )
        assertEquals(
            "INVALID_REQUEST",
            callRaw(f.path, f.ownerToken, 400, """{"text":123}""").first["code"].asString(),
        )
        assertEquals(
            "INVALID_REQUEST",
            call("/api/v1/parties/not-a-uuid/booking/preview", f.ownerToken, 400, valid).first["code"].asString(),
        )
    }

    @Test
    fun `OpenAPI 문서에 parseBooking 계약과 보안·오류 응답을 노출한다`() {
        val response = mvc.perform(request(HttpMethod.GET, "/v3/api-docs")).andReturn().response
        assertEquals(200, response.status)
        val doc = mapper.readTree(response.contentAsByteArray)
        val op = doc["paths"]["/api/v1/parties/{partyId}/booking/preview"]["post"]
        assertEquals("parseBooking", op["operationId"].asString())
        assertTrue(op["responses"].has("200"))
        assertTrue(op["responses"].has("400"))
        assertTrue(op["responses"].has("401"))
        assertTrue(op["responses"].has("403"))
        assertTrue(op["responses"].has("404"))
        assertTrue(op["responses"].has("500"))
    }
}
