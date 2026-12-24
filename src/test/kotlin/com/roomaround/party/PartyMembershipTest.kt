// 파티 나가기와 해산의 투표 재평가, 초대·위임 정리, 기록 보존과 동시 경합을 검증한다.
package com.roomaround.party

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest
class PartyMembershipTest {
    @Autowired private lateinit var members: Members

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var rounds: PartyRounds

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var transfers: OwnershipTransfers

    @Autowired private lateinit var membership: PartyMembership

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var records: PlayRecords

    @Autowired private lateinit var db: JdbcTemplate

    private fun member(): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "M" + id.value.toString().take(14)))
        return id
    }

    private fun themes(count: Int): Pair<VenueId, List<ThemeId>> {
        val region = "R-${UUID.randomUUID().toString().take(8)}"
        db.update("insert into region(code) values (?)", region)
        val venue = Venue(VenueId(UUID.randomUUID()), "지점", region)
        catalog.register(venue)
        val ids = List(count) { ThemeId(UUID.randomUUID()).also { catalog.register(Theme(it, venue.id, "테마$it")) } }
        return venue.id to ids
    }

    private fun partyWith(
        owner: MemberId,
        guests: List<MemberId>,
        capacity: Int = guests.size + 1,
    ): PartyId {
        val partyId = parties.create(owner, capacity, Instant.parse("2100-01-01T00:00:00Z"))
        guests.forEach { guest ->
            invitations.answer(guest, invitations.invite(partyId, owner, guest).id, Reply.ACCEPTED)
        }
        return partyId
    }

    @Test
    fun `방장은 위임 전 나갈 수 없고 위임 수락 후 이탈하며 대기 중 위임 대상 이탈 시 위임이 철회된다`() {
        val owner = member()
        val first = member()
        val second = member()
        val partyId = partyWith(owner, listOf(first, second))

        assertThrows<OwnerActionRequired> { membership.leave(partyId, owner) }

        val pending = transfers.request(partyId, owner, first)
        membership.leave(partyId, first)
        val cancelledStatus =
            db.queryForObject("select status from ownership_transfer where id=?", String::class.java, pending.id)
        assertEquals("CANCELLED", cancelledStatus)
        assertThrows<PartyMissing> { transfers.current(partyId, owner) }

        val next = transfers.request(partyId, owner, second)
        transfers.answer(partyId, second, next.id, Reply.ACCEPTED)
        membership.leave(partyId, owner)
        assertEquals(1, parties.status(partyId, second).memberCount)

        val reinvited = invitations.invite(partyId, second, first)
        invitations.answer(first, reinvited.id, Reply.ACCEPTED)
        assertEquals(2, parties.status(partyId, second).memberCount)
    }

    @Test
    fun `진행 중 투표에서 미투표 이탈자를 제외하고 조기 마감 조건을 즉시 재평가한다`() {
        val owner = member()
        val guest = member()
        val partyId = partyWith(owner, listOf(guest))
        val (_, candidates) = themes(2)
        val round = parties.recommend(partyId, owner, candidates).roundId
        parties.startVote(partyId, owner, round)
        parties.vote(partyId, owner, round, candidates.first())

        membership.leave(partyId, guest)

        val status = parties.status(partyId, owner)
        assertEquals(PartyStage.SELECTED, status.stage)
        assertEquals(PollResult.Selected(candidates.first()), status.result)
        val pollStatus = db.queryForObject("select status from poll where round_id=?", String::class.java, round)
        assertEquals("SELECTED", pollStatus)
    }

    @Test
    fun `진행 중 투표에서 미투표 이탈로 동률 조기 마감되고 기투표 이탈자의 표는 익명으로 합산된다`() {
        val owner = member()
        val voter = member()
        val absent = member()
        val partyId = partyWith(owner, listOf(voter, absent))
        val (_, candidates) = themes(2)
        val round = parties.recommend(partyId, owner, candidates).roundId
        parties.startVote(partyId, owner, round)

        // voter가 먼저 투표한 뒤 이탈해도 표는 남는다.
        parties.vote(partyId, voter, round, candidates[0])
        membership.leave(partyId, voter)
        assertEquals(PollResult.Voting, parties.status(partyId, owner).result)

        // owner가 다른 후보에 투표하고 미투표자 absent가 이탈하면 1:1 동률로 즉시 마감된다.
        parties.vote(partyId, owner, round, candidates[1])
        membership.leave(partyId, absent)

        val status = parties.status(partyId, owner)
        assertEquals(PartyStage.TIED, status.stage)
        assertEquals(PollResult.Tie(candidates.toSet()), status.result)
        val pollStatus = db.queryForObject("select status from poll where round_id=?", String::class.java, round)
        assertEquals("TIE", pollStatus)
    }

    @Test
    fun `파티 해산은 초대와 위임 요청을 정리하고 예약과 개인 기록은 보존한다`() {
        val owner = member()
        val guest = member()
        val invitee = member()
        val partyId = partyWith(owner, listOf(guest), capacity = 3)
        val pendingInvite = invitations.invite(partyId, owner, invitee)
        val pendingTransfer = transfers.request(partyId, owner, guest)

        // 정원 2로 맞춘 뒤 예약과 개인 기록을 남기고 해산한다.
        db.update("update party set capacity=2 where id=?", partyId.value)
        val (venueId, candidates) = themes(1)
        val round = parties.recommend(partyId, owner, candidates).roundId
        parties.selectOnly(partyId, owner, round)
        val booking =
            bookings.confirm(partyId, owner, BookingRequest(round, venueId, Instant.EPOCH, 2, UUID.randomUUID()))
        bookings.confirmCompletion(booking.ref, owner)
        bookings.confirmCompletion(booking.ref, guest)
        records.record(owner, booking.ref, Performance(120, 60, 1))
        records.record(guest, booking.ref, Performance(120, 60, 2))

        membership.disband(partyId, owner)

        assertEquals(PartyStage.DISBANDED, parties.status(partyId, owner).stage)
        assertEquals(PartyStage.DISBANDED, parties.status(partyId, guest).stage)
        val expiredAt =
            db.queryForObject("select expired_at from invitation where id=?", Instant::class.java, pendingInvite.id)
        assertNotNull(expiredAt)
        val transferStatus =
            db.queryForObject(
                "select status from ownership_transfer where id=?",
                String::class.java,
                pendingTransfer.id,
            )
        assertEquals("CANCELLED", transferStatus)
        assertThrows<PartyConflict> { invitations.answer(invitee, pendingInvite.id, Reply.ACCEPTED) }
        assertThrows<PartyConflict> { invitations.invite(partyId, owner, member()) }
        assertThrows<PartyConflict> { membership.disband(partyId, owner) }
        assertThrows<PartyConflict> { membership.leave(partyId, guest) }

        // 예약과 개인 기록, 완료 확인은 모두 보존된다.
        val bookingCount =
            db.queryForObject("select count(*) from booking where party_id=?", Int::class.java, partyId.value)
        assertEquals(1, bookingCount)
        assertEquals(
            2,
            db.queryForObject("select count(*) from play_completion where party_id=?", Int::class.java, partyId.value),
        )
        assertEquals(
            2,
            db.queryForObject("select count(*) from play_record where party_id=?", Int::class.java, partyId.value),
        )
        assertTrue(records.hasPartyRecord(owner, partyId))
        assertTrue(records.hasPartyRecord(guest, partyId))
    }

    @Test
    fun `해산과 초대 수락이 동시에 도착해도 상태가 일관되게 직렬화된다`() {
        repeat(6) {
            val owner = member()
            val invitee = member()
            val partyId = partyWith(owner, emptyList(), capacity = 2)
            val invite = invitations.invite(partyId, owner, invitee)
            val pool = Executors.newFixedThreadPool(2)
            try {
                val barrier = CyclicBarrier(2)
                val disbandFuture =
                    pool.submit<Result<Unit>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        runCatching { membership.disband(partyId, owner) }
                    }
                val acceptFuture =
                    pool.submit<Result<Invitation>> {
                        barrier.await(5, TimeUnit.SECONDS)
                        runCatching { invitations.answer(invitee, invite.id, Reply.ACCEPTED) }
                    }
                val disbanded = disbandFuture.get(10, TimeUnit.SECONDS)
                val accepted = acceptFuture.get(10, TimeUnit.SECONDS)
                assertTrue(disbanded.isSuccess)
                if (accepted.isFailure) {
                    assertTrue(accepted.exceptionOrNull() is PartyConflict)
                    assertEquals(1, parties.status(partyId, owner).memberCount)
                } else {
                    assertEquals(2, parties.status(partyId, owner).memberCount)
                    assertEquals(PartyStage.DISBANDED, parties.status(partyId, invitee).stage)
                }
            } finally {
                pool.shutdownNow()
            }
        }
    }

    @Test
    fun `해산된 파티의 투표 회차 조회는 마감 경과 후에도 투표 상태와 선택을 변경하지 않는다`() {
        val owner = member()
        val guest = member()
        val partyId = partyWith(owner, listOf(guest))
        val (_, candidates) = themes(2)
        val round = parties.recommend(partyId, owner, candidates).roundId
        parties.startVote(partyId, owner, round)
        parties.vote(partyId, owner, round, candidates.first())

        membership.disband(partyId, owner)

        val beforeDeadline = rounds.round(partyId, owner, round)
        assertNull(beforeDeadline.round.deadline)

        // 해산 시점은 마감 전이고 현재 시각은 마감 후인 상황을 재현해도 poll/selection이 변경되지 않는다.
        db.update("update poll set started_at = now() - interval '10 days' where round_id=?", round)
        db.update("update party set disbanded_at = now() - interval '9 days' where id=?", partyId.value)
        val afterDeadline = rounds.round(partyId, owner, round)
        assertNull(afterDeadline.round.deadline)
        assertNull(afterDeadline.round.selectedThemeId)
        assertEquals("VOTING", db.queryForObject("select status from poll where round_id=?", String::class.java, round))
        val selectionCount =
            db.queryForObject("select count(*) from selection where party_id=?", Int::class.java, partyId.value)
        assertEquals(0, selectionCount)
    }

    @Test
    fun `종료 시각 전 이탈이나 해산은 경험 테마로 오분류되지 않고 해산 후 완료 확인과 미진행 후기를 차단한다`() {
        val owner = member()
        val leaver = member()
        val partyId = partyWith(owner, listOf(leaver))
        val region = "R-${UUID.randomUUID().toString().take(8)}"
        db.update("insert into region(code) values (?)", region)
        val venue = Venue(VenueId(UUID.randomUUID()), "시간 지점", region)
        catalog.register(venue)
        val theme = ThemeId(UUID.randomUUID())
        catalog.register(Theme(theme, venue.id, "시간 테마", durationSeconds = 3600))
        val round = parties.recommend(partyId, owner, listOf(theme)).roundId
        parties.selectOnly(partyId, owner, round)
        val booking =
            bookings.confirm(
                partyId,
                owner,
                BookingRequest(round, venue.id, Instant.now().plusSeconds(3600), 2, UUID.randomUUID()),
            )

        // 종료 시각 전 이탈 및 해산 후, 예약 시각을 과거로 이동해 endsAt 경과를 재현한다.
        membership.leave(partyId, leaver)
        membership.disband(partyId, owner)
        db.update(
            "update booking set scheduled_at = now() - interval '3 hours', duration_seconds = 3600 where party_id=?",
            partyId.value,
        )
        db.update(
            "update participant set left_at = now() - interval '4 hours' where party_id=? and member_id=?",
            partyId.value,
            leaver.value,
        )
        db.update("update party set disbanded_at = now() - interval '4 hours' where id=?", partyId.value)

        assertFalse(theme in records.playedThemes(leaver))
        assertFalse(theme in records.playedThemes(owner))
        assertFalse(theme in rounds.round(partyId, owner, round).context.played)
        assertThrows<IllegalStateException> { bookings.reviewBooking(booking.ref, owner) }

        // 해산된 파티에서 종료 시간 미상 예약의 신규 confirmCompletion 쓰기도 차단된다.
        db.update("update booking set duration_seconds = null where party_id=?", partyId.value)
        assertThrows<PartyConflict> { bookings.confirmCompletion(booking.ref, owner) }
    }

    @Test
    fun `종료 전 이탈 후 재참여해도 놓친 예약은 경험 테마로 포함되지 않는다`() {
        val owner = member()
        val leaver = member()
        val partyId = partyWith(owner, listOf(leaver))
        val region = "R-${UUID.randomUUID().toString().take(8)}"
        db.update("insert into region(code) values (?)", region)
        val venue = Venue(VenueId(UUID.randomUUID()), "재참여 지점", region)
        catalog.register(venue)
        val theme = ThemeId(UUID.randomUUID())
        catalog.register(Theme(theme, venue.id, "재참여 테마", durationSeconds = 3600))
        val round = parties.recommend(partyId, owner, listOf(theme)).roundId
        parties.selectOnly(partyId, owner, round)
        bookings.confirm(
            partyId,
            owner,
            BookingRequest(round, venue.id, Instant.now().plusSeconds(3600), 2, UUID.randomUUID()),
        )

        // 종료 전 이탈 -> 예약 종료 경과 -> 재초대 수락으로 left_at이 null로 초기화된다.
        membership.leave(partyId, leaver)
        db.update(
            "update booking set scheduled_at = now() - interval '3 hours', duration_seconds = 3600 where party_id=?",
            partyId.value,
        )
        val rejoin = invitations.invite(partyId, owner, leaver)
        invitations.answer(leaver, rejoin.id, Reply.ACCEPTED)

        assertEquals(2, parties.status(partyId, owner).memberCount)
        assertFalse(theme in records.playedThemes(leaver))
        assertTrue(theme in records.playedThemes(owner))
        assertTrue(theme in rounds.round(partyId, owner, round).context.played)

        val leaverParty = partyWith(leaver, emptyList(), capacity = 1)
        val leaverRound = parties.recommend(leaverParty, leaver, listOf(theme)).roundId
        assertFalse(theme in rounds.round(leaverParty, leaver, leaverRound).context.played)
    }
}
