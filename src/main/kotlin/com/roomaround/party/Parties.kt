// 참여자 권한으로 실행하는 파티 명령과 화면에 필요한 조회를 공개한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

interface Parties {
    fun create(
        owner: MemberId,
        capacity: Int,
        expectedAt: Instant,
    ): PartyId

    fun rescheduleInvalid(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        expectedAt: Instant,
    )

    fun recommend(
        id: PartyId,
        actor: MemberId,
        themes: Collection<ThemeId>,
        previousRound: UUID? = null,
    ): Recommendation

    fun selectOnly(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    )

    fun startVote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    )

    fun vote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): PollResult

    fun breakTie(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    )

    fun status(
        id: PartyId,
        actor: MemberId,
    ): PartyStatus
}

interface Bookings {
    fun confirm(
        id: PartyId,
        actor: MemberId,
        request: BookingRequest,
    ): Booking

    fun revise(
        id: PartyId,
        actor: MemberId,
        previous: BookingDetails,
        request: BookingRequest,
    ): Booking

    fun cancelBooking(
        id: PartyId,
        actor: MemberId,
        previous: BookingDetails,
    )

    fun confirmCompletion(
        id: PartyId,
        actor: MemberId,
    )

    fun reviewBooking(
        id: PartyId,
        actor: MemberId,
    ): Booking
}

interface Invitations {
    fun invite(
        id: PartyId,
        actor: MemberId,
        recipient: MemberId,
    ): Invitation

    fun answer(
        actor: MemberId,
        invitationId: UUID,
        reply: Reply,
    ): Invitation

    fun findForMember(
        actor: MemberId,
        ids: Set<UUID>,
    ): Map<UUID, Invitation>
}
