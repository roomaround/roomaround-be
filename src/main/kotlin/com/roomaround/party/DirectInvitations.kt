// 닉네임 검색, 지명 초대, 초대 목록·상세 조회 및 수락·거절 계약을 정의한다.
package com.roomaround.party

import com.roomaround.api.CursorPage
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import java.time.Instant
import java.util.UUID

enum class InvitationStatus {
    PENDING,
    ACCEPTED,
    DECLINED,
    EXPIRED,
}

enum class InvitationExpiresReason {
    FULL,
    STARTED,
    DISBANDED,
    EXPIRED,
    ALREADY_JOINED,
}

data class InvitationView(
    val id: UUID,
    val party: PartyId,
    val sender: MemberId,
    val recipient: MemberId,
    val status: InvitationStatus,
    val expiresReason: InvitationExpiresReason?,
    val partyName: String,
    val expectedAt: Instant?,
    val vacancies: Int,
)

class InvitationMissing : NoSuchElementException()

class InviteeMissing : NoSuchElementException()

class InvitationRecipientRequired : IllegalArgumentException()

class InvitationAccessDenied : IllegalArgumentException()

class InvitationAlreadyPending : IllegalStateException()

class PartyFull : IllegalStateException()

class AlreadyJoined : IllegalStateException()

class InvitationExpired : IllegalStateException()

class InvitationCursorInvalid : IllegalArgumentException()

interface DirectInvitations {
    fun findInvitee(
        partyId: PartyId,
        actor: MemberId,
        nickname: String,
    ): PublicMemberProfile

    fun invite(
        partyId: PartyId,
        actor: MemberId,
        recipient: MemberId,
    ): InvitationView

    fun listForParty(
        partyId: PartyId,
        actor: MemberId,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<InvitationView>

    fun get(
        invitationId: UUID,
        actor: MemberId,
    ): InvitationView

    fun reply(
        invitationId: UUID,
        actor: MemberId,
        reply: Reply,
    ): InvitationView
}
