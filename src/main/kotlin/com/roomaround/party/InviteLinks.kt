// 파티 초대 링크 발급, 게스트 미리보기 및 수락 확정 계약을 정의한다.
package com.roomaround.party

import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

enum class InvitePreviewAvailability {
    OPEN,
    FULL,
    STARTED,
    DISBANDED,
    EXPIRED,
    ALREADY_JOINED,
}

data class InviteLinkIssued(
    val id: UUID,
    val url: String,
    val expiresAt: Instant,
)

data class InviteLinkPreview(
    val name: String,
    val expectedAt: Instant,
    val vacancies: Int,
    val availability: InvitePreviewAvailability,
)

class InviteLinkMissing : NoSuchElementException()

class InviteLinkExpired : IllegalStateException()

interface InviteLinks {
    fun issue(
        partyId: PartyId,
        actor: MemberId,
    ): InviteLinkIssued

    fun preview(
        token: String,
        viewer: MemberId? = null,
        clientKey: String? = null,
    ): InviteLinkPreview

    fun accept(
        token: String,
        actor: MemberId,
    ): PartyId
}
