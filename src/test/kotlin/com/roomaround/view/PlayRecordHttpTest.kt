// 격리 DB와 접근 토큰으로 비공개 플레이 기록의 파티 연동, 직접 입력, 조회, 수정, 삭제와 OpenAPI 계약을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.community.Community
import com.roomaround.community.PostDraft
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.BookingRef
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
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
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class PlayRecordHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var playRecords: PlayRecords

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

    private data class PartyFixture(
        val owner: MemberId,
        val guest: MemberId,
        val outsider: MemberId,
        val ownerToken: String,
        val guestToken: String,
        val outsiderToken: String,
        val party: PartyId,
        val themeId: ThemeId,
        val themeName: String,
        val venueName: String,
        val revision: UUID,
    ) {
        fun recordPath(rev: UUID = revision) = "/api/v1/parties/${party.value}/booking/$rev/records"
    }

    private data class ManualSpec(
        val themeId: ThemeId? = null,
        val themeName: String = "사라진 열쇠",
        val venueName: String = "열쇠방 홍대점",
        val playedAt: String = "2026-01-20T09:00:00Z",
        val headcount: Int? = 2,
        val durationSeconds: Int? = 3600,
        val performance: Map<String, Any?> =
            mapOf("escaped" to true, "hints" to 1, "elapsedSeconds" to 3400),
        val requestId: UUID = UUID.randomUUID(),
        val duplicateConfirmed: Boolean? = null,
    ) {
        fun toMap(): Map<String, Any?> =
            buildMap {
                put("themeId", themeId?.value?.toString())
                put("themeName", themeName)
                put("venueName", venueName)
                put("playedAt", playedAt)
                put("headcount", headcount)
                put("durationSeconds", durationSeconds)
                put("performance", performance)
                put("requestId", requestId.toString())
                if (duplicateConfirmed != null) put("duplicateConfirmed", duplicateConfirmed)
            }
    }

    private fun partyFixture(
        durationSeconds: Int? = 3600,
        scheduledAt: Instant = Instant.now().minusSeconds(7200),
        confirmOwnerCompletion: Boolean = false,
    ): PartyFixture {
        val owner = member()
        val guest = member()
        val outsider = member()
        val venue = Venue(VenueId(UUID.randomUUID()), "열쇠방 홍대점", "SEOUL-MAPO")
        catalog.register(venue)
        val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "사라진 열쇠", durationSeconds)
        catalog.register(theme)
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        val round = parties.recommend(party, owner, listOf(theme.id))
        parties.selectOnly(party, owner, round.roundId)
        val booking =
            bookings.confirm(
                party,
                owner,
                BookingRequest(round.roundId, venue.id, scheduledAt, 2, UUID.randomUUID()),
            )
        if (confirmOwnerCompletion) {
            bookings.confirmCompletion(booking.ref, owner)
        }
        return PartyFixture(
            owner = owner,
            guest = guest,
            outsider = outsider,
            ownerToken = sessions.accessToken(owner.value),
            guestToken = sessions.accessToken(guest.value),
            outsiderToken = sessions.accessToken(outsider.value),
            party = party,
            themeId = theme.id,
            themeName = theme.name,
            venueName = venue.name,
            revision = booking.revision,
        )
    }

    private data class HttpResult(
        val status: Int,
        val body: JsonNode?,
        val location: String?,
        val wwwAuthenticate: String?,
        val cacheControl: String?,
    )

    private fun callRaw(
        method: HttpMethod,
        path: String,
        token: String?,
        expectedStatus: Int,
        rawJson: String? = null,
    ): HttpResult {
        val req = request(method, path)
        if (rawJson != null) {
            req.contentType("application/json").content(rawJson)
        }
        token?.let { req.header("Authorization", "Bearer $it") }
        val response = mvc.perform(req).andReturn().response
        assertEquals(expectedStatus, response.status, response.contentAsString)
        if (expectedStatus >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        }
        val body =
            if (expectedStatus == 204) {
                assertEquals("", response.contentAsString)
                null
            } else {
                mapper.readTree(response.contentAsByteArray)
            }
        return HttpResult(
            status = response.status,
            body = body,
            location = response.getHeader("Location"),
            wwwAuthenticate = response.getHeader("WWW-Authenticate"),
            cacheControl = response.getHeader("Cache-Control"),
        )
    }

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        expectedStatus: Int,
        body: Map<String, Any?>? = null,
    ): HttpResult = callRaw(method, path, token, expectedStatus, body?.let(mapper::writeValueAsString))

    private fun errorCode(
        method: HttpMethod,
        path: String,
        token: String?,
        expectedStatus: Int,
        body: Map<String, Any?>? = null,
    ): String = checkNotNull(call(method, path, token, expectedStatus, body).body)["code"].asString()

    private fun createManual(
        token: String,
        spec: ManualSpec = ManualSpec(),
    ): JsonNode = checkNotNull(call(HttpMethod.POST, "/api/v1/members/me/records", token, 201, spec.toMap()).body)

    @Test
    fun `파티 플레이 기록은 성공 시간 계산, 실패 시간 누락, 멱등 재시도와 한 건 제한을 검증한다`() {
        val f = partyFixture(durationSeconds = 3600)
        val ownerKey = UUID.randomUUID()
        val ownerBody =
            mapOf(
                "requestId" to ownerKey.toString(),
                "performance" to mapOf("escaped" to true, "hints" to 1, "remainingSeconds" to 200),
            )

        val created = call(HttpMethod.POST, f.recordPath(), f.ownerToken, 201, ownerBody)
        val record = checkNotNull(created.body)
        assertEquals("/api/v1/members/me/records/${record["id"].asString()}", created.location)
        assertEquals(f.party.value.toString(), record["partyId"].asString())
        assertEquals(f.themeId.value.toString(), record["themeId"].asString())
        assertEquals(f.themeName, record["themeName"].asString())
        assertEquals(f.venueName, record["venueName"].asString())
        assertEquals(3600, record["durationSeconds"].asInt())
        assertEquals(3400, record["performance"]["elapsedSeconds"].asInt())
        assertEquals(200, record["performance"]["remainingSeconds"].asInt())

        val retried = call(HttpMethod.POST, f.recordPath(), f.ownerToken, 201, ownerBody)
        assertEquals(record, retried.body)

        val reusedKey =
            mapOf("requestId" to ownerKey.toString(), "performance" to mapOf("escaped" to false, "hints" to 2))
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.POST, f.recordPath(), f.ownerToken, 409, reusedKey))

        val secondAttempt =
            mapOf("requestId" to UUID.randomUUID().toString(), "performance" to mapOf("escaped" to false, "hints" to 2))
        assertEquals("RECORD_EXISTS", errorCode(HttpMethod.POST, f.recordPath(), f.ownerToken, 409, secondAttempt))

        val guestBody =
            mapOf("requestId" to UUID.randomUUID().toString(), "performance" to mapOf("escaped" to false, "hints" to 2))
        val guestRecord = checkNotNull(call(HttpMethod.POST, f.recordPath(), f.guestToken, 201, guestBody).body)
        assertEquals(false, guestRecord["performance"]["escaped"].asBoolean())
        assertFalse(guestRecord["performance"].has("elapsedSeconds"))
        assertFalse(guestRecord["performance"].has("remainingSeconds"))
    }

    @Test
    fun `파티 플레이 기록은 인증, 참여, 종료 여부, 예약 버전과 성과 유효성을 검증한다`() {
        val unfinished = partyFixture(durationSeconds = 3600, scheduledAt = Instant.now().plusSeconds(3600))
        val validBody =
            mapOf(
                "requestId" to UUID.randomUUID().toString(),
                "performance" to mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 3000),
            )
        val unauth = call(HttpMethod.POST, unfinished.recordPath(), null, 401, validBody)
        assertEquals("AUTH_REQUIRED", checkNotNull(unauth.body)["code"].asString())
        assertEquals("Bearer", unauth.wwwAuthenticate)

        val outsiderCode = errorCode(HttpMethod.POST, unfinished.recordPath(), unfinished.outsiderToken, 404, validBody)
        assertEquals("NOT_FOUND", outsiderCode)
        val stalePath = unfinished.recordPath(UUID.randomUUID())
        assertEquals("STALE_BOOKING", errorCode(HttpMethod.POST, stalePath, unfinished.ownerToken, 409, validBody))
        val notFinished = errorCode(HttpMethod.POST, unfinished.recordPath(), unfinished.ownerToken, 409, validBody)
        assertEquals("NOT_FINISHED", notFinished)

        val finished = partyFixture(durationSeconds = 3600)
        val mismatchSum =
            mapOf(
                "requestId" to UUID.randomUUID().toString(),
                "performance" to
                    mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 1000, "remainingSeconds" to 1000),
            )
        val sumCode = errorCode(HttpMethod.POST, finished.recordPath(), finished.ownerToken, 400, mismatchSum)
        assertEquals("INVALID_PERFORMANCE", sumCode)

        val failureWithNull =
            """{"requestId":"${UUID.randomUUID()}","performance":{"escaped":false,"hints":1,"elapsedSeconds":null}}"""
        val nullRes = callRaw(HttpMethod.POST, finished.recordPath(), finished.ownerToken, 400, failureWithNull)
        assertEquals("INVALID_PERFORMANCE", checkNotNull(nullRes.body)["code"].asString())

        val successWithNullElapsed =
            """{"requestId":"${UUID.randomUUID()}","performance":""" +
                """{"escaped":true,"hints":1,"elapsedSeconds":null,"remainingSeconds":200}}"""
        val nullElapsedRes =
            callRaw(HttpMethod.POST, finished.recordPath(), finished.ownerToken, 400, successWithNullElapsed)
        assertEquals("INVALID_PERFORMANCE", checkNotNull(nullElapsedRes.body)["code"].asString())

        val successWithNullRemaining =
            """{"requestId":"${UUID.randomUUID()}","performance":""" +
                """{"escaped":true,"hints":1,"elapsedSeconds":3400,"remainingSeconds":null}}"""
        val nullRemainingRes =
            callRaw(HttpMethod.POST, finished.recordPath(), finished.ownerToken, 400, successWithNullRemaining)
        assertEquals("INVALID_PERFORMANCE", checkNotNull(nullRemainingRes.body)["code"].asString())

        val unknown = partyFixture(durationSeconds = null, confirmOwnerCompletion = true)
        val guestUnfinished = errorCode(HttpMethod.POST, unknown.recordPath(), unknown.guestToken, 409, validBody)
        assertEquals("NOT_FINISHED", guestUnfinished)
        val missingRemaining = errorCode(HttpMethod.POST, unknown.recordPath(), unknown.ownerToken, 400, validBody)
        assertEquals("INVALID_PERFORMANCE", missingRemaining)
        val bothTimes =
            mapOf(
                "requestId" to UUID.randomUUID().toString(),
                "performance" to
                    mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 2500, "remainingSeconds" to 500),
            )
        call(HttpMethod.POST, unknown.recordPath(), unknown.ownerToken, 201, bothTimes)
    }

    @Test
    fun `파티 플레이 기록을 서로 다른 키로 동시 요청하면 한 건만 저장되고 나머지는 RECORD_EXISTS다`() {
        val f = partyFixture(durationSeconds = 3600)
        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val tasks =
                List(2) {
                    pool.submit<Pair<Int, String>> {
                        barrier.await(10, TimeUnit.SECONDS)
                        val body =
                            mapOf(
                                "requestId" to UUID.randomUUID().toString(),
                                "performance" to mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 3000),
                            )
                        val res =
                            mvc
                                .perform(
                                    request(HttpMethod.POST, f.recordPath())
                                        .header("Authorization", "Bearer ${f.ownerToken}")
                                        .contentType("application/json")
                                        .content(mapper.writeValueAsString(body)),
                                ).andReturn()
                                .response
                        res.status to res.contentAsString
                    }
                }
            val outcomes = tasks.map { it.get(10, TimeUnit.SECONDS) }
            assertEquals(1, outcomes.count { it.first == 201 })
            val conflict = outcomes.single { it.first == 409 }
            assertEquals("RECORD_EXISTS", mapper.readTree(conflict.second)["code"].asString())
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `직접 기록은 미래 일시와 유사 중복을 검사하고 duplicateConfirmed 후 저장한다`() {
        val actor = member()
        val token = sessions.accessToken(actor.value)
        val venue = Venue(VenueId(UUID.randomUUID()), "열쇠방 홍대점", "SEOUL-MAPO")
        catalog.register(venue)
        val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "사라진 열쇠", 3600)
        catalog.register(theme)

        val future = ManualSpec(themeId = theme.id, playedAt = "2099-01-20T09:00:00Z").toMap()
        assertEquals("FUTURE_PLAY", errorCode(HttpMethod.POST, "/api/v1/members/me/records", token, 400, future))

        val unknownTheme = ManualSpec(themeId = ThemeId(UUID.randomUUID())).toMap()
        val unknownCode = errorCode(HttpMethod.POST, "/api/v1/members/me/records", token, 400, unknownTheme)
        assertEquals("INVALID_REQUEST", unknownCode)

        val firstKey = UUID.randomUUID()
        val firstBody = ManualSpec(themeId = theme.id, requestId = firstKey).toMap()
        val created = call(HttpMethod.POST, "/api/v1/members/me/records", token, 201, firstBody)
        val first = checkNotNull(created.body)
        assertEquals("/api/v1/members/me/records/${first["id"].asString()}", created.location)
        assertTrue(first["partyId"].isNull)
        assertEquals(200, first["performance"]["remainingSeconds"].asInt())
        assertTrue(theme.id in playRecords.playedThemes(actor))

        assertEquals(first, call(HttpMethod.POST, "/api/v1/members/me/records", token, 201, firstBody).body)
        val reused = firstBody + ("venueName" to "다른 지점")
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.POST, "/api/v1/members/me/records", token, 409, reused))

        val similar =
            ManualSpec(
                themeId = null,
                themeName = "  사라진   열쇠 ",
                venueName = "열쇠방 홍대점",
                playedAt = "2026-01-20T11:30:00Z",
            ).toMap()
        val dupCode = errorCode(HttpMethod.POST, "/api/v1/members/me/records", token, 409, similar)
        assertEquals("POSSIBLE_DUPLICATE", dupCode)

        val confirmed =
            call(HttpMethod.POST, "/api/v1/members/me/records", token, 201, similar + ("duplicateConfirmed" to true))
        val second = checkNotNull(confirmed.body)
        assertTrue(second["themeId"].isNull)
        assertTrue(second["id"].asString() != first["id"].asString())
    }

    @Test
    fun `내 플레이 기록 목록은 플레이 일시 역순 커서와 성공 여부 필터 및 구버전 기록을 지원한다`() {
        val owner = member()
        val other = member()
        val ownerToken = sessions.accessToken(owner.value)
        val otherToken = sessions.accessToken(other.value)

        val r1 =
            createManual(
                ownerToken,
                ManualSpec(
                    themeName = "테마 1",
                    playedAt = "2026-01-10T09:00:00Z",
                    performance = mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 3000),
                ),
            )["id"].asString()
        val r2 =
            createManual(
                ownerToken,
                ManualSpec(
                    themeName = "테마 2",
                    playedAt = "2026-01-12T09:00:00Z",
                    performance = mapOf("escaped" to false, "hints" to 3),
                ),
            )["id"].asString()
        val legacyId = UUID.randomUUID()
        db.update(
            """insert into play_record(
                   id,member_id,venue_name,played_at,headcount,elapsed_seconds,remaining_seconds,hints,escaped,duration_seconds
               ) values (?,?,?,?,2,3100,500,1,null,3600)""",
            legacyId,
            owner.value,
            "구버전 지점",
            Timestamp.from(Instant.parse("2026-01-11T09:00:00Z")),
        )

        val page1Res = call(HttpMethod.GET, "/api/v1/members/me/records?limit=2", ownerToken, 200)
        assertEquals("no-store", page1Res.cacheControl)
        val page1 = checkNotNull(page1Res.body)
        assertEquals(listOf(r2, legacyId.toString()), page1["items"].values().map { it["id"].asString() })
        assertTrue(page1["items"][1]["performance"]["escaped"].isNull)
        val cursor = page1["nextCursor"].asString()
        assertNotNull(cursor)

        val page2Path = "/api/v1/members/me/records?limit=2&cursor=$cursor"
        val page2 = checkNotNull(call(HttpMethod.GET, page2Path, ownerToken, 200).body)
        assertEquals(listOf(r1), page2["items"].values().map { it["id"].asString() })
        assertTrue(page2["nextCursor"].isNull)

        val changedFilter = "/api/v1/members/me/records?escaped=true&cursor=$cursor"
        assertEquals("INVALID_CURSOR", errorCode(HttpMethod.GET, changedFilter, ownerToken, 400))
        val stolenCursor = "/api/v1/members/me/records?cursor=$cursor"
        assertEquals("INVALID_CURSOR", errorCode(HttpMethod.GET, stolenCursor, otherToken, 400))
        val invalidLimit = "/api/v1/members/me/records?limit=51"
        assertEquals("INVALID_REQUEST", errorCode(HttpMethod.GET, invalidLimit, ownerToken, 400))

        val escapedRes = call(HttpMethod.GET, "/api/v1/members/me/records?escaped=true", ownerToken, 200)
        assertEquals(listOf(r1), checkNotNull(escapedRes.body)["items"].values().map { it["id"].asString() })
        val failedRes = call(HttpMethod.GET, "/api/v1/members/me/records?escaped=false", ownerToken, 200)
        assertEquals(listOf(r2), checkNotNull(failedRes.body)["items"].values().map { it["id"].asString() })
    }

    @Test
    fun `상세 조회는 본인 기록과 구버전 기록을 반환하고 다른 회원의 조회를 차단한다`() {
        val owner = member()
        val other = member()
        val ownerToken = sessions.accessToken(owner.value)
        val otherToken = sessions.accessToken(other.value)
        val created = createManual(ownerToken)
        val recordId = created["id"].asString()

        val otherList = checkNotNull(call(HttpMethod.GET, "/api/v1/members/me/records", otherToken, 200).body)
        assertTrue(otherList["items"].isEmpty)
        assertEquals("NOT_FOUND", errorCode(HttpMethod.GET, "/api/v1/members/me/records/$recordId", otherToken, 404))

        val detail = checkNotNull(call(HttpMethod.GET, "/api/v1/members/me/records/$recordId", ownerToken, 200).body)
        assertEquals(recordId, detail["id"].asString())
    }

    @Test
    fun `파티 기록 수정은 성과만 허용하고 지점·일시 변경과 타인 수정을 차단한다`() {
        val f = partyFixture(durationSeconds = 3600)
        val created =
            checkNotNull(
                call(
                    HttpMethod.POST,
                    f.recordPath(),
                    f.ownerToken,
                    201,
                    mapOf(
                        "requestId" to UUID.randomUUID().toString(),
                        "performance" to mapOf("escaped" to false, "hints" to 2),
                    ),
                ).body,
            )
        val id = created["id"].asString()
        val path = "/api/v1/members/me/records/$id"

        val illegalEdit =
            mapOf(
                "performance" to mapOf("escaped" to true, "hints" to 1, "elapsedSeconds" to 3000),
                "manualDetails" to
                    mapOf(
                        "themeId" to null,
                        "themeName" to "변경 테마",
                        "venueName" to "변경 지점",
                        "playedAt" to "2026-01-10T09:00:00Z",
                        "headcount" to 2,
                        "durationSeconds" to 3600,
                    ),
            )
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.PATCH, path, f.ownerToken, 409, illegalEdit))

        val updated =
            checkNotNull(
                call(
                    HttpMethod.PATCH,
                    path,
                    f.ownerToken,
                    200,
                    mapOf("performance" to mapOf("escaped" to true, "hints" to 0, "elapsedSeconds" to 3200)),
                ).body,
            )
        assertEquals(3200, updated["performance"]["elapsedSeconds"].asInt())
        assertEquals(400, updated["performance"]["remainingSeconds"].asInt())

        val otherEdit = mapOf("performance" to mapOf("escaped" to false, "hints" to 1))
        assertEquals("NOT_FOUND", errorCode(HttpMethod.PATCH, path, f.guestToken, 404, otherEdit))
    }

    @Test
    fun `직접 기록 수정은 미래 일시와 유사 중복을 검증하고 duplicateConfirmed 후 반영한다`() {
        val owner = member()
        val token = sessions.accessToken(owner.value)
        createManual(token, ManualSpec(themeName = "미스터리", venueName = "지점 A", playedAt = "2026-01-05T09:00:00Z"))
        val second =
            createManual(
                token,
                ManualSpec(themeName = "다른 테마", venueName = "지점 B", playedAt = "2026-01-06T09:00:00Z"),
            )
        val path = "/api/v1/members/me/records/${second["id"].asString()}"
        val collideDetails =
            mapOf(
                "themeId" to null,
                "themeName" to "미스터리",
                "venueName" to "지점 A",
                "playedAt" to "2026-01-05T11:00:00Z",
                "headcount" to 3,
                "durationSeconds" to 3600,
            )
        val editCollide =
            mapOf(
                "performance" to mapOf("escaped" to true, "hints" to 1, "elapsedSeconds" to 3100),
                "manualDetails" to collideDetails,
            )
        assertEquals("POSSIBLE_DUPLICATE", errorCode(HttpMethod.PATCH, path, token, 409, editCollide))

        val confirmed =
            checkNotNull(call(HttpMethod.PATCH, path, token, 200, editCollide + ("duplicateConfirmed" to true)).body)
        assertEquals("미스터리", confirmed["themeName"].asString())
        assertEquals(3, confirmed["headcount"].asInt())
        assertEquals(500, confirmed["performance"]["remainingSeconds"].asInt())

        val editFuture =
            mapOf(
                "performance" to mapOf("escaped" to false, "hints" to 0),
                "manualDetails" to (collideDetails + ("playedAt" to "2099-01-05T11:00:00Z")),
            )
        assertEquals("FUTURE_PLAY", errorCode(HttpMethod.PATCH, path, token, 400, editFuture))
    }

    @Test
    fun `내 기록을 삭제하면 본인 통계와 기록 목록만 갱신하고 공개 후기는 보존한다`() {
        val f = partyFixture(durationSeconds = 3600)
        val review =
            community.publish(
                f.owner,
                PostDraft(UUID.randomUUID(), "좋은 테마", "단서가 자연스러워요", 9),
                BookingRef(f.party, f.revision),
            )
        val saved =
            checkNotNull(
                call(
                    HttpMethod.POST,
                    f.recordPath(),
                    f.ownerToken,
                    201,
                    mapOf(
                        "requestId" to UUID.randomUUID().toString(),
                        "performance" to mapOf("escaped" to true, "hints" to 1, "elapsedSeconds" to 3400),
                    ),
                ).body,
            )
        val path = "/api/v1/members/me/records/${saved["id"].asString()}"
        assertTrue(playRecords.hasPartyRecord(f.owner, f.party))

        assertEquals("NOT_FOUND", errorCode(HttpMethod.DELETE, path, f.guestToken, 404))

        call(HttpMethod.DELETE, path, f.ownerToken, 204)
        assertFalse(playRecords.hasPartyRecord(f.owner, f.party))
        assertEquals("NOT_FOUND", errorCode(HttpMethod.GET, path, f.ownerToken, 404))
        assertEquals("NOT_FOUND", errorCode(HttpMethod.DELETE, path, f.ownerToken, 404))

        assertEquals(review, community.find(review.id))
        assertEquals(1, community.reviews(f.themeId).size)
    }

    @Test
    fun `직접 기록의 동일 키 동시 재시도는 같은 201을 반환하고 다른 키 동시 중복은 한 건만 저장한다`() {
        val actor = member()
        val token = sessions.accessToken(actor.value)
        val sameKey = UUID.randomUUID()
        val retryOutcomes =
            runConcurrently(2) {
                val payload = ManualSpec(requestId = sameKey, playedAt = "2026-01-15T09:00:00Z").toMap()
                postManualRaw(token, payload)
            }
        assertTrue(retryOutcomes.all { it.first == 201 })
        val retryIds = retryOutcomes.map { mapper.readTree(it.second)["id"].asString() }.distinct()
        assertEquals(1, retryIds.size)

        val dupOutcomes =
            runConcurrently(2) {
                val payload = ManualSpec(requestId = UUID.randomUUID(), playedAt = "2026-01-16T09:00:00Z").toMap()
                postManualRaw(token, payload)
            }
        assertEquals(1, dupOutcomes.count { it.first == 201 })
        val conflict = dupOutcomes.single { it.first == 409 }
        assertEquals("POSSIBLE_DUPLICATE", mapper.readTree(conflict.second)["code"].asString())
    }

    private fun runConcurrently(
        count: Int,
        action: () -> Pair<Int, String>,
    ): List<Pair<Int, String>> {
        val barrier = CyclicBarrier(count)
        val pool = Executors.newFixedThreadPool(count)
        try {
            val tasks =
                List(count) {
                    pool.submit<Pair<Int, String>> {
                        barrier.await(10, TimeUnit.SECONDS)
                        action()
                    }
                }
            return tasks.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private fun postManualRaw(
        token: String,
        payload: Map<String, Any?>,
    ): Pair<Int, String> {
        val res =
            mvc
                .perform(
                    request(HttpMethod.POST, "/api/v1/members/me/records")
                        .header("Authorization", "Bearer $token")
                        .contentType("application/json")
                        .content(mapper.writeValueAsString(payload)),
                ).andReturn()
                .response
        return res.status to res.contentAsString
    }

    @Test
    fun `OpenAPI 문서에 플레이 기록 6개 계약을 노출한다`() {
        val response = mvc.perform(request(HttpMethod.GET, "/v3/api-docs")).andReturn().response
        assertEquals(200, response.status)
        val doc = mapper.readTree(response.contentAsByteArray)

        val writeParty = doc["paths"]["/api/v1/parties/{partyId}/booking/{revision}/records"]["post"]
        assertEquals("writePartyRecord", writeParty["operationId"].asString())
        assertTrue(writeParty["responses"].has("201"))
        assertTrue(writeParty["responses"].has("409"))

        val manual = doc["paths"]["/api/v1/members/me/records"]["post"]
        assertEquals("recordManual", manual["operationId"].asString())
        assertTrue(manual["responses"].has("201"))

        val list = doc["paths"]["/api/v1/members/me/records"]["get"]
        assertEquals("myRecords", list["operationId"].asString())

        val detail = doc["paths"]["/api/v1/members/me/records/{recordId}"]["get"]
        assertEquals("getRecord", detail["operationId"].asString())

        val edit = doc["paths"]["/api/v1/members/me/records/{recordId}"]["patch"]
        assertEquals("editRecord", edit["operationId"].asString())

        val delete = doc["paths"]["/api/v1/members/me/records/{recordId}"]["delete"]
        assertEquals("deleteRecord", delete["operationId"].asString())
    }
}
