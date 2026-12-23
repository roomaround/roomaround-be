// 테마 찜 저장, 해제, 최근 저장 순 커서 목록과 탐색 일치를 격리 DB에서 검증한다.
package com.roomaround.view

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
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.internal.auth.Sessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
@Transactional
internal class BookmarkHttpApiTest {
    @TestConfiguration(proxyBeanMethods = false)
    class Database {
        @Bean
        @ServiceConnection
        fun postgres() =
            PostgreSQLContainer("postgres:17-alpine").apply {
                System.getenv("AO_SESSION_ID")?.let { withLabel("ao.session", it) }
            }
    }

    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var sessions: Sessions

    private val first = ThemeId(UUID(0, 1))
    private val second = ThemeId(UUID(0, 2))
    private val third = ThemeId(UUID(0, 3))
    private val fourth = ThemeId(UUID(0, 4))

    private fun seed() {
        val source = VerifiedSource("https://example.org/theme", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.randomUUID()), "열쇠방 홍대점", "SEOUL-MAPO")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL", "서울"), RegionInput("SEOUL-MAPO", "마포구", "SEOUL")),
                listOf(
                    VenueInput(
                        venue,
                        "서울 마포구 예시로 10",
                        source.copy(url = "https://example.org/venue"),
                        "https://example.org/book",
                    ),
                ),
                listOf(
                    ThemeInput(
                        Theme(first, venue.id, "테마 1", 3600),
                        2..5,
                        source,
                        setOf("추리"),
                        "보통",
                        FearLevel.LOW,
                    ),
                    ThemeInput(Theme(second, venue.id, "테마 2", 3600), 2..5, source),
                    ThemeInput(Theme(third, venue.id, "테마 3", 3600), 2..5, source),
                    ThemeInput(Theme(fourth, venue.id, "테마 4", 3600), 2..5, source),
                ),
            ),
        )
    }

    private fun token(member: MemberId): String {
        members.register(
            Identity("test", member.value.toString()),
            Member(member, "회원" + member.value.toString().take(6)),
        )
        db.update(
            "update member_account set auth_status='ACTIVE',email=? where id=?",
            "${member.value}@example.org",
            member.value,
        )
        return sessions.issue(member.value).accessToken
    }

    private fun get(
        path: String,
        expected: Int = 200,
        token: String? = null,
        params: Map<String, List<String>> = emptyMap(),
    ): JsonNode {
        val response =
            mvc
                .get(path) {
                    if (token != null) header("Authorization", "Bearer $token")
                    params.forEach { (key, values) -> param(key, *values.toTypedArray()) }
                }.andReturn()
                .response
        assertEquals(expected, response.status, response.contentAsString)
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun put(
        path: String,
        expected: Int = 204,
        token: String? = null,
    ): String {
        val response =
            mvc
                .put(path) {
                    if (token != null) header("Authorization", "Bearer $token")
                }.andReturn()
                .response
        assertEquals(expected, response.status, response.contentAsString)
        return response.contentAsString
    }

    private fun delete(
        path: String,
        expected: Int = 204,
        token: String? = null,
    ): String {
        val response =
            mvc
                .delete(path) {
                    if (token != null) header("Authorization", "Bearer $token")
                }.andReturn()
                .response
        assertEquals(expected, response.status, response.contentAsString)
        return response.contentAsString
    }

    @Test
    fun `중복 저장과 해제를 안전하게 처리하고 검색 및 상세의 찜 상태와 일치시킨다`() {
        seed()
        val actor = token(MemberId(UUID.randomUUID()))
        val empty = get("/api/v1/members/me/bookmarks", token = actor)
        assertEquals(0, empty["items"].size())
        assertTrue(empty["nextCursor"].isNull)

        // 저장 전 상태 확인
        assertEquals(false, get("/api/v1/themes/${first.value}", token = actor)["theme"]["bookmarked"].asBoolean())
        assertEquals(false, get("/api/v1/themes", token = actor)["items"][0]["bookmarked"].asBoolean())

        // 저장 및 중복 저장
        assertEquals("", put("/api/v1/members/me/bookmarks/${first.value}", 204, actor))
        val savedAtBefore =
            db.queryForObject(
                "select saved_at from bookmark where theme_id=?",
                Timestamp::class.java,
                first.value,
            )
        assertEquals("", put("/api/v1/members/me/bookmarks/${first.value}", 204, actor))
        val savedAtAfter =
            db.queryForObject(
                "select saved_at from bookmark where theme_id=?",
                Timestamp::class.java,
                first.value,
            )
        assertEquals(savedAtBefore, savedAtAfter)

        // 목록, 검색, 상세 모두 true
        val listed = get("/api/v1/members/me/bookmarks", token = actor)
        assertEquals(1, listed["items"].size())
        assertEquals(first.value.toString(), listed["items"][0]["id"].asString())
        assertEquals(true, listed["items"][0]["bookmarked"].asBoolean())
        assertEquals(true, get("/api/v1/themes/${first.value}", token = actor)["theme"]["bookmarked"].asBoolean())
        assertEquals(true, get("/api/v1/themes", token = actor)["items"][0]["bookmarked"].asBoolean())
        assertTrue(get("/api/v1/themes/${first.value}")["theme"]["bookmarked"].isNull)

        // 해제 및 중복 해제
        assertEquals("", delete("/api/v1/members/me/bookmarks/${first.value}", 204, actor))
        assertEquals("", delete("/api/v1/members/me/bookmarks/${first.value}", 204, actor))
        assertEquals(0, get("/api/v1/members/me/bookmarks", token = actor)["items"].size())
        assertEquals(false, get("/api/v1/themes/${first.value}", token = actor)["theme"]["bookmarked"].asBoolean())
        assertEquals(false, get("/api/v1/themes", token = actor)["items"][0]["bookmarked"].asBoolean())
    }

    @Test
    fun `같은 저장 시각의 항목도 커서로 누락 없이 조회하고 사용자별로 격리한다`() {
        seed()
        val actorId = MemberId(UUID.randomUUID())
        val actor = token(actorId)
        val other = token(MemberId(UUID.randomUUID()))

        listOf(first, second, third, fourth).forEach {
            put("/api/v1/members/me/bookmarks/${it.value}", 204, actor)
        }
        put("/api/v1/members/me/bookmarks/${second.value}", 204, other)

        // 1, 2, 3은 같은 시각으로, 4는 더 최근 시각으로 고정한다.
        val tied = Timestamp.from(Instant.parse("2026-06-01T10:00:00Z"))
        val latest = Timestamp.from(Instant.parse("2026-06-01T10:00:05Z"))
        db.update(
            "update bookmark set saved_at=? where member_id=? and theme_id in (?,?,?)",
            tied,
            actorId.value,
            first.value,
            second.value,
            third.value,
        )
        db.update(
            "update bookmark set saved_at=? where member_id=? and theme_id=?",
            latest,
            actorId.value,
            fourth.value,
        )

        val collected = mutableListOf<String>()
        var cursor: String? = null
        var firstCursor: String? = null
        do {
            val params =
                buildMap {
                    put("limit", listOf("2"))
                    if (cursor != null) put("cursor", listOf(cursor))
                }
            val page = get("/api/v1/members/me/bookmarks", token = actor, params = params)
            page["items"].forEach { collected += it["id"].asString() }
            cursor = if (page["nextCursor"].isNull) null else page["nextCursor"].asString()
            if (firstCursor == null) firstCursor = cursor
        } while (cursor != null)

        assertEquals(
            listOf(fourth.value, third.value, second.value, first.value).map { it.toString() },
            collected,
        )

        // 다른 회원은 본인 항목만 보고 타인 커서를 사용할 수 없다.
        val otherList = get("/api/v1/members/me/bookmarks", token = other)
        val otherItems = otherList["items"]
        assertEquals(
            listOf(second.value.toString()),
            (0 until otherItems.size()).map { otherItems[it]["id"].asString() },
        )
        val invalidCursor =
            get(
                "/api/v1/members/me/bookmarks",
                400,
                other,
                mapOf("cursor" to listOf(checkNotNull(firstCursor))),
            )
        assertEquals("INVALID_CURSOR", invalidCursor["code"].asString())
    }

    @Test
    fun `해제 후 다시 저장하면 최근 저장 순 맨 위로 이동한다`() {
        seed()
        val actorId = MemberId(UUID.randomUUID())
        val actor = token(actorId)
        put("/api/v1/members/me/bookmarks/${first.value}", 204, actor)
        put("/api/v1/members/me/bookmarks/${second.value}", 204, actor)
        db.update(
            "update bookmark set saved_at=? where member_id=? and theme_id=?",
            Timestamp.from(Instant.parse("2026-06-01T10:00:00Z")),
            actorId.value,
            first.value,
        )
        db.update(
            "update bookmark set saved_at=? where member_id=? and theme_id=?",
            Timestamp.from(Instant.parse("2026-06-01T10:00:05Z")),
            actorId.value,
            second.value,
        )
        assertEquals(
            second.value.toString(),
            get("/api/v1/members/me/bookmarks", token = actor)["items"][0]["id"].asString(),
        )

        delete("/api/v1/members/me/bookmarks/${first.value}", 204, actor)
        put("/api/v1/members/me/bookmarks/${first.value}", 204, actor)
        assertEquals(
            first.value.toString(),
            get("/api/v1/members/me/bookmarks", token = actor)["items"][0]["id"].asString(),
        )
    }

    @Test
    fun `인증 실패와 잘못된 요청 및 없는 테마를 거부한다`() {
        seed()
        val actorId = MemberId(UUID.randomUUID())
        val actor = token(actorId)

        // 미인증
        assertEquals("AUTH_REQUIRED", get("/api/v1/members/me/bookmarks", 401)["code"].asString())
        val unauthPut = mvc.put("/api/v1/members/me/bookmarks/${first.value}").andReturn().response
        assertEquals(401, unauthPut.status)
        val unauthDel = mvc.delete("/api/v1/members/me/bookmarks/${first.value}").andReturn().response
        assertEquals(401, unauthDel.status)

        // 잘못된 토큰
        assertEquals("INVALID_TOKEN", get("/api/v1/members/me/bookmarks", 401, "invalid")["code"].asString())

        // 잘못된 파라미터와 커서
        listOf(
            mapOf("limit" to listOf("0")),
            mapOf("limit" to listOf("51")),
            mapOf("limit" to listOf("")),
            mapOf("limit" to listOf("1", "2")),
            mapOf("cursor" to listOf("")),
        ).forEach {
            assertEquals("INVALID_REQUEST", get("/api/v1/members/me/bookmarks", 400, actor, it)["code"].asString())
        }
        assertEquals(
            "INVALID_CURSOR",
            get("/api/v1/members/me/bookmarks", 400, actor, mapOf("cursor" to listOf("bad")))["code"].asString(),
        )

        // 잘못된 UUID 및 없는 테마
        put("/api/v1/members/me/bookmarks/not-uuid", 400, actor)
        delete("/api/v1/members/me/bookmarks/0-0-0-0-1", 400, actor)
        val unknown = UUID.randomUUID()
        val missingPut = put("/api/v1/members/me/bookmarks/$unknown", 404, actor)
        assertEquals("NOT_FOUND", mapper.readTree(missingPut)["code"].asString())
        val missingDel = delete("/api/v1/members/me/bookmarks/$unknown", 404, actor)
        assertEquals("NOT_FOUND", mapper.readTree(missingDel)["code"].asString())

        // 만료된 토큰
        db.update(
            "update login_session set access_until=clock_timestamp()-interval '1 second' where member_id=?",
            actorId.value,
        )
        assertEquals("ACCESS_EXPIRED", get("/api/v1/members/me/bookmarks", 401, actor)["code"].asString())
    }

    @Test
    fun `실제 OpenAPI에 찜 세 연산과 상태 코드가 반영된다`() {
        val doc = get("/v3/api-docs")
        val paths = doc["paths"]
        val listOp = paths["/api/v1/members/me/bookmarks"]["get"]
        assertEquals("bookmarks", listOp["operationId"].asString())
        assertEquals("INVALID_REQUEST, INVALID_CURSOR", listOp["responses"]["400"]["description"].asString())
        assertTrue(listOp["responses"]["401"]["headers"].has("WWW-Authenticate"))
        assertEquals("FORBIDDEN", listOp["responses"]["403"]["description"].asString())

        val addOp = paths["/api/v1/members/me/bookmarks/{themeId}"]["put"]
        assertEquals("addBookmark", addOp["operationId"].asString())
        assertTrue(addOp["responses"].has("204"))
        assertEquals("NOT_FOUND", addOp["responses"]["404"]["description"].asString())

        val removeOp = paths["/api/v1/members/me/bookmarks/{themeId}"]["delete"]
        assertEquals("removeBookmark", removeOp["operationId"].asString())
        assertTrue(removeOp["responses"].has("204"))
        assertEquals("NOT_FOUND", removeOp["responses"]["404"]["description"].asString())
    }
}
