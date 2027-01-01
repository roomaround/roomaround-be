// 생성 키를 원본 입력과 묶고 파티 잠금 안에서 조건과 회차를 함께 갱신한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.CandidateConfirmationRequired
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConditions
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyCriteria
import com.roomaround.party.PartyFilters
import com.roomaround.party.PartyId
import com.roomaround.party.PartyManagement
import com.roomaround.party.PartyMissing
import com.roomaround.party.PollResult
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import tools.jackson.module.kotlin.jacksonObjectMapper
import java.sql.ResultSet
import java.sql.Timestamp
import java.util.UUID

internal fun ResultSet.criteria(): PartyCriteria {
    fun values(key: String) = (getArray(key).array as Array<*>).map { it as String }
    return PartyCriteria(values("regions"), values("genres"), values("difficulties"))
}

@Service
@Transactional
internal class PostgresPartyManagement(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
) : PartyManagement {
    private val json = jacksonObjectMapper()

    override fun create(
        owner: MemberId,
        requestId: UUID,
        input: PartyConditions,
        filters: PartyFilters,
    ): PartyId {
        val conditions = input.normalized()
        val original = json.writeValueAsString(conditions)
        val id = UUID.randomUUID()
        val inserted =
            db.update(
                """insert into party_creation(creator_id,request_id,party_id,original_input)
                   values (?,?,?,?::jsonb) on conflict (creator_id,request_id) do nothing""",
                owner.value,
                requestId,
                id,
                original,
            )
        if (inserted == 0) {
            val existing =
                db.queryForList(
                    """select party_id from party_creation
                       where creator_id=? and request_id=? and original_input=?::jsonb""",
                    UUID::class.java,
                    owner.value,
                    requestId,
                    original,
                )
            val replay = PartyId(existing.singleOrNull() ?: throw PartyConflict())
            // HTTP 응답을 구성할 때까지 다른 파티 쓰기를 막는다.
            parties.lock(replay)
            return replay
        }
        conditions.validate(filters, parties.now(), 1)
        db.update("insert into party(id,owner_id,capacity) values (?,?,?)", id, owner.value, conditions.capacity)
        db.update("insert into participant(party_id,member_id) values (?,?)", id, owner.value)
        save(PartyId(id), conditions)
        return PartyId(id)
    }

    override fun edit(
        id: PartyId,
        actor: MemberId,
        input: PartyConditions,
        filters: PartyFilters,
        confirmedRound: UUID?,
    ) {
        val party = parties.lock(id)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        party.requireActive()
        val existing =
            db
                .query(
                    "select * from party where id=?",
                    { row, _ -> row.getInt("capacity") to row.criteria() },
                    id.value,
                ).single()
        val conditions = input.normalized()
        val now = parties.now()
        conditions.validate(filters, now, party.members.size, existing.first)
        val changed =
            existing.first != conditions.capacity ||
                party.expectedAt != conditions.expectedAt ||
                existing.second != conditions.criteria
        if (changed) invalidate(id, party.expectedAt, confirmedRound)
        save(id, conditions)
    }

    private fun invalidate(
        id: PartyId,
        expectedAt: java.time.Instant?,
        confirmed: UUID?,
    ) {
        val round = polls.latest(id) ?: return
        val result = polls.load(round, expectedAt)?.resultAt(parties.now())
        if (result == PollResult.Voting || result is PollResult.Tie || parties.booking(id) != null) {
            throw PartyConflict()
        }
        if (confirmed != round.roundId) throw CandidateConfirmationRequired(round.roundId)
        if (result != null) polls.finish(round, result)
        db.update("delete from selection where party_id=?", id.value)
        db.update("update recommendation set invalidated=true where party_id=?", id.value)
    }

    private fun save(
        id: PartyId,
        conditions: PartyConditions,
    ) {
        db.update(
            """update party set name=?,intro=?,capacity=?,expected_at=?,regions=?,genres=?,difficulties=? where id=?""",
            conditions.name,
            conditions.intro,
            conditions.capacity,
            Timestamp.from(conditions.expectedAt),
            conditions.criteria.regions.toTypedArray(),
            conditions.criteria.genres.toTypedArray(),
            conditions.criteria.difficulties.toTypedArray(),
            id.value,
        )
    }
}
