// 예약 확정 시 테마 시간을 고정하고 참여자별 후기 자격을 판정한다.
package com.roomaround.party.internal

import com.roomaround.catalog.Catalog
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRequest
import com.roomaround.party.Party
import com.roomaround.party.PartyId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit

@Component
internal class BookingStore(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val catalog: Catalog,
) {
    fun confirm(
        party: Party,
        themeId: ThemeId,
        request: BookingRequest,
    ): Booking {
        val theme = checkNotNull(catalog.theme(themeId))
        require(theme.venueId == request.venueId && request.headcount > 0)
        val scheduled = request.scheduledAt.truncatedTo(ChronoUnit.MICROS)
        val existing = parties.booking(party.id)
        if (existing != null) {
            check(existing.details.headcount == request.headcount && existing.details.scheduledAt == scheduled)
            return existing
        }
        require(request.mismatchConfirmed || request.headcount == party.members.size)
        val venue = checkNotNull(catalog.venueFor(themeId))
        db.update(
            """insert into booking(party_id,confirmed_by,venue_name,scheduled_at,headcount,duration_seconds)
               values (?,?,?,?,?,?)""",
            party.id.value,
            party.owner.value,
            venue.name,
            Timestamp.from(scheduled),
            request.headcount,
            theme.durationSeconds,
        )
        return checkNotNull(parties.booking(party.id))
    }

    fun cancel(
        id: PartyId,
        previous: BookingDetails,
    ) {
        val booking = parties.booking(id) ?: return
        check(booking.details == previous && parties.now() < booking.details.scheduledAt)
        db.update("delete from booking where party_id=?", id.value)
    }

    fun complete(
        id: PartyId,
        actor: MemberId,
    ) {
        val details = checkNotNull(parties.booking(id)).details
        check(details.endsAt == null && parties.now() > details.scheduledAt)
        db.update(
            "insert into play_completion(party_id,member_id) values (?,?) on conflict do nothing",
            id.value,
            actor.value,
        )
    }

    fun canReview(
        booking: Booking,
        actor: MemberId,
        now: Instant,
    ): Boolean {
        booking.details.endsAt?.let { return now >= it }
        return now > booking.details.scheduledAt &&
            db.queryForObject(
                "select exists(select 1 from play_completion where party_id=? and member_id=?)",
                Boolean::class.java,
                booking.partyId.value,
                actor.value,
            ) == true
    }
}
