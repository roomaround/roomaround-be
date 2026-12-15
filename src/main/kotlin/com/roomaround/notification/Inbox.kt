// 초대 및 응답 알림을 수신자별로 조회하고 읽음 상태만 변경한다.
package com.roomaround.notification

import com.roomaround.member.MemberId
import com.roomaround.party.Invitation
import java.time.Instant
import java.util.UUID

data class Notice(
    val invitation: Invitation,
    val kind: String,
    val readAt: Instant?,
)

interface Inbox {
    fun list(actor: MemberId): List<Notice>

    fun read(
        actor: MemberId,
        invitationId: UUID,
    )
}
