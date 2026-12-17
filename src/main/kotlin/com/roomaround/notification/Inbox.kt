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

interface Inbox {
    fun list(actor: MemberId): List<Notice>

    fun read(
        actor: MemberId,
        sourceId: UUID,
    )

    fun readAll(actor: MemberId)
}
