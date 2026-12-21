// 테스트 전용 목록에서 실제 인증 필터, 공통 MVC 오류와 PostgreSQL 키 조회를 검증한다.
package com.roomaround.api

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.MemberTestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestComponent
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, CursorTestApi::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
@Transactional
internal class CursorHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Test
    fun `동일 시각과 새 항목의 삽입에도 다음 페이지에서 기존 항목을 반복하지 않는다`() {
        val member = member()
        val token = sessions.accessToken(member)
        val time = Instant.parse("2026-12-21T00:00:00Z")
        (1..51).forEach { record(member, it, time) }
        val first = list(member, token)
        assertEquals((51 downTo 32).map { id(it).toString() }, ids(first))
        val cursor = first["nextCursor"].asString()

        record(member, 52, time)
        record(member, 53, time.plusSeconds(1))
        val next = list(member, token, cursor, 50)
        assertEquals((31 downTo 1).map { id(it).toString() }, ids(next))
        assertTrue(next["nextCursor"].isNull)
        assertTrue(ids(first).intersect(ids(next).toSet()).isEmpty())

        val refreshed = list(member, token, limit = 50)
        assertEquals(id(53).toString(), ids(refreshed).first())
        assertEquals(50, ids(refreshed).size)
        assertEquals(3, ids(list(member, token, refreshed["nextCursor"].asString())).size)
    }

    @Test
    fun `잘못된 커서와 바뀐 필터를 400으로 반환하고 비공개 대상은 404로 숨긴다`() {
        val owner = member()
        val other = member()
        val ownerToken = sessions.accessToken(owner)
        val otherToken = sessions.accessToken(other)
        record(owner, 1, Instant.EPOCH)
        record(owner, 2, Instant.EPOCH)
        val cursor = list(owner, ownerToken, limit = 1)["nextCursor"].asString()
        val another = recordsPath(other)
        val path = recordsPath(owner)
        val first = problem(path, ownerToken, 400, "INVALID_CURSOR", mapOf("cursor" to ""))
        val changed = problem(path, ownerToken, 400, "INVALID_CURSOR", mapOf("cursor" to cursor, "escaped" to "true"))
        val stolen = problem(another, otherToken, 400, "INVALID_CURSOR", mapOf("cursor" to cursor))
        val hidden = problem(path, otherToken, 404, "NOT_FOUND", mapOf("cursor" to cursor))
        val malformed = problem(path, otherToken, 404, "NOT_FOUND", mapOf("cursor" to "malformed"))
        val missing = problem(recordsPath(UUID.randomUUID()), otherToken, 404, "NOT_FOUND")
        assertEquals(hidden["title"], missing["title"])
        assertEquals(hidden["errors"], missing["errors"])
        val requestIds = listOf(first, changed, stolen, hidden, malformed, missing).map { it["requestId"].asString() }
        assertEquals(6, requestIds.toSet().size)
        problem(path, ownerToken, 400, "INVALID_REQUEST", mapOf("limit" to "51"))
        problem(path, ownerToken, 400, "INVALID_REQUEST", mapOf("limit" to "invalid"))
        assertTrue(list(other, otherToken)["nextCursor"].isNull)
        assertTrue(list(other, otherToken)["items"].isEmpty)
    }

    @Test
    fun `인증 누락과 만료 무효 토큰 및 권한 오류를 서로 구별한다`() {
        val owner = member()
        val participant = member()
        val outsider = member()
        val party = UUID.randomUUID()
        db.update("insert into party(id,owner_id,capacity) values (?,?,2)", party, owner)
        db.update("insert into participant(party_id,member_id) values (?,?),(?,?)", party, owner, party, participant)
        val path = "/api/v1/test/parties/$party/owner"
        val token = sessions.accessToken(participant)
        val outsiderToken = sessions.accessToken(outsider)
        val forbidden = problem(path, token, 403, "FORBIDDEN")
        val hidden = problem(path, outsiderToken, 404, "NOT_FOUND")
        val missing = problem(path, null, 401, "AUTH_REQUIRED")
        val invalid = problem(path, "invalid", 401, "INVALID_TOKEN")
        db.update("update login_session set access_until=clock_timestamp() where member_id=?", participant)
        val expired = problem(path, token, 401, "ACCESS_EXPIRED")
        assertEquals(5, listOf(forbidden, hidden, missing, invalid, expired).map { it["requestId"] }.toSet().size)
    }

    private fun member(): UUID =
        UUID.randomUUID().also {
            db.update(
                "insert into member_account(id,nickname,email,auth_status) values (?,?,?,'ACTIVE')",
                it,
                "$it",
                "$it@example.org",
            )
        }

    private fun id(number: Int): UUID = UUID(0, number.toLong())

    private fun record(
        owner: UUID,
        number: Int,
        time: Instant,
    ) {
        db.update(
            """insert into play_record(id,member_id,venue_name,played_at,escaped,elapsed_seconds,remaining_seconds,hints)
               values (?,?,'test',?,true,60,60,0)""",
            id(number),
            owner,
            Timestamp.from(time),
        )
    }

    private fun list(
        owner: UUID,
        token: String,
        cursor: String? = null,
        limit: Int? = null,
    ): JsonNode {
        val response =
            mvc
                .get(recordsPath(owner)) {
                    header("Authorization", "Bearer $token")
                    cursor?.let { param("cursor", it) }
                    limit?.let { param("limit", it.toString()) }
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.nextCursor") { hasJsonPath() }
                }.andReturn()
                .response
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun problem(
        path: String,
        token: String?,
        statusCode: Int,
        code: String,
        params: Map<String, String> = emptyMap(),
    ): JsonNode {
        val response =
            mvc
                .get(path) {
                    token?.let { header("Authorization", "Bearer $it") }
                    header("X-Request-Id", "client-value")
                    params.forEach { (key, value) -> param(key, value) }
                }.andExpect {
                    status { isEqualTo(statusCode) }
                    content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                    jsonPath("$.status") { value(statusCode) }
                    jsonPath("$.code") { value(code) }
                    jsonPath("$.title") { isString() }
                    jsonPath("$.requestId") { isString() }
                    jsonPath("$.errors") { isArray() }
                }.andReturn()
                .response
        val body = mapper.readTree(response.contentAsByteArray)
        UUID.fromString(body["requestId"].asString())
        assertNotEquals("client-value", body["requestId"].asString())
        val challenge =
            when (code) {
                "AUTH_REQUIRED" -> "Bearer"
                "ACCESS_EXPIRED", "INVALID_TOKEN" -> INVALID_TOKEN_CHALLENGE
                else -> null
            }
        assertEquals(challenge, response.getHeader("WWW-Authenticate"))
        assertNull(response.getHeader("Retry-After"))
        return body
    }

    private fun recordsPath(owner: UUID) = "/api/v1/test/members/$owner/records"

    private fun ids(page: JsonNode) = page["items"].values().map { it["id"].asString() }

    private companion object {
        const val INVALID_TOKEN_CHALLENGE = "Bearer error=\"invalid_token\""
    }
}

