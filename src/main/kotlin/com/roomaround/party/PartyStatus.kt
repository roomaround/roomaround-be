// 파티 공통 진행 단계와 조회한 참여자의 투표 필요 여부를 구분한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.VenueId
import java.time.Instant
import java.util.UUID

data class BookingRequest(
    val roundId: UUID,
    val venueId: VenueId,
    val scheduledAt: Instant,
    val headcount: Int,
    val requestId: UUID,
    val mismatchConfirmed: Boolean = false,
)

data class BookingDetails(
    val venueName: String,
    val scheduledAt: Instant,
    val headcount: Int?,
    val durationSeconds: Int? = null,
) {
    val endsAt: Instant? get() = durationSeconds?.let { scheduledAt.plusSeconds(it.toLong()) }

    init {
        require(durationSeconds == null || durationSeconds > 0)
        require(venueName.isNotBlank() && (headcount == null || headcount > 0))
    }
}

data class BookingRef(
    val partyId: PartyId,
    val revision: UUID,
)

data class Booking(
    val partyId: PartyId,
    val themeId: ThemeId,
    val details: BookingDetails,
    val revision: UUID,
) {
    val ref: BookingRef get() = BookingRef(partyId, revision)
}

enum class PartyStage {
    RECRUITING,
    READY,
    RECOMMENDED,
    VOTING,
    INVALID,
    TIED,
    SELECTED,
    BOOKED,
    PLAYED,
    DISBANDED,
}

data class PartyStatus(
    val memberCount: Int,
    val full: Boolean,
    val recommendation: Recommendation?,
    val result: PollResult?,
    val needsVote: Boolean,
    val booking: Booking?,
    val canReview: Boolean,
    val played: Boolean,
    val expectedAt: Instant?,
    val canReschedule: Boolean,
    val votingDeadline: Instant?,
    val disbanded: Boolean = false,
) {
    val stage: PartyStage
        get() =
            if (disbanded) {
                PartyStage.DISBANDED
            } else {
                when (result) {
                    null -> {
                        when {
                            !full -> PartyStage.RECRUITING
                            recommendation == null -> PartyStage.READY
                            else -> PartyStage.RECOMMENDED
                        }
                    }

                    PollResult.Voting -> {
                        PartyStage.VOTING
                    }

                    PollResult.Invalid -> {
                        PartyStage.INVALID
                    }

                    is PollResult.Tie -> {
                        PartyStage.TIED
                    }

                    is PollResult.Selected -> {
                        when {
                            booking == null -> PartyStage.SELECTED
                            played -> PartyStage.PLAYED
                            else -> PartyStage.BOOKED
                        }
                    }
                }
            }
}
