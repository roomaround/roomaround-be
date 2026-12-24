// 파티 잠금 안에서 추천 요청과 이력 조회, 단일 후보와 동률 후보 확정의 권한과 상태를 검증한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.InvalidCandidate
import com.roomaround.party.OwnerRequired
import com.roomaround.party.Party
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PartyRounds
import com.roomaround.party.PollResult
import com.roomaround.party.Ranking
import com.roomaround.party.Recommendation
import com.roomaround.party.RecommendationContext
import com.roomaround.party.RecommendationOutcome
import com.roomaround.party.RoundDetail
import com.roomaround.party.RoundHistory
import com.roomaround.party.RoundStatus
import com.roomaround.party.RoundTally
import com.roomaround.party.RoundView
import com.roomaround.party.StaleRound
import com.roomaround.party.VoteProgress
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional
internal class PostgresPartyRounds(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
    private val rounds: RoundStore,
) : PartyRounds {
    override fun verifyMember(
        id: PartyId,
        actor: MemberId,
    ) {
        if (!rounds.isMember(id, actor)) throw PartyMissing()
    }

    override fun recommend(
        id: PartyId,
        actor: MemberId,
        requestId: UUID,
        previousRound: UUID?,
        ranker: (RecommendationContext) -> Ranking,
    ): RecommendationOutcome {
        val party = owner(id, actor)
        party.requireActive()
        val replay = rounds.byRequest(id, requestId)
        return if (replay != null) {
            if (replay.invalidated || replay.previousRoundId != previousRound) throw PartyConflict()
            RecommendationOutcome.Created(view(party, replay.round, actor), context(party))
        } else {
            open(party, actor, requestId, previousRound, ranker)
        }
    }

    private fun open(
        party: Party,
        actor: MemberId,
        requestId: UUID,
        previousRound: UUID?,
        ranker: (RecommendationContext) -> Ranking,
    ): RecommendationOutcome {
        val id = party.id
        val current = polls.latest(id)
        if (previousRound != current?.roundId) throw StaleRound()
        val now = parties.now()
        val poll = current?.let { polls.load(it, party.expectedAt) }
        val result = poll?.resultAt(now)
        val booked = poll != null && parties.booking(id) != null
        if (party.expired(now) || !party.full || !canRecommend(poll, result, booked)) throw PartyConflict()
        val currentContext = context(party)
        val ranking = ranker(currentContext)
        if (ranking.themes.isEmpty()) return RecommendationOutcome.Empty(ranking.exhausted)
        if (poll != null) {
            polls.finish(poll.round, checkNotNull(result))
            db.update("delete from selection where party_id=?", id.value)
        }
        val created = polls.createRound(id, Recommendation(UUID.randomUUID(), ranking.themes), requestId, previousRound)
        return RecommendationOutcome.Created(view(party, created, actor), currentContext)
    }

    override fun history(
        id: PartyId,
        actor: MemberId,
        after: UUID?,
        size: Int,
    ): RoundHistory {
        val party = member(id, actor)
        return RoundHistory(rounds.page(id, after, size).map { view(party, it, actor) }, context(party))
    }

    override fun round(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ): RoundDetail {
        val party = member(id, actor)
        val target = rounds.find(id, roundId) ?: throw PartyMissing()
        return RoundDetail(view(party, target, actor), context(party))
    }

    override fun select(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): RoundDetail {
        val party = owner(id, actor)
        party.requireActive()
        val current = polls.latest(id)
        if (current?.roundId != roundId) throw StaleRound()
        if (theme !in current.candidates) throw InvalidCandidate()
        val now = parties.now()
        val poll = polls.load(current, party.expectedAt)
        when (val result = poll?.resultAt(now)) {
            null -> {
                if (party.expired(now) || !party.full || current.candidates.size != 1) throw PartyConflict()
                polls.start(id, roundId, true)
                polls.finish(current, PollResult.Selected(theme))
            }

            is PollResult.Tie -> {
                if (theme !in result.leaders) throw InvalidCandidate()
                polls.finish(current, checkNotNull(poll).breakTie(theme, now))
            }

            is PollResult.Selected -> {
                if (result.themeId != theme) throw PartyConflict()
            }

            else -> {
                throw PartyConflict()
            }
        }
        return RoundDetail(view(party, current, actor), context(party))
    }

    private fun member(
        id: PartyId,
        actor: MemberId,
    ): Party {
        val party = parties.lock(id)
        if (actor !in party.members) throw PartyMissing()
        return party
    }

    private fun owner(
        id: PartyId,
        actor: MemberId,
    ): Party {
        val party = member(id, actor)
        if (actor != party.owner) throw OwnerRequired()
        return party
    }

    private fun context(party: Party): RecommendationContext {
        val members = party.members.sortedBy { it.value.toString() }
        return RecommendationContext(
            party.id,
            party.members.size,
            members,
            rounds.criteria(party.id),
            rounds.shown(party.id),
            rounds.played(members),
        )
    }

    private fun view(
        party: Party,
        round: Recommendation,
        actor: MemberId,
    ): RoundView {
        val poll = polls.load(round, party.expectedAt)
        val asOf = party.disbandedAt ?: parties.now()
        val result = poll?.resultAt(asOf)
        if (poll != null && result != null && !party.disbanded) polls.finish(round, result)
        val eligible = rounds.electors(round.roundId)
        val counts = rounds.tally(round.roundId)
        val totals = tally(round, result, eligible, counts)
        val top = totals?.maxOfOrNull { it.votes } ?: 0
        val topThemes = if (top > 0) totals?.filter { it.votes == top }?.map { it.themeId }.orEmpty() else emptyList()
        val leaders = if (topThemes.size > 1) topThemes else emptyList()
        return RoundView(
            round.roundId,
            round.candidates.toList(),
            statusOf(result),
            if (!party.disbanded && result == PollResult.Voting) poll?.deadline else null,
            rounds.vote(round.roundId, actor),
            totals,
            leaders,
            (result as? PollResult.Selected)?.themeId,
            if (eligible > 0) VoteProgress(minOf(counts.values.sum(), eligible), eligible) else null,
        )
    }
}

private fun canRecommend(
    poll: Any?,
    result: PollResult?,
    booked: Boolean,
): Boolean = poll == null || (!booked && (result is PollResult.Selected || result == PollResult.Invalid))

private fun statusOf(result: PollResult?): RoundStatus =
    when (result) {
        null -> RoundStatus.RECOMMENDED
        PollResult.Voting -> RoundStatus.VOTING
        PollResult.Invalid -> RoundStatus.INVALID
        is PollResult.Tie -> RoundStatus.TIED
        is PollResult.Selected -> RoundStatus.SELECTED
    }

private fun tally(
    round: Recommendation,
    result: PollResult?,
    eligible: Int,
    counts: Map<ThemeId, Int>,
): List<RoundTally>? =
    if (result != null && result != PollResult.Voting && eligible > 0) {
        round.candidates.map { RoundTally(it, counts[it] ?: 0) }
    } else {
        null
    }
