// 격리 DB와 접근 토큰으로 예약 확정, 버전별 수정·취소, 경합, 개인 종료 확인과 OpenAPI 계약을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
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
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, PartyHttpProviders::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class BookingHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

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

    private data class Fixture(
        val party: PartyId,
        val roundId: UUID,
        val themeId: ThemeId,
        val venueId: VenueId,
        val otherVenueId: VenueId,
        val ownerToken: String,
        val guestToken: String,
        val outsiderToken: String,
    ) {
        val bookingPath get() = "/api/v1/parties/${party.value}/booking"

        val partyPath get() = "/api/v1/parties/${party.value}"

        fun revisionPath(revision: UUID) = "/api/v1/parties/${party.value}/booking/$revision"

        fun completionPath(revision: UUID) = "/api/v1/parties/${party.value}/booking/$revision/completion/me"

        fun payload(
            scheduledAt: String = "2099-01-20T09:00:00Z",
            headcount: Int = 2,
            requestId: UUID = UUID.randomUUID(),
            mismatchConfirmed: Boolean? = null,
        ): Map<String, Any?> =
            buildMap {
                put("roundId", roundId.toString())
                put("venueId", venueId.value.toString())
                put("scheduledAt", scheduledAt)
                put("headcount", headcount)
                put("requestId", requestId.toString())
                if (mismatchConfirmed != null) put("mismatchConfirmed", mismatchConfirmed)
            }
    }

    private fun fixture(
        durationSeconds: Int? = 3600,
        selectTheme: Boolean = true,
    ): Fixture {
        val owner = member()
        val guest = member()
        val outsider = member()
        val venue = Venue(VenueId(UUID.randomUUID()), "열쇠방 홍대점", "SEOUL-MAPO")
        val otherVenue = Venue(VenueId(UUID.randomUUID()), "다른 지점", "SEOUL-MAPO")
        catalog.register(venue)
        catalog.register(otherVenue)
        val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "테스트 테마", durationSeconds)
        catalog.register(theme)
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        val round = parties.recommend(party, owner, listOf(theme.id))
        if (selectTheme) {
            parties.selectOnly(party, owner, round.roundId)
        }
        return Fixture(
            party = party,
            roundId = round.roundId,
            themeId = theme.id,
            venueId = venue.id,
            otherVenueId = otherVenue.id,
            ownerToken = sessions.accessToken(owner.value),
            guestToken = sessions.accessToken(guest.value),
            outsiderToken = sessions.accessToken(outsider.value),
        )
    }

    private fun callRaw(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        rawJson: String? = null,
    ): Pair<JsonNode?, String?> {
        val req = request(method, path)
        if (rawJson != null) {
            req.contentType("application/json").content(rawJson)
        }
        token?.let { req.header("Authorization", "Bearer $it") }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        if (status >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        }
        if (status == 204) {
            assertEquals("", response.contentAsString)
            return null to response.getHeader("WWW-Authenticate")
        }
        return mapper.readTree(response.contentAsByteArray) to response.getHeader("WWW-Authenticate")
    }

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Map<String, Any?>? = null,
    ): Pair<JsonNode?, String?> = callRaw(method, path, token, status, body?.let(mapper::writeValueAsString))

    private fun errorCode(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Map<String, Any?>? = null,
    ): String = checkNotNull(call(method, path, token, status, body).first)["code"].asString()

    private fun getParty(
        f: Fixture,
        token: String,
    ): JsonNode = checkNotNull(call(HttpMethod.GET, f.partyPath, token, 200).first)

    @Test
    fun `방장은 예약을 확정하고 동일 키 재시도와 당시 소요 시간 보존을 확인한다`() {
        val f = fixture(durationSeconds = 3600)
        val requestId = UUID.randomUUID()
        val payload = f.payload(requestId = requestId)

        val confirmed = checkNotNull(call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, payload).first)
        assertEquals(f.party.value.toString(), confirmed["partyId"].asString())
        assertEquals(f.themeId.value.toString(), confirmed["themeId"].asString())
        assertEquals("열쇠방 홍대점", confirmed["venueName"].asString())
        assertEquals("2099-01-20T09:00:00Z", confirmed["scheduledAt"].asString())
        assertEquals(2, confirmed["headcount"].asInt())
        assertEquals(3600, confirmed["durationSeconds"].asInt())
        assertEquals("2099-01-20T10:00:00Z", confirmed["endsAt"].asString())
        assertEquals(requestId.toString(), confirmed["revision"].asString())

        // 이후 카탈로그 소요 시간이 바뀌어도 기존 예약의 소요 시간과 종료 시각은 보존된다.
        db.update("update theme set duration_seconds=5400 where id=?", f.themeId.value)

        val retried = checkNotNull(call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, payload).first)
        assertEquals(confirmed, retried)

        val detail = getParty(f, f.guestToken)
        assertEquals(requestId.toString(), detail["booking"]["revision"].asString())
        assertEquals(3600, detail["booking"]["durationSeconds"].asInt())
        assertEquals("2099-01-20T10:00:00Z", detail["booking"]["endsAt"].asString())

        // 같은 키에 다른 조건은 REQUEST_REUSED, 다른 키로 중복 확정은 STATE_CONFLICT.
        val changedSameKey = payload + ("headcount" to 3) + ("mismatchConfirmed" to true)
        assertEquals("REQUEST_REUSED", errorCode(HttpMethod.POST, f.bookingPath, f.ownerToken, 409, changedSameKey))
        val otherKey = payload + ("requestId" to UUID.randomUUID().toString())
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.POST, f.bookingPath, f.ownerToken, 409, otherKey))
    }

    @Test
    fun `예약 확정 시 권한과 미선정 상태를 검증한다`() {
        val unselected = fixture(selectTheme = false)
        assertEquals(
            "STATE_CONFLICT",
            errorCode(HttpMethod.POST, unselected.bookingPath, unselected.ownerToken, 409, unselected.payload()),
        )

        val f = fixture()
        val valid = f.payload()
        val (unauth, challenge) = call(HttpMethod.POST, f.bookingPath, null, 401, valid)
        assertEquals("AUTH_REQUIRED", checkNotNull(unauth)["code"].asString())
        assertEquals("Bearer", challenge)
        assertEquals("FORBIDDEN", errorCode(HttpMethod.POST, f.bookingPath, f.guestToken, 403, valid))
        assertEquals("NOT_FOUND", errorCode(HttpMethod.POST, f.bookingPath, f.outsiderToken, 404, valid))
        assertEquals(
            "NOT_FOUND",
            errorCode(HttpMethod.POST, "/api/v1/parties/${UUID.randomUUID()}/booking", f.ownerToken, 404, valid),
        )
    }

    @Test
    fun `예약 확정 시 회차, 지점, 인원 차이 및 입력 형식을 검증한다`() {
        val f = fixture()
        assertEquals(
            "STALE_ROUND",
            errorCode(
                HttpMethod.POST,
                f.bookingPath,
                f.ownerToken,
                409,
                f.payload() + ("roundId" to UUID.randomUUID().toString()),
            ),
        )
        assertEquals(
            "INVALID_VENUE",
            errorCode(
                HttpMethod.POST,
                f.bookingPath,
                f.ownerToken,
                400,
                f.payload() + ("venueId" to f.otherVenueId.value.toString()),
            ),
        )
        assertEquals(
            "INVALID_HEADCOUNT",
            errorCode(HttpMethod.POST, f.bookingPath, f.ownerToken, 400, f.payload(headcount = 0)),
        )
        assertEquals(
            "INVALID_REQUEST",
            checkNotNull(callRaw(HttpMethod.POST, f.bookingPath, f.ownerToken, 400, "{}").first)["code"].asString(),
        )
        val extraField =
            """{"roundId":"${f.roundId}","venueId":"${f.venueId.value}","scheduledAt":"2099-01-20T09:00:00Z",""" +
                """"headcount":2,"requestId":"${UUID.randomUUID()}","extra":true}"""
        assertEquals(
            "INVALID_REQUEST",
            checkNotNull(callRaw(HttpMethod.POST, f.bookingPath, f.ownerToken, 400, extraField).first)["code"]
                .asString(),
        )

        val mismatchKey = UUID.randomUUID()
        val mismatch = f.payload(headcount = 3, requestId = mismatchKey)
        assertEquals("HEADCOUNT_MISMATCH", errorCode(HttpMethod.POST, f.bookingPath, f.ownerToken, 409, mismatch))
        val confirmed =
            checkNotNull(
                call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, mismatch + ("mismatchConfirmed" to true)).first,
            )
        assertEquals(3, confirmed["headcount"].asInt())
        assertEquals(mismatchKey.toString(), confirmed["revision"].asString())
    }

    @Test
    fun `시작 전 수정은 새 requestId로 버전을 교체하고 구버전과 재사용 키를 거절한다`() {
        val f = fixture(durationSeconds = 3600)
        val rev1 = UUID.randomUUID()
        call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, f.payload(requestId = rev1))

        // 기존 revision을 requestId로 재사용하면 409 REQUEST_REUSED, 기존 예약 유지.
        assertEquals(
            "REQUEST_REUSED",
            errorCode(
                HttpMethod.PUT,
                f.revisionPath(rev1),
                f.ownerToken,
                409,
                f.payload(scheduledAt = "2099-01-20T11:00:00Z", requestId = rev1),
            ),
        )
        assertEquals(rev1.toString(), getParty(f, f.ownerToken)["booking"]["revision"].asString())

        // 새 requestId로 시작 전 수정 성공 후 getParty.booking으로 새 버전 재조회 확인.
        val rev2 = UUID.randomUUID()
        val revised =
            checkNotNull(
                call(
                    HttpMethod.PUT,
                    f.revisionPath(rev1),
                    f.ownerToken,
                    200,
                    f.payload(scheduledAt = "2099-01-20T11:00:00Z", requestId = rev2),
                ).first,
            )
        assertEquals(rev2.toString(), revised["revision"].asString())
        assertEquals("2099-01-20T11:00:00Z", revised["scheduledAt"].asString())
        assertEquals(rev2.toString(), getParty(f, f.ownerToken)["booking"]["revision"].asString())

        // 구버전으로 수정/취소 요청은 STALE_BOOKING.
        assertEquals("STALE_BOOKING", errorCode(HttpMethod.PUT, f.revisionPath(rev1), f.ownerToken, 409, f.payload()))
        assertEquals("STALE_BOOKING", errorCode(HttpMethod.DELETE, f.revisionPath(rev1), f.ownerToken, 409))
    }

    @Test
    fun `예약 취소는 취소된 키 재사용과 시작 후 변경·취소를 거절한다`() {
        val f = fixture(durationSeconds = 3600)
        val rev1 = UUID.randomUUID()
        call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, f.payload(requestId = rev1))

        assertEquals("FORBIDDEN", errorCode(HttpMethod.DELETE, f.revisionPath(rev1), f.guestToken, 403))
        assertEquals("NOT_FOUND", errorCode(HttpMethod.DELETE, f.revisionPath(rev1), f.outsiderToken, 404))

        // 취소 성공 후 booking은 null이고 취소된 키로 예약을 되살리지 못한다.
        call(HttpMethod.DELETE, f.revisionPath(rev1), f.ownerToken, 204)
        val afterCancel = getParty(f, f.ownerToken)
        assertTrue(afterCancel["booking"].isNull)
        assertEquals("SELECTED", afterCancel["party"]["stage"].asString())
        assertEquals(
            "REQUEST_REUSED",
            errorCode(HttpMethod.POST, f.bookingPath, f.ownerToken, 409, f.payload(requestId = rev1)),
        )
        assertTrue(getParty(f, f.ownerToken)["booking"].isNull)
        assertEquals("STALE_BOOKING", errorCode(HttpMethod.DELETE, f.revisionPath(rev1), f.ownerToken, 409))

        // 이미 시작된 예약은 수정과 취소를 모두 거절한다.
        val rev2 = UUID.randomUUID()
        call(
            HttpMethod.POST,
            f.bookingPath,
            f.ownerToken,
            200,
            f.payload(scheduledAt = "2000-01-01T00:00:00Z", requestId = rev2),
        )
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.PUT, f.revisionPath(rev2), f.ownerToken, 409, f.payload()))
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.DELETE, f.revisionPath(rev2), f.ownerToken, 409))
    }

    @Test
    fun `수정과 취소가 같은 버전에서 경합하면 한쪽만 성공하고 다른 쪽은 STALE_BOOKING을 받는다`() {
        val f = fixture()
        val rev1 = UUID.randomUUID()
        val rev2 = UUID.randomUUID()
        call(HttpMethod.POST, f.bookingPath, f.ownerToken, 200, f.payload(requestId = rev1))

        val barrier = CyclicBarrier(2)
        val pool = Executors.newFixedThreadPool(2)
        try {
            val reviseFuture =
                pool.submit<Pair<Int, String>> {
                    barrier.await(10, TimeUnit.SECONDS)
                    val req =
                        request(HttpMethod.PUT, f.revisionPath(rev1))
                            .header("Authorization", "Bearer ${f.ownerToken}")
                            .contentType("application/json")
                            .content(
                                mapper.writeValueAsString(
                                    f.payload(scheduledAt = "2099-01-20T12:00:00Z", requestId = rev2),
                                ),
                            )
                    val res = mvc.perform(req).andReturn().response
                    res.status to res.contentAsString
                }
            val cancelFuture =
                pool.submit<Pair<Int, String>> {
                    barrier.await(10, TimeUnit.SECONDS)
                    val req =
                        request(HttpMethod.DELETE, f.revisionPath(rev1))
                            .header("Authorization", "Bearer ${f.ownerToken}")
                    val res = mvc.perform(req).andReturn().response
                    res.status to res.contentAsString
                }
            val (reviseStatus, reviseBody) = reviseFuture.get(10, TimeUnit.SECONDS)
            val (cancelStatus, cancelBody) = cancelFuture.get(10, TimeUnit.SECONDS)

            val detail = getParty(f, f.ownerToken)
            if (reviseStatus == 200) {
                assertEquals(409, cancelStatus, cancelBody)
                assertEquals("STALE_BOOKING", mapper.readTree(cancelBody)["code"].asString())
                assertEquals(rev2.toString(), detail["booking"]["revision"].asString())
            } else {
                assertEquals(204, cancelStatus, cancelBody)
                assertEquals(409, reviseStatus, reviseBody)
                assertEquals("STALE_BOOKING", mapper.readTree(reviseBody)["code"].asString())
                assertTrue(detail["booking"].isNull)
            }
        } finally {
            pool.shutdownNow()
        }
    }

    @Test
    fun `소요 시간이 있거나 시작 전이면 개인 종료 확인을 거절한다`() {
        val known = fixture(durationSeconds = 3600)
        val knownRev = UUID.randomUUID()
        call(
            HttpMethod.POST,
            known.bookingPath,
            known.ownerToken,
            200,
            known.payload(scheduledAt = "2000-01-01T00:00:00Z", requestId = knownRev),
        )
        assertEquals("STATE_CONFLICT", errorCode(HttpMethod.PUT, known.completionPath(knownRev), known.ownerToken, 409))

        val unknown = fixture(durationSeconds = null)
        val futureRev = UUID.randomUUID()
        call(HttpMethod.POST, unknown.bookingPath, unknown.ownerToken, 200, unknown.payload(requestId = futureRev))
        assertEquals(
            "STATE_CONFLICT",
            errorCode(HttpMethod.PUT, unknown.completionPath(futureRev), unknown.guestToken, 409),
        )
    }

    @Test
    fun `소요 시간 미상이고 시작 후일 때만 본인 종료를 허용하고 다른 버전은 STALE_BOOKING으로 거절한다`() {
        val unknown = fixture(durationSeconds = null)
        val futureRev = UUID.randomUUID()
        val startedRev = UUID.randomUUID()
        call(HttpMethod.POST, unknown.bookingPath, unknown.ownerToken, 200, unknown.payload(requestId = futureRev))
        call(
            HttpMethod.PUT,
            unknown.revisionPath(futureRev),
            unknown.ownerToken,
            200,
            unknown.payload(scheduledAt = "2000-01-01T00:00:00Z", requestId = startedRev),
        )

        assertEquals(
            "STALE_BOOKING",
            errorCode(HttpMethod.PUT, unknown.completionPath(futureRev), unknown.guestToken, 409),
        )
        val (unauth, challenge) = call(HttpMethod.PUT, unknown.completionPath(startedRev), null, 401)
        assertEquals("AUTH_REQUIRED", checkNotNull(unauth)["code"].asString())
        assertEquals("Bearer", challenge)
        assertEquals(
            "NOT_FOUND",
            errorCode(HttpMethod.PUT, unknown.completionPath(startedRev), unknown.outsiderToken, 404),
        )

        call(HttpMethod.PUT, unknown.completionPath(startedRev), unknown.guestToken, 204)
        // 동일 참여자의 재요청은 멱등하게 204를 반환한다.
        call(HttpMethod.PUT, unknown.completionPath(startedRev), unknown.guestToken, 204)
        assertTrue(getParty(unknown, unknown.guestToken)["canReview"].asBoolean())
        assertFalse(getParty(unknown, unknown.ownerToken)["canReview"].asBoolean())
    }

    @Test
    fun `OpenAPI 문서에 예약 확정·수정·취소·종료 확인 4개 계약을 노출한다`() {
        val response = mvc.perform(request(HttpMethod.GET, "/v3/api-docs")).andReturn().response
        assertEquals(200, response.status)
        val doc = mapper.readTree(response.contentAsByteArray)

        val confirm = doc["paths"]["/api/v1/parties/{partyId}/booking"]["post"]
        assertEquals("confirmBooking", confirm["operationId"].asString())
        assertTrue(confirm["responses"].has("200"))
        assertTrue(confirm["responses"].has("409"))

        val revise = doc["paths"]["/api/v1/parties/{partyId}/booking/{revision}"]["put"]
        assertEquals("reviseBooking", revise["operationId"].asString())
        assertTrue(revise["responses"].has("200"))
        assertTrue(revise["responses"].has("409"))

        val cancel = doc["paths"]["/api/v1/parties/{partyId}/booking/{revision}"]["delete"]
        assertEquals("cancelBooking", cancel["operationId"].asString())
        assertTrue(cancel["responses"].has("204"))
        assertTrue(cancel["responses"].has("409"))

        val complete = doc["paths"]["/api/v1/parties/{partyId}/booking/{revision}/completion/me"]["put"]
        assertEquals("confirmCompletion", complete["operationId"].asString())
        assertTrue(complete["responses"].has("204"))
        assertTrue(complete["responses"].has("409"))
    }
}
