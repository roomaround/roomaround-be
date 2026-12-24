// 지명 초대 HTTP API의 닉네임 검색, 차단 비노출, 동시 수락, 만료 사유와 OpenAPI 계약을 검증한다.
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
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.notification.Inbox
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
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

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        "roomaround.invitation.search-limit-per-minute=5",
    ],
)
@AutoConfigureMockMvc
internal class DirectInvitationHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var blocks: MemberBlocks

    @Autowired private lateinit var inbox: Inbox

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var ingestion: CatalogIngestion

    private val themeId = ThemeId(UUID.nameUUIDFromBytes("invite-http-theme".toByteArray()))

    @BeforeEach
    fun prepareCatalog() {
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(VenueId(UUID.nameUUIDFromBytes("invite-http-venue".toByteArray())), "초대 지점", "SEOUL-MAPO")
        val theme = Theme(themeId, venue.id, "초대 테마")
        ingestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL-MAPO", "마포")),
                listOf(VenueInput(venue, "마포", source)),
                listOf(ThemeInput(theme, 1..8, source, setOf("추리"), "보통")),
            ),
        )
    }

    private fun member(
        nickname: String = "M" + UUID.randomUUID().toString().substringBefore('-'),
        avatar: String? = "https://example.org/avatar.png",
        status: String = "ACTIVE",
    ): Pair<MemberId, String> {
        val id = UUID.randomUUID()
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            avatar,
            "$id@example.org",
            status,
        )
        return MemberId(id) to nickname
    }

    private fun createParty(
        owner: MemberId,
        capacity: Int = 3,
        name: String = "평일 추리 모임",
        expectedAt: String = "2100-01-01T00:00:00Z",
    ): PartyId {
        val ownerToken = sessions.accessToken(owner.value)
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                ownerToken,
                201,
                mapOf(
                    "name" to name,
                    "intro" to "함께 추리해요",
                    "capacity" to capacity,
                    "expectedAt" to expectedAt,
                    "criteria" to
                        mapOf(
                            "regions" to listOf("SEOUL-MAPO"),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        ),
                    "requestId" to UUID.randomUUID(),
                ),
            )
        return PartyId(UUID.fromString(created["party"]["id"].asString()))
    }

    private fun sendInvite(
        partyId: PartyId,
        ownerToken: String,
        target: MemberId,
    ): String =
        call(
            HttpMethod.POST,
            "/api/v1/parties/${partyId.value}/invitations",
            ownerToken,
            200,
            mapOf("memberId" to target.value),
        )["id"].asString()

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Any? = null,
    ): JsonNode {
        val req = request(method, path)
        token?.let { req.header("Authorization", "Bearer $it") }
        body?.let {
            val bytes = if (it is String) it.toByteArray() else mapper.writeValueAsBytes(it)
            req.contentType("application/json").content(bytes)
        }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun assertError(
        method: HttpMethod,
        path: String,
        token: String?,
        expected: Pair<Int, String>,
        body: Any? = null,
    ): JsonNode {
        val response = call(method, path, token, expected.first, body)
        assertEquals(expected.second, response["code"].asString())
        return response
    }

    @Test
    fun `닉네임 검색은 대소문자를 무시한 완전 일치만 허용하고 권한과 차단 여부를 보호한다`() {
        val (owner, _) = member("Host" + UUID.randomUUID().toString().take(6))
        val (joinedMember, _) = member("Join" + UUID.randomUUID().toString().take(6))
        val targetSuffix = UUID.randomUUID().toString().take(6)
        val (target, targetNick) = member("Key$targetSuffix", "https://example.org/key.png")
        val (blockedByOwner, blockedByOwnerNick) = member("BlkA" + UUID.randomUUID().toString().take(6))
        val (blockingOwner, blockingOwnerNick) = member("BlkB" + UUID.randomUUID().toString().take(6))
        val (_, withdrawnNick) = member("Gone" + UUID.randomUUID().toString().take(6), status = "WITHDRAWN")
        val (outsider, _) = member("Out" + UUID.randomUUID().toString().take(6))

        val partyId = createParty(owner, capacity = 3)
        val ownerToken = sessions.accessToken(owner.value)
        val joinedToken = sessions.accessToken(joinedMember.value)
        val outsiderToken = sessions.accessToken(outsider.value)

        val joinInviteId = sendInvite(partyId, ownerToken, joinedMember)
        call(
            HttpMethod.PUT,
            "/api/v1/invitations/$joinInviteId/reply",
            joinedToken,
            200,
            mapOf("reply" to "ACCEPTED"),
        )
        blocks.block(owner, blockedByOwner)
        blocks.block(blockingOwner, owner)

        val searchPath = "/api/v1/parties/${partyId.value}/invitees/search"
        assertError(HttpMethod.POST, searchPath, null, 401 to "AUTH_REQUIRED", mapOf("nickname" to targetNick))
        assertError(HttpMethod.POST, searchPath, outsiderToken, 404 to "NOT_FOUND", mapOf("nickname" to targetNick))
        assertError(HttpMethod.POST, searchPath, joinedToken, 403 to "FORBIDDEN", mapOf("nickname" to targetNick))

        val extraField = """{"nickname":"$targetNick","extra":1}"""
        val tooLong = mapOf("nickname" to "a".repeat(17))
        assertError(HttpMethod.POST, searchPath, ownerToken, 400 to "INVALID_REQUEST", mapOf("nickname" to "   "))
        assertError(HttpMethod.POST, searchPath, ownerToken, 400 to "INVALID_REQUEST", extraField)
        assertError(HttpMethod.POST, searchPath, ownerToken, 400 to "INVALID_REQUEST", tooLong)

        val found = call(HttpMethod.POST, searchPath, ownerToken, 200, mapOf("nickname" to targetNick.lowercase()))
        assertEquals(target.value.toString(), found["id"].asString())
        assertEquals(targetNick, found["nickname"].asString())
        assertEquals("https://example.org/key.png", found["avatarUrl"].asString())

        val partial = mapOf("nickname" to targetNick.dropLast(1))
        assertError(HttpMethod.POST, searchPath, ownerToken, 404 to "NOT_FOUND", partial)
        assertError(HttpMethod.POST, searchPath, ownerToken, 404 to "NOT_FOUND", mapOf("nickname" to withdrawnNick))
        assertError(
            HttpMethod.POST,
            searchPath,
            ownerToken,
            404 to "NOT_FOUND",
            mapOf("nickname" to blockedByOwnerNick),
        )
        assertError(HttpMethod.POST, searchPath, ownerToken, 404 to "NOT_FOUND", mapOf("nickname" to blockingOwnerNick))

        val limitedReq =
            request(HttpMethod.POST, searchPath)
                .header("Authorization", "Bearer $ownerToken")
                .contentType("application/json")
                .content(mapper.writeValueAsBytes(mapOf("nickname" to targetNick)))
        val limitedRes = mvc.perform(limitedReq).andReturn().response
        assertEquals(429, limitedRes.status, limitedRes.contentAsString)
        assertEquals("RATE_LIMITED", mapper.readTree(limitedRes.contentAsByteArray)["code"].asString())
        assertNotNull(limitedRes.getHeader("Retry-After"))
    }

    @Test
    fun `중복 초대는 알림을 추가하지 않고 알림 읽음은 참여로 처리되지 않는다`() {
        val (owner, _) = member()
        val (guest, _) = member()
        val (blocked, _) = member()
        val (third, _) = member()
        val partyId = createParty(owner, capacity = 3)
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val thirdToken = sessions.accessToken(third.value)
        blocks.block(blocked, owner)

        val invitePath = "/api/v1/parties/${partyId.value}/invitations"
        assertError(HttpMethod.POST, invitePath, ownerToken, 404 to "NOT_FOUND", mapOf("memberId" to blocked.value))
        assertError(HttpMethod.POST, invitePath, ownerToken, 404 to "NOT_FOUND", mapOf("memberId" to UUID.randomUUID()))
        assertError(HttpMethod.POST, invitePath, ownerToken, 409 to "ALREADY_JOINED", mapOf("memberId" to owner.value))

        val created = call(HttpMethod.POST, invitePath, ownerToken, 200, mapOf("memberId" to guest.value))
        val invitationId = UUID.fromString(created["id"].asString())
        assertEquals("PENDING", created["status"].asString())
        assertTrue(created["expiresReason"].isNull)
        assertEquals(2, created["vacancies"].asInt())
        assertEquals(1, inbox.list(guest).size)

        assertError(HttpMethod.POST, invitePath, ownerToken, 409 to "INVITE_PENDING", mapOf("memberId" to guest.value))
        assertEquals(1, inbox.list(guest).size)

        inbox.read(guest, invitationId)
        assertNotNull(inbox.list(guest).single().readAt)
        val afterRead = call(HttpMethod.GET, "/api/v1/invitations/$invitationId", guestToken, 200)
        assertEquals("PENDING", afterRead["status"].asString())
        assertEquals(2, afterRead["vacancies"].asInt())

        val ownerView = call(HttpMethod.GET, "/api/v1/invitations/$invitationId", ownerToken, 200)
        assertEquals(invitationId.toString(), ownerView["id"].asString())
        assertError(HttpMethod.GET, "/api/v1/invitations/$invitationId", thirdToken, 403 to "FORBIDDEN")
        assertError(HttpMethod.GET, "/api/v1/invitations/${UUID.randomUUID()}", ownerToken, 404 to "NOT_FOUND")

        val replyPath = "/api/v1/invitations/$invitationId/reply"
        assertError(HttpMethod.PUT, replyPath, ownerToken, 403 to "FORBIDDEN", mapOf("reply" to "DECLINED"))
        val declined = call(HttpMethod.PUT, replyPath, guestToken, 200, mapOf("reply" to "DECLINED"))
        assertEquals("DECLINED", declined["status"].asString())
        val declinedAgain = call(HttpMethod.PUT, replyPath, guestToken, 200, mapOf("reply" to "DECLINED"))
        assertEquals("DECLINED", declinedAgain["status"].asString())
        assertEquals(1, inbox.list(owner).count { it.kind == "DECLINED" })
        assertError(HttpMethod.PUT, replyPath, guestToken, 409 to "STATE_CONFLICT", mapOf("reply" to "ACCEPTED"))

        val reinvited = call(HttpMethod.POST, invitePath, ownerToken, 200, mapOf("memberId" to guest.value))
        assertFalse(reinvited["id"].asString() == invitationId.toString())
        assertEquals("PENDING", reinvited["status"].asString())
    }

    @Test
    fun `마지막 자리 동시 수락 시 한 명만 성공하고 나머지는 FULL로 만료된다`() {
        val (owner, _) = member()
        val (first, _) = member()
        val (second, _) = member()
        val partyId = createParty(owner, capacity = 2)
        val ownerToken = sessions.accessToken(owner.value)
        val firstToken = sessions.accessToken(first.value)
        val secondToken = sessions.accessToken(second.value)

        val firstInviteId = sendInvite(partyId, ownerToken, first)
        val secondInviteId = sendInvite(partyId, ownerToken, second)
        val outcomes = raceAccept(listOf(firstInviteId to firstToken, secondInviteId to secondToken))
        val winner = outcomes.single { it.second.first == 200 }
        val loser = outcomes.single { it.second.first == 409 }

        assertEquals("ACCEPTED", winner.second.second["status"].asString())
        assertEquals(0, winner.second.second["vacancies"].asInt())
        assertEquals("PARTY_FULL", loser.second.second["code"].asString())

        val winnerToken = if (winner.first == firstInviteId) firstToken else secondToken
        val retry =
            call(
                HttpMethod.PUT,
                "/api/v1/invitations/${winner.first}/reply",
                winnerToken,
                200,
                mapOf("reply" to "ACCEPTED"),
            )
        assertEquals("ACCEPTED", retry["status"].asString())
        assertEquals(1, inbox.list(owner).count { it.kind == "ACCEPTED" })

        val loserView = call(HttpMethod.GET, "/api/v1/invitations/${loser.first}", ownerToken, 200)
        assertEquals("EXPIRED", loserView["status"].asString())
        assertEquals("FULL", loserView["expiresReason"].asString())
        assertEquals(0, loserView["vacancies"].asInt())

        val invitePath = "/api/v1/parties/${partyId.value}/invitations"
        val (extra, _) = member()
        assertError(HttpMethod.POST, invitePath, ownerToken, 409 to "PARTY_FULL", mapOf("memberId" to extra.value))
    }

    @Test
    fun `발송한 초대 목록은 방장만 커서 페이지네이션으로 조회한다`() {
        val (owner, _) = member()
        val (first, _) = member()
        val (second, _) = member()
        val partyId = createParty(owner, capacity = 3)
        val ownerToken = sessions.accessToken(owner.value)
        val firstToken = sessions.accessToken(first.value)

        val firstInviteId = sendInvite(partyId, ownerToken, first)
        val secondInviteId = sendInvite(partyId, ownerToken, second)
        call(HttpMethod.PUT, "/api/v1/invitations/$firstInviteId/reply", firstToken, 200, mapOf("reply" to "ACCEPTED"))

        val invitePath = "/api/v1/parties/${partyId.value}/invitations"
        assertError(HttpMethod.GET, invitePath, firstToken, 403 to "FORBIDDEN")

        val page1 = call(HttpMethod.GET, "$invitePath?limit=1", ownerToken, 200)
        assertEquals(1, page1["items"].size())
        val cursor = page1["nextCursor"].asString()
        assertTrue(cursor.isNotBlank())
        val page2 = call(HttpMethod.GET, "$invitePath?limit=1&cursor=$cursor", ownerToken, 200)
        assertEquals(1, page2["items"].size())
        assertTrue(page2["nextCursor"].isNull)
        val listedIds = setOf(page1["items"][0]["id"].asString(), page2["items"][0]["id"].asString())
        assertEquals(setOf(firstInviteId, secondInviteId), listedIds)

        assertError(HttpMethod.GET, "$invitePath?cursor=tampered", ownerToken, 400 to "INVALID_CURSOR")
        assertError(HttpMethod.GET, "$invitePath?limit=51", ownerToken, 400 to "INVALID_REQUEST")
    }

    @Test
    fun `일정 경과와 모집 종료 시 만료 사유를 노출하고 응답과 새 초대를 막는다`() {
        val (owner, _) = member()
        val (guest1, _) = member()
        val (guest2, _) = member()
        val ownerToken = sessions.accessToken(owner.value)
        val guest1Token = sessions.accessToken(guest1.value)
        val guest2Token = sessions.accessToken(guest2.value)

        val expiredParty = createParty(owner, capacity = 2)
        val expInviteId = sendInvite(expiredParty, ownerToken, guest1)
        db.update(
            "update party set expected_at = clock_timestamp() - interval '1 hour' where id = ?",
            expiredParty.value,
        )
        val expView = call(HttpMethod.GET, "/api/v1/invitations/$expInviteId", guest1Token, 200)
        assertEquals("EXPIRED", expView["status"].asString())
        assertEquals("EXPIRED", expView["expiresReason"].asString())
        assertError(
            HttpMethod.PUT,
            "/api/v1/invitations/$expInviteId/reply",
            guest1Token,
            409 to "INVITE_EXPIRED",
            mapOf("reply" to "ACCEPTED"),
        )
        assertError(
            HttpMethod.POST,
            "/api/v1/parties/${expiredParty.value}/invitations",
            ownerToken,
            409 to "STATE_CONFLICT",
            mapOf("memberId" to guest2.value),
        )

        val startedParty = createParty(owner, capacity = 2)
        val acceptedInviteId = sendInvite(startedParty, ownerToken, guest1)
        val pendingInviteId = sendInvite(startedParty, ownerToken, guest2)
        call(
            HttpMethod.PUT,
            "/api/v1/invitations/$acceptedInviteId/reply",
            guest1Token,
            200,
            mapOf("reply" to "ACCEPTED"),
        )
        val round = parties.recommend(startedParty, owner, listOf(themeId))
        parties.selectOnly(startedParty, owner, round.roundId)
        val startedView = call(HttpMethod.GET, "/api/v1/invitations/$pendingInviteId", guest2Token, 200)
        assertEquals("EXPIRED", startedView["status"].asString())
        assertEquals("STARTED", startedView["expiresReason"].asString())
        assertError(
            HttpMethod.PUT,
            "/api/v1/invitations/$pendingInviteId/reply",
            guest2Token,
            409 to "INVITE_EXPIRED",
            mapOf("reply" to "ACCEPTED"),
        )
    }

    @Test
    fun `이미 참여한 회원의 미응답 초대와 초대 후 차단된 관계의 수락을 거부한다`() {
        val (owner, _) = member()
        val (guest1, _) = member()
        val (guest2, _) = member()
        val ownerToken = sessions.accessToken(owner.value)
        val guest1Token = sessions.accessToken(guest1.value)
        val guest2Token = sessions.accessToken(guest2.value)

        val joinedParty = createParty(owner, capacity = 3)
        val staleInviteId = sendInvite(joinedParty, ownerToken, guest1)
        db.update("insert into participant(party_id, member_id) values (?, ?)", joinedParty.value, guest1.value)
        val staleView = call(HttpMethod.GET, "/api/v1/invitations/$staleInviteId", guest1Token, 200)
        assertEquals("EXPIRED", staleView["status"].asString())
        assertEquals("ALREADY_JOINED", staleView["expiresReason"].asString())
        assertError(
            HttpMethod.PUT,
            "/api/v1/invitations/$staleInviteId/reply",
            guest1Token,
            409 to "ALREADY_JOINED",
            mapOf("reply" to "ACCEPTED"),
        )

        val blockedParty = createParty(owner, capacity = 3)
        val blockedInviteId = sendInvite(blockedParty, ownerToken, guest2)
        blocks.block(owner, guest2)
        assertError(
            HttpMethod.PUT,
            "/api/v1/invitations/$blockedInviteId/reply",
            guest2Token,
            409 to "STATE_CONFLICT",
            mapOf("reply" to "ACCEPTED"),
        )
    }

    @Test
    fun `회차 무효화 후 정원을 늘려 모집으로 돌아온 파티에서는 초대 발송과 수락이 다시 가능하다`() {
        val (owner, _) = member()
        val (guest1, _) = member()
        val (guest2, _) = member()
        val ownerToken = sessions.accessToken(owner.value)
        val guest1Token = sessions.accessToken(guest1.value)
        val guest2Token = sessions.accessToken(guest2.value)

        val partyId = createParty(owner, capacity = 2)
        val firstId = sendInvite(partyId, ownerToken, guest1)
        call(HttpMethod.PUT, "/api/v1/invitations/$firstId/reply", guest1Token, 200, mapOf("reply" to "ACCEPTED"))
        val round = parties.recommend(partyId, owner, listOf(themeId))
        parties.selectOnly(partyId, owner, round.roundId)

        val criteria =
            mapOf(
                "regions" to listOf("SEOUL-MAPO"),
                "genres" to listOf("추리"),
                "difficulties" to emptyList<String>(),
            )
        val editBody =
            mapOf(
                "name" to "평일 추리 모임",
                "intro" to "함께 추리해요",
                "capacity" to 3,
                "expectedAt" to "2100-01-01T00:00:00Z",
                "criteria" to criteria,
                "invalidateCandidates" to true,
                "confirmedRoundId" to round.roundId,
            )
        call(HttpMethod.PUT, "/api/v1/parties/${partyId.value}", ownerToken, 200, editBody)

        val invitePath = "/api/v1/parties/${partyId.value}/invitations"
        val reopened = call(HttpMethod.POST, invitePath, ownerToken, 200, mapOf("memberId" to guest2.value))
        assertEquals("PENDING", reopened["status"].asString())
        assertTrue(reopened["expiresReason"].isNull)
        assertEquals(1, reopened["vacancies"].asInt())

        val replyPath = "/api/v1/invitations/${reopened["id"].asString()}/reply"
        val accepted = call(HttpMethod.PUT, replyPath, guest2Token, 200, mapOf("reply" to "ACCEPTED"))
        assertEquals("ACCEPTED", accepted["status"].asString())
        assertEquals(0, accepted["vacancies"].asInt())
    }

    @Test
    fun `해산된 파티는 지명 초대를 거부하고 기존 대기 초대를 DISBANDED 만료로 노출한다`() {
        val (owner, _) = member("해산방장")
        val (guest, _) = member("해산게스트")
        val (other, _) = member("해산후보")
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val partyId = createParty(owner, capacity = 3)
        val invId = sendInvite(partyId, ownerToken, guest)

        db.update("update party set disbanded_at = clock_timestamp() where id = ?", partyId.value)

        val inviteErr =
            call(
                HttpMethod.POST,
                "/api/v1/parties/${partyId.value}/invitations",
                ownerToken,
                409,
                mapOf("memberId" to other.value),
            )
        assertEquals("STATE_CONFLICT", inviteErr["code"].asString())

        val detail = call(HttpMethod.GET, "/api/v1/invitations/$invId", guestToken, 200)
        assertEquals("EXPIRED", detail["status"].asString())
        assertEquals("DISBANDED", detail["expiresReason"].asString())

        val replyErr =
            call(
                HttpMethod.PUT,
                "/api/v1/invitations/$invId/reply",
                guestToken,
                409,
                mapOf("reply" to "ACCEPTED"),
            )
        assertEquals("INVITE_EXPIRED", replyErr["code"].asString())
    }

    @Test
    fun `이탈한 회원은 재초대를 수락해 파티에 다시 참여할 수 있다`() {
        val (owner, _) = member("재참여방장")
        val (guest, _) = member("재참여게스트")
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val partyId = createParty(owner, capacity = 2)

        val firstInvId = sendInvite(partyId, ownerToken, guest)
        call(HttpMethod.PUT, "/api/v1/invitations/$firstInvId/reply", guestToken, 200, mapOf("reply" to "ACCEPTED"))
        db.update(
            "update participant set left_at = clock_timestamp() where party_id = ? and member_id = ?",
            partyId.value,
            guest.value,
        )

        val secondInvId = sendInvite(partyId, ownerToken, guest)
        val rejoined =
            call(
                HttpMethod.PUT,
                "/api/v1/invitations/$secondInvId/reply",
                guestToken,
                200,
                mapOf("reply" to "ACCEPTED"),
            )
        assertEquals("ACCEPTED", rejoined["status"].asString())
        assertEquals(0, rejoined["vacancies"].asInt())
        val activeCount =
            db.queryForObject(
                "select count(*) from participant where party_id = ? and member_id = ? and left_at is null",
                Int::class.java,
                partyId.value,
                guest.value,
            )
        assertEquals(1, activeCount)
    }

    @Test
    fun `지명 초대 OpenAPI 문서는 계약된 경로, 응답 코드와 스키마를 노출한다`() {
        val docs = call(HttpMethod.GET, "/v3/api-docs", null, 200)
        val paths = docs["paths"]
        val searchOp = paths["/api/v1/parties/{partyId}/invitees/search"]["post"]
        val inviteOp = paths["/api/v1/parties/{partyId}/invitations"]["post"]
        val listOp = paths["/api/v1/parties/{partyId}/invitations"]["get"]
        val detailOp = paths["/api/v1/invitations/{invitationId}"]["get"]
        val replyOp = paths["/api/v1/invitations/{invitationId}/reply"]["put"]

        assertEquals("findInvitee", searchOp["operationId"].asString())
        assertEquals("inviteMember", inviteOp["operationId"].asString())
        assertEquals("partyInvitations", listOp["operationId"].asString())
        assertEquals("invitation", detailOp["operationId"].asString())
        assertEquals("replyInvitation", replyOp["operationId"].asString())

        assertEquals(setOf("200", "400", "401", "403", "404", "429", "500"), searchOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), inviteOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "500"), listOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "500"), detailOp["responses"].propertyNames())
        assertEquals(setOf("200", "400", "401", "403", "404", "409", "500"), replyOp["responses"].propertyNames())
        assertTrue(searchOp["responses"]["429"]["headers"].has("Retry-After"))
        assertTrue(inviteOp["responses"]["401"]["headers"].has("WWW-Authenticate"))

        val schemas = docs["components"]["schemas"]
        assertEquals(setOf("nickname"), schemas["NameInput"]["properties"].propertyNames())
        assertEquals(
            setOf(
                "id",
                "partyId",
                "sender",
                "recipient",
                "status",
                "expiresReason",
                "partyName",
                "expectedAt",
                "vacancies",
            ),
            schemas["Invite"]["properties"].propertyNames(),
        )
        assertEquals(setOf("items", "nextCursor"), schemas["InvitePage"]["properties"].propertyNames())
    }

    private fun raceAccept(targets: List<Pair<String, String>>): List<Pair<String, Pair<Int, JsonNode>>> {
        val barrier = CyclicBarrier(targets.size)
        val pool = Executors.newFixedThreadPool(targets.size)
        try {
            val futures =
                targets.map { (invId, tok) ->
                    pool.submit<Pair<String, Pair<Int, JsonNode>>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        val res =
                            mvc
                                .perform(
                                    request(HttpMethod.PUT, "/api/v1/invitations/$invId/reply")
                                        .header("Authorization", "Bearer $tok")
                                        .contentType("application/json")
                                        .content(mapper.writeValueAsBytes(mapOf("reply" to "ACCEPTED"))),
                                ).andReturn()
                                .response
                        invId to (res.status to mapper.readTree(res.contentAsByteArray))
                    }
                }
            return futures.map { it.get(10, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }
}
