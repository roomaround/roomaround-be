// 탐색 API의 실제 인증 필터, 응답과 실패 조건을 격리 DB에서 검증한다.
package com.roomaround.view

import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.PublicThemeReviews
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
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.internal.auth.Sessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID

@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
@Transactional
internal class ThemeDiscoveryApiTest {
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

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var reviews: PublicThemeReviews

    private val first = ThemeId(UUID(0, 1))
    private val second = ThemeId(UUID(0, 2))

    private fun seed() {
        val source = VerifiedSource("https://example.org/theme", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.randomUUID()), "ABC 홍대점", "MAPO")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL", "서울"), RegionInput("MAPO", "마포", "SEOUL")),
                listOf(
                    VenueInput(
                        venue,
                        "서울 마포구",
                        source.copy(
                            url = "https://example.org/venue",
                            verifiedAt = Instant.parse("2020-01-01T00:00:00Z"),
                        ),
                        "https://example.org/book",
                    ),
                ),
                listOf(
                    ThemeInput(
                        Theme(first, venue.id, "Room A"),
                        2..4,
                        source,
                        setOf("추리,모험"),
                        "보통",
                        FearLevel.MEDIUM,
                    ),
                    ThemeInput(Theme(second, venue.id, "Room B"), 1..6, source),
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

    @Test
    fun `게스트 응답은 모바일 카드와 지점 상세 형태를 따르고 미확인 값을 유지한다`() {
        seed()
        val filters = get("/api/v1/catalog/filters")
        assertEquals(6, filters["maxCapacity"].asInt())
        assertEquals("SEOUL", filters["regions"][0]["parentCode"].asString())
        val result =
            get(
                "/api/v1/themes",
                params =
                    mapOf(
                        "q" to listOf("a bc"),
                        "regions" to listOf("SEOUL", "OTHER"),
                        "genres" to listOf("추리,모험"),
                    ),
            )
        val card = result["items"][0]
        assertEquals(first.value.toString(), card["id"].asString())
        assertEquals("보통", card["fear"].asString())
        assertEquals(2, card["minPlayers"].asInt())
        assertEquals(true, card["bookmarked"].isNull)
        assertEquals(true, card["averageStars"].isNull)
        assertEquals(0, card["reviewCount"].asInt())
        assertEquals(true, result["nextCursor"].isNull)
        val detail = get("/api/v1/themes/${first.value}")
        assertEquals(card, detail["theme"])
        assertEquals("https://example.org/book", detail["venue"]["bookingUrl"].asString())
        assertEquals("https://example.org/venue", detail["venue"]["sourceUrl"].asString())
        assertEquals("2020-01-01T00:00:00Z", detail["venue"]["verifiedAt"].asString())
        assertEquals("https://example.org/theme", detail["sourceUrl"].asString())
        assertEquals("1970-01-01T00:00:00Z", detail["verifiedAt"].asString())
        assertEquals(0, detail["recentReviews"]["items"].size())
        assertEquals(true, detail["recentReviews"]["nextCursor"].isNull)
        assertEquals(0, get("/api/v1/themes", params = mapOf("players" to listOf("7")))["items"].size())
    }

    @Test
    fun `회원 인증 주체의 찜을 읽고 게스트와 다른 회원의 커서를 거절한다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)
        val other = token(MemberId(UUID.randomUUID()))
        members.bookmark(actor, first, true)
        val result = get("/api/v1/themes", token = access, params = mapOf("limit" to listOf("1")))
        assertEquals(true, result["items"][0]["bookmarked"].asBoolean())
        val cursor = mapOf("cursor" to listOf(result["nextCursor"].asString()))
        val next = get("/api/v1/themes", token = access, params = cursor)
        assertEquals(second.value.toString(), next["items"][0]["id"].asString())
        assertEquals(false, next["items"][0]["bookmarked"].asBoolean())
        for (viewer in listOf(null, other)) {
            assertEquals("INVALID_CURSOR", get("/api/v1/themes", 400, viewer, cursor)["code"].asString())
        }
        assertEquals(
            "INVALID_CURSOR",
            get("/api/v1/themes", 400, access, cursor + ("q" to listOf("A")))["code"].asString(),
        )
        assertEquals(true, get("/api/v1/themes/${first.value}", token = access)["theme"]["bookmarked"].asBoolean())
    }

    @Test
    fun `잘못된 요청과 존재하지 않는 상세는 공통 오류를 반환한다`() {
        val invalid =
            listOf(
                mapOf("q" to listOf("")),
                mapOf("regions" to listOf("")),
                mapOf("regions" to listOf("SEOUL", "SEOUL")),
                mapOf("fearMax" to listOf("미상")),
                mapOf("players" to listOf("0")),
                mapOf("limit" to listOf("")),
                mapOf("limit" to listOf("51")),
                mapOf("limit" to listOf("1", "2")),
            )
        invalid.forEach {
            assertEquals("INVALID_REQUEST", get("/api/v1/themes", 400, params = it)["code"].asString())
        }
        assertEquals(
            "INVALID_CURSOR",
            get("/api/v1/themes", 400, params = mapOf("cursor" to listOf("bad")))["code"].asString(),
        )
        assertEquals("INVALID_REQUEST", get("/api/v1/themes/not-uuid", 400)["code"].asString())
        assertEquals("NOT_FOUND", get("/api/v1/themes/${first.value}", 404)["code"].asString())
        seed()
        assertEquals("INVALID_REQUEST", get("/api/v1/themes/0-0-0-0-1", 400)["code"].asString())
    }

    @Test
    fun `인증 실패는 게스트 조회로 우회되지 않고 공개 범위는 세 GET에 한정된다`() {
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)
        db.update(
            "update login_session set access_until=clock_timestamp()-interval '1 second' where member_id=?",
            actor.value,
        )
        for (path in listOf("/api/v1/themes", "/api/v1/themes/${first.value}", "/api/v1/catalog/filters")) {
            assertEquals("INVALID_TOKEN", get(path, 401, "invalid")["code"].asString())
            assertEquals("ACCESS_EXPIRED", get(path, 401, access)["code"].asString())
        }
        for (path in listOf("/api/v1/members/me", "/api/v1/themes/${first.value}/reviews")) {
            assertEquals("AUTH_REQUIRED", get(path, 401)["code"].asString())
        }
        mvc.post("/api/v1/themes").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `빈 카탈로그와 기존 후기의 실제 별점 및 신규 후기 공개 프로필을 반환한다`() {
        val filters = get("/api/v1/catalog/filters")
        assertEquals(true, filters["maxCapacity"].isNull)
        assertEquals(0, filters["regions"].size())
        assertEquals(0, filters["genres"].size())
        assertEquals(0, filters["difficulties"].size())
        seed()
        val actor = MemberId(UUID.randomUUID())
        token(actor)
        val legacy = community.publish(actor, PostDraft(UUID.randomUUID(), "이전 후기", "본문", 9, first))
        db.update("update post set created_at=null where id=?", legacy.id)
        val old = get("/api/v1/themes/${first.value}")
        assertEquals(1, old["theme"]["reviewCount"].asInt())
        assertEquals(0, old["recentReviews"]["items"].size())
        db.update("update member_account set avatar=? where id=?", "https://example.org/avatar", actor.value)
        val draft = PostDraft(UUID.randomUUID(), "후기 제목", "비공개 본문", 9, first)
        val fresh = community.publish(actor, draft)
        val detail = get("/api/v1/themes/${first.value}")
        val review = detail["recentReviews"]["items"][0]
        assertEquals(fresh.id.toString(), review["postId"].asString())
        assertEquals(actor.value.toString(), review["author"]["id"].asString())
        assertEquals("https://example.org/avatar", review["author"]["avatarUrl"].asString())
        assertEquals("후기 제목", review["title"].asString())
        assertEquals(9, review["halfStars"].asInt())
        assertEquals(false, review["partyLinked"].asBoolean())
        assertEquals(false, review.has("body"))
        assertEquals(false, review.has("partyId"))
        assertEquals(false, review["author"].has("email"))
        val created = Instant.parse(review["createdAt"].asString())
        assertEquals(true, created.isBefore(Instant.now().plusSeconds(1)))
        assertEquals(fresh.id, community.publish(actor, draft).id)
        assertEquals(review, get("/api/v1/themes/${first.value}")["recentReviews"]["items"][0])
        val card = get("/api/v1/themes")["items"][0]
        assertEquals(4.5, card["averageStars"].asDouble())
        assertEquals(2, card["reviewCount"].asInt())
        assertEquals(0, get("/api/v1/themes/${second.value}")["recentReviews"]["items"].size())
    }

    @Test
    fun `HTTP 미리보기의 마지막 커서로 확인된 다음 후기를 읽는다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)
        val ids =
            (1..4)
                .map {
                    community.publish(actor, PostDraft(UUID.randomUUID(), "후기 $it", "본문", 8, first)).id.also { post ->
                        db.update(
                            "update post set created_at=? where id=?",
                            java.sql.Timestamp.from(Instant.EPOCH),
                            post,
                        )
                    }
                }.sortedByDescending { it.toString() }
        val detail = get("/api/v1/themes/${first.value}", token = access)
        val preview = detail["recentReviews"]
        val items = preview["items"]
        assertEquals(3, items.size())
        assertEquals(ids.take(3).map { it.toString() }, (0 until items.size()).map { items[it]["postId"].asString() })
        val cursor = preview["nextCursor"].asString()
        val next = reviews.page(first, actor.value, cursor)
        assertEquals(ids.takeLast(1), next.items.map { it.postId })
        assertEquals(null, next.nextCursor)
    }

    @Test
    fun `실제 OpenAPI에 선택 인증과 오류가 표시된다`() {
        val doc = get("/v3/api-docs")
        val paths = doc["paths"]
        val search = paths["/api/v1/themes"]["get"]
        assertEquals("themes", search["operationId"].asString())
        assertEquals(0, search["security"][0].size())
        assertEquals(true, search["security"][1].has("serviceToken"))
        assertEquals("INVALID_REQUEST, INVALID_CURSOR", search["responses"]["400"]["description"].asString())
        assertEquals(true, paths["/api/v1/catalog/filters"]["get"]["security"][1].has("serviceToken"))
        val detail = paths["/api/v1/themes/{themeId}"]["get"]
        assertEquals("NOT_FOUND", detail["responses"]["404"]["description"].asString())
        assertEquals(true, search["responses"]["401"]["headers"].has("WWW-Authenticate"))
        val genres = search["parameters"].single { it["name"].asString() == "genres" }["schema"]
        assertEquals(50, genres["maxItems"].asInt())
        assertEquals(true, genres["uniqueItems"].asBoolean())
        assertEquals(64, genres["items"]["maxLength"].asInt())
        assertEquals(3, doc["components"]["schemas"]["ReviewPreview"]["properties"]["items"]["maxItems"].asInt())
        val review = doc["components"]["schemas"]["ReviewCard"]["properties"]
        assertEquals(false, review.has("body"))
        assertEquals(true, review.has("createdAt"))
        val filters = doc["components"]["schemas"]["Filters"]
        assertEquals(true, filters["required"].any { it.asString() == "maxCapacity" })
        assertEquals(true, filters["properties"]["maxCapacity"]["type"].any { it.asString() == "null" })
        val venue = doc["components"]["schemas"]["Venue"]
        assertEquals(true, venue["required"].any { it.asString() == "sourceUrl" })
        assertEquals(true, venue["required"].any { it.asString() == "verifiedAt" })
    }
}
