// 공개 테마 후기 HTTP 계약, 정렬·커서 공유, 파티 ID 보호, 삭제 후 평균 null과 OpenAPI 보안을 통합 검증한다.
package com.roomaround.community.internal

import com.roomaround.TestcontainersConfiguration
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
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class ThemeReviewHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var transactions: TransactionTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Test
    fun `게스트와 회원은 테마 상세 미리보기와 같은 정렬 및 커서로 후기를 이어본다`() {
        val theme = createTheme()
        val author = activeMember("리뷰작성자")
        val sameTime = Instant.parse("2027-01-20T10:00:00Z")
        val ids = (1..4).map { idx -> insertManualReviewRow(author, theme, "후기 $idx", 8, sameTime) }
        val expectedOrder = ids.map { it.toString() }.sortedDescending()

        val detailRes =
            mvc
                .get("/api/v1/themes/${theme.value}")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.recentReviews.items.length()") { value(3) }
                    jsonPath("$.recentReviews.nextCursor") { isString() }
                }.andReturn()
                .response
        val detailNode = mapper.readTree(detailRes.contentAsByteArray)["recentReviews"]
        val previewIds = detailNode["items"].values().map { it["postId"].asString() }
        val nextCursor = detailNode["nextCursor"].asString()
        assertEquals(expectedOrder.take(3), previewIds)

        val nextRes =
            mvc
                .get("/api/v1/themes/${theme.value}/reviews") {
                    param("cursor", nextCursor)
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.items.length()") { value(1) }
                    jsonPath("$.nextCursor") { value(null) }
                }.andReturn()
                .response
        val nextIds = mapper.readTree(nextRes.contentAsByteArray)["items"].values().map { it["postId"].asString() }
        assertEquals(expectedOrder.drop(3), nextIds)
    }

    @Test
    fun `직접 후기 작성은 개인 기록을 만들지 않고 수정 후 마지막 삭제 시 평균은 null이다`() {
        val theme = createTheme()
        val author = activeMember("직접작성자")
        val token = bearer(author)

        val postId = writeManual(token, theme, "첫 직접 후기", "정말 흥미진진했습니다.", 9)
        val recordCount =
            db.queryForObject("select count(*) from play_record where member_id = ?", Int::class.java, author.value)
        assertEquals(0, recordCount)

        mvc
            .put("/api/v1/reviews/$postId") {
                header("Authorization", token)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("title" to "수정된 후기", "body" to "수정된 본문", "halfStars" to 7))
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.halfStars") { value(7) }
                jsonPath("$.review.themeId") { value(theme.value.toString()) }
            }

        mvc.get("/api/v1/themes/${theme.value}").andExpect {
            status { isOk() }
            jsonPath("$.theme.averageStars") { value(3.5) }
            jsonPath("$.theme.reviewCount") { value(1) }
        }

        mvc.delete("/api/v1/posts/$postId") { header("Authorization", token) }.andExpect { status { isNoContent() } }
        val afterRes =
            mvc
                .get("/api/v1/themes/${theme.value}")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val themeNode = mapper.readTree(afterRes.contentAsByteArray)["theme"]
        assertTrue(themeNode["averageStars"].isNull)
        assertEquals(0, themeNode["reviewCount"].asInt())
        mvc.get("/api/v1/reviews/$postId").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
    }

    @Test
    fun `파티 후기는 비참여자에게 partyId를 숨기고 내 후기에 직접 후기와 함께 구분 표시된다`() {
        val theme = createTheme()
        val host = activeMember("파티방장")
        val member = activeMember("파티참여자")
        val outsider = activeMember("외부회원")
        val partyId = UUID.randomUUID()
        val partyPostId = insertPartyReviewRow(partyId, host, member, theme)

        assertPartyIdVisibility(partyPostId, bearer(outsider), null, mine = false)
        assertPartyIdVisibility(partyPostId, null, null, mine = false)
        assertPartyIdVisibility(partyPostId, bearer(member), partyId.toString(), mine = false)
        assertPartyIdVisibility(partyPostId, bearer(host), partyId.toString(), mine = true)

        val manualId = writeManual(bearer(host), theme, "직접 후기", "혼자 또 왔어요", 8)
        val myRes =
            mvc
                .get("/api/v1/members/me/reviews") { header("Authorization", bearer(host)) }
                .andExpect {
                    status { isOk() }
                    jsonPath("$.items.length()") { value(2) }
                }.andReturn()
                .response
        val items = mapper.readTree(myRes.contentAsByteArray)["items"]
        assertEquals(manualId.toString(), items[0]["postId"].asString())
        assertEquals(false, items[0]["partyLinked"].asBoolean())
        assertEquals(partyPostId.toString(), items[1]["postId"].asString())
        assertEquals(true, items[1]["partyLinked"].asBoolean())
    }

    @Test
    fun `OpenAPI 문서에 선택 인증과 필수 인증 보안 요구사항이 정확히 반영된다`() {
        val docs =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val paths = mapper.readTree(docs.contentAsByteArray)["paths"]

        val themeReviewsGet = paths["/api/v1/themes/{themeId}/reviews"]["get"]
        assertEquals(2, themeReviewsGet["security"].size())
        assertTrue(themeReviewsGet["security"][0].isEmpty)
        assertNotNull(themeReviewsGet["security"][1]["serviceToken"])

        val reviewGet = paths["/api/v1/reviews/{postId}"]["get"]
        assertEquals(2, reviewGet["security"].size())
        assertTrue(reviewGet["security"][0].isEmpty)
        assertNotNull(reviewGet["security"][1]["serviceToken"])

        val writePost = paths["/api/v1/themes/{themeId}/reviews"]["post"]
        assertEquals(1, writePost["security"].size())
        assertNotNull(writePost["security"][0]["serviceToken"])

        val editPut = paths["/api/v1/reviews/{postId}"]["put"]
        assertEquals(1, editPut["security"].size())
        assertNotNull(editPut["security"][0]["serviceToken"])

        val myReviewsGet = paths["/api/v1/members/me/reviews"]["get"]
        assertEquals(1, myReviewsGet["security"].size())
        assertNotNull(myReviewsGet["security"][0]["serviceToken"])
    }

    private fun bearer(id: MemberId) = "Bearer " + sessions.accessToken(id.value)

    private fun activeMember(label: String): MemberId {
        val id = UUID.randomUUID()
        val nickname = "$label-${id.toString().take(8)}"
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            null,
            "$nickname@example.test",
            "ACTIVE",
        )
        return MemberId(id)
    }

    private fun createTheme(): ThemeId {
        val regionCode = "seoul-${UUID.randomUUID().toString().take(8)}"
        val venueId = VenueId(UUID.randomUUID())
        val themeId = ThemeId(UUID.randomUUID())
        val source = VerifiedSource("https://example.org/theme/$themeId", Instant.parse("2026-01-01T00:00:00Z"))
        ingestion.upsert(
            CatalogBatch(
                regions = listOf(RegionInput(regionCode, "서울", null)),
                venues = listOf(VenueInput(Venue(venueId, "열쇠방", regionCode), "서울 마포구", source)),
                themes =
                    listOf(
                        ThemeInput(
                            theme = Theme(themeId, venueId, "사라진 열쇠", 3600),
                            imageUrl = null,
                            genres = setOf("추리"),
                            difficulty = "보통",
                            fear = FearLevel.LOW,
                            players = 2..4,
                            description = "테스트 테마",
                            source = source,
                        ),
                    ),
            ),
        )
        return themeId
    }

    private fun insertPartyReviewRow(
        partyId: UUID,
        host: MemberId,
        member: MemberId,
        themeId: ThemeId,
    ): UUID {
        val roundId = UUID.randomUUID()
        val postId = UUID.randomUUID()
        val playedAt = Timestamp.from(Instant.now().minus(3, ChronoUnit.HOURS))
        val createdAt = Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS))
        transactions.executeWithoutResult {
            val insertParty = "insert into party(id,owner_id,capacity,expected_at) values (?,?,?,?)"
            db.update(insertParty, partyId, host.value, 2, playedAt)
            val insertMember = "insert into participant(party_id,member_id) values (?,?), (?,?)"
            db.update(insertMember, partyId, host.value, partyId, member.value)
        }
        db.update("insert into recommendation(id,party_id) values (?,?)", roundId, partyId)
        db.update("insert into candidate(round_id,theme_id,position) values (?,?,1)", roundId, themeId.value)
        val insertPoll = "insert into poll(round_id,party_id,started_at,status,selected_theme_id) values (?,?,?,?,?)"
        db.update(insertPoll, roundId, partyId, playedAt, "SELECTED", themeId.value)
        db.update("insert into selection(party_id,round_id,theme_id) values (?,?,?)", partyId, roundId, themeId.value)
        val revision = UUID.randomUUID()
        db.update("insert into booking_request(party_id,revision) values (?,?)", partyId, revision)
        val insertBooking =
            "insert into booking(party_id,confirmed_by,venue_name,scheduled_at,headcount,duration_seconds,revision) " +
                "values (?,?,?,?,?,?,?)"
        db.update(insertBooking, partyId, host.value, "홍대지점", playedAt, 2, 3600, revision)
        val insertPost = "insert into post(id,author_id,request_id,title,body,created_at) values (?,?,?,?,?,?)"
        db.update(insertPost, postId, host.value, UUID.randomUUID(), "파티 후기", "파티 본문", createdAt)
        val insertReview = "insert into review(post_id,author_id,party_id,theme_id,half_stars) values (?,?,?,?,?)"
        db.update(insertReview, postId, host.value, partyId, themeId.value, 10)
        return postId
    }

    private fun writeManual(
        token: String,
        theme: ThemeId,
        title: String,
        body: String,
        halfStars: Int,
    ): UUID {
        val res =
            mvc
                .post("/api/v1/themes/${theme.value}/reviews") {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content =
                        json(
                            mapOf(
                                "title" to title,
                                "body" to body,
                                "halfStars" to halfStars,
                                "requestId" to UUID.randomUUID().toString(),
                            ),
                        )
                }.andExpect {
                    status { isCreated() }
                    header { exists("Location") }
                    jsonPath("$.review.partyLinked") { value(false) }
                    jsonPath("$.partyId") { value(null) }
                }.andReturn()
                .response
        return UUID.fromString(mapper.readTree(res.contentAsByteArray)["review"]["postId"].asString())
    }

    private fun assertPartyIdVisibility(
        postId: UUID,
        token: String?,
        expectedPartyId: String?,
        mine: Boolean,
    ) {
        mvc
            .get("/api/v1/reviews/$postId") {
                token?.let { header("Authorization", it) }
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.partyLinked") { value(true) }
                jsonPath("$.partyId") { value(expectedPartyId) }
                jsonPath("$.mine") { value(mine) }
            }
    }

    private fun insertManualReviewRow(
        author: MemberId,
        themeId: ThemeId,
        title: String,
        halfStars: Int,
        createdAt: Instant,
    ): UUID {
        val postId = UUID.randomUUID()
        db.update(
            "insert into post(id, author_id, request_id, title, body, created_at) values (?, ?, ?, ?, ?, ?)",
            postId,
            author.value,
            UUID.randomUUID(),
            title,
            "본문 $title",
            Timestamp.from(createdAt),
        )
        db.update(
            "insert into review(post_id, author_id, party_id, theme_id, half_stars) values (?, ?, null, ?, ?)",
            postId,
            author.value,
            themeId.value,
            halfStars,
        )
        return postId
    }

    private fun json(value: Any): String = mapper.writeValueAsString(value)
}
