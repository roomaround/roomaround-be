// 출시 대상 모바일 흐름(가입~탈퇴·재가입)과 권한·경합·중복·버전 충돌을 실제 PostgreSQL과 MockMvc로 통합 검증한다.
package com.roomaround.view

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
import com.roomaround.member.internal.auth.TestIssuer
import com.roomaround.member.internal.auth.TestProviders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpMethod
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class, TestProviders::class, PartyHttpProviders::class)
@SpringBootTest(
    properties = [
        "roomaround.auth.clients.google-android=test-client",
        "roomaround.auth.clients.kakao-android=test-client",
        "roomaround.auth.clients.apple-ios=test-client",
        "roomaround.auth.apple.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "roomaround.auth.terms-version=v1",
        "roomaround.auth.privacy-version=v2",
        "roomaround.auth.policy-publications[0].policy=TERMS",
        "roomaround.auth.policy-publications[0].version=v1",
        "roomaround.auth.policy-publications[0].effective-at=2026-12-01T00:00:00Z",
        "roomaround.auth.policy-publications[0].url=https://example.org/terms/v1",
        "roomaround.auth.policy-publications[1].policy=PRIVACY",
        "roomaround.auth.policy-publications[1].version=v2",
        "roomaround.auth.policy-publications[1].effective-at=2026-12-02T00:00:00Z",
        "roomaround.auth.policy-publications[1].url=https://example.org/privacy/v2",
    ],
)
@AutoConfigureMockMvc
internal class ReleaseFlowE2eTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var ingestion: CatalogIngestion

    private lateinit var catalogSeed: SeededCatalog

    @BeforeEach
    fun seedCatalog() {
        val region = "SEOUL-MAPO"
        val venueId = VenueId(UUID.nameUUIDFromBytes("e2e-venue-mapo".toByteArray()))
        val t1 = ThemeId(UUID.nameUUIDFromBytes("e2e-theme-1".toByteArray()))
        val t2 = ThemeId(UUID.nameUUIDFromBytes("e2e-theme-2".toByteArray()))
        val t3 = ThemeId(UUID.nameUUIDFromBytes("e2e-theme-3".toByteArray()))
        val source = VerifiedSource("https://example.org/e2e-source", Instant.parse("2026-01-01T00:00:00Z"))
        val venue = Venue(venueId, "출시검증 홍대점", region)
        ingestion.upsert(
            CatalogBatch(
                regions = listOf(RegionInput(region, "마포")),
                venues = listOf(VenueInput(venue, "서울시 마포구", source)),
                themes =
                    listOf(t1, t2, t3).mapIndexed { index, id ->
                        ThemeInput(
                            theme = Theme(id, venueId, "출시검증테마${index + 1}", 3600),
                            players = 2..4,
                            source = source,
                            genres = setOf("추리"),
                            difficulty = "보통",
                            fear = FearLevel.LOW,
                            description = "출시 통합 검증용 합성 테마 ${index + 1}",
                            imageUrl = "https://example.org/e2e-theme-${index + 1}.png",
                        )
                    },
            ),
        )
        catalogSeed = SeededCatalog(region, venueId, listOf(t1, t2, t3))
    }

    @Test
    fun `가입부터 탐색, 파티, 초대, 투표, 예약, 후기, 기록, 커뮤니티, 알림, 통계, 탈퇴, 즉시 재가입까지 전 과정을 통과한다`() {
        val tag = UUID.randomUUID().toString().take(6)
        val ownerSubject = "owner-$tag"
        val owner = signUpViaAuth(ownerSubject, "방장$tag", "$ownerSubject@example.org")
        val guest = signUpViaAuth("guest-$tag", "참여$tag", "guest-$tag@example.org")
        val linkJoiner = signUpViaAuth("link-$tag", "링크$tag", "link-$tag@example.org")
        val outsider = signUpViaAuth("out-$tag", "외부$tag", "out-$tag@example.org")
        val ctx = FlowContext(owner, guest, linkJoiner, outsider, ownerSubject, tag)

        verifyPreferencesAndDiscovery(ctx.owner, catalogSeed)
        val partyId = createAndJoinParty(ctx.owner, ctx.guest, ctx.linkJoiner, catalogSeed.region)
        val bookingRev = recommendVoteAndBook(ctx.owner, ctx.guest, partyId, catalogSeed.venueId)
        verifyReviewsAndRecords(ctx, partyId, bookingRev, catalogSeed.themes.first())
        verifyCommunityAndReport(ctx)
        verifyNotificationsHomeSummary(ctx.owner, ctx.guest)
        verifyOwnerWithdrawalAndReSignup(ctx, partyId)
    }

    @Test
    fun `권한 거부, 초대·링크 동시 수락 경합, 중복 제출 멱등성·충돌, 예약 버전 충돌을 검증한다`() {
        val tag = UUID.randomUUID().toString().take(6)
        val owner = signUpViaAuth("race-o-$tag", "경합방$tag", "race-o-$tag@example.org")
        val c1 = signUpViaAuth("race-a-$tag", "경합일$tag", "race-a-$tag@example.org")
        val c2 = signUpViaAuth("race-b-$tag", "경합이$tag", "race-b-$tag@example.org")
        val outsider = signUpViaAuth("race-x-$tag", "외부인$tag", "race-x-$tag@example.org")

        // 비인증 홈 조회 401
        val unauth = callRaw(HttpMethod.GET, "/api/v1/home", token = null)
        assertEquals(401, unauth.status)

        // 지명 초대 동시 수락 경합 (정원 2명 = 방장 + 1명)
        val directPartyId = createParty(owner.token, capacity = 2, region = catalogSeed.region)
        val inv1 = inviteDirect(directPartyId, owner.token, c1.id)
        val inv2 = inviteDirect(directPartyId, owner.token, c2.id)
        val directRace =
            raceTwo(
                { callRaw(HttpMethod.PUT, "/api/v1/invitations/$inv1/reply", c1.token, mapOf("reply" to "ACCEPTED")) },
                { callRaw(HttpMethod.PUT, "/api/v1/invitations/$inv2/reply", c2.token, mapOf("reply" to "ACCEPTED")) },
            )
        assertEquals(listOf(200, 409), directRace.map { it.status }.sorted())
        assertEquals("PARTY_FULL", directRace.single { it.status == 409 }.json["code"].asString())

        // 비참여자 파티 상세 조회 404
        assertEquals(404, callRaw(HttpMethod.GET, "/api/v1/parties/$directPartyId", outsider.token).status)

        // 초대링크 동시 수락 경합 (정원 2명 = 방장 + 1명)
        val linkPartyId = createParty(owner.token, capacity = 2, region = catalogSeed.region)
        val linkUrl =
            call(HttpMethod.POST, "/api/v1/parties/$linkPartyId/invite-links", owner.token, 200)["url"].asString()
        val linkToken = linkUrl.substringAfterLast('/')
        val linkRace =
            raceTwo(
                {
                    val body = mapOf("token" to linkToken)
                    callRaw(HttpMethod.POST, "/api/v1/invite-links/accept", c1.token, body)
                },
                {
                    val body = mapOf("token" to linkToken)
                    callRaw(HttpMethod.POST, "/api/v1/invite-links/accept", c2.token, body)
                },
            )
        assertEquals(listOf(200, 409), linkRace.map { it.status }.sorted())
        assertEquals("PARTY_FULL", linkRace.single { it.status == 409 }.json["code"].asString())

        // 추천 → 투표/선택 → 예약 중복 제출 멱등성·충돌 + 예약 버전 충돌(STALE_BOOKING) + 비방장 403
        verifyBookingIdempotencyAndStale(owner, c1, c2, linkPartyId)
    }

    private fun verifyPreferencesAndDiscovery(
        owner: SignedUpMember,
        seed: SeededCatalog,
    ) {
        call(
            HttpMethod.PUT,
            "/api/v1/members/me/preferences",
            owner.token,
            200,
            mapOf(
                "regions" to listOf(seed.region),
                "genres" to listOf("추리"),
                "difficulties" to listOf("보통"),
                "fear" to "낮음",
            ),
        )
        val filters = call(HttpMethod.GET, "/api/v1/catalog/filters", token = null, expected = 200)
        assertTrue(filters["regions"].values().any { it["code"].asString() == seed.region })

        val list = call(HttpMethod.GET, "/api/v1/themes?regions=${seed.region}&limit=20", owner.token, 200)
        assertTrue(list["items"].values().size >= 3)

        val firstThemeId = seed.themes.first().value
        val detail = call(HttpMethod.GET, "/api/v1/themes/$firstThemeId", owner.token, 200)
        assertEquals(firstThemeId.toString(), detail["theme"]["id"].asString())

        call(HttpMethod.PUT, "/api/v1/members/me/bookmarks/$firstThemeId", owner.token, 204)
        val bookmarks = call(HttpMethod.GET, "/api/v1/members/me/bookmarks", owner.token, 200)
        assertTrue(bookmarks["items"].values().any { it["id"].asString() == firstThemeId.toString() })
    }

    private fun createAndJoinParty(
        owner: SignedUpMember,
        guest: SignedUpMember,
        linkJoiner: SignedUpMember,
        region: String,
    ): UUID {
        val partyId = createParty(owner.token, capacity = 3, region = region)
        val inviteId = inviteDirect(partyId, owner.token, guest.id)
        val accepted =
            call(
                HttpMethod.PUT,
                "/api/v1/invitations/$inviteId/reply",
                guest.token,
                200,
                mapOf("reply" to "ACCEPTED"),
            )
        assertEquals("ACCEPTED", accepted["status"].asString())

        val linkToken =
            call(HttpMethod.POST, "/api/v1/parties/$partyId/invite-links", owner.token, 200)["url"]
                .asString()
                .substringAfterLast('/')
        val preview =
            call(HttpMethod.POST, "/api/v1/invite-links/preview", token = null, 200, mapOf("token" to linkToken))
        assertTrue(preview["name"].asString().isNotBlank())
        val joined =
            call(HttpMethod.POST, "/api/v1/invite-links/accept", linkJoiner.token, 200, mapOf("token" to linkToken))
        assertEquals(partyId.toString(), joined["party"]["id"].asString())
        return partyId
    }

    private fun recommendVoteAndBook(
        owner: SignedUpMember,
        guest: SignedUpMember,
        partyId: UUID,
        venueId: VenueId,
    ): UUID {
        val roundId = recommendAndVote(owner, guest, partyId)
        return bookAndConfirmCompletion(owner, partyId, roundId, venueId)
    }

    private fun recommendAndVote(
        owner: SignedUpMember,
        guest: SignedUpMember,
        partyId: UUID,
    ): UUID {
        val roundResp =
            call(
                HttpMethod.POST,
                "/api/v1/parties/$partyId/rounds",
                owner.token,
                200,
                mapOf("requestId" to UUID.randomUUID(), "previousRoundId" to null),
            )
        val round = roundResp["round"]
        val roundId = UUID.fromString(round["id"].asString())
        val candidates = round["candidates"].values()
        assertTrue(candidates.size >= 2)
        val chosenThemeId = UUID.fromString(candidates.first()["theme"]["id"].asString())

        call(HttpMethod.POST, "/api/v1/parties/$partyId/rounds/$roundId/poll", owner.token, 200)
        call(
            HttpMethod.POST,
            "/api/v1/parties/$partyId/rounds/$roundId/ballots",
            owner.token,
            200,
            mapOf("themeId" to chosenThemeId),
        )
        val voted =
            call(
                HttpMethod.POST,
                "/api/v1/parties/$partyId/rounds/$roundId/ballots",
                guest.token,
                200,
                mapOf("themeId" to chosenThemeId),
            )
        assertEquals(chosenThemeId.toString(), voted["myVote"].asString())

        // 방장이 최종 후보 확정(마감 후 동률 선택 시나리오로 전환)
        db.update(
            "update poll set status = 'TIE', started_at = clock_timestamp() - interval '2 days' where round_id = ?",
            roundId,
        )
        call(
            HttpMethod.POST,
            "/api/v1/parties/$partyId/rounds/$roundId/selection",
            owner.token,
            200,
            mapOf("themeId" to chosenThemeId),
        )
        return roundId
    }

    private fun bookAndConfirmCompletion(
        owner: SignedUpMember,
        partyId: UUID,
        roundId: UUID,
        venueId: VenueId,
    ): UUID {
        val scheduled = Instant.now().plus(2, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val booked =
            call(
                HttpMethod.POST,
                "/api/v1/parties/$partyId/booking",
                owner.token,
                200,
                bookingPayload(roundId, venueId.value, scheduled, headcount = 3),
            )
        val rev1 = UUID.fromString(booked["revision"].asString())

        val revisedScheduled = scheduled.plus(1, ChronoUnit.HOURS)
        val revised =
            call(
                HttpMethod.PUT,
                "/api/v1/parties/$partyId/booking/$rev1",
                owner.token,
                200,
                bookingPayload(roundId, venueId.value, revisedScheduled, headcount = 3),
            )
        val rev2 = UUID.fromString(revised["revision"].asString())
        assertNotEquals(rev1, rev2)

        // 종료 후 소요 시간 미상인 예약만 개인 종료 확인(204) 가능 — 소요 시간 존재 시 409 STATE_CONFLICT
        val past = Instant.now().minus(3, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS)
        db.update("update booking set scheduled_at = ? where party_id = ?", Timestamp.from(past), partyId)
        val knownCompletion =
            callRaw(HttpMethod.PUT, "/api/v1/parties/$partyId/booking/$rev2/completion/me", owner.token)
        assertEquals(409, knownCompletion.status)
        assertEquals("STATE_CONFLICT", knownCompletion.json["code"].asString())
        db.update("update booking set duration_seconds = null where party_id = ?", partyId)
        call(HttpMethod.PUT, "/api/v1/parties/$partyId/booking/$rev2/completion/me", owner.token, 204)
        return rev2
    }

    private fun verifyReviewsAndRecords(
        ctx: FlowContext,
        partyId: UUID,
        bookingRev: UUID,
        themeId: ThemeId,
    ) {
        val partyReview =
            call(
                HttpMethod.POST,
                "/api/v1/parties/$partyId/booking/$bookingRev/reviews",
                ctx.owner.token,
                201,
                mapOf("requestId" to UUID.randomUUID(), "title" to "파티 후기", "body" to "재미있었습니다.", "halfStars" to 9),
            )
        val partyReviewPostId = partyReview["review"]["postId"].asString()

        val manualReview =
            call(
                HttpMethod.POST,
                "/api/v1/themes/${themeId.value}/reviews",
                ctx.owner.token,
                201,
                mapOf("requestId" to UUID.randomUUID(), "title" to "직접 후기", "body" to "추천합니다.", "halfStars" to 8),
            )
        assertTrue(manualReview["review"]["postId"].asString().isNotBlank())

        val frame = call(HttpMethod.GET, "/api/v1/reviews/$partyReviewPostId/frame", ctx.owner.token, 200)
        assertEquals("파티 후기", frame["title"].asString())

        val perf = mapOf("escaped" to true, "hints" to 1, "elapsedSeconds" to 2400, "remainingSeconds" to 1200)
        call(
            HttpMethod.POST,
            "/api/v1/parties/$partyId/booking/$bookingRev/records",
            ctx.owner.token,
            201,
            mapOf("requestId" to UUID.randomUUID(), "performance" to perf),
        )
        call(
            HttpMethod.POST,
            "/api/v1/members/me/records",
            ctx.owner.token,
            201,
            mapOf(
                "requestId" to UUID.randomUUID(),
                "themeId" to themeId.value,
                "themeName" to "출시검증테마1",
                "venueName" to "출시검증 홍대점",
                "playedAt" to
                    Instant
                        .now()
                        .minus(5, ChronoUnit.DAYS)
                        .truncatedTo(ChronoUnit.SECONDS)
                        .toString(),
                "headcount" to 2,
                "durationSeconds" to 3600,
                "performance" to perf,
            ),
        )
    }

    private fun verifyCommunityAndReport(ctx: FlowContext) {
        val post =
            call(
                HttpMethod.POST,
                "/api/v1/posts",
                ctx.owner.token,
                201,
                mapOf("requestId" to UUID.randomUUID(), "title" to "모집글", "body" to "함께 가요"),
            )
        val postId = post["post"]["id"].asString()
        val comment =
            call(
                HttpMethod.POST,
                "/api/v1/posts/$postId/comments",
                ctx.guest.token,
                201,
                mapOf("requestId" to UUID.randomUUID(), "body" to "참여 희망합니다."),
            )
        assertTrue(comment["id"].asString().isNotBlank())

        val receipt =
            call(
                HttpMethod.POST,
                "/api/v1/reports",
                ctx.outsider.token,
                202,
                mapOf(
                    "targetType" to "POST",
                    "targetId" to postId,
                    "reason" to "합성 신고 테스트",
                    "requestId" to UUID.randomUUID(),
                ),
            )
        assertEquals("RECEIVED", receipt["status"].asString())
    }

    private fun verifyNotificationsHomeSummary(
        owner: SignedUpMember,
        guest: SignedUpMember,
    ) {
        val unread = call(HttpMethod.GET, "/api/v1/notifications/unread-count", guest.token, 200)
        assertTrue(unread["count"].asInt() >= 1)

        val notifications = call(HttpMethod.GET, "/api/v1/notifications", guest.token, 200)
        val firstNotifId = notifications["items"].values().first()["id"].asString()
        call(HttpMethod.PUT, "/api/v1/notifications/$firstNotifId/read", guest.token, 204)

        val home = call(HttpMethod.GET, "/api/v1/home", owner.token, 200)
        assertTrue(home.has("parties") && home.has("recommendations") && home.has("recruitments"))

        val summary = call(HttpMethod.GET, "/api/v1/members/me/summary", owner.token, 200)
        assertEquals(2L, summary["plays"].asLong())
        assertEquals(2L, summary["escaped"].asLong())
        assertEquals(2L, summary["reviews"].asLong())
        assertEquals(1L, summary["bookmarks"].asLong())
        assertEquals(1L, summary["activeParties"].asLong())
    }

    private fun verifyOwnerWithdrawalAndReSignup(
        ctx: FlowContext,
        partyId: UUID,
    ) {
        // 방장 상태에서는 탈퇴 사전 확인이 requiresAction=true이고 탈퇴 실행은 409 OWNER_ACTION_REQUIRED
        val planBefore = call(HttpMethod.GET, "/api/v1/members/me/withdrawal", ctx.owner.token, 200)
        assertTrue(planBefore["requiresAction"].asBoolean())
        val blockedWithdraw =
            callRaw(
                HttpMethod.POST,
                "/api/v1/members/me/withdrawal",
                ctx.owner.token,
                mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
            )
        assertEquals(409, blockedWithdraw.status)
        assertEquals("OWNER_ACTION_REQUIRED", blockedWithdraw.json["code"].asString())

        // 참여자 탈퇴 후 기존 세션 401
        call(
            HttpMethod.POST,
            "/api/v1/members/me/withdrawal",
            ctx.guest.token,
            204,
            mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
        )
        assertEquals(401, callRaw(HttpMethod.GET, "/api/v1/members/me", ctx.guest.token).status)

        // 방장 파티 해산 후 탈퇴 → 기존 세션 401
        call(HttpMethod.DELETE, "/api/v1/parties/$partyId", ctx.owner.token, 204)
        val planAfter = call(HttpMethod.GET, "/api/v1/members/me/withdrawal", ctx.owner.token, 200)
        assertFalse(planAfter["requiresAction"].asBoolean())
        call(
            HttpMethod.POST,
            "/api/v1/members/me/withdrawal",
            ctx.owner.token,
            204,
            mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
        )
        assertEquals(401, callRaw(HttpMethod.GET, "/api/v1/members/me", ctx.owner.token).status)
        assertEquals(200, callRaw(HttpMethod.GET, "/api/v1/members/me", ctx.linkJoiner.token).status)

        // 동일 소셜 subject로 즉시 재가입
        val rejoined = signUpViaAuth(ctx.ownerSubject, "재가${ctx.tag}", "${ctx.ownerSubject}@example.org")
        assertNotEquals(ctx.owner.id, rejoined.id)
        val me = call(HttpMethod.GET, "/api/v1/members/me", rejoined.token, 200)
        assertEquals(rejoined.id.toString(), me["id"].asString())
    }

    private fun verifyBookingIdempotencyAndStale(
        owner: SignedUpMember,
        c1: SignedUpMember,
        c2: SignedUpMember,
        partyId: UUID,
    ) {
        val partyDetail = call(HttpMethod.GET, "/api/v1/parties/$partyId", owner.token, 200)
        val members = partyDetail["members"].values().map { it["id"].asString() }.toSet()
        val guest = if (c1.id.toString() in members) c1 else c2
        val roundId = prepareSelectedRound(owner.token, partyId, catalogSeed.themes.first().value)

        val requestId = UUID.randomUUID()
        val scheduled = Instant.now().plus(3, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        val body1 = bookingPayload(roundId, catalogSeed.venueId.value, scheduled, headcount = 2, requestId = requestId)
        val first = call(HttpMethod.POST, "/api/v1/parties/$partyId/booking", owner.token, 200, body1)
        val replay = call(HttpMethod.POST, "/api/v1/parties/$partyId/booking", owner.token, 200, body1)
        assertEquals(first["revision"].asString(), replay["revision"].asString())

        val conflictBody =
            bookingPayload(roundId, catalogSeed.venueId.value, scheduled.plusSeconds(3600), 2, requestId)
        val reused = callRaw(HttpMethod.POST, "/api/v1/parties/$partyId/booking", owner.token, conflictBody)
        assertEquals(409, reused.status)
        assertEquals("REQUEST_REUSED", reused.json["code"].asString())

        val rev1 = UUID.fromString(first["revision"].asString())
        val forbiddenBody = bookingPayload(roundId, catalogSeed.venueId.value, scheduled.plusSeconds(7200), 2)
        val forbidden = callRaw(HttpMethod.PUT, "/api/v1/parties/$partyId/booking/$rev1", guest.token, forbiddenBody)
        assertEquals(403, forbidden.status)

        call(HttpMethod.PUT, "/api/v1/parties/$partyId/booking/$rev1", owner.token, 200, forbiddenBody)
        val staleBody = bookingPayload(roundId, catalogSeed.venueId.value, scheduled.plusSeconds(10800), 2)
        val stale = callRaw(HttpMethod.PUT, "/api/v1/parties/$partyId/booking/$rev1", owner.token, staleBody)
        assertEquals(409, stale.status)
        assertEquals("STALE_BOOKING", stale.json["code"].asString())
    }

    private fun prepareSelectedRound(
        ownerToken: String,
        partyId: UUID,
        themeId: UUID,
    ): UUID {
        val roundId =
            UUID.fromString(
                call(
                    HttpMethod.POST,
                    "/api/v1/parties/$partyId/rounds",
                    ownerToken,
                    200,
                    mapOf("requestId" to UUID.randomUUID(), "previousRoundId" to null),
                )["round"]["id"].asString(),
            )
        db.update(
            "insert into poll(round_id, party_id, started_at, status, selected_theme_id) " +
                "values (?, ?, clock_timestamp(), 'SELECTED', ?)",
            roundId,
            partyId,
            themeId,
        )
        db.update(
            "insert into selection(party_id, round_id, theme_id) values (?, ?, ?) on conflict do nothing",
            partyId,
            roundId,
            themeId,
        )
        return roundId
    }

    private fun signUpViaAuth(
        subject: String,
        nickname: String,
        email: String,
    ): SignedUpMember {
        val attempt =
            call(
                HttpMethod.POST,
                "/api/v1/auth/attempts",
                token = null,
                expected = 200,
                body = mapOf("provider" to "GOOGLE", "platform" to "ANDROID"),
            )
        val jwt = TestIssuer.sign(attempt["nonce"].asString(), subject, email = email)
        val login =
            call(
                HttpMethod.POST,
                "/api/v1/auth/login",
                token = null,
                expected = 200,
                body = mapOf("attemptId" to attempt["attemptId"].asString(), "idToken" to jwt),
            )
        assertEquals("COMPLETE_SIGNUP", login["nextStep"].asString())
        val signup =
            call(
                HttpMethod.POST,
                "/api/v1/auth/signup",
                token = null,
                expected = 200,
                body =
                    mapOf(
                        "signupToken" to login["signup"]["signupToken"].asString(),
                        "nickname" to nickname,
                        "email" to email,
                        "consents" to
                            mapOf(
                                "termsVersion" to "v1",
                                "privacyVersion" to "v2",
                                "acceptTerms" to true,
                                "acceptPrivacy" to true,
                            ),
                    ),
            )
        val token = signup["accessToken"].asString()
        val me = call(HttpMethod.GET, "/api/v1/members/me", token, 200)
        return SignedUpMember(
            id = UUID.fromString(me["id"].asString()),
            token = token,
        )
    }

    private fun createParty(
        ownerToken: String,
        capacity: Int,
        region: String,
    ): UUID {
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                ownerToken,
                201,
                mapOf(
                    "name" to "출시검증 파티",
                    "intro" to "함께 플레이해요",
                    "capacity" to capacity,
                    "expectedAt" to
                        Instant
                            .now()
                            .plus(7, ChronoUnit.DAYS)
                            .truncatedTo(ChronoUnit.SECONDS)
                            .toString(),
                    "criteria" to
                        mapOf(
                            "regions" to listOf(region),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        ),
                    "requestId" to UUID.randomUUID(),
                ),
            )
        return UUID.fromString(created["party"]["id"].asString())
    }

    private fun inviteDirect(
        partyId: UUID,
        ownerToken: String,
        targetId: UUID,
    ): String =
        call(
            HttpMethod.POST,
            "/api/v1/parties/$partyId/invitations",
            ownerToken,
            200,
            mapOf("memberId" to targetId),
        )["id"].asString()

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        expected: Int,
        body: Any? = null,
    ): JsonNode {
        val result = callRaw(method, path, token, body)
        assertEquals(expected, result.status, "[$method $path] ${result.bodyText}")
        return result.json
    }

    private fun callRaw(
        method: HttpMethod,
        path: String,
        token: String?,
        body: Any? = null,
    ): RawResult {
        val req = request(method, path)
        token?.let { req.header("Authorization", "Bearer $it") }
        body?.let { req.contentType(MediaType.APPLICATION_JSON).content(mapper.writeValueAsBytes(it)) }
        val response = mvc.perform(req).andReturn().response
        val text = response.contentAsString
        val json = if (text.isBlank()) mapper.createObjectNode() else mapper.readTree(text)
        return RawResult(response.status, text, json)
    }
}