@TestComponent
@RestController
internal class CursorTestApi(
    private val pages: CursorPages,
    private val db: JdbcTemplate,
) {
    @GetMapping("/api/v1/test/members/{owner}/records")
    fun records(
        @PathVariable owner: UUID,
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
        @RequestParam(required = false) escaped: Boolean?,
    ): CursorPage<Record> {
        val viewer = UUID.fromString(principal.name)
        val filters = escaped?.let { mapOf("escaped" to listOf(it.toString())) }.orEmpty()
        val scope = CursorScope("records/$owner", viewer, filters, "playedAt:desc,id:desc")
        return pages.page(
            CursorRequest(scope, cursor, limit),
            authorize = { if (viewer != owner) throw ApiFailure(404, "NOT_FOUND") },
            fetch = { after, size -> fetch(owner, escaped, after, size) },
            position = { CursorPosition(listOf(it.playedAt.toString()), it.id.toString()) },
        )
    }

    private fun fetch(
        owner: UUID,
        escaped: Boolean?,
        after: CursorPosition?,
        size: Int,
    ): List<Record> {
        val time = after?.let { Timestamp.from(Instant.parse(it.values.single())) }
        return db.query(
            """select id,played_at from play_record where member_id=?
               and (?::boolean is null or escaped=?)
               and (?::timestamptz is null or (played_at,id)<(?,?))
               order by played_at desc,id desc limit ?""",
            { row, _ -> Record(row.getObject("id", UUID::class.java), row.getTimestamp("played_at").toInstant()) },
            owner,
            escaped,
            escaped,
            time,
            time,
            after?.let { UUID.fromString(it.id) },
            size,
        )
    }

    @GetMapping("/api/v1/test/parties/{partyId}/owner")
    fun owner(
        @PathVariable partyId: UUID,
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
    ) {
        val viewer = UUID.fromString(principal.name)
        val owner =
            db
                .query(
                    """select owner_id from party join participant on party.id=participant.party_id
                       where party.id=? and member_id=?""",
                    { row, _ -> row.getObject("owner_id", UUID::class.java) },
                    partyId,
                    viewer,
                ).singleOrNull() ?: throw ApiFailure(404, "NOT_FOUND")
        if (viewer != owner) throw ApiFailure(403, "FORBIDDEN")
    }

    data class Record(
        val id: UUID,
        val playedAt: Instant,
    )
}
