// 게시판·내 글 조회, 일반 글·모집 관리, 공통 삭제 HTTP 계약과 도메인 규칙을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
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
import com.roomaround.community.ReportTarget
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.Members
import com.roomaround.party.BookingDetails
import com.roomaround.party.Parties
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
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
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class PostHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var blocks: MemberBlocks

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var reviews: PublicThemeReviews

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var playRecords: PlayRecords

    private val basePath = "/api/v1/posts"

    @Test
    fun `인증 토큰 없이는 6개 게시판 경로 모두 401로 거절한다`() {
        val id = UUID.randomUUID()
        mvc.get(basePath).andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc
            .post(basePath) {
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isUnauthorized() } }
        mvc.get("$basePath/$id").andExpect { status { isUnauthorized() } }
        mvc
            .put("$basePath/$id") {
                contentType = MediaType.APPLICATION_JSON
                content = "{}"
            }.andExpect { status { isUnauthorized() } }
        mvc.delete("$basePath/$id").andExpect { status { isUnauthorized() } }
        mvc.put("$basePath/$id/closure").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `일반 글 작성과 요청 키 멱등 재시도 및 충돌을 처리한다`() {
        val alice = member(avatar = "https://example.org/alice.png")
        val aliceToken = bearer(alice)
        val reqId = UUID.randomUUID()

        val created =
            mvc
                .post(basePath) {
                    header("Authorization", aliceToken)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(mapOf("title" to "  일반 글 제목  ", "body" to "  본문 내용  ", "requestId" to "$reqId"))
                }.andExpect {
                    status { isCreated() }
                    jsonPath("$.post.category") { value("GENERAL") }
                    jsonPath("$.post.title") { value("일반 글 제목") }
                    jsonPath("$.body") { value("본문 내용") }
                    jsonPath("$.mine") { value(true) }
                    jsonPath("$.post.recruitment") { isEmpty() }
                    jsonPath("$.review") { isEmpty() }
                }.andReturn()
        val postId = mapper.readTree(created.response.contentAsByteArray)["post"]["id"].asString()
        assertEquals("$basePath/$postId", created.response.getHeader("Location"))

        // 동일 requestId + 동일 내용 재시도 -> 동일 게시글 반환
        mvc
            .post(basePath) {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("title" to "일반 글 제목", "body" to "본문 내용", "requestId" to "$reqId"))
            }.andExpect {
                status { isCreated() }
                jsonPath("$.post.id") { value(postId) }
            }

        // 동일 requestId + 다른 내용 -> 409 STATE_CONFLICT
        mvc
            .post(basePath) {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("title" to "다른 제목", "body" to "본문 내용", "requestId" to "$reqId"))
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }
    }

    @Test
    fun `모집글 작성·조회·수정·마감은 파티 참여자를 늘리지 않고 마감 후 수정을 막는다`() {
        val alice = member()
        val bob = member()
        val aliceToken = bearer(alice)
        val themeId = verifiedTheme(maxPlayers = 4)
        members.bookmark(MemberId(alice), themeId, saved = true)
        val partyId = parties.create(MemberId(alice), capacity = 3, expectedAt = future(48))
        val recId = createRecruitment(aliceToken, themeId, additionalPlayers = 2, partyId = partyId.value)

        mvc.get("$basePath/$recId") { header("Authorization", bearer(bob)) }.andExpect {
            status { isOk() }
            jsonPath("$.post.category") { value("RECRUITMENT") }
            jsonPath("$.post.recruitment.status") { value("OPEN") }
            jsonPath("$.post.recruitment.theme.bookmarked") { value(false) }
            jsonPath("$.mine") { value(false) }
        }
        mvc.get("$basePath/$recId") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.post.recruitment.theme.bookmarked") { value(true) }
            jsonPath("$.mine") { value(true) }
        }

        community.comment(MemberId(bob), recId, "참여 희망합니다")
        val editPayload =
            mapOf(
                "title" to "수정된 모집글",
                "body" to "수정된 본문",
                "recruitment" to recruitmentBody(themeId, future(36), 1, partyId.value),
            )
        mvc
            .put("$basePath/$recId") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(editPayload)
            }.andExpect {
                status { isOk() }
                jsonPath("$.post.title") { value("수정된 모집글") }
                jsonPath("$.post.commentCount") { value(1) }
                jsonPath("$.post.recruitment.additionalPlayers") { value(1) }
            }

        closeRec(aliceToken, recId)
        closeRec(aliceToken, recId)
        mvc.get("$basePath/$recId") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.post.recruitment.status") { value("CLOSED") }
        }
        assertEquals(1, countWhere("participant", "party_id", partyId.value))

        mvc
            .put("$basePath/$recId") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(editPayload)
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }
    }

    @Test
    fun `mine, category, openOnly, 양방향 차단을 페이지 분할 전에 적용하고 커서 혼용을 거절한다`() {
        val alice = member()
        val bob = member()
        val carol = member()
        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)
        val themeId = verifiedTheme(maxPlayers = 5)

        val bobGeneral = createGeneral(bobToken, "밥 일반글")
        val aliceGeneral = createGeneral(aliceToken, "앨리스 일반글")
        val aliceOpenRec = createRecruitment(aliceToken, themeId, title = "앨리스 모집중")
        val aliceClosedRec = createRecruitment(aliceToken, themeId, title = "앨리스 마감")
        closeRec(aliceToken, aliceClosedRec)
        val aliceExpiredRec = createRecruitment(aliceToken, themeId, title = "앨리스 만료")
        db.update(
            "update post_recruitment set expected_at = ? where post_id = ?",
            Timestamp.from(Instant.now().minus(1, ChronoUnit.HOURS)),
            aliceExpiredRec,
        )
        val carolOpenRec = createRecruitment(bearer(carol), themeId, title = "캐롤 모집중")
        blocks.block(MemberId(alice), MemberId(bob))
        blocks.block(MemberId(carol), MemberId(alice))
        mvc.get("$basePath/$bobGeneral") { header("Authorization", aliceToken) }.andExpect { status { isNotFound() } }
        mvc.get("$basePath/$carolOpenRec") { header("Authorization", aliceToken) }.andExpect { status { isNotFound() } }
        mvc.get("$basePath/$aliceGeneral") { header("Authorization", bobToken) }.andExpect { status { isNotFound() } }
        mvc.get("$basePath/$aliceExpiredRec") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.post.recruitment.status") { value("EXPIRED") }
        }
        mvc.get("$basePath?openOnly=true&mine=true") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(1) }
            jsonPath("$.items[0].id") { value(aliceOpenRec.toString()) }
        }
        mvc.get("$basePath?openOnly=true&category=GENERAL") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
        }
        val page1 =
            mvc
                .get("$basePath?mine=true&limit=2") { header("Authorization", aliceToken) }
                .andExpect { status { isOk() } }
                .andReturn()
        val cursor = mapper.readTree(page1.response.contentAsByteArray)["nextCursor"].asString()
        mvc.get("$basePath?mine=false&cursor=$cursor&limit=2") { header("Authorization", aliceToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_CURSOR") }
        }
        mvc.get("$basePath?mine=true&cursor=$cursor&limit=2") { header("Authorization", bobToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_CURSOR") }
        }
        mvc.get("$basePath?mine=true&cursor=$cursor&limit=2") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(2) }
            jsonPath("$.nextCursor") { isEmpty() }
        }
    }

    @Test
    fun `후기 카드 ID 일관성과 공통 삭제 시 별점 갱신 및 개인 기록·댓글·신고 보존을 검증한다`() {
        val alice = member()
        val bob = member()
        val aliceToken = bearer(alice)
        val themeId = verifiedTheme()

        val aliceReview =
            community.publish(
                MemberId(alice),
                PostDraft(UUID.randomUUID(), "앨리스 후기", "재미있었어요", halfStars = 9, manualTheme = themeId),
            )
        val bobReview =
            community.publish(
                MemberId(bob),
                PostDraft(UUID.randomUUID(), "밥 후기", "무난했어요", halfStars = 7, manualTheme = themeId),
            )
        playRecords.recordManual(
            MemberId(alice),
            BookingDetails("테스트지점", Instant.now().minus(2, ChronoUnit.HOURS), 2, 3600),
            Performance(2400, 1200, 1, true),
        )
        community.comment(MemberId(bob), aliceReview.id, "좋은 후기 감사합니다")
        community.report(MemberId(bob), ReportTarget.Article(aliceReview.id), "신고 테스트")

        mvc.get("$basePath?mine=true&category=REVIEW") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].id") { value(aliceReview.id.toString()) }
            jsonPath("$.items[0].category") { value("REVIEW") }
            jsonPath("$.items[0].commentCount") { value(1) }
        }
        mvc.get("$basePath/${aliceReview.id}") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.post.id") { value(aliceReview.id.toString()) }
            jsonPath("$.review.postId") { value(aliceReview.id.toString()) }
            jsonPath("$.review.halfStars") { value(9) }
        }
        mvc.put("$basePath/${aliceReview.id}/closure") { header("Authorization", aliceToken) }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("STATE_CONFLICT") }
        }

        mvc.delete("$basePath/${aliceReview.id}") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
        }
        mvc.get("$basePath/${aliceReview.id}") { header("Authorization", aliceToken) }.andExpect {
            status { isNotFound() }
        }
        val statsAfterFirst = checkNotNull(reviews.stats(setOf(themeId))[themeId])
        assertEquals(1L, statsAfterFirst.reviewCount)
        assertEquals(3.5, statsAfterFirst.averageStars)

        mvc.delete("$basePath/${bobReview.id}") { header("Authorization", bearer(bob)) }.andExpect {
            status { isNoContent() }
        }
        assertNull(reviews.stats(setOf(themeId))[themeId])
        assertNull(community.averageStars(themeId))
        assertTrue(reviews.page(themeId, alice).items.isEmpty())
        assertEquals(1, countWhere("play_record", "member_id", alice))
        assertEquals(1, countWhere("post_comment", "post_id", aliceReview.id))
        assertEquals(1, countWhere("report", "post_id", aliceReview.id))
    }

    @Test
    fun `모집 일정, 인원 제한, 파티 권한과 텍스트 길이 입력을 검증한다`() {
        val alice = member()
        val bob = member()
        val aliceToken = bearer(alice)
        val themeId = verifiedTheme(maxPlayers = 3)
        val partyId = parties.create(MemberId(alice), capacity = 2, expectedAt = future(48))

        postExpectBadRequest(
            aliceToken,
            "INVALID_SCHEDULE",
            recruitmentBody(themeId, Instant.now().minus(1, ChronoUnit.HOURS), 1, null),
        )
        postExpectBadRequest(aliceToken, "INVALID_CAPACITY", recruitmentBody(themeId, future(24), 4, null))
        postExpectBadRequest(aliceToken, "INVALID_CAPACITY", recruitmentBody(themeId, future(24), 2, partyId.value))

        mvc
            .post(basePath) {
                header("Authorization", bearer(bob))
                contentType = MediaType.APPLICATION_JSON
                content =
                    json(
                        mapOf(
                            "title" to "남의 파티",
                            "body" to "본문",
                            "requestId" to UUID.randomUUID().toString(),
                            "recruitment" to recruitmentBody(themeId, future(24), 1, partyId.value),
                        ),
                    )
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN") }
            }

        listOf("   ", "가".repeat(81)).forEach { badTitle ->
            mvc
                .post(basePath) {
                    header("Authorization", aliceToken)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(mapOf("title" to badTitle, "body" to "본문", "requestId" to "${UUID.randomUUID()}"))
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_REQUEST") }
                }
        }
    }

    @Test
    fun `타인 수정·삭제와 유형 불일치 수정·마감을 거부한다`() {
        val alice = member()
        val bob = member()
        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)
        val themeId = verifiedTheme(maxPlayers = 3)
        val generalId = createGeneral(aliceToken, "일반글")

        mvc
            .put("$basePath/$generalId") {
                header("Authorization", bobToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("title" to "수정", "body" to "수정"))
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN") }
            }
        mvc.delete("$basePath/$generalId") { header("Authorization", bobToken) }.andExpect {
            status { isForbidden() }
            jsonPath("$.code") { value("FORBIDDEN") }
        }
        mvc.put("$basePath/$generalId/closure") { header("Authorization", aliceToken) }.andExpect {
            status { isConflict() }
            jsonPath("$.code") { value("STATE_CONFLICT") }
        }
        mvc
            .put("$basePath/$generalId") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content =
                    json(
                        mapOf(
                            "title" to "유형 변경 시도",
                            "body" to "본문",
                            "recruitment" to recruitmentBody(themeId, future(24), 1, null),
                        ),
                    )
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }
    }

    @Test
    fun `구버전 created_at 누락 게시글의 requestId 재사용과 차단 관계 쓰기 요청을 안전하게 거부한다`() {
        val alice = member()
        val bob = member()
        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)
        val themeId = verifiedTheme(maxPlayers = 4)

        // V7 이전 레거시 게시글(created_at IS NULL)의 requestId 재사용 -> 409 STATE_CONFLICT (500 아님)
        val legacyReqId = UUID.randomUUID()
        db.update(
            "insert into post(id, author_id, request_id, title, body, created_at) values (?,?,?,?,?,null)",
            UUID.randomUUID(),
            alice,
            legacyReqId,
            "레거시 글",
            "레거시 본문",
        )
        mvc
            .post(basePath) {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("title" to "레거시 글", "body" to "레거시 본문", "requestId" to "$legacyReqId"))
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }

        // 차단 관계의 상대 게시글에 대한 edit / delete / closure -> 존재 여부 비노출 404 NOT_FOUND
        val aliceRec = createRecruitment(aliceToken, themeId, title = "앨리스 모집글")
        blocks.block(MemberId(alice), MemberId(bob))

        mvc
            .put("$basePath/$aliceRec") {
                header("Authorization", bobToken)
                contentType = MediaType.APPLICATION_JSON
                content =
                    json(
                        mapOf(
                            "title" to "수정 시도",
                            "body" to "본문",
                            "recruitment" to recruitmentBody(themeId, future(24), 1, null),
                        ),
                    )
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        mvc.delete("$basePath/$aliceRec") { header("Authorization", bobToken) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
        mvc.put("$basePath/$aliceRec/closure") { header("Authorization", bobToken) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
    }

    private fun postExpectBadRequest(
        token: String,
        code: String,
        recruitment: Map<String, Any>,
    ) {
        mvc
            .post(basePath) {
                header("Authorization", token)
                contentType = MediaType.APPLICATION_JSON
                content =
                    json(
                        mapOf(
                            "title" to "검증 실패 테스트",
                            "body" to "본문",
                            "requestId" to UUID.randomUUID().toString(),
                            "recruitment" to recruitment,
                        ),
                    )
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value(code) }
            }
    }

    private fun member(avatar: String? = null): UUID {
        val id = UUID.randomUUID()
        val nickname = "P" + id.toString().substringBefore('-')
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            avatar,
            "post-$nickname@example.org",
            "ACTIVE",
        )
        return id
    }

    private fun bearer(id: UUID) = "Bearer " + sessions.accessToken(id)

    private fun verifiedTheme(maxPlayers: Int = 4): ThemeId {
        val regionCode = "R-" + UUID.randomUUID().toString().substringBefore('-')
        val venueId = VenueId(UUID.randomUUID())
        val themeId = ThemeId(UUID.randomUUID())
        val source = VerifiedSource("https://example.org/source", Instant.parse("2026-01-01T00:00:00Z"))
        ingestion.upsert(
            CatalogBatch(
                regions = listOf(RegionInput(regionCode, "테스트지역")),
                venues = listOf(VenueInput(Venue(venueId, "테스트지점", regionCode), "서울시 테스트구", source)),
                themes =
                    listOf(
                        ThemeInput(
                            theme = Theme(themeId, venueId, "사라진 열쇠", 3600),
                            players = 2..maxPlayers,
                            source = source,
                            genres = setOf("추리"),
                            difficulty = "보통",
                            fear = FearLevel.LOW,
                            description = "테스트 테마",
                            imageUrl = "https://example.org/theme.png",
                        ),
                    ),
            ),
        )
        return themeId
    }

    private fun future(hours: Long = 24) = Instant.now().plus(hours, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)

    private fun recruitmentBody(
        themeId: ThemeId,
        expectedAt: Instant,
        additionalPlayers: Int,
        partyId: UUID?,
    ): Map<String, Any> =
        buildMap {
            put("themeId", themeId.value.toString())
            put("expectedAt", expectedAt.toString())
            put("additionalPlayers", additionalPlayers)
            if (partyId != null) put("partyId", partyId.toString())
        }

    private fun createGeneral(
        token: String,
        title: String,
    ): UUID {
        val payload = mapOf("title" to title, "body" to "본문입니다.", "requestId" to UUID.randomUUID().toString())
        val res =
            mvc
                .post(basePath) {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(payload)
                }.andExpect { status { isCreated() } }
                .andReturn()
        return UUID.fromString(mapper.readTree(res.response.contentAsByteArray)["post"]["id"].asString())
    }

    private fun createRecruitment(
        token: String,
        themeId: ThemeId,
        additionalPlayers: Int = 2,
        partyId: UUID? = null,
        title: String = "모집합니다",
    ): UUID {
        val payload =
            mapOf(
                "title" to title,
                "body" to "함께 가실 분 구해요.",
                "requestId" to UUID.randomUUID().toString(),
                "recruitment" to recruitmentBody(themeId, future(), additionalPlayers, partyId),
            )
        val res =
            mvc
                .post(basePath) {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(payload)
                }.andExpect { status { isCreated() } }
                .andReturn()
        return UUID.fromString(mapper.readTree(res.response.contentAsByteArray)["post"]["id"].asString())
    }

    private fun closeRec(
        token: String,
        id: UUID,
    ) {
        mvc.put("$basePath/$id/closure") { header("Authorization", token) }.andExpect { status { isNoContent() } }
    }

    private fun countWhere(
        table: String,
        column: String,
        id: UUID,
    ): Int = checkNotNull(db.queryForObject("select count(*) from $table where $column = ?", Int::class.java, id))

    private fun json(value: Any): String = mapper.writeValueAsString(value)
}
