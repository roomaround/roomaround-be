// 파티 잠금 안에서 예약과 개인별 종료 확인 명령을 실행한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingRef
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.OwnerRequired
import com.roomaround.party.Party
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PollResult
import com.roomaround.party.StaleBooking
import com.roomaround.party.StaleRound
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional
internal class PostgresBookings(
    private val parties: PartyStore,
    private val polls: PollStore,
    private val bookings: BookingStore,
) : Bookings {
    override fun confirm(
        id: PartyId,
        actor: MemberId,
        request: BookingRequest,
    ): Booking {
        val party = owner(id, actor)
        val latest = polls.latest(id) ?: throw PartyConflict()
        if (latest.roundId != request.roundId) throw StaleRound()
        val poll = polls.load(latest, party.expectedAt) ?: throw PartyConflict()
        val result = poll.resultAt(parties.now())
        if (result !is PollResult.Selected) throw PartyConflict()
        polls.finish(poll.round, result)
        return bookings.confirm(party, result.themeId, request)
    }

    override fun revise(
        id: PartyId,
        actor: MemberId,
        revision: UUID,
        request: BookingRequest,
    ): Booking {
        val party = owner(id, actor)
        val booking = parties.booking(id) ?: throw StaleBooking()
        if (booking.revision != revision) throw StaleBooking()
        if (polls.latest(id)?.roundId != request.roundId) throw StaleRound()
        return bookings.revise(party, booking, request)
    }

    override fun cancelBooking(
        id: PartyId,
        actor: MemberId,
        revision: UUID,
    ) {
        owner(id, actor)
        bookings.cancel(id, revision)
    }

    override fun confirmCompletion(
        ref: BookingRef,
        actor: MemberId,
    ) {
        val party = parties.lock(ref.partyId)
        if (actor !in party.members) throw PartyMissing()
        party.requireActive()
        val booking = parties.booking(ref.partyId) ?: throw StaleBooking()
        if (booking.revision != ref.revision) throw StaleBooking()
        bookings.complete(booking, actor)
    }

    override fun reviewBooking(
        ref: BookingRef,
        actor: MemberId,
    ): Booking {
        val (party, booking) = currentBooking(ref, actor)
        if (!bookings.canReview(booking, actor, party.disbandedAt ?: parties.now())) throw PartyConflict()
        return booking
    }

    private fun owner(
        id: PartyId,
        actor: MemberId,
    ): Party {
        val party = parties.lock(id)
        if (actor !in party.members) throw PartyMissing()
        if (actor != party.owner) throw OwnerRequired()
        party.requireActive()
        return party
    }

    private fun currentBooking(
        ref: BookingRef,
        actor: MemberId,
    ): Pair<Party, Booking> {
        val party = parties.lock(ref.partyId)
        party.requireMember(actor)
        val booking = parties.booking(ref.partyId) ?: throw StaleBooking()
        if (booking.revision != ref.revision) throw StaleBooking()
        return party to booking
    }
}
