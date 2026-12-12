// 본인이 직접 남기거나 파티 예약에서 가져온 비공개 플레이 기록을 관리한다.
package com.roomaround.play

import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.PartyId
import java.util.UUID

data class Performance(
    val elapsedSeconds: Int,
    val remainingSeconds: Int,
    val hints: Int,
) {
    init {
        require(elapsedSeconds >= 0 && remainingSeconds >= 0 && hints >= 0)
    }
}

data class PlayRecord(
    val id: UUID,
    val party: PartyId?,
    val details: BookingDetails,
    val performance: Performance,
)

interface PlayRecords {
    fun record(
        actor: MemberId,
        party: PartyId,
        performance: Performance,
    ): UUID

    fun recordManual(
        actor: MemberId,
        details: BookingDetails,
        performance: Performance,
    ): UUID

    fun list(actor: MemberId): List<PlayRecord>
}
