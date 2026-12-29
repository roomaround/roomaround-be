// 확정된 예약 정보 또는 직접 입력한 매장과 일정을 기록 작성자에게만 제공한다.
package com.roomaround.play.internal

import com.roomaround.catalog.Catalog
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRef
import com.roomaround.party.Bookings
import com.roomaround.party.PartyId
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import com.roomaround.play.PlayRecords
import com.roomaround.play.PlaySummary
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional
internal class PostgresPlayRecords(
    private val db: JdbcTemplate,
    private val bookings: Bookings,
    private val catalog: Catalog,
    private val store: PlayRecordStore,
) : PlayRecords {
    override fun record(
        actor: MemberId,
        ref: BookingRef,
        performance: Performance,
    ): UUID {
        val booking = bookings.reviewBooking(ref, actor)
        val themeName = catalog.theme(booking.themeId)?.name ?: booking.details.venueName
        val id = UUID.randomUUID()
        store.insert(
            NewPlayRecordRow(
                id = id,
                actor = actor,
                party = ref.partyId,
                themeId = booking.themeId,
                themeName = themeName,
                details = booking.details,
                performance = performance.resolve(booking.details.durationSeconds),
                requestId = null,
            ),
        )
        return id
    }

    override fun recordManual(
        actor: MemberId,
        details: BookingDetails,
        performance: Performance,
    ): UUID {
        require(details.scheduledAt <= store.now())
        val id = UUID.randomUUID()
        store.insert(
            NewPlayRecordRow(
                id = id,
                actor = actor,
                party = null,
                themeId = null,
                themeName = null,
                details = details,
                performance = performance.resolve(details.durationSeconds),
                requestId = null,
            ),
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

    @Transactional(readOnly = true)
    override fun list(actor: MemberId): List<PlayRecord> = store.fetchPage(actor, null, null, Int.MAX_VALUE)

    @Transactional(readOnly = true)
    override fun summary(actor: MemberId): PlaySummary =
        checkNotNull(
            db.queryForObject(
                """select count(*) as plays,
                          count(*) filter (where escaped = true) as escaped
                   from play_record
                   where member_id=?""",
                { row, _ ->
                    PlaySummary(
                        plays = row.getLong("plays"),
                        escaped = row.getLong("escaped"),
                    )
                },
                actor.value,
            ),
        )

    @Transactional(readOnly = true)
    override fun playedThemes(actor: MemberId): Set<ThemeId> =
        db
            .queryForList(
                """select distinct s.theme_id from selection s
                   join play_record r on r.party_id=s.party_id
                   where r.member_id=?
                   union
                   select distinct r.theme_id from play_record r
                   where r.member_id=? and r.theme_id is not null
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
                actor.value,
            ).map { ThemeId(checkNotNull(it)) }
            .toSet()

    override fun deleteAllForMember(member: MemberId) {
        db.update("delete from play_record where member_id=?", member.value)
        db.update("delete from play_completion where member_id=?", member.value)
    }
}