private fun bookingPayload(
    roundId: UUID,
    venueId: UUID,
    scheduledAt: Instant,
    headcount: Int,
    requestId: UUID = UUID.randomUUID(),
): Map<String, Any> =
    mapOf(
        "roundId" to roundId,
        "venueId" to venueId,
        "scheduledAt" to scheduledAt.toString(),
        "headcount" to headcount,
        "requestId" to requestId,
    )

private fun raceTwo(
    first: () -> RawResult,
    second: () -> RawResult,
): List<RawResult> {
    val barrier = CyclicBarrier(2)
    Executors.newFixedThreadPool(2).use { pool ->
        val f1 =
            pool.submit<RawResult> {
                barrier.await(10, TimeUnit.SECONDS)
                first()
            }
        val f2 =
            pool.submit<RawResult> {
                barrier.await(10, TimeUnit.SECONDS)
                second()
            }
        return listOf(f1.get(10, TimeUnit.SECONDS), f2.get(10, TimeUnit.SECONDS))
    }
}

private data class FlowContext(
    val owner: SignedUpMember,
    val guest: SignedUpMember,
    val linkJoiner: SignedUpMember,
    val outsider: SignedUpMember,
    val ownerSubject: String,
    val tag: String,
)

private data class SeededCatalog(
    val region: String,
    val venueId: VenueId,
    val themes: List<ThemeId>,
)

private data class SignedUpMember(
    val id: UUID,
    val token: String,
)

private data class RawResult(
    val status: Int,
    val bodyText: String,
    val json: JsonNode,
)
