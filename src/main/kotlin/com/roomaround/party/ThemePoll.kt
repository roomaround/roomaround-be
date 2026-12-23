// 투표 시점의 후보와 참여자를 기준으로 마감과 득표 결과를 판정한다.
package com.roomaround.party

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import java.time.Duration
import java.time.Instant
import java.util.UUID

data class VoteStarted(
    val party: PartyId,
    val roundId: UUID,
    val members: Set<MemberId>,
)

class Recommendation(
    val roundId: UUID,
    themes: Collection<ThemeId>,
) {
    val candidates: Set<ThemeId> = java.util.Collections.unmodifiableSet(LinkedHashSet(themes))

    init {
        require(themes.size in 1..MAX_CANDIDATES && candidates.size == themes.size)
    }

    private companion object {
        const val MAX_CANDIDATES = 3
    }
}

sealed interface PollResult {
    data object Voting : PollResult

    data object Invalid : PollResult

    data class Tie(
        val leaders: Set<ThemeId>,
    ) : PollResult

    data class Selected(
        val themeId: ThemeId,
    ) : PollResult
}

internal data class PollClosure(
    val closed: Boolean,
    val selected: ThemeId?,
)

internal class ThemePoll(
    val round: Recommendation,
    private val electors: Set<MemberId>,
    internal val startedAt: Instant,
    private val votes: Map<MemberId, ThemeId>,
    private val closure: PollClosure = PollClosure(false, null),
    expectedAt: Instant? = null,
) {
    val deadline = minOf(startedAt.plus(Duration.ofDays(VOTING_DAYS)), expectedAt ?: Instant.MAX)

    fun isElector(member: MemberId): Boolean = member in electors

    fun hasVoted(member: MemberId): Boolean = member in votes

    fun submit(
        member: MemberId,
        roundId: UUID,
        theme: ThemeId,
        now: Instant,
    ): PollResult {
        require(member in electors && roundId == round.roundId && theme in round.candidates)
        check(now >= startedAt && resultAt(now) == PollResult.Voting && member !in votes)
        val updated = votes + (member to theme)
        return if (updated.size == electors.size) tally(updated) else PollResult.Voting
    }

    fun resultAt(now: Instant): PollResult {
        closure.selected?.let { return PollResult.Selected(it) }
        val expired = now >= deadline
        return if (closure.closed || expired || votes.size == electors.size) tally(votes) else PollResult.Voting
    }

    fun needsVote(
        member: MemberId,
        now: Instant,
    ): Boolean = member in electors && member !in votes && resultAt(now) == PollResult.Voting

    fun breakTie(
        theme: ThemeId,
        now: Instant,
    ): PollResult.Selected {
        val tie = resultAt(now)
        check(tie is PollResult.Tie)
        require(theme in tie.leaders)
        return PollResult.Selected(theme)
    }

    private fun tally(ballots: Map<MemberId, ThemeId>): PollResult {
        val counts = ballots.values.groupingBy { it }.eachCount()
        val maximum = counts.values.maxOrNull() ?: return PollResult.Invalid
        val leaders = counts.filterValues { it == maximum }.keys
        return leaders.singleOrNull()?.let(PollResult::Selected)
            ?: PollResult.Tie(java.util.Set.copyOf(leaders))
    }

    private companion object {
        const val VOTING_DAYS = 5L
    }
}
