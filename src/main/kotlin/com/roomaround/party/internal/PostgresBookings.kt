// 파티 잠금 안에서 예약과 개인별 종료 확인 명령을 실행한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingRef
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.PartyId
import com.roomaround.party.PollResult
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
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val poll = checkNotNull(polls.latest(id)?.let { polls.load(it, party.expectedAt) })
        check(poll.round.roundId == request.roundId)
        val result = poll.resultAt(parties.now())
        check(result is PollResult.Selected)
        polls.finish(poll.round, result)
        return bookings.confirm(party, result.themeId, request)
    }

    override fun revise(
        id: PartyId,
        actor: MemberId,
        revision: UUID,
        request: BookingRequest,
    ): Booking {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        val booking = checkNotNull(parties.booking(id))
        check(booking.revision == revision && polls.latest(id)?.roundId == request.roundId)
        bookings.cancel(id, revision)
        return bookings.confirm(party, booking.themeId, request)
    }

    override fun cancelBooking(
        id: PartyId,
        actor: MemberId,
        revision: UUID,
    ) {
        val party = parties.lock(id)
        party.requireOwner(actor)
        party.requireActive()
        bookings.cancel(id, revision)
    }

    override fun confirmCompletion(
        ref: BookingRef,
        actor: MemberId,
    ) {
        val (party, booking) = currentBooking(ref, actor)
        party.requireActive()
        bookings.complete(booking, actor)
    }

    override fun reviewBooking(
        ref: BookingRef,
        actor: MemberId,
    ): Booking {
        val (party, booking) = currentBooking(ref, actor)
        check(bookings.canReview(booking, actor, party.disbandedAt ?: parties.now()))
        return booking
    }

    private fun currentBooking(
        ref: BookingRef,
        actor: MemberId,
    ): Pair<com.roomaround.party.Party, Booking> {
        val party = parties.lock(ref.partyId)
        party.requireMember(actor)
        val booking = checkNotNull(parties.booking(ref.partyId))
        check(booking.revision == ref.revision)
        return party to booking
    }
}
