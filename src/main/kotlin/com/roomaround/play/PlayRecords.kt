// 본인이 직접 남기거나 파티 예약에서 가져온 비공개 플레이 기록을 관리한다.
package com.roomaround.play

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import java.util.UUID

data class Performance(
    val elapsedSeconds: Int?,
    val remainingSeconds: Int?,
    val hints: Int,
    val escaped: Boolean? = true,
) {
    init {
        require(hints >= 0 && listOfNotNull(elapsedSeconds, remainingSeconds).all { it >= 0 })
        require((escaped == false) == (elapsedSeconds == null && remainingSeconds == null))
    }

    internal fun resolve(duration: Int?): Performance {
        require(escaped != null)
        if (!escaped) return this
        val elapsed = elapsedSeconds ?: requireNotNull(duration) - requireNotNull(remainingSeconds)
        val remaining = remainingSeconds ?: requireNotNull(duration) - elapsed
        require(duration == null || elapsed.toLong() + remaining == duration.toLong())
        return copy(elapsedSeconds = elapsed, remainingSeconds = remaining)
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
        ref: BookingRef,
        performance: Performance,
    ): UUID

    fun recordManual(
        actor: MemberId,
        details: BookingDetails,
        performance: Performance,
    ): UUID

    fun hasPartyRecord(
        actor: MemberId,
        party: PartyId,
    ): Boolean

    fun list(actor: MemberId): List<PlayRecord>

    fun playedThemes(actor: MemberId): Set<ThemeId>
}
