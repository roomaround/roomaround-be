// 본인이 직접 남기거나 파티 예약에서 가져온 비공개 플레이 기록을 관리한다.
package com.roomaround.play

import com.roomaround.api.CursorPage
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingDetails
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import java.time.Instant
import java.util.UUID

data class Performance(
    val elapsedSeconds: Int?,
    val remainingSeconds: Int?,
    val hints: Int,
    val escaped: Boolean? = true,
) {
    init {
        if (hints < 0 || listOfNotNull(elapsedSeconds, remainingSeconds).any { it < 0 }) {
            throw InvalidPerformance()
        }
        if ((escaped == false) != (elapsedSeconds == null && remainingSeconds == null)) {
            throw InvalidPerformance()
        }
    }

    internal fun resolve(duration: Int?): Performance {
        val succeeded = escaped ?: throw InvalidPerformance()
        if (!succeeded) return this
        val resolvedElapsed = elapsedSeconds ?: complement(duration, remainingSeconds)
        val resolvedRemaining = remainingSeconds ?: complement(duration, resolvedElapsed)
        if (duration != null && resolvedElapsed.toLong() + resolvedRemaining.toLong() != duration.toLong()) {
            throw InvalidPerformance()
        }
        return copy(elapsedSeconds = resolvedElapsed, remainingSeconds = resolvedRemaining)
    }

    private fun complement(
        duration: Int?,
        known: Int?,
    ): Int {
        val diff =
            if (duration == null || known == null) {
                -1L
            } else {
                duration.toLong() - known.toLong()
            }
        if (diff < 0L || diff > Int.MAX_VALUE) throw InvalidPerformance()
        return diff.toInt()
    }
}

data class ManualRecordDetails(
    val themeId: ThemeId?,
    val themeName: String,
    val venueName: String,
    val playedAt: Instant,
    val headcount: Int?,
    val durationSeconds: Int?,
) {
    init {
        require(themeName.isNotBlank() && themeName.length <= MAX_NAME_LENGTH)
        require(venueName.isNotBlank() && venueName.length <= MAX_NAME_LENGTH)
        require(headcount == null || headcount > 0)
        require(durationSeconds == null || durationSeconds > 0)
    }

    private companion object {
        const val MAX_NAME_LENGTH = 100
    }
}

data class ManualRecordCommand(
    val details: ManualRecordDetails,
    val performance: Performance,
    val requestId: UUID,
    val duplicateConfirmed: Boolean = false,
)

data class RecordEditCommand(
    val performance: Performance,
    val manualDetails: ManualRecordDetails? = null,
    val duplicateConfirmed: Boolean = false,
)

data class PlaySummary(
    val plays: Long,
    val escaped: Long,
)

data class PlayRecord(
    val id: UUID,
    val party: PartyId?,
    val details: BookingDetails,
    val performance: Performance,
    val themeId: ThemeId? = null,
    val themeName: String = "",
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

    fun summary(actor: MemberId): PlaySummary

    fun playedThemes(actor: MemberId): Set<ThemeId>

    fun deleteAllForMember(member: MemberId)
}

interface PlayRecordManagement {
    fun recordParty(
        actor: MemberId,
        ref: BookingRef,
        requestId: UUID,
        performance: Performance,
    ): PlayRecord

    fun recordManual(
        actor: MemberId,
        command: ManualRecordCommand,
    ): PlayRecord

    fun page(
        actor: MemberId,
        escaped: Boolean?,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PlayRecord>

    fun get(
        actor: MemberId,
        recordId: UUID,
    ): PlayRecord

    fun edit(
        actor: MemberId,
        recordId: UUID,
        command: RecordEditCommand,
    ): PlayRecord

    fun delete(
        actor: MemberId,
        recordId: UUID,
    )
}
