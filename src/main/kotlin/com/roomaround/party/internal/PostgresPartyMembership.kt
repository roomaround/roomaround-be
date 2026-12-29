// 파티 행 잠금 안에서 참여자 이탈, 진행 중 투표 재평가, 해산 및 초대·위임 정리를 직렬화한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.OwnerActionRequired
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMembership
import com.roomaround.party.PartyMissing
import com.roomaround.party.PollResult
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

@Service
@Transactional
internal class PostgresPartyMembership(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
) : PartyMembership {
    override fun leave(
        partyId: PartyId,
        actor: MemberId,
    ) {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (party.disbanded) throw PartyConflict()
        if (actor == party.owner) throw OwnerActionRequired()
        db.update(
            "update participant set left_at=clock_timestamp() where party_id=? and member_id=? and left_at is null",
            partyId.value,
            actor.value,
        )
        db.update(
            """insert into booking_exclusion(party_id,revision,member_id)
               select b.party_id,b.revision,p.member_id
               from booking b
               join participant p on p.party_id=b.party_id and p.member_id=?
               where b.party_id=?
                 and b.duration_seconds is not null
                 and p.left_at < b.scheduled_at + b.duration_seconds * interval '1 second'
               on conflict do nothing""",
            actor.value,
            partyId.value,
        )
        db.update(
            """update ownership_transfer set status='CANCELLED',decided_at=clock_timestamp()
               where party_id=? and to_member_id=? and status='PENDING'""",
            partyId.value,
            actor.value,
        )
        reevaluatePoll(partyId, actor, party.expectedAt)
    }

    override fun disband(
        partyId: PartyId,
        actor: MemberId,
    ) {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        if (party.disbanded) throw PartyConflict()
        db.update(
            "update party set disbanded_at=clock_timestamp() where id=? and disbanded_at is null",
            partyId.value,
        )
        db.update(
            """update invitation set expired_at=clock_timestamp()
               where party_id=? and reply is null and expired_at is null""",
            partyId.value,
        )
        db.update(
            """update ownership_transfer set status='CANCELLED',decided_at=clock_timestamp()
               where party_id=? and status='PENDING'""",
            partyId.value,
        )
    }

    override fun leaveAllForWithdrawal(actor: MemberId) {
        val activeParties =
            db.query(
                """select p.id, p.owner_id
                   from party p
                   join participant m on m.party_id=p.id and m.member_id=?
                   where p.disbanded_at is null and m.left_at is null
                   order by p.id
                   for update of p""",
                { row, _ ->
                    PartyId(row.getObject("id", java.util.UUID::class.java)) to
                        MemberId(row.getObject("owner_id", java.util.UUID::class.java))
                },
                actor.value,
            )
        if (activeParties.any { (_, owner) -> owner == actor }) {
            throw OwnerActionRequired()
        }
        activeParties.forEach { (partyId, _) ->
            leave(partyId, actor)
        }
        db.update(
            """update invitation set expired_at=clock_timestamp()
               where recipient_id=? and reply is null and expired_at is null""",
            actor.value,
        )
        db.update(
            """update ownership_transfer set status='CANCELLED',decided_at=clock_timestamp()
               where to_member_id=? and status='PENDING'""",
            actor.value,
        )
    }

    private fun reevaluatePoll(
        partyId: PartyId,
        actor: MemberId,
        expectedAt: java.time.Instant?,
    ) {
        val round = polls.latest(partyId) ?: return
        val poll = polls.load(round, expectedAt) ?: return
        val now = parties.now()
        val current = poll.resultAt(now)
        if (current != PollResult.Voting) {
            polls.finish(round, current)
        } else {
            val excluded =
                db.update(
                    """update elector set excluded_at=clock_timestamp()
                       where round_id=? and member_id=? and excluded_at is null
                         and not exists (select 1 from ballot where round_id=? and member_id=?)""",
                    round.roundId,
                    actor.value,
                    round.roundId,
                    actor.value,
                )
            if (excluded > 0) {
                val updated = checkNotNull(polls.load(round, expectedAt))
                val next = updated.resultAt(now)
                if (next != PollResult.Voting) {
                    polls.finish(round, next)
                }
            }
        }
    }
}
