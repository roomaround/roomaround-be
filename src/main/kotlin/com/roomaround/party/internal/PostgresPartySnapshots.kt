// 참여 중인 파티마다 최신 유효 회차와 현재 예약을 읽고 쓰기 없이 투표 결과를 계산한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.PartyId
import com.roomaround.party.PartySnapshot
import com.roomaround.party.PartySnapshots
import com.roomaround.party.PartyStatus
import com.roomaround.party.PollClosure
import com.roomaround.party.PollResult
import com.roomaround.party.Recommendation
import com.roomaround.party.ThemePoll
import com.roomaround.party.VoteProgress
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Repository
import java.sql.ResultSet
import java.time.Instant
import java.util.UUID

@Repository
internal class PostgresPartySnapshots(
    private val db: JdbcTemplate,
) : PartySnapshots {
    override fun participating(
        actor: MemberId,
        id: PartyId?,
    ): List<PartySnapshot> =
        db.query(
            """select p.*, statement_timestamp() as as_of, r.id as round_id,
                      v.started_at,v.status,v.selected_theme_id,
                      b.revision,b.scheduled_at,b.duration_seconds,b.venue_name,b.headcount,s.theme_id,
                      c.member_id is not null as completed,
                      array(select member_id from participant where party_id=p.id and left_at is null
                            order by member_id=p.owner_id desc,member_id) as members,
                      array(select theme_id from candidate where round_id=r.id order by position,theme_id) as themes,
                      array(select member_id from elector where round_id=r.id and excluded_at is null) as eligible,
                      array(select member_id from ballot where round_id=r.id order by member_id) as voters,
                      array(select theme_id from ballot where round_id=r.id order by member_id) as votes
               from participant me join party p on p.id=me.party_id
               left join lateral (select id from recommendation where party_id=p.id and not invalidated
                                  order by revision desc limit 1) r on true
               left join poll v on v.round_id=r.id
               left join selection s on s.party_id=p.id
               left join booking b on b.party_id=p.id
               left join play_completion c on c.party_id=p.id and c.member_id=me.member_id
               where me.member_id=? and me.left_at is null and (?::uuid is null or p.id=?)""",
            { row, _ -> SnapshotRow(row, actor).snapshot() },
            actor.value,
            id?.value,
            id?.value,
        )
}

private class SnapshotRow(
    private val row: ResultSet,
    private val actor: MemberId,
) {
    private val id = PartyId(row.uuid("id"))
    private val owner = MemberId(row.uuid("owner_id"))
    private val members = ids("members").map(::MemberId)
    private val now = row.getTimestamp("as_of").toInstant()
    private val expected = row.getTimestamp("expected_at")?.toInstant()
    private val disbandedAt = row.getTimestamp("disbanded_at")?.toInstant()
    private val disbanded = disbandedAt != null
    private val asOf = disbandedAt ?: now
    private val capacity = row.getInt("capacity")
    private val eligible = ids("eligible").map(::MemberId).toSet()
    private val votes = ids("voters").map(::MemberId).zip(ids("votes").map(::ThemeId)).toMap()
    private val round =
        row.getObject("round_id", UUID::class.java)?.let { Recommendation(it, ids("themes").map(::ThemeId)) }
    private val poll = row.getTimestamp("started_at")?.let { poll(it.toInstant()) }
    private val result = poll?.resultAt(asOf)
    private val booking = row.getObject("revision", UUID::class.java)?.let { booking(it) }
    private val details = booking?.details
    private val played = details?.endsAt?.let { asOf >= it } == true
    private val started = details != null && details.endsAt == null && asOf > details.scheduledAt

    private fun ids(key: String) = (row.getArray(key).array as Array<*>).map { it as UUID }

    private fun poll(startedAt: Instant): ThemePoll {
        val selected = row.getObject("selected_theme_id", UUID::class.java)?.let(::ThemeId)
        return ThemePoll(
            checkNotNull(round),
            eligible,
            startedAt,
            votes,
            PollClosure(row.getString("status") != "VOTING", selected),
            expected,
        )
    }

    private fun booking(revision: UUID): Booking {
        val data =
            BookingDetails(
                row.getString("venue_name"),
                row.getTimestamp("scheduled_at").toInstant(),
                row.getObject("headcount", Int::class.javaObjectType),
                row.getObject("duration_seconds", Int::class.javaObjectType),
            )
        return Booking(id, ThemeId(row.uuid("theme_id")), data, revision)
    }

    private fun status() =
        PartyStatus(
            members.size,
            members.size == capacity,
            round,
            result,
            !disbanded && poll?.needsVote(actor, now) == true,
            booking,
            played || (started && row.getBoolean("completed")),
            played,
            expected,
            !disbanded &&
                owner == actor &&
                (result == PollResult.Invalid || (poll == null && expected != null && expected <= now)),
            poll?.deadline?.takeIf { !disbanded && result == PollResult.Voting },
            disbanded,
        )

    fun snapshot() =
        PartySnapshot(
            id,
            row.getString("name"),
            row.getString("intro"),
            row.criteria(),
            capacity,
            owner,
            members,
            row.getTimestamp("created_at").toInstant(),
            status(),
            VoteProgress(votes.size, eligible.size).takeIf { eligible.isNotEmpty() },
            !disbanded && started && !row.getBoolean("completed"),
        )
}
