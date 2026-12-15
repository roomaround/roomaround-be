// 파티 공통 진행 단계와 조회한 참여자의 투표 필요 여부를 구분한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.VenueId
import java.time.Instant

data class BookingRequest(
    val venueId: VenueId,
    val scheduledAt: Instant,
    val headcount: Int?,
)

data class BookingDetails(
    val venueName: String,
    val scheduledAt: Instant,
    val headcount: Int?,
) {
    init {
        require(venueName.isNotBlank() && (headcount == null || headcount > 0))
    }
}

data class Booking(
    val partyId: PartyId,
    val themeId: ThemeId,
    val details: BookingDetails,
)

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
}

data class PartyStatus(
    val memberCount: Int,
    val full: Boolean,
    val recommendation: Recommendation?,
    val result: PollResult?,
    val needsVote: Boolean,
    val booking: Booking?,
    val canReview: Boolean,
) {
    val stage: PartyStage
        get() =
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
                        canReview -> PartyStage.PLAYED
                        else -> PartyStage.BOOKED
                    }
                }
            }
}
