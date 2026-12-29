// 초대, 응답과 투표 시작 알림을 수신자별로 조회하고 읽음 상태만 변경한다.
package com.roomaround.notification

import com.roomaround.member.MemberId
import com.roomaround.party.Invitation
import com.roomaround.party.PartyId
import java.time.Instant
import java.util.UUID

data class Notice(
    val invitation: Invitation?,
    val roundId: UUID?,
    val party: PartyId,
    val createdAt: Instant,
    val kind: String,
    val readAt: Instant?,
)

data class NotificationEntry(
    val id: UUID,
    val kind: String,
    val partyId: UUID,
    val invitationId: UUID?,
    val roundId: UUID?,
    val createdAt: Instant,
    val readAt: Instant?,
)

data class NotificationCursorKey(
    val createdAt: Instant,
    val id: UUID,
)

interface Inbox {
    fun list(actor: MemberId): List<Notice>

    fun listPage(
        actor: MemberId,
        unreadOnly: Boolean,
        after: NotificationCursorKey?,
        limit: Int,
    ): List<NotificationEntry>

    fun unreadCount(actor: MemberId): Long

    fun read(
        actor: MemberId,
        sourceId: UUID,
    )

    fun markRead(
        actor: MemberId,
        notificationId: UUID,
    ): Boolean

    fun readAll(actor: MemberId)

    fun deleteAllForRecipient(member: MemberId)
}
