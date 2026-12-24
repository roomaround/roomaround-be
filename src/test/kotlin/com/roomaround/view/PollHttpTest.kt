// 격리 DB와 실제 접근 토큰으로 비밀 투표 시작과 제출, 동시성, 마감 및 일정 재설정의 HTTP 계약을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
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
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.Invitations
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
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
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class PollHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Suppress("LongParameterList")
    private class Fixture(
        val owner: MemberId,
        val guest: MemberId,
        val ownerToken: String,
        val guestToken: String,
        val party: PartyId,
    ) {
        val roundsPath get() = "/api/v1/parties/${party.value}/rounds"
        val reschedulePath get() = "/api/v1/parties/${party.value}/reschedule"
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

    private fun fixture(
        themes: List<String>,
        full: Boolean = true,
        expectedAt: Instant = Instant.parse("2100-01-01T00:00:00Z"),
    ): Fixture {
        val region = "POLL-${UUID.randomUUID()}".take(REGION_LENGTH)
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.randomUUID()), "투표 지점", region)
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput(region, "투표 지역")),
                listOf(VenueInput(venue, "주소", source)),
                themes.map { name ->
                    ThemeInput(
                        Theme(ThemeId(UUID.randomUUID()), venue.id, name),
                        1..CAPACITY,
                        source,
                        setOf("추리"),
                        "보통",
                    )
                },
            ),
        )
        val owner = member()
        val guest = member()
        val ownerToken = sessions.accessToken(owner.value)
        val body =
            mapOf(
                "name" to "투표 모임",
                "intro" to "비밀 투표 테스트",
                "capacity" to CAPACITY,
                "expectedAt" to expectedAt.toString(),
                "criteria" to
                    mapOf(
                        "regions" to listOf(region),
                        "genres" to emptyList<String>(),
                        "difficulties" to emptyList<String>(),
                    ),
                "requestId" to UUID.randomUUID(),
            )
        val created = call(HttpMethod.POST, "/api/v1/parties", ownerToken, 201, body)
        val party = PartyId(UUID.fromString(created["party"]["id"].asString()))
        if (full) invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        return Fixture(owner, guest, ownerToken, sessions.accessToken(guest.value), party)
    }

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Map<String, Any?>? = null,
    ): JsonNode {
        val req = request(method, path)
        token?.let { req.header("Authorization", "Bearer $it") }
        body?.let { req.contentType("application/json").content(mapper.writeValueAsBytes(it)) }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        val result = mapper.readTree(response.contentAsByteArray)
        if (status >= 400) assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        return result
    }

    private fun recommend(
        f: Fixture,
        previous: String? = null,
    ): JsonNode =
        call(
            HttpMethod.POST,
            f.roundsPath,
            f.ownerToken,
            200,
            mapOf("requestId" to UUID.randomUUID(), "previousRoundId" to previous),
        )["round"]

    private fun startPoll(
        f: Fixture,
        roundId: String,
        status: Int = 200,
        token: String? = f.ownerToken,
    ): JsonNode = call(HttpMethod.POST, "${f.roundsPath}/$roundId/poll", token, status)

    private fun castVote(
        f: Fixture,
        roundId: String,
        themeId: Any?,
        status: Int = 200,
        token: String? = f.ownerToken,
    ): JsonNode = call(HttpMethod.POST, "${f.roundsPath}/$roundId/ballots", token, status, mapOf("themeId" to themeId))

    private fun reschedule(
        f: Fixture,
        roundId: Any?,
        expectedAt: Any?,
        status: Int = 200,
        token: String? = f.ownerToken,
    ): JsonNode =
        call(
            HttpMethod.PUT,
            f.reschedulePath,
            token,
            status,
            mapOf("expectedAt" to expectedAt, "roundId" to roundId),
        )

    private fun JsonNode.candidateIds(): List<String> = this["candidates"].values().map { it["theme"]["id"].asString() }

    @Test
    fun `방장이 후보 2~3개로 투표를 시작하면 대상마다 알림 한 건이 생기고 권한과 조건 위반을 거부한다`() {
        val f = fixture(listOf("가", "나"))
        val round = recommend(f)
        val roundId = round["id"].asString()
        val outsider = sessions.accessToken(member().value)

        assertEquals("AUTH_REQUIRED", startPoll(f, roundId, 401, null)["code"].asString())
        assertEquals("NOT_FOUND", startPoll(f, roundId, 404, outsider)["code"].asString())
        assertEquals("FORBIDDEN", startPoll(f, roundId, 403, f.guestToken)["code"].asString())
        assertEquals("STALE_ROUND", startPoll(f, UUID.randomUUID().toString(), 409)["code"].asString())

        val started = startPoll(f, roundId)
        assertEquals("VOTING", started["status"].asString())
        assertTrue(started["deadline"].isString)
        assertTrue(started["myVote"].isNull && started["totals"].isNull && started["selectedThemeId"].isNull)
        assertEquals(0, started["leaders"].size())
        assertEquals(0, started["voteProgress"]["votedCount"].asInt())
        assertEquals(2, started["voteProgress"]["eligibleCount"].asInt())

        val notices =
            db.queryForList(
                "select recipient_id from notification where round_id=? and kind='VOTE_STARTED'",
                UUID::class.java,
                UUID.fromString(roundId),
            )
        assertEquals(setOf(f.owner.value, f.guest.value), notices.toSet())
        assertEquals(2, notices.size)

        assertEquals("STATE_CONFLICT", startPoll(f, roundId, 409)["code"].asString())

        val single = fixture(listOf("단독"))
        val singleRound = recommend(single)["id"].asString()
        assertEquals("STATE_CONFLICT", startPoll(single, singleRound, 409)["code"].asString())

        val three = fixture(listOf("가", "나", "다"))
        val threeRound = recommend(three)["id"].asString()
        assertEquals("VOTING", startPoll(three, threeRound)["status"].asString())

        val expired = fixture(listOf("가", "나"))
        val expiredRound = recommend(expired)["id"].asString()
        db.update(
            "update party set expected_at=? where id=?",
            Timestamp.from(Instant.now().minusSeconds(60)),
            expired.party.value,
        )
        assertEquals("STATE_CONFLICT", startPoll(expired, expiredRound, 409)["code"].asString())

        val notFull = fixture(listOf("가", "나"))
        val notFullRound = recommend(notFull)["id"].asString()
        db.update("delete from participant where party_id=? and member_id=?", notFull.party.value, notFull.guest.value)
        assertEquals("STATE_CONFLICT", startPoll(notFull, notFullRound, 409)["code"].asString())
    }

    @Test
    fun `비밀 투표 제출은 마감 전 득표를 숨기고 단독 선정과 동률 및 응답 유실 복구를 구분한다`() {
        val f = fixture(listOf("가", "나"))
        val round = recommend(f)
        val roundId = round["id"].asString()
        val candidates = round.candidateIds()
        val outsider = sessions.accessToken(member().value)

        assertEquals("POLL_CLOSED", castVote(f, roundId, candidates[0], 409)["code"].asString())
        startPoll(f, roundId)

        assertEquals("AUTH_REQUIRED", castVote(f, roundId, candidates[0], 401, null)["code"].asString())
        assertEquals("NOT_FOUND", castVote(f, roundId, candidates[0], 404, outsider)["code"].asString())
        assertEquals("INVALID_CANDIDATE", castVote(f, roundId, UUID.randomUUID(), 400)["code"].asString())
        assertEquals("INVALID_REQUEST", castVote(f, roundId, "not-a-uuid", 400)["code"].asString())
        assertEquals("STALE_ROUND", castVote(f, UUID.randomUUID().toString(), candidates[0], 409)["code"].asString())

        val firstVote = castVote(f, roundId, candidates[0], 200, f.ownerToken)
        assertEquals("VOTING", firstVote["status"].asString())
        assertEquals(candidates[0], firstVote["myVote"].asString())
        assertTrue(firstVote["totals"].isNull)
        assertEquals(0, firstVote["leaders"].size())
        assertEquals(1, firstVote["voteProgress"]["votedCount"].asInt())
        assertEquals(2, firstVote["voteProgress"]["eligibleCount"].asInt())

        val guestDetail = call(HttpMethod.GET, "${f.roundsPath}/$roundId", f.guestToken, 200)
        assertTrue(guestDetail["myVote"].isNull && guestDetail["totals"].isNull && guestDetail["leaders"].isEmpty)

        assertEquals("ALREADY_VOTED", castVote(f, roundId, candidates[1], 409, f.ownerToken)["code"].asString())

        val secondVote = castVote(f, roundId, candidates[0], 200, f.guestToken)
        assertEquals("SELECTED", secondVote["status"].asString())
        assertTrue(secondVote["deadline"].isNull)
        assertEquals(candidates[0], secondVote["myVote"].asString())
        assertEquals(candidates[0], secondVote["selectedThemeId"].asString())
        assertEquals(listOf(2, 0), secondVote["totals"].values().map { it["votes"].asInt() })
        assertTrue(secondVote["leaders"].isEmpty)
        assertEquals(2, secondVote["voteProgress"]["votedCount"].asInt())
        assertEquals(2, secondVote["voteProgress"]["eligibleCount"].asInt())

        assertEquals("ALREADY_VOTED", castVote(f, roundId, candidates[0], 409, f.guestToken)["code"].asString())
        assertEquals(secondVote, call(HttpMethod.GET, "${f.roundsPath}/$roundId", f.guestToken, 200))

        val tiedFixture = fixture(listOf("가", "나"))
        val tiedRound = recommend(tiedFixture)
        val tiedId = tiedRound["id"].asString()
        val tiedCandidates = tiedRound.candidateIds()
        startPoll(tiedFixture, tiedId)
        castVote(tiedFixture, tiedId, tiedCandidates[0], 200, tiedFixture.ownerToken)
        val tied = castVote(tiedFixture, tiedId, tiedCandidates[1], 200, tiedFixture.guestToken)
        assertEquals("TIED", tied["status"].asString())
        assertTrue(tied["selectedThemeId"].isNull && tied["deadline"].isNull)
        assertEquals(listOf(1, 1), tied["totals"].values().map { it["votes"].asInt() })
        assertEquals(tiedCandidates.toSet(), tied["leaders"].values().map { it.asString() }.toSet())
    }

    @Test
    fun `투표권 없는 참여자는 403으로 거부하고 동시 제출에서도 한 명당 한 표와 마감을 보장한다`() {
        val f = fixture(listOf("가", "나"))
        val round = recommend(f)
        val roundId = round["id"].asString()
        val candidates = round.candidateIds()
        startPoll(f, roundId)

        val latecomer = member()
        db.update("update party set capacity=3 where id=?", f.party.value)
        db.update("insert into participant(party_id,member_id) values (?,?)", f.party.value, latecomer.value)
        assertEquals(
            "FORBIDDEN",
            castVote(f, roundId, candidates[0], 403, sessions.accessToken(latecomer.value))["code"].asString(),
        )

        val executor = Executors.newFixedThreadPool(2)
        try {
            val ready = CountDownLatch(2)
            val go = CountDownLatch(1)
            val ownerFutures =
                List(2) { index ->
                    executor.submit<Int> {
                        ready.countDown()
                        go.await()
                        val req =
                            request(HttpMethod.POST, "${f.roundsPath}/$roundId/ballots")
                                .header("Authorization", "Bearer ${f.ownerToken}")
                                .contentType("application/json")
                                .content(mapper.writeValueAsBytes(mapOf("themeId" to candidates[index])))
                        mvc
                            .perform(req)
                            .andReturn()
                            .response.status
                    }
                }
            ready.await()
            go.countDown()
            val statuses = ownerFutures.map { it.get() }.sorted()
            assertEquals(listOf(200, 409), statuses)
            val count =
                db.queryForObject(
                    "select count(*) from ballot where round_id=? and member_id=?",
                    Int::class.java,
                    UUID.fromString(roundId),
                    f.owner.value,
                )
            assertEquals(1, count)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `서로 다른 참여자의 동시 투표 제출도 누락 없이 마감된다`() {
        val executor = Executors.newFixedThreadPool(2)
        try {
            val both = fixture(listOf("가", "나"))
            val bothRound = recommend(both)
            val bothId = bothRound["id"].asString()
            val bothTheme = bothRound.candidateIds().first()
            startPoll(both, bothId)
            val bothReady = CountDownLatch(2)
            val bothGo = CountDownLatch(1)
            val tokens = listOf(both.ownerToken, both.guestToken)
            val results =
                tokens.map { token ->
                    executor.submit<JsonNode> {
                        bothReady.countDown()
                        bothGo.await()
                        castVote(both, bothId, bothTheme, 200, token)
                    }
                }
            bothReady.await()
            bothGo.countDown()
            val states = results.map { it.get()["status"].asString() }.sorted()
            assertEquals(listOf("SELECTED", "VOTING"), states)
        } finally {
            executor.shutdownNow()
        }
    }

    @Test
    fun `예정 시각과 5일 중 이른 마감 및 이탈 규칙과 0표 무효 마감을 적용한다`() {
        val earlyExpected =
            Instant
                .now()
                .plus(2, ChronoUnit.DAYS)
                .truncatedTo(ChronoUnit.SECONDS)
        val early = fixture(listOf("가", "나"), expectedAt = earlyExpected)
        val earlyRound = recommend(early)
        val earlyId = earlyRound["id"].asString()
        val earlyStarted = startPoll(early, earlyId)
        assertEquals(earlyExpected, Instant.parse(earlyStarted["deadline"].asString()))

        db.update("update party set expected_at=clock_timestamp()-interval '1 minute' where id=?", early.party.value)
        assertEquals("POLL_CLOSED", castVote(early, earlyId, earlyRound.candidateIds()[0], 409)["code"].asString())
        val invalid = call(HttpMethod.GET, "${early.roundsPath}/$earlyId", early.ownerToken, 200)
        assertEquals("INVALID", invalid["status"].asString())
        assertEquals(listOf(0, 0), invalid["totals"].values().map { it["votes"].asInt() })
        assertEquals(0, invalid["voteProgress"]["votedCount"].asInt())
        assertEquals(2, invalid["voteProgress"]["eligibleCount"].asInt())

        val depart = fixture(listOf("가", "나"))
        val departRound = recommend(depart)
        val departId = departRound["id"].asString()
        val departCandidates = departRound.candidateIds()
        startPoll(depart, departId)
        castVote(depart, departId, departCandidates[0], 200, depart.ownerToken)
        val deleteNotice = "delete from notification where round_id=? and recipient_id=?"
        db.update(deleteNotice, UUID.fromString(departId), depart.guest.value)
        db.update("delete from elector where round_id=? and member_id=?", UUID.fromString(departId), depart.guest.value)
        val afterDeparture = call(HttpMethod.GET, "${depart.roundsPath}/$departId", depart.ownerToken, 200)
        assertEquals("SELECTED", afterDeparture["status"].asString())
        assertEquals(departCandidates[0], afterDeparture["selectedThemeId"].asString())
        assertEquals(1, afterDeparture["voteProgress"]["votedCount"].asInt())
        assertEquals(1, afterDeparture["voteProgress"]["eligibleCount"].asInt())
        assertTrue(afterDeparture["leaders"].isEmpty)

        val fiveDays = fixture(listOf("가", "나"))
        val fiveRound = recommend(fiveDays)
        val fiveId = fiveRound["id"].asString()
        val fiveCandidates = fiveRound.candidateIds()
        startPoll(fiveDays, fiveId)
        castVote(fiveDays, fiveId, fiveCandidates[0], 200, fiveDays.ownerToken)
        db.update(
            "update poll set started_at=clock_timestamp()-interval '5 days 1 minute' where round_id=?",
            UUID.fromString(fiveId),
        )
        val closedCode = castVote(fiveDays, fiveId, fiveCandidates[1], 409, fiveDays.guestToken)["code"].asString()
        assertEquals("POLL_CLOSED", closedCode)
        val afterFiveDays = call(HttpMethod.GET, "${fiveDays.roundsPath}/$fiveId", fiveDays.guestToken, 200)
        assertEquals("SELECTED", afterFiveDays["status"].asString())
        assertEquals(fiveCandidates[0], afterFiveDays["selectedThemeId"].asString())
        assertEquals(listOf(1, 0), afterFiveDays["totals"].values().map { it["votes"].asInt() })
        assertTrue(afterFiveDays["leaders"].isEmpty)
        assertEquals(1, afterFiveDays["voteProgress"]["votedCount"].asInt())
        assertEquals(2, afterFiveDays["voteProgress"]["eligibleCount"].asInt())
    }

    @Test
    fun `일정 재설정은 첫 추천 전과 기존 후보 유지 및 무효 회차와 오래된 요청을 구분한다`() {
        val future = Instant.parse("2101-01-01T00:00:00Z").toString()
        val outsider = sessions.accessToken(member().value)

        val beforeRec = fixture(listOf("가", "나"))
        assertEquals("AUTH_REQUIRED", reschedule(beforeRec, null, future, 401, null)["code"].asString())
        assertEquals("NOT_FOUND", reschedule(beforeRec, null, future, 404, outsider)["code"].asString())
        assertEquals("FORBIDDEN", reschedule(beforeRec, null, future, 403, beforeRec.guestToken)["code"].asString())
        assertEquals("INVALID_SCHEDULE", reschedule(beforeRec, null, Instant.EPOCH.toString(), 400)["code"].asString())
        assertEquals("INVALID_REQUEST", reschedule(beforeRec, null, "not-a-date", 400)["code"].asString())
        call(HttpMethod.PUT, beforeRec.reschedulePath, beforeRec.ownerToken, 400, mapOf("expectedAt" to future))
        assertEquals("STATE_CONFLICT", reschedule(beforeRec, null, future, 409)["code"].asString())
        assertEquals("STALE_ROUND", reschedule(beforeRec, UUID.randomUUID().toString(), future, 409)["code"].asString())

        db.update(
            "update party set expected_at=? where id=?",
            Timestamp.from(Instant.now().minusSeconds(60)),
            beforeRec.party.value,
        )
        val recoveredBeforeRec = reschedule(beforeRec, null, future)
        assertEquals(future, recoveredBeforeRec["party"]["expectedAt"].asString())
        assertEquals("READY", recoveredBeforeRec["party"]["stage"].asString())
        assertTrue(recoveredBeforeRec["roundId"].isNull)
        assertFalse(recoveredBeforeRec["canReschedule"].asBoolean())

        val keepCandidates = fixture(listOf("가", "나"))
        val roundId = recommend(keepCandidates)["id"].asString()
        assertEquals("STATE_CONFLICT", reschedule(keepCandidates, roundId, future, 409)["code"].asString())
        db.update(
            "update party set expected_at=? where id=?",
            Timestamp.from(Instant.now().minusSeconds(60)),
            keepCandidates.party.value,
        )
        assertEquals("STALE_ROUND", reschedule(keepCandidates, null, future, 409)["code"].asString())
        val otherRound = UUID.randomUUID().toString()
        assertEquals("STALE_ROUND", reschedule(keepCandidates, otherRound, future, 409)["code"].asString())

        val recoveredRound = reschedule(keepCandidates, roundId, future)
        assertEquals("RECOMMENDED", recoveredRound["party"]["stage"].asString())
        assertEquals("CHECK_CANDIDATES", recoveredRound["party"]["nextAction"].asString())
        assertEquals(roundId, recoveredRound["roundId"].asString())
        assertFalse(recoveredRound["canReschedule"].asBoolean())
        assertEquals("VOTING", startPoll(keepCandidates, roundId)["status"].asString())
        assertEquals("STATE_CONFLICT", reschedule(keepCandidates, roundId, future, 409)["code"].asString())
        val keepCandidatesList =
            call(HttpMethod.GET, "${keepCandidates.roundsPath}/$roundId", keepCandidates.ownerToken, 200).candidateIds()
        castVote(keepCandidates, roundId, keepCandidatesList[0], 200, keepCandidates.ownerToken)
        castVote(keepCandidates, roundId, keepCandidatesList[1], 200, keepCandidates.guestToken)
        assertEquals("STATE_CONFLICT", reschedule(keepCandidates, roundId, future, 409)["code"].asString())
        call(
            HttpMethod.POST,
            "${keepCandidates.roundsPath}/$roundId/selection",
            keepCandidates.ownerToken,
            200,
            mapOf("themeId" to keepCandidatesList[0]),
        )
        assertEquals("STATE_CONFLICT", reschedule(keepCandidates, roundId, future, 409)["code"].asString())
    }

    @Test
    fun `무효 투표 후 일정을 재설정하면 기존 무효 회차를 유지하고 새 추천을 허용한다`() {
        val future = Instant.parse("2101-01-01T00:00:00Z").toString()
        val invalidPoll = fixture(listOf("가", "나", "다", "라"))
        val invalidRoundId = recommend(invalidPoll)["id"].asString()
        startPoll(invalidPoll, invalidRoundId)
        db.update(
            "update party set expected_at=? where id=?",
            Timestamp.from(Instant.now().minusSeconds(60)),
            invalidPoll.party.value,
        )
        val afterInvalid = reschedule(invalidPoll, invalidRoundId, future)
        assertEquals("INVALID", afterInvalid["party"]["stage"].asString())
        assertEquals(future, afterInvalid["party"]["expectedAt"].asString())
        assertEquals(invalidRoundId, afterInvalid["roundId"].asString())
        val nextRound = recommend(invalidPoll, invalidRoundId)
        assertEquals("RECOMMENDED", nextRound["status"].asString())
    }

    @Test
    fun `해산된 파티는 투표 시작과 투표 제출 및 일정 재설정을 STATE_CONFLICT로 거부한다`() {
        val future = Instant.parse("2101-01-01T00:00:00Z").toString()
        val f = fixture(listOf("가", "나"))
        val roundId = recommend(f)["id"].asString()
        val candidates = call(HttpMethod.GET, "${f.roundsPath}/$roundId", f.ownerToken, 200).candidateIds()
        db.update("update party set disbanded_at = clock_timestamp() where id = ?", f.party.value)

        assertEquals("STATE_CONFLICT", startPoll(f, roundId, 409)["code"].asString())
        assertEquals("STATE_CONFLICT", castVote(f, roundId, candidates[0], 409, f.ownerToken)["code"].asString())
        assertEquals("STATE_CONFLICT", reschedule(f, roundId, future, 409)["code"].asString())
    }

    private companion object {
        const val CAPACITY = 2
        const val REGION_LENGTH = 40
    }
}
