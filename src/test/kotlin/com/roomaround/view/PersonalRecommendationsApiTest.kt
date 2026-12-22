// 개인 추천 목록 API의 취향 필터, 플레이 이력 제외, 안정적 페이지네이션, 오류 응답과 OpenAPI 계약을 검증한다.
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
import com.roomaround.member.Preferences
import com.roomaround.member.internal.auth.Sessions
import com.roomaround.party.BookingRef
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Parties
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import org.springframework.test.web.servlet.get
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
internal class PersonalRecommendationsApiTest {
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

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var playRecords: PlayRecords

    private val t1 = ThemeId(UUID(0, 1))
    private val t2 = ThemeId(UUID(0, 2))
    private val t3 = ThemeId(UUID(0, 3))
    private val t4 = ThemeId(UUID(0, 4))
    private val t5 = ThemeId(UUID(0, 5))
    private val t6 = ThemeId(UUID(0, 6))
    private val mapoVenueId = VenueId(UUID(0, 101))
    private val busanVenueId = VenueId(UUID(0, 102))

    private fun seed() {
        val source = VerifiedSource("https://example.org/theme", Instant.EPOCH)
        val mapo = Venue(mapoVenueId, "마포점", "SEOUL-MAPO")
        val busan = Venue(busanVenueId, "부산점", "BUSAN")
        ingestion.upsert(
            CatalogBatch(
                listOf(
                    RegionInput("SEOUL", "서울"),
                    RegionInput("SEOUL-MAPO", "마포구", "SEOUL"),
                    RegionInput("BUSAN", "부산"),
                    RegionInput("DAEGU", "대구"),
                ),
                listOf(
                    VenueInput(mapo, "서울 마포구", source, "https://example.org/book"),
                    VenueInput(busan, "부산 해운대구", source, null),
                ),
                listOf(
                    ThemeInput(Theme(t1, mapo.id, "추리 보통", 3600), 2..4, source, setOf("추리"), "보통", FearLevel.LOW),
                    ThemeInput(Theme(t2, mapo.id, "추리 어려움", 3600), 2..4, source, setOf("추리"), "어려움", FearLevel.MEDIUM),
                    ThemeInput(Theme(t3, mapo.id, "모험 보통", 3600), 2..4, source, setOf("모험"), "보통", FearLevel.LOW),
                    ThemeInput(Theme(t4, mapo.id, "공포 높음", 3600), 2..4, source, setOf("추리"), "보통", FearLevel.HIGH),
                    ThemeInput(Theme(t5, mapo.id, "공포 미상", 3600), 2..4, source, setOf("추리"), "보통", null),
                    ThemeInput(Theme(t6, busan.id, "부산 추리", 3600), 2..4, source, setOf("추리"), "보통", FearLevel.LOW),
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

    private fun recordPlayedTheme(
        member: MemberId,
        theme: ThemeId,
        withPlayRecord: Boolean = true,
        confirmCompletion: Boolean = false,
    ) {
        val scheduledAt = Instant.now().plusSeconds(3600)
        val partyId = parties.create(member, 1, scheduledAt)
        val round = parties.recommend(partyId, member, listOf(theme))
        parties.selectOnly(partyId, member, round.roundId)
        val request =
            BookingRequest(
                roundId = round.roundId,
                venueId = if (theme == t6) busanVenueId else mapoVenueId,
                scheduledAt = scheduledAt,
                headcount = 1,
                requestId = UUID.randomUUID(),
            )
        bookings.confirm(partyId, member, request)
        val past = Instant.now().minusSeconds(7200)
        db.update("update booking set scheduled_at=? where party_id=?", Timestamp.from(past), partyId.value)
        if (confirmCompletion) {
            db.update("update booking set duration_seconds=null where party_id=?", partyId.value)
            bookings.confirmCompletion(BookingRef(partyId, request.requestId), member)
        }
        if (withPlayRecord) {
            playRecords.record(
                member,
                BookingRef(partyId, request.requestId),
                Performance(elapsedSeconds = 2400, remainingSeconds = 1200, hints = 1, escaped = true),
            )
        }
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
    fun `선호 지역과 공포 상한을 적용하고 미상 공포도와 타인 기록이 아닌 본인 플레이 이력을 제외한다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val other = MemberId(UUID.randomUUID())
        val access = token(actor)
        token(other)
        members.setPreferences(
            actor,
            Preferences(setOf("추리"), setOf("보통"), FearLevel.MEDIUM.label, setOf("SEOUL")),
        )
        members.bookmark(actor, t2, true)
        recordPlayedTheme(actor, t1, withPlayRecord = true)
        recordPlayedTheme(other, t2, withPlayRecord = true)

        val result = get("/api/v1/members/me/recommendations", token = access)
        val items = result["items"]
        // t1: played by actor -> excluded
        // t4: HIGH fear (> MEDIUM) -> excluded
        // t5: null fear with cap -> excluded
        // t6: BUSAN (outside SEOUL) -> excluded
        // t2: genre match (score 0.5), t3: difficulty match (score 0.5) -> tie broken by UUID asc
        assertEquals(
            listOf(t2.value.toString(), t3.value.toString()),
            (0 until items.size()).map { items[it]["theme"]["id"].asString() },
        )
        assertTrue(items[0]["theme"]["bookmarked"].asBoolean())
        assertFalse(items[1]["theme"]["bookmarked"].asBoolean())
        assertEquals(
            listOf("선호 장르 일치", "선호 지역 일치", "공포도 한도 이내"),
            items[0]["reasons"].list().map { it.asString() },
        )
        assertEquals(
            listOf("선호 난이도 일치", "선호 지역 일치", "공포도 한도 이내"),
            items[1]["reasons"].list().map { it.asString() },
        )
        assertTrue(result["nextCursor"].isNull)
    }

    @Test
    fun `종료 확인된 예약도 플레이 이력으로 제외하고 결과가 없으면 빈자리를 채우지 않는다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)
        members.setPreferences(
            actor,
            Preferences(setOf("추리"), setOf("보통"), FearLevel.LOW.label, setOf("SEOUL-MAPO")),
        )
        recordPlayedTheme(actor, t1, withPlayRecord = false, confirmCompletion = true)
        val single = get("/api/v1/members/me/recommendations", token = access, params = mapOf("limit" to listOf("2")))
        assertEquals(listOf(t3.value.toString()), single["items"].list().map { it["theme"]["id"].asString() })
        assertTrue(single["nextCursor"].isNull)

        members.setPreferences(
            actor,
            Preferences(setOf("추리"), setOf("보통"), FearLevel.MEDIUM.label, setOf("DAEGU")),
        )
        val empty = get("/api/v1/members/me/recommendations", token = access)
        assertEquals(0, empty["items"].size())
        assertTrue(empty["nextCursor"].isNull)
    }

    @Test
    fun `취향 미입력 시 미상 공포도를 포함해 안정적으로 정렬하고 홈 두 건과 전체 첫 결과가 일치한다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)
        val allIds = listOf(t1, t2, t3, t4, t5, t6).map { it.value.toString() }

        val full = get("/api/v1/members/me/recommendations", token = access)
        assertEquals(allIds, full["items"].list().map { it["theme"]["id"].asString() })
        assertEquals(listOf("아직 플레이하지 않은 테마"), full["items"][0]["reasons"].list().map { it.asString() })
        assertTrue(full["nextCursor"].isNull)

        val homeTwo = get("/api/v1/members/me/recommendations", token = access, params = mapOf("limit" to listOf("2")))
        assertEquals(allIds.take(2), homeTwo["items"].list().map { it["theme"]["id"].asString() })

        val cursor1 = homeTwo["nextCursor"].asString()
        val page2 =
            get(
                "/api/v1/members/me/recommendations",
                token = access,
                params = mapOf("limit" to listOf("2"), "cursor" to listOf(cursor1)),
            )
        assertEquals(allIds.subList(2, 4), page2["items"].list().map { it["theme"]["id"].asString() })

        val page3 =
            get(
                "/api/v1/members/me/recommendations",
                token = access,
                params = mapOf("limit" to listOf("2"), "cursor" to listOf(page2["nextCursor"].asString())),
            )
        assertEquals(allIds.subList(4, 6), page3["items"].list().map { it["theme"]["id"].asString() })
        assertTrue(page3["nextCursor"].isNull)
    }

    @Test
    fun `타인 커서와 취향 변경 후 이전 커서를 거절한다`() {
        seed()
        val actor = MemberId(UUID.randomUUID())
        val other = MemberId(UUID.randomUUID())
        val access = token(actor)
        val otherAccess = token(other)

        val firstPage =
            get(
                "/api/v1/members/me/recommendations",
                token = access,
                params = mapOf("limit" to listOf("1")),
            )
        val cursor = firstPage["nextCursor"].asString()

        assertEquals(
            "INVALID_CURSOR",
            get(
                "/api/v1/members/me/recommendations",
                400,
                access,
                mapOf("cursor" to listOf("bad")),
            )["code"].asString(),
        )
        assertEquals(
            "INVALID_CURSOR",
            get(
                "/api/v1/members/me/recommendations",
                400,
                otherAccess,
                mapOf("cursor" to listOf(cursor)),
            )["code"].asString(),
        )

        members.setPreferences(
            actor,
            Preferences(setOf("추리"), setOf("보통"), FearLevel.MEDIUM.label, setOf("SEOUL")),
        )
        assertEquals(
            "INVALID_CURSOR",
            get(
                "/api/v1/members/me/recommendations",
                400,
                access,
                mapOf("cursor" to listOf(cursor)),
            )["code"].asString(),
        )
    }

    @Test
    fun `잘못된 파라미터와 인증 실패를 거절한다`() {
        val actor = MemberId(UUID.randomUUID())
        val access = token(actor)

        listOf(
            mapOf("cursor" to listOf("")),
            mapOf("cursor" to listOf("a", "b")),
            mapOf("limit" to listOf("")),
            mapOf("limit" to listOf("0")),
            mapOf("limit" to listOf("51")),
            mapOf("limit" to listOf("abc")),
            mapOf("limit" to listOf("1", "2")),
        ).forEach { params ->
            assertEquals(
                "INVALID_REQUEST",
                get("/api/v1/members/me/recommendations", 400, access, params)["code"].asString(),
            )
        }

        assertEquals("AUTH_REQUIRED", get("/api/v1/members/me/recommendations", 401)["code"].asString())
        assertEquals("INVALID_TOKEN", get("/api/v1/members/me/recommendations", 401, "invalid")["code"].asString())
        db.update(
            "update login_session set access_until=clock_timestamp()-interval '1 second' where member_id=?",
            actor.value,
        )
        assertEquals("ACCESS_EXPIRED", get("/api/v1/members/me/recommendations", 401, access)["code"].asString())
    }

    @Test
    fun `실제 OpenAPI에 인증과 오류 응답 및 ThemePickPage 스키마가 표시된다`() {
        val doc = get("/v3/api-docs")
        val op = doc["paths"]["/api/v1/members/me/recommendations"]["get"]
        assertEquals("personalPicks", op["operationId"].asString())
        assertTrue(op["security"][0].has("serviceToken"))
        assertEquals("INVALID_REQUEST, INVALID_CURSOR", op["responses"]["400"]["description"].asString())
        assertEquals("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN", op["responses"]["401"]["description"].asString())
        assertTrue(op["responses"]["401"]["headers"].has("WWW-Authenticate"))
        assertEquals("FORBIDDEN", op["responses"]["403"]["description"].asString())
        assertEquals("INTERNAL_ERROR", op["responses"]["500"]["description"].asString())
        assertEquals(
            "#/components/schemas/ThemePickPage",
            op["responses"]["200"]["content"]["application/json"]["schema"]["\$ref"].asString(),
        )
        val pageSchema = doc["components"]["schemas"]["ThemePickPage"]
        assertEquals(listOf("items", "nextCursor"), pageSchema["required"].list().map { it.asString() })
        assertEquals(50, pageSchema["properties"]["items"]["maxItems"].asInt())
    }

    private fun JsonNode.list(): List<JsonNode> = (0 until size()).map { get(it) }
}
