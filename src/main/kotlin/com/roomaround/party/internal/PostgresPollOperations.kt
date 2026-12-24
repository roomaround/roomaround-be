// 파티 잠금 안에서 비밀 투표 시작과 표 제출, 마감 확정과 일정 재설정을 처리한다.
package com.roomaround.party.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.AlreadyVoted
import com.roomaround.party.ElectorRequired
import com.roomaround.party.InvalidCandidate
import com.roomaround.party.InvalidSchedule
import com.roomaround.party.OwnerRequired
import com.roomaround.party.Party
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PollClosed
import com.roomaround.party.PollOperations
import com.roomaround.party.PollResult
import com.roomaround.party.Recommendation
import com.roomaround.party.RecommendationContext
import com.roomaround.party.RoundDetail
import com.roomaround.party.RoundStatus
import com.roomaround.party.RoundTally
import com.roomaround.party.RoundView
import com.roomaround.party.StaleRound
import com.roomaround.party.VoteProgress
import com.roomaround.party.VoteStarted
import org.springframework.context.ApplicationEventPublisher
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.Timestamp
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.UUID

@Service
@Transactional
internal class PostgresPollOperations(
    private val db: JdbcTemplate,
    private val parties: PartyStore,
    private val polls: PollStore,
    private val rounds: RoundStore,
    private val events: ApplicationEventPublisher,
) : PollOperations {
    override fun start(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
    ): RoundDetail {
        val party = owner(id, actor)
        party.requireActive()
        val current = polls.latest(id)
        if (current?.roundId != roundId) throw StaleRound()
        val now = parties.now()
        if (party.expired(now) || !party.full || current.candidates.size !in MIN_CANDIDATES..MAX_CANDIDATES) {
            throw PartyConflict()
        }
        if (polls.load(current, party.expectedAt) != null) throw PartyConflict()
        polls.start(id, roundId, direct = false)
        events.publishEvent(VoteStarted(id, roundId, party.members))
        return RoundDetail(view(party, current, actor, parties.now()), context(party))
    }

    override fun vote(
        id: PartyId,
        actor: MemberId,
        roundId: UUID,
        theme: ThemeId,
    ): RoundDetail {
        val party = member(id, actor)
        party.requireActive()
        val current = polls.latest(id)
        if (current?.roundId != roundId) throw StaleRound()
        val poll = polls.load(current, party.expectedAt) ?: throw PollClosed()
        if (!poll.isElector(actor)) throw ElectorRequired()
        if (theme !in current.candidates) throw InvalidCandidate()
        val now = parties.now()
        if (poll.hasVoted(actor)) throw AlreadyVoted()
        if (now < poll.startedAt || poll.resultAt(now) != PollResult.Voting) throw PollClosed()
        val result = poll.submit(actor, roundId, theme, now)
        db.update(
            "insert into ballot(round_id,member_id,theme_id) values (?,?,?)",
            roundId,
            actor.value,
            theme.value,
        )
        polls.finish(current, result)
        return RoundDetail(view(party, current, actor, now), context(party))
    }

    override fun reschedule(
        id: PartyId,
        actor: MemberId,
        roundId: UUID?,
        expectedAt: Instant,
    ) {
        val party = owner(id, actor)
        party.requireActive()
        val normalized = expectedAt.truncatedTo(ChronoUnit.MICROS)
        val now = parties.now()
        if (normalized <= now || normalized > MAX_EXPECTED_AT) throw InvalidSchedule()
        val current = polls.latest(id)
        if (current?.roundId != roundId) throw StaleRound()
        val poll = current?.let { polls.load(it, party.expectedAt) }
        if (poll == null) {
            if (!party.expired(now)) throw PartyConflict()
        } else {
            if (poll.resultAt(now) != PollResult.Invalid) throw PartyConflict()
            polls.finish(current, PollResult.Invalid)
        }
        db.update("update party set expected_at=? where id=?", Timestamp.from(normalized), id.value)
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
        now: Instant,
    ): RoundView {
        val poll = polls.load(round, party.expectedAt)
        val result = poll?.resultAt(now)
        if (poll != null && result != null) polls.finish(round, result)
        val eligible = rounds.electors(round.roundId)
        val counts = rounds.tally(round.roundId)
        val totals = pollTally(round, result, eligible, counts)
        val top = totals?.maxOfOrNull { it.votes } ?: 0
        val topThemes = if (top > 0) totals?.filter { it.votes == top }?.map { it.themeId }.orEmpty() else emptyList()
        val leaders = if (topThemes.size > 1) topThemes else emptyList()
        return RoundView(
            round.roundId,
            round.candidates.toList(),
            pollStatusOf(result),
            if (result == PollResult.Voting) poll.deadline else null,
            rounds.vote(round.roundId, actor),
            totals,
            leaders,
            (result as? PollResult.Selected)?.themeId,
            if (eligible > 0) VoteProgress(minOf(counts.values.sum(), eligible), eligible) else null,
        )
    }

    private companion object {
        const val MIN_CANDIDATES = 2
        const val MAX_CANDIDATES = 3
        val MAX_EXPECTED_AT: Instant = Instant.parse("9999-12-31T23:59:59.999999Z")
    }
}

private fun pollStatusOf(result: PollResult?): RoundStatus =
    when (result) {
        null -> RoundStatus.RECOMMENDED
        PollResult.Voting -> RoundStatus.VOTING
        PollResult.Invalid -> RoundStatus.INVALID
        is PollResult.Tie -> RoundStatus.TIED
        is PollResult.Selected -> RoundStatus.SELECTED
    }

private fun pollTally(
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
