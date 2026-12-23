// 같은 파티의 변경을 직렬화하고 권한 검사와 쓰기를 한 트랜잭션으로 처리한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Parties
import com.roomaround.party.PartyId
import com.roomaround.party.PartyStatus
import com.roomaround.party.PollResult
import com.roomaround.party.Recommendation
import com.roomaround.party.VoteStarted
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Service
@Transactional
internal class PostgresParties(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
    private val bookings: BookingStore,
    private val events: ApplicationEventPublisher,
) : Parties {
    override fun create(
        owner: MemberId,
        capacity: Int,
        expectedAt: Instant,
    ): PartyId {
        require(capacity > 0 && expectedAt > parties.now())
        val id = UUID.randomUUID()
        db.update(
            "insert into party(id,owner_id,capacity,expected_at) values (?,?,?,?)",
            id,
            owner.value,
            capacity,
            Timestamp.from(expectedAt),
        )
        db.update("insert into participant(party_id,member_id) values (?,?)", id, owner.value)
        return PartyId(id)
    }

    override fun reschedule(
        id: PartyId,
        actor: MemberId,
        roundId: UUID?,
        expectedAt: Instant,
    ) {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val round = polls.latest(id)
        check(round?.roundId == roundId)
        val poll = round?.let { polls.load(it, party.expectedAt) }
        val now = parties.now()
        require(expectedAt > now)
        if (poll == null) {
            check(party.expired(now))
        } else {
            check(poll.resultAt(now) == PollResult.Invalid)
            polls.finish(poll.round, PollResult.Invalid)
        }
        db.update("update party set expected_at=? where id=?", Timestamp.from(expectedAt), id.value)
    }

    override fun recommend(
        id: PartyId,
        actor: MemberId,
        themes: Collection<ThemeId>,
        previousRound: UUID?,
    ): Recommendation {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val round = Recommendation(UUID.randomUUID(), themes)
        val current = polls.latest(id)
        party.requireUpcoming(parties.now())
        check(party.full && previousRound == current?.roundId)
        val poll = current?.let { polls.load(it, party.expectedAt) }
        if (poll != null) {
            val result = poll.resultAt(parties.now())
            check((result is PollResult.Selected || result == PollResult.Invalid) && parties.booking(id) == null)
            polls.finish(poll.round, result)
            db.update("delete from selection where party_id=?", id.value)
        }
        return polls.createRound(id, round)
    }

    override fun selectOnly(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ) = open(id, actor, roundId, direct = true)

    override fun startVote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ) = open(id, actor, roundId, direct = false)

    private fun open(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        direct: Boolean,
    ) {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val round = checkNotNull(polls.latest(id))
        party.requireUpcoming(parties.now())
        check(party.full && round.roundId == roundId && polls.load(round, party.expectedAt) == null)
        check(direct == (round.candidates.size == 1))
        polls.start(id, roundId, direct)
        if (direct) {
            polls.finish(round, PollResult.Selected(round.candidates.single()))
        } else {
            events.publishEvent(VoteStarted(id, roundId, party.members))
        }
    }

    override fun vote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): PollResult {
        val party = parties.lock(id)
        party.requireMember(actor)
        party.requireActive()
        val poll = checkNotNull(polls.latest(id)?.let { polls.load(it, party.expectedAt) })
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
        roundId: UUID,
        theme: ThemeId,
    ) {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val poll = checkNotNull(polls.latest(id)?.let { polls.load(it, party.expectedAt) })
        check(poll.round.roundId == roundId)
        polls.finish(poll.round, poll.breakTie(theme, parties.now()))
    }

    override fun status(
        id: PartyId,
        actor: MemberId,
    ): PartyStatus {
        val party = parties.lock(id)
        party.requireMember(actor)
        val round = polls.latest(id)
        val poll = round?.let { polls.load(it, party.expectedAt) }
        val now = parties.now()
        val asOf = party.disbandedAt ?: now
        val result = poll?.resultAt(asOf)
        if (poll != null && !party.disbanded) polls.finish(poll.round, checkNotNull(result))
        val booking = parties.booking(id)
        return PartyStatus(
            party.members.size,
            party.full,
            round,
            result,
            !party.disbanded && poll?.needsVote(actor, asOf) == true,
            booking,
            booking != null && bookings.canReview(booking, actor, asOf),
            booking?.details?.endsAt?.let { asOf >= it } == true,
            party.expectedAt,
            !party.disbanded &&
                party.owner == actor &&
                (result == PollResult.Invalid || (poll == null && party.expired(now))),
            poll?.deadline?.takeIf { !party.disbanded && result == PollResult.Voting },
            party.disbanded,
        )
    }
}
