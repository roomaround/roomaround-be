// 참여자 권한으로 실행하는 파티 명령과 화면에 필요한 조회를 공개한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import java.util.UUID

interface Parties {
    fun create(
        owner: MemberId,
        capacity: Int,
    ): PartyId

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

    fun recommend(
        id: PartyId,
        actor: MemberId,
        themes: Collection<ThemeId>,
        previousRound: UUID? = null,
    ): Recommendation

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
        theme: ThemeId,
    )

    fun confirm(
        id: PartyId,
        actor: MemberId,
        details: BookingDetails,
    ): Booking

    fun reviewBooking(
        id: PartyId,
        actor: MemberId,
    ): Booking

    fun status(
        id: PartyId,
        actor: MemberId,
    ): PartyStatus
}

interface PartyChat {
    fun send(
        id: PartyId,
        actor: MemberId,
        body: String,
    )

    fun messages(
        id: PartyId,
        actor: MemberId,
    ): List<Message>
}

data class Message(
    val author: MemberId,
    val body: String,
)
