// 예약 확정 시 테마 시간을 고정하고 참여자별 후기 자격을 판정한다.
package com.roomaround.party.internal

import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingHeadcountMismatch
import com.roomaround.party.BookingRequest
import com.roomaround.party.BookingRequestReused
import com.roomaround.party.InvalidBookingHeadcount
import com.roomaround.party.InvalidBookingVenue
import com.roomaround.party.Party
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.StaleBooking
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Component
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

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
        val theme = validateRequest(themeId, request)
        val scheduled = request.scheduledAt.truncatedTo(ChronoUnit.MICROS)
        val existing = parties.booking(party.id)
        if (existing != null) {
            return matchExisting(existing, request, scheduled)
        }
        if (!request.mismatchConfirmed && request.headcount != party.members.size) {
            throw BookingHeadcountMismatch()
        }
        claimRequest(party.id, request.requestId)
        return insertBooking(party, theme, scheduled, request)
    }

    fun revise(
        party: Party,
        existing: Booking,
        request: BookingRequest,
    ): Booking {
        val theme = validateRequest(existing.themeId, request)
        val failure =
            when {
                parties.now() >= existing.details.scheduledAt -> PartyConflict()
                !request.mismatchConfirmed && request.headcount != party.members.size -> BookingHeadcountMismatch()
                else -> null
            }
        if (failure != null) throw failure
        claimRequest(party.id, request.requestId)
        deleteBooking(party.id, existing.revision)
        val scheduled = request.scheduledAt.truncatedTo(ChronoUnit.MICROS)
        return insertBooking(party, theme, scheduled, request)
    }

    fun cancel(
        id: PartyId,
        revision: UUID,
    ) {
        val booking = parties.booking(id)
        val failure =
            when {
                booking == null || booking.revision != revision -> StaleBooking()
                parties.now() >= booking.details.scheduledAt -> PartyConflict()
                else -> null
            }
        if (failure != null) throw failure
        deleteBooking(id, revision)
    }

    fun complete(
        booking: Booking,
        actor: MemberId,
    ) {
        val details = booking.details
        if (details.endsAt != null || parties.now() <= details.scheduledAt) throw PartyConflict()
        db.update(
            "insert into play_completion(party_id,member_id) values (?,?) on conflict do nothing",
            booking.partyId.value,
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

    private fun validateRequest(
        themeId: ThemeId,
        request: BookingRequest,
    ): Theme {
        val theme = catalog.theme(themeId)
        val failure =
            when {
                request.headcount <= 0 -> InvalidBookingHeadcount()
                theme == null -> PartyConflict()
                theme.venueId != request.venueId -> InvalidBookingVenue()
                else -> null
            }
        if (failure != null) throw failure
        return checkNotNull(theme)
    }

    private fun matchExisting(
        existing: Booking,
        request: BookingRequest,
        scheduled: Instant,
    ): Booking {
        if (existing.revision != request.requestId) throw PartyConflict()
        if (existing.details.headcount != request.headcount || existing.details.scheduledAt != scheduled) {
            throw BookingRequestReused()
        }
        return existing
    }

    private fun claimRequest(
        partyId: PartyId,
        requestId: UUID,
    ) {
        val claimed =
            db.update(
                "insert into booking_request(party_id,revision) values (?,?) on conflict do nothing",
                partyId.value,
                requestId,
            )
        if (claimed != 1) throw BookingRequestReused()
    }

    private fun deleteBooking(
        id: PartyId,
        revision: UUID,
    ) {
        if (db.update("delete from booking where party_id=? and revision=?", id.value, revision) != 1) {
            throw StaleBooking()
        }
    }

    private fun insertBooking(
        party: Party,
        theme: Theme,
        scheduled: Instant,
        request: BookingRequest,
    ): Booking {
        val venue = catalog.venueFor(theme.id) ?: throw PartyConflict()
        db.update(
            """insert into booking(party_id,confirmed_by,venue_name,scheduled_at,headcount,duration_seconds,revision)
               values (?,?,?,?,?,?,?)""",
            party.id.value,
            party.owner.value,
            venue.name,
            Timestamp.from(scheduled),
            request.headcount,
            theme.durationSeconds,
            request.requestId,
        )
        return checkNotNull(parties.booking(party.id))
    }
}
