// 추천 회차의 생성과 이력 조회, 단일 후보와 동률 후보 확정에 필요한 공개 계약을 정의한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

enum class RoundStatus {
    RECOMMENDED,
    VOTING,
    INVALID,
    TIED,
    SELECTED,
}

data class RoundTally(
    val themeId: ThemeId,
    val votes: Int,
)

// myVote는 조회자 본인의 표뿐이다. totals는 마감 뒤에만 채우며 개별 투표 내역은 담지 않는다.
data class RoundView(
    val roundId: UUID,
    val candidates: List<ThemeId>,
    val status: RoundStatus,
    val deadline: Instant?,
    val myVote: ThemeId?,
    val totals: List<RoundTally>?,
    val leaders: List<ThemeId>,
    val selectedThemeId: ThemeId?,
    val voteProgress: VoteProgress?,
)

// 추천 계산에 필요한 파티 사실이다. shown은 유효한 이전 회차의 후보 전체다.
data class RecommendationContext(
    val party: PartyId,
    val size: Int,
    val members: List<MemberId>,
    val criteria: PartyCriteria,
    val shown: Set<ThemeId>,
    val played: Set<ThemeId>,
)

// exhausted는 조건에 맞는 테마는 있으나 이전에 보여 준 후보를 빼면 남지 않았다는 뜻이다.
data class Ranking(
    val themes: List<ThemeId>,
    val exhausted: Boolean,
)

data class RoundDetail(
    val round: RoundView,
    val context: RecommendationContext,
)

data class RoundHistory(
    val rounds: List<RoundView>,
    val context: RecommendationContext,
)

sealed interface RecommendationOutcome {
    data class Created(
        val round: RoundView,
        val context: RecommendationContext,
    ) : RecommendationOutcome

    data class Empty(
        val exhausted: Boolean,
    ) : RecommendationOutcome
}

class StaleRound : IllegalStateException()

class InvalidCandidate : IllegalArgumentException()

interface PartyRounds {
    fun verifyMember(
        id: PartyId,
        actor: MemberId,
    )

    fun recommend(
        id: PartyId,
        actor: MemberId,
        requestId: UUID,
        previousRound: UUID?,
        ranker: (RecommendationContext) -> Ranking,
    ): RecommendationOutcome

    fun history(
        id: PartyId,
        actor: MemberId,
        after: UUID?,
        size: Int,
    ): RoundHistory

    fun round(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ): RoundDetail

    fun select(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): RoundDetail
}
