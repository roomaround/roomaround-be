// 같은 파티의 변경을 직렬화하고 권한 검사와 쓰기를 한 트랜잭션으로 처리한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.Invitation
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.PartyStatus
import com.roomaround.party.PollResult
import com.roomaround.party.Recommendation
import com.roomaround.party.Reply
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.util.UUID

@Service
@Transactional
internal class PostgresParties(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
    private val events: ApplicationEventPublisher,
) : Parties {
    override fun create(
        owner: MemberId,
        capacity: Int,
    ): PartyId {
        require(capacity > 0)
        val id = UUID.randomUUID()
        db.update("insert into party(id,owner_id,capacity) values (?,?,?)", id, owner.value, capacity)
        db.update("insert into participant(party_id,member_id) values (?,?)", id, owner.value)
        return PartyId(id)
    }

    override fun invite(
        id: PartyId,
        actor: MemberId,
        recipient: MemberId,
    ): Invitation {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireVacancy(recipient)
        val invitation = Invitation(UUID.randomUUID(), id, actor, recipient)
        db.update(
            "insert into invitation(id,party_id,recipient_id) values (?,?,?)",
            invitation.id,
            id.value,
            recipient.value,
        )
        events.publishEvent(invitation)
        return invitation
    }

    override fun answer(
        actor: MemberId,
        invitationId: UUID,
        reply: Reply,
    ): Invitation {
        val id = db.queryForObject("select party_id from invitation where id=?", UUID::class.java, invitationId)
        val party = parties.lock(PartyId(checkNotNull(id)))
        val original = parties.invitation(party, invitationId)
        val answer = original.answeredBy(actor, reply)
        if (original.reply == null) {
            if (reply == Reply.ACCEPTED) {
                party.requireVacancy(actor)
                db.update("insert into participant(party_id,member_id) values (?,?)", id, actor.value)
            }
            db.update("update invitation set reply=? where id=?", reply.name, invitationId)
            events.publishEvent(answer)
        }
        return answer
    }

    override fun recommend(
        id: PartyId,
        actor: MemberId,
        themes: Collection<ThemeId>,
        previousRound: UUID?,
    ): Recommendation {
        val party = parties.lock(id)
        party.requireOwner(actor)
        val current = polls.latest(id)
        check(party.full && previousRound == current?.roundId && current?.let(polls::load) == null)
        return polls.createRound(id, themes)
    }

    override fun startVote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ) {
        val party = parties.lock(id)
        party.requireOwner(actor)
        val round = checkNotNull(polls.latest(id))
        check(party.full && round.roundId == roundId && polls.load(round) == null)
        polls.start(id, roundId)
    }

    override fun vote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): PollResult {
        parties.lock(id).requireMember(actor)
        val poll = checkNotNull(polls.latest(id)?.let(polls::load))
        val result = poll.submit(actor, roundId, theme, parties.now())
        db.update(
            "insert into ballot(round_id,member_id,theme_id) values (?,?,?)",
            roundId,
            actor.value,
            theme.value,
        )
        polls.finish(poll.round, result)
        return result
    }

    override fun breakTie(
        id: PartyId,
        actor: MemberId,
        theme: ThemeId,
    ) {
        parties.lock(id).requireOwner(actor)
        val poll = checkNotNull(polls.latest(id)?.let(polls::load))
        polls.finish(poll.round, poll.breakTie(theme, parties.now()))
    }

    override fun confirm(
        id: PartyId,
        actor: MemberId,
        details: BookingDetails,
    ): Booking {
        parties.lock(id).requireOwner(actor)
        val poll = checkNotNull(polls.latest(id)?.let(polls::load))
        val result = poll.resultAt(parties.now())
        check(result is PollResult.Selected && parties.booking(id) == null)
        polls.finish(poll.round, result)
        db.update(
            "insert into booking(party_id,confirmed_by,venue_name,scheduled_at,headcount) values (?,?,?,?,?)",
            id.value,
            actor.value,
            details.venueName,
            Timestamp.from(details.scheduledAt),
            details.headcount,
        )
        return checkNotNull(parties.booking(id))
    }

    override fun reviewBooking(
        id: PartyId,
        actor: MemberId,
    ): Booking {
        parties.lock(id).requireMember(actor)
        val booking = checkNotNull(parties.booking(id))
        check(parties.now() > booking.details.scheduledAt)
        return booking
    }

    override fun status(
        id: PartyId,
        actor: MemberId,
    ): PartyStatus {
        val party = parties.lock(id)
        party.requireMember(actor)
        val round = polls.latest(id)
        val poll = round?.let(polls::load)
        val now = parties.now()
        val result = poll?.resultAt(now)
        if (poll != null) polls.finish(poll.round, checkNotNull(result))
        val booking = parties.booking(id)
        return PartyStatus(
            party.members.size,
            party.full,
            round,
            result,
            poll?.needsVote(actor, now) == true,
            booking,
            booking != null && now > booking.details.scheduledAt,
        )
    }
}
