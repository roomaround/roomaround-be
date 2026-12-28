// 격리된 PostgreSQL에서 초대와 투표 알림 조회, 배지, 읽음 처리와 OpenAPI 계약을 검증한다.
package com.roomaround.notification.internal

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.Members
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.Reply
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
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
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import org.springframework.transaction.annotation.Transactional
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
@Transactional
internal class NotificationHttpIntegrationTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var catalog: Catalog

    @Test
    fun `동일 시각 알림은 ID 내림차순으로 커서 페이지네이션한다`() {
        val owner = member("알림방장")
        val guest = member("알림손님")
        val ownerToken = sessions.accessToken(owner.value)
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        val invite = invitations.invite(party, owner, guest)
        invitations.answer(guest, invite.id, Reply.ACCEPTED)
        val round = startVote(party, owner)

        val tiedTime = Instant.parse("2027-01-03T09:00:00Z")
        db.update(
            "update notification set created_at = ? where recipient_id = ?",
            Timestamp.from(tiedTime),
            owner.value,
        )

        val ordered = listOf(invite.id, round).sortedByDescending { it.toString() }
        val firstRes =
            mvc
                .get("/api/v1/notifications") {
                    header("Authorization", "Bearer $ownerToken")
                    param("limit", "1")
                }.andExpect {
                    status { isOk() }
                    content { contentTypeCompatibleWith(MediaType.APPLICATION_JSON) }
                    jsonPath("$.items[0].id") { value(ordered[0].toString()) }
                    jsonPath("$.nextCursor") { isString() }
                }.andReturn()
                .response
        val cursor = mapper.readTree(firstRes.contentAsByteArray)["nextCursor"].asString()
        mvc
            .get("/api/v1/notifications") {
                header("Authorization", "Bearer $ownerToken")
                param("cursor", cursor)
                param("limit", "1")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items[0].id") { value(ordered[1].toString()) }
                jsonPath("$.nextCursor") { value(null) }
            }
    }

    @Test
    fun `읽음 처리는 멱등하고 타인 접근과 초대 및 투표 부수효과를 차단한다`() {
        val owner = member("알림방장")
        val guest = member("알림손님")
        val other = member("알림타인")
        val ownerToken = sessions.accessToken(owner.value)
        val guestToken = sessions.accessToken(guest.value)
        val otherToken = sessions.accessToken(other.value)
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        val invite1 = invitations.invite(party, owner, guest)
        val invite2 = invitations.invite(party, owner, other)
        invitations.answer(guest, invite1.id, Reply.ACCEPTED)
        val round = startVote(party, owner)

        mvc
            .put("/api/v1/notifications/${invite2.id}/read") {
                header("Authorization", "Bearer $otherToken")
            }.andExpect { status { isNoContent() } }
        assertNull(db.queryForObject("select reply from invitation where id = ?", String::class.java, invite2.id))

        mvc
            .put("/api/v1/notifications/${invite2.id}/read") {
                header("Authorization", "Bearer $ownerToken")
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }

        assertVoteReadIdempotent(guest, guestToken, round)
        mvc
            .put("/api/v1/notifications/read-all") {
                header("Authorization", "Bearer $ownerToken")
            }.andExpect { status { isNoContent() } }
        mvc
            .get("/api/v1/notifications/unread-count") {
                header("Authorization", "Bearer $ownerToken")
            }.andExpect {
                status { isOk() }
                jsonPath("$.count") { value(0) }
            }
    }

    @Test
    fun `OpenAPI 문서에 알림 4개 경로와 스키마가 노출된다`() {
        val docs =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
                .let { mapper.readTree(it.contentAsByteArray) }

        val paths = docs["paths"]
        assertEquals("notifications", paths["/api/v1/notifications"]["get"]["operationId"].asString())
        assertEquals("unreadCount", paths["/api/v1/notifications/unread-count"]["get"]["operationId"].asString())
        assertEquals(
            "readNotification",
            paths["/api/v1/notifications/{notificationId}/read"]["put"]["operationId"].asString(),
        )
        assertEquals("readAll", paths["/api/v1/notifications/read-all"]["put"]["operationId"].asString())

        val schemas = docs["components"]["schemas"]
        assertTrue(schemas.has("Notification"))
        assertTrue(schemas.has("NotificationPage"))
        assertTrue(schemas.has("UnreadCount"))
    }

    private fun assertVoteReadIdempotent(
        guest: MemberId,
        guestToken: String,
        round: UUID,
    ) {
        mvc
            .put("/api/v1/notifications/$round/read") {
                header("Authorization", "Bearer $guestToken")
            }.andExpect { status { isNoContent() } }
        val readAtSql = "select read_at from notification where recipient_id = ? and round_id = ?"
        val firstReadAt = db.queryForObject(readAtSql, Timestamp::class.java, guest.value, round)
        assertNotNull(firstReadAt)
        mvc
            .put("/api/v1/notifications/$round/read") {
                header("Authorization", "Bearer $guestToken")
            }.andExpect { status { isNoContent() } }
        assertEquals(firstReadAt, db.queryForObject(readAtSql, Timestamp::class.java, guest.value, round))
        val ballotSql = "select count(*) from ballot where round_id = ? and member_id = ?"
        assertEquals(0, db.queryForObject(ballotSql, Int::class.java, round, guest.value))
    }

    private fun startVote(
        party: PartyId,
        owner: MemberId,
    ): UUID {
        val venue = Venue(VenueId(UUID.randomUUID()), "알림지점", "서울")
        catalog.register(venue)
        val themes =
            List(2) {
                val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "알림테마 $it")
                catalog.register(theme)
                theme.id
            }
        val round = parties.recommend(party, owner, themes).roundId
        parties.startVote(party, owner, round)
        return round
    }

    private fun member(prefix: String): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "$prefix${id.value.toString().take(8)}"))
        db.update(
            "update member_account set auth_status = 'ACTIVE', email = ? where id = ?",
            "${id.value}@example.org",
            id.value,
        )
        return id
    }
}
