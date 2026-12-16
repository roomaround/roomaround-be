// 파티 잠금 안에서 예약과 개인별 종료 확인 명령을 실행한다.
package com.roomaround.party.internal

import com.roomaround.member.MemberId
import com.roomaround.party.Booking
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.PartyId
import com.roomaround.party.PollResult
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional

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
        previous: BookingDetails,
        request: BookingRequest,
    ): Booking {
        val party = parties.lock(id)
        party.requireOwner(actor)
        val booking = checkNotNull(parties.booking(id))
        check(booking.details == previous && polls.latest(id)?.roundId == request.roundId)
        bookings.cancel(id, previous)
        return bookings.confirm(party, booking.themeId, request)
    }

    override fun cancelBooking(
        id: PartyId,
        actor: MemberId,
        previous: BookingDetails,
    ) {
        parties.lock(id).requireOwner(actor)
        bookings.cancel(id, previous)
    }

    override fun confirmCompletion(
        id: PartyId,
        actor: MemberId,
    ) {
        parties.lock(id).requireMember(actor)
        bookings.complete(id, actor)
    }

    override fun reviewBooking(
        id: PartyId,
        actor: MemberId,
    ): Booking {
        parties.lock(id).requireMember(actor)
        val booking = checkNotNull(parties.booking(id))
        check(bookings.canReview(booking, actor, parties.now()))
        return booking
    }
}
