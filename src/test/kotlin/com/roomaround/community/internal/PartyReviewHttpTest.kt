// 파티 종료 후 후기 작성(멱등·충돌·버전·종료 검증)과 본인 공유 프레임 조회를 Testcontainers로 통합 검증한다.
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
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class PartyReviewHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var transactions: TransactionTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Test
    fun `인증 없는 파티 후기 작성과 프레임 조회는 401이다`() {
        val partyId = UUID.randomUUID()
        val revision = UUID.randomUUID()
        mvc
            .post("/api/v1/parties/$partyId/booking/$revision/reviews") {
                contentType = MediaType.APPLICATION_JSON
                content = reviewJson("제목", "본문", 8, UUID.randomUUID())
            }.andExpect {
                status { isUnauthorized() }
                header { string("WWW-Authenticate", "Bearer") }
                jsonPath("$.code") { value("AUTH_REQUIRED") }
            }

        mvc.get("/api/v1/reviews/${UUID.randomUUID()}/frame").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
    }

    @Test
    fun `종료된 파티 후기 작성은 201과 Location을 반환하고 멱등성·중복·롤백을 보장한다`() {
        val (themeId, themeName) = createTheme("사라진 열쇠")
        val host = activeMember("파티방장")
        val member = activeMember("파티참여")
        val playedAt = Instant.now().minus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        val party = seedParty(PartySeed(host, member, themeId, "홍대지점", playedAt, durationSeconds = 3600))
        val requestId = UUID.randomUUID()

        val postId = postPartyReview(host, party, ReviewPayload("  완벽한 추리  ", "  재밌었습니다  ", 9, requestId))
        assertEquals(0, countRecords(host))
        assertIdempotentAndConflict(host, party, postId, requestId)
        assertDuplicateRollsBackAndMemberCanWrite(host, member, party)
        assertFramePayload(host, postId, themeName, playedAt)
    }

    @Test
    fun `버전 불일치 비참여자 미종료 입력 오류는 계약된 상태 코드를 반환한다`() {
        val (themeId, _) = createTheme("미종료 테마")
        val host = activeMember("방장")
        val member = activeMember("참여")
        val outsider = activeMember("외부")
        val futureAt = Instant.now().plus(2, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        val futureParty = seedParty(PartySeed(host, member, themeId, "강남지점", futureAt, durationSeconds = 3600))

        assertWriteError(host, futureParty.partyId to UUID.randomUUID(), 8, 409, "STALE_BOOKING")
        assertWriteError(outsider, futureParty.partyId to futureParty.revision, 8, 404, "NOT_FOUND")
        assertWriteError(host, futureParty.partyId to futureParty.revision, 8, 409, "NOT_FINISHED")
        assertWriteError(host, futureParty.partyId to futureParty.revision, 11, 400, "INVALID_REQUEST")
    }

    @Test
    fun `소요 시간 미상 예약은 종료 확인한 참여자만 후기를 작성할 수 있다`() {
        val (themeId, _) = createTheme("시간 미상 테마")
        val host = activeMember("확인방장")
        val member = activeMember("미확인참여")
        val startedAt = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        val party = seedParty(PartySeed(host, member, themeId, "홍대2호점", startedAt, durationSeconds = null))
        db.update("insert into play_completion(party_id, member_id) values (?, ?)", party.partyId, host.value)

        assertWriteError(member, party.partyId to party.revision, 8, 409, "NOT_FINISHED")
        postPartyReview(host, party, ReviewPayload("확인자 후기", "본문", 8))
    }

    @Test
    fun `공유 프레임은 타인 참여자 직접 후기 무평가 후기 삭제된 후기 일반 글을 차단한다`() {
        val (themeId, _) = createTheme("프레임 테마")
        val host = activeMember("프레임작성자")
        val member = activeMember("프레임참여자")
        val outsider = activeMember("프레임외부인")
        val playedAt = Instant.now().minus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.MICROS)
        val party = seedParty(PartySeed(host, member, themeId, "신촌지점", playedAt, durationSeconds = 3600))
        val partyPostId = postPartyReview(host, party, ReviewPayload("공유할 후기", "본문", 9))

        assertFrameError(member, partyPostId, 403, "FORBIDDEN")
        assertFrameError(outsider, partyPostId, 403, "FORBIDDEN")

        val manualPostId = postManualReview(host, themeId)
        assertFrameError(host, manualPostId, 409, "STATE_CONFLICT")

        val legacyPostId = insertLegacyPartyReview(host, member, themeId, playedAt)
        assertFrameError(host, legacyPostId, 409, "STATE_CONFLICT")

        val generalPostId = insertGeneralPost(host)
        assertFrameError(host, generalPostId, 404, "NOT_FOUND")

        mvc.delete("/api/v1/posts/$partyPostId") { header("Authorization", bearer(host)) }.andExpect {
            status { isNoContent() }
        }
        assertFrameError(host, partyPostId, 404, "NOT_FOUND")
    }

    @Test
    fun `OpenAPI 문서에 파티 후기 작성과 프레임 조회 보안 요구사항이 반영된다`() {
        val docs =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val paths = mapper.readTree(docs.contentAsByteArray)["paths"]

        val writeParty = paths["/api/v1/parties/{partyId}/booking/{revision}/reviews"]["post"]
        assertEquals(1, writeParty["security"].size())
        assertNotNull(writeParty["security"][0]["serviceToken"])
        assertNotNull(writeParty["responses"]["201"]["headers"]["Location"])

        val frameGet = paths["/api/v1/reviews/{postId}/frame"]["get"]
        assertEquals(1, frameGet["security"].size())
        assertNotNull(frameGet["security"][0]["serviceToken"])
    }

    private fun postPartyReview(
        actor: MemberId,
        party: SeededParty,
        payload: ReviewPayload,
    ): UUID {
        val res =
            mvc
                .post("/api/v1/parties/${party.partyId}/booking/${party.revision}/reviews") {
                    header("Authorization", bearer(actor))
                    contentType = MediaType.APPLICATION_JSON
                    content = reviewJson(payload.title, payload.body, payload.halfStars, payload.requestId)
                }.andExpect {
                    status { isCreated() }
                    header { exists("Location") }
                    jsonPath("$.review.partyLinked") { value(true) }
                    jsonPath("$.partyId") { value(party.partyId.toString()) }
                    jsonPath("$.mine") { value(true) }
                }.andReturn()
                .response
        val postId = mapper.readTree(res.contentAsByteArray)["review"]["postId"].asString()
        assertEquals("/api/v1/reviews/$postId", res.getHeader("Location"))
        return UUID.fromString(postId)
    }

    private fun assertIdempotentAndConflict(
        actor: MemberId,
        party: SeededParty,
        postId: UUID,
        requestId: UUID,
    ) {
        mvc
            .post("/api/v1/parties/${party.partyId}/booking/${party.revision}/reviews") {
                header("Authorization", bearer(actor))
                contentType = MediaType.APPLICATION_JSON
                content = reviewJson("완벽한 추리", "재밌었습니다", 9, requestId)
            }.andExpect {
                status { isCreated() }
                jsonPath("$.review.postId") { value(postId.toString()) }
            }
        mvc
            .post("/api/v1/parties/${party.partyId}/booking/${party.revision}/reviews") {
                header("Authorization", bearer(actor))
                contentType = MediaType.APPLICATION_JSON
                content = reviewJson("다른 제목", "재밌었습니다", 9, requestId)
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }
    }

    private fun assertDuplicateRollsBackAndMemberCanWrite(
        host: MemberId,
        member: MemberId,
        party: SeededParty,
    ) {
        val duplicateReqId = UUID.randomUUID()
        mvc
            .post("/api/v1/parties/${party.partyId}/booking/${party.revision}/reviews") {
                header("Authorization", bearer(host))
                contentType = MediaType.APPLICATION_JSON
                content = reviewJson("중복 시도", "두 번째 후기", 7, duplicateReqId)
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("REVIEW_EXISTS") }
            }
        val orphanCount =
            db.queryForObject(
                "select count(*) from post where author_id = ? and request_id = ?",
                Int::class.java,
                host.value,
                duplicateReqId,
            )
        assertEquals(0, orphanCount)
        postPartyReview(member, party, ReviewPayload("함께한 후기", "좋았어요", 10))
    }

    private fun assertFramePayload(
        host: MemberId,
        postId: UUID,
        themeName: String,
        playedAt: Instant,
    ) {
        val frameRes =
            mvc
                .get("/api/v1/reviews/$postId/frame") {
                    header("Authorization", bearer(host))
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.title") { value("완벽한 추리") }
                    jsonPath("$.themeName") { value(themeName) }
                    jsonPath("$.venueName") { value("홍대지점") }
                    jsonPath("$.halfStars") { value(9) }
                    jsonPath("$.nickname") { isString() }
                }.andReturn()
                .response
        val frameNode = mapper.readTree(frameRes.contentAsByteArray)
        assertEquals(
            setOf("title", "themeName", "venueName", "playedAt", "halfStars", "nickname"),
            frameNode.propertyNames(),
        )
        assertEquals(playedAt, Instant.parse(frameNode["playedAt"].asString()))
    }

    private fun assertWriteError(
        actor: MemberId,
        target: Pair<UUID, UUID>,
        halfStars: Int,
        status: Int,
        code: String,
    ) {
        val (partyId, revision) = target
        mvc
            .post("/api/v1/parties/$partyId/booking/$revision/reviews") {
                header("Authorization", bearer(actor))
                contentType = MediaType.APPLICATION_JSON
                content = reviewJson("제목", "본문", halfStars, UUID.randomUUID())
            }.andExpect {
                status { isEqualTo(status) }
                jsonPath("$.code") { value(code) }
            }
    }

    private fun assertFrameError(
        actor: MemberId,
        postId: UUID,
        status: Int,
        code: String,
    ) {
        mvc
            .get("/api/v1/reviews/$postId/frame") {
                header("Authorization", bearer(actor))
            }.andExpect {
                status { isEqualTo(status) }
                jsonPath("$.code") { value(code) }
            }
    }

    private fun postManualReview(
        actor: MemberId,
        themeId: ThemeId,
    ): UUID =
        UUID.fromString(
            mapper
                .readTree(
                    mvc
                        .post("/api/v1/themes/${themeId.value}/reviews") {
                            header("Authorization", bearer(actor))
                            contentType = MediaType.APPLICATION_JSON
                            content = reviewJson("직접 후기", "본문", 8, UUID.randomUUID())
                        }.andExpect { status { isCreated() } }
                        .andReturn()
                        .response.contentAsByteArray,
                )["review"]["postId"]
                .asString(),
        )

    private fun insertLegacyPartyReview(
        host: MemberId,
        member: MemberId,
        themeId: ThemeId,
        playedAt: Instant,
    ): UUID {
        val legacyParty = seedParty(PartySeed(host, member, themeId, "건대지점", playedAt, durationSeconds = 3600))
        val legacyPostId = UUID.randomUUID()
        db.update(
            "insert into post(id, author_id, request_id, title, body) values (?, ?, ?, ?, ?)",
            legacyPostId,
            host.value,
            UUID.randomUUID(),
            "과거 후기",
            "과거 본문",
        )
        db.update(
            "insert into review(post_id, author_id, party_id, theme_id, half_stars) values (?, ?, ?, ?, null)",
            legacyPostId,
            host.value,
            legacyParty.partyId,
            themeId.value,
        )
        return legacyPostId
    }

    private fun insertGeneralPost(author: MemberId): UUID {
        val id = UUID.randomUUID()
        db.update(
            "insert into post(id, author_id, request_id, title, body) values (?, ?, ?, ?, ?)",
            id,
            author.value,
            UUID.randomUUID(),
            "일반 글",
            "일반 본문",
        )
        return id
    }

    private fun countRecords(member: MemberId): Int? =
        db.queryForObject("select count(*) from play_record where member_id = ?", Int::class.java, member.value)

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

    private fun createTheme(name: String): Pair<ThemeId, String> {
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
                            theme = Theme(themeId, venueId, name, 3600),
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
        return themeId to name
    }

    private fun seedParty(seed: PartySeed): SeededParty {
        val partyId = UUID.randomUUID()
        val roundId = UUID.randomUUID()
        val revision = UUID.randomUUID()
        val ts = Timestamp.from(seed.scheduledAt)
        transactions.executeWithoutResult {
            db.update(
                "insert into party(id,owner_id,capacity,expected_at) values (?,?,?,?)",
                partyId,
                seed.host.value,
                2,
                ts,
            )
            db.update(
                "insert into participant(party_id,member_id) values (?,?), (?,?)",
                partyId,
                seed.host.value,
                partyId,
                seed.member.value,
            )
        }
        db.update("insert into recommendation(id,party_id) values (?,?)", roundId, partyId)
        db.update("insert into candidate(round_id,theme_id,position) values (?,?,1)", roundId, seed.themeId.value)
        db.update(
            "insert into poll(round_id,party_id,started_at,status,selected_theme_id) values (?,?,?,?,?)",
            roundId,
            partyId,
            ts,
            "SELECTED",
            seed.themeId.value,
        )
        db.update(
            "insert into selection(party_id,round_id,theme_id) values (?,?,?)",
            partyId,
            roundId,
            seed.themeId.value,
        )
        db.update("insert into booking_request(party_id,revision) values (?,?)", partyId, revision)
        db.update(
            "insert into booking(party_id,confirmed_by,venue_name,scheduled_at,headcount,duration_seconds,revision) " +
                "values (?,?,?,?,?,?,?)",
            partyId,
            seed.host.value,
            seed.venueName,
            ts,
            2,
            seed.durationSeconds,
            revision,
        )
        return SeededParty(partyId, revision)
    }

    private fun reviewJson(
        title: String,
        body: String,
        halfStars: Int,
        requestId: UUID,
    ): String =
        mapper.writeValueAsString(
            mapOf(
                "title" to title,
                "body" to body,
                "halfStars" to halfStars,
                "requestId" to requestId.toString(),
            ),
        )

    private data class PartySeed(
        val host: MemberId,
        val member: MemberId,
        val themeId: ThemeId,
        val venueName: String,
        val scheduledAt: Instant,
        val durationSeconds: Int?,
    )

    private data class ReviewPayload(
        val title: String,
        val body: String,
        val halfStars: Int,
        val requestId: UUID = UUID.randomUUID(),
    )

    private data class SeededParty(
        val partyId: UUID,
        val revision: UUID,
    )
}
