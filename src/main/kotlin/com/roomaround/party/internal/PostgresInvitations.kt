// 초대 응답과 참여 처리를 묶고 발신자와 수신자에게만 초대 상태를 제공한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.Invitation
import com.roomaround.party.Invitations
import com.roomaround.party.PartyConflict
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
internal class PostgresInvitations(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val events: ApplicationEventPublisher,
) : Invitations {
    override fun invite(
        id: PartyId,
        actor: MemberId,
        recipient: MemberId,
    ): Invitation {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        party.requireUpcoming(parties.now())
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
            if (party.disbanded || parties.invitationExpired(party.id, invitationId)) throw PartyConflict()
            if (reply == Reply.ACCEPTED) {
                party.requireUpcoming(parties.now())
                party.requireVacancy(actor)
                db.update(
                    """insert into participant(party_id,member_id,left_at) values (?,?,null)
                       on conflict (party_id,member_id) do update set left_at=null""",
                    id,
                    actor.value,
                )
            }
            db.update("update invitation set reply=? where id=?", reply.name, invitationId)
            events.publishEvent(answer)
        }
        return answer
    }

    @Transactional(readOnly = true)
    override fun findForMember(
        actor: MemberId,
        ids: Set<UUID>,
    ): Map<UUID, Invitation> =
        db
            .query(
                """select i.*,p.owner_id from invitation i join party p on p.id=i.party_id
               where i.id=any(?) and (i.recipient_id=? or p.owner_id=?)""",
                { row, _ ->
                    Invitation(
                        row.uuid("id"),
                        PartyId(row.uuid("party_id")),
                        MemberId(row.uuid("owner_id")),
                        MemberId(row.uuid("recipient_id")),
                        row.getString("reply")?.let(Reply::valueOf),
                    )
                },
                ids.toTypedArray(),
                actor.value,
                actor.value,
            ).associateBy { it.id }
}
