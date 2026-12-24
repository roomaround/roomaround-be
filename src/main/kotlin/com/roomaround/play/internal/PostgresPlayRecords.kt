// 확정된 예약 정보 또는 직접 입력한 매장과 일정을 기록 작성자에게만 제공한다.
package com.roomaround.play.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRef
import com.roomaround.party.Bookings
import com.roomaround.party.PartyId
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import com.roomaround.play.PlayRecords
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.util.UUID

@Service
@Transactional
internal class PostgresPlayRecords(
    private val db: JdbcTemplate,
    private val bookings: Bookings,
) : PlayRecords {
    override fun record(
        actor: MemberId,
        ref: BookingRef,
        performance: Performance,
    ): UUID = save(actor, ref.partyId, bookings.reviewBooking(ref, actor).details, performance)

    override fun recordManual(
        actor: MemberId,
        details: BookingDetails,
        performance: Performance,
    ): UUID {
        val now = checkNotNull(db.queryForObject("select clock_timestamp()", Timestamp::class.java)).toInstant()
        require(details.scheduledAt <= now)
        return save(actor, null, details, performance)
    }

    private fun save(
        actor: MemberId,
        party: PartyId?,
        details: BookingDetails,
        performance: Performance,
    ): UUID {
        val result = performance.resolve(details.durationSeconds)
        val id = UUID.randomUUID()
        db.update(
            """insert into play_record(id,member_id,party_id,venue_name,played_at,headcount,
               elapsed_seconds,remaining_seconds,hints,escaped,duration_seconds) values (?,?,?,?,?,?,?,?,?,?,?)""",
            id,
            actor.value,
            party?.value,
            details.venueName,
            Timestamp.from(details.scheduledAt),
            details.headcount,
            result.elapsedSeconds,
            result.remainingSeconds,
            result.hints,
            result.escaped,
            details.durationSeconds,
        )
        return id
    }

    @Transactional(readOnly = true)
    override fun hasPartyRecord(
        actor: MemberId,
        party: PartyId,
    ): Boolean =
        db.queryForObject(
            "select exists(select 1 from play_record where member_id=? and party_id=?)",
            Boolean::class.java,
            actor.value,
            party.value,
        ) == true

    override fun list(actor: MemberId): List<PlayRecord> =
        db.query(
            "select * from play_record where member_id=? order by played_at desc,id",
            { row, _ ->
                val details =
                    BookingDetails(
                        row.getString("venue_name"),
                        row.getTimestamp("played_at").toInstant(),
                        row.getObject("headcount", Int::class.javaObjectType),
                        row.getObject("duration_seconds", Int::class.javaObjectType),
                    )
                val performance =
                    Performance(
                        row.getObject("elapsed_seconds", Int::class.javaObjectType),
                        row.getObject("remaining_seconds", Int::class.javaObjectType),
                        row.getInt("hints"),
                        row.getObject("escaped", Boolean::class.javaObjectType),
                    )
                PlayRecord(
                    row.getObject("id", UUID::class.java),
                    row.getObject("party_id", UUID::class.java)?.let(::PartyId),
                    details,
                    performance,
                )
            },
            actor.value,
        )

    @Transactional(readOnly = true)
    override fun playedThemes(actor: MemberId): Set<ThemeId> =
        db
            .queryForList(
                """select distinct s.theme_id from selection s
                   join play_record r on r.party_id=s.party_id
                   where r.member_id=?
                   union
                   select distinct s.theme_id from selection s
                   join party pt on pt.id=s.party_id
                   join booking b on b.party_id=s.party_id
                   join participant p on p.party_id=s.party_id
                   where p.member_id=? and (
                     exists (select 1 from play_completion c where c.party_id=s.party_id and c.member_id=p.member_id)
                     or (b.duration_seconds is not null
                         and b.scheduled_at + b.duration_seconds * interval '1 second' <= clock_timestamp()
                         and (p.left_at is null
                              or p.left_at >= b.scheduled_at + b.duration_seconds * interval '1 second')
                         and not exists (
                              select 1 from booking_exclusion e
                              where e.party_id=s.party_id
                                and e.revision=b.revision
                                and e.member_id=p.member_id)
                         and (pt.disbanded_at is null
                              or pt.disbanded_at >= b.scheduled_at + b.duration_seconds * interval '1 second')))""",
                UUID::class.java,
                actor.value,
                actor.value,
            ).map { ThemeId(checkNotNull(it)) }
            .toSet()
}
