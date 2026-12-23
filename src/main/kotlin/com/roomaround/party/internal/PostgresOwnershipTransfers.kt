// 파티 행 잠금 안에서 방장 위임 요청의 생성, 조회, 응답과 철회를 직렬화해 저장한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.OwnerRequired
import com.roomaround.party.OwnershipTransfer
import com.roomaround.party.OwnershipTransferStatus
import com.roomaround.party.OwnershipTransfers
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.Reply
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

@Service
@Transactional
internal class PostgresOwnershipTransfers(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
) : OwnershipTransfers {
    override fun request(
        partyId: PartyId,
        actor: MemberId,
        target: MemberId,
    ): OwnershipTransfer {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        party.requireActive()
        require(target != party.owner)
        if (target !in party.members) throw PartyConflict()
        if (findPending(partyId) != null) throw PartyConflict()
        val transfer = OwnershipTransfer(UUID.randomUUID(), partyId, actor, target, OwnershipTransferStatus.PENDING)
        db.update(
            """insert into ownership_transfer(id,party_id,from_member_id,to_member_id,status)
               values (?,?,?,?,?)""",
            transfer.id,
            partyId.value,
            actor.value,
            target.value,
            transfer.status.name,
        )
        return transfer
    }

    @Transactional(readOnly = true)
    override fun current(
        partyId: PartyId,
        actor: MemberId,
    ): OwnershipTransfer {
        val isMember =
            db.queryForObject(
                "select exists(select 1 from participant where party_id=? and member_id=? and left_at is null)",
                Boolean::class.java,
                partyId.value,
                actor.value,
            ) == true
        if (!isMember) throw PartyMissing()
        val transfer = findPending(partyId) ?: throw PartyMissing()
        if (!transfer.visibleTo(actor)) throw PartyMissing()
        return transfer
    }

    override fun answer(
        partyId: PartyId,
        actor: MemberId,
        transferId: UUID,
        reply: Reply,
    ): OwnershipTransfer {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        party.requireActive()
        val transfer = findById(partyId, transferId) ?: throw PartyMissing()
        val updated = transfer.answeredBy(actor, reply)
        if (reply == Reply.ACCEPTED && (party.owner != transfer.fromMember || transfer.toMember !in party.members)) {
            throw PartyConflict()
        }
        val rows =
            db.update(
                """update ownership_transfer set status=?,decided_at=clock_timestamp()
                   where id=? and party_id=? and status='PENDING'""",
                updated.status.name,
                transferId,
                partyId.value,
            )
        if (rows != 1) throw PartyConflict()
        if (reply == Reply.ACCEPTED) {
            db.update("update party set owner_id=? where id=?", transfer.toMember.value, partyId.value)
        }
        return updated
    }

    override fun cancel(
        partyId: PartyId,
        actor: MemberId,
        transferId: UUID,
    ) {
        val party = parties.lock(partyId)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        party.requireActive()
        val transfer = findById(partyId, transferId) ?: throw PartyMissing()
        val updated = transfer.cancelledBy(actor)
        val rows =
            db.update(
                """update ownership_transfer set status=?,decided_at=clock_timestamp()
                   where id=? and party_id=? and status='PENDING'""",
                updated.status.name,
                transferId,
                partyId.value,
            )
        if (rows != 1) throw PartyConflict()
    }

    private fun findPending(partyId: PartyId): OwnershipTransfer? =
        db
            .query(
                """select id,party_id,from_member_id,to_member_id,status
                   from ownership_transfer where party_id=? and status='PENDING'""",
                ::mapRow,
                partyId.value,
            ).singleOrNull()

    private fun findById(
        partyId: PartyId,
        transferId: UUID,
    ): OwnershipTransfer? =
        db
            .query(
                """select id,party_id,from_member_id,to_member_id,status
                   from ownership_transfer where id=? and party_id=?""",
                ::mapRow,
                transferId,
                partyId.value,
            ).singleOrNull()

    private fun mapRow(
        row: ResultSet,
        @Suppress("UNUSED_PARAMETER") index: Int,
    ): OwnershipTransfer =
        OwnershipTransfer(
            id = row.uuid("id"),
            party = PartyId(row.uuid("party_id")),
            fromMember = MemberId(row.uuid("from_member_id")),
            toMember = MemberId(row.uuid("to_member_id")),
            status = OwnershipTransferStatus.valueOf(row.getString("status")),
        )
}
