// 파티 상태에 조회자별 후기와 기록을 결합하고 목록의 우선순위와 명단 범위를 결정한다.
package com.roomaround.view

import com.roomaround.community.Community
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.party.PartyFilters
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PartySnapshot
import com.roomaround.party.PartySnapshots
import com.roomaround.party.PartyStage
import com.roomaround.party.VoteProgress
import com.roomaround.play.PlayRecords
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant

fun interface PartyProfiles {
    fun find(ids: Set<MemberId>): Map<MemberId, Member>
}

fun interface PartyFilterSource {
    fun current(): PartyFilters
}

class PartyCursorInvalid : IllegalArgumentException()

enum class NextAction {
    INVITE,
    RECOMMEND,
    CHECK_CANDIDATES,
    VOTE,
    RESCHEDULE,
    BREAK_TIE,
    BOOK,
    CONFIRM_COMPLETION,
    REVIEW,
    NONE,
}

data class PartyCard(
    val id: PartyId,
    val name: String,
    val owner: MemberId,
    val memberCount: Int,
    val capacity: Int,
    val expectedAt: Instant?,
    val stage: PartyStage,
    val nextAction: NextAction,
    val voteProgress: VoteProgress?,
)

data class PartyPreview(
    val card: PartyCard,
    val memberPreview: List<Member>,
    val position: PartyPosition,
)

data class PartyPosition(
    val noAction: Boolean,
    val expectedAt: Instant?,
    val createdAt: Instant,
    val id: PartyId,
)

private data class PartyRow(
    val party: PartySnapshot,
    val card: PartyCard,
) {
    val position = PartyPosition(card.nextAction == NextAction.NONE, card.expectedAt, party.createdAt, party.id)
}

data class PartyPage(
    val items: List<PartyPreview>,
    val nextCursor: PartyPosition?,
)

data class PartyDetail(
    val snapshot: PartySnapshot,
    val card: PartyCard,
    val members: List<Member>,
    val isOwner: Boolean,
    val needsReview: Boolean,
    val hasRecord: Boolean,
)

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
class PartyScreens(
    private val parties: PartySnapshots,
    private val community: Community,
    private val records: PlayRecords,
) {
    fun detail(
        actor: MemberId,
        id: PartyId,
        profiles: PartyProfiles,
    ): PartyDetail {
        val party = parties.participating(actor, id).singleOrNull() ?: throw PartyMissing()
        val people = profiles.find(party.members.toSet())
        val card = card(party, actor)
        return PartyDetail(
            party,
            card,
            party.members.map(people::getValue),
            party.owner == actor,
            card.nextAction == NextAction.REVIEW,
            party.status.canReview && records.list(actor).any { it.party == id },
        )
    }

    fun mine(
        actor: MemberId,
        profiles: PartyProfiles,
        limit: Int = DEFAULT_PAGE,
        after: PartyPosition? = null,
        stage: PartyStage? = null,
    ): PartyPage {
        require(limit in 1..MAX_WINDOW)
        val sorted =
            parties
                .participating(actor)
                .asSequence()
                .filter { stage == null || it.status.stage == stage }
                .map { PartyRow(it, card(it, actor)) }
                .sortedWith(
                    compareBy<PartyRow> { it.position.noAction }
                        .thenBy { it.position.expectedAt ?: Instant.MAX }
                        .thenByDescending { it.position.createdAt }
                        .thenBy { it.position.id.value },
                ).toList()
        val offset =
            after?.let { key ->
                val index = sorted.indexOfFirst { it.position == key }
                if (index < 0) throw PartyCursorInvalid()
                index + 1
            } ?: 0
        val page = sorted.subList(offset, minOf(offset + limit, sorted.size))
        val people = profiles.find(page.flatMap { it.party.members.take(PREVIEW) }.toSet())
        val items =
            page.map { row ->
                PartyPreview(
                    row.card,
                    row.party.members
                        .take(PREVIEW)
                        .map(people::getValue),
                    row.position,
                )
            }
        return PartyPage(items, if (offset + limit < sorted.size) page.last().position else null)
    }

    private fun card(
        party: PartySnapshot,
        actor: MemberId,
    ) = PartyCard(
        party.id,
        party.name,
        party.owner,
        party.members.size,
        party.capacity,
        party.status.expectedAt,
        party.status.stage,
        action(party, actor),
        party.voteProgress,
    )

    private fun action(
        party: PartySnapshot,
        actor: MemberId,
    ): NextAction {
        val status = party.status
        return when {
            status.needsVote -> NextAction.VOTE
            party.needsCompletion -> NextAction.CONFIRM_COMPLETION
            status.canReview && !community.reviewed(actor, party.id) -> NextAction.REVIEW
            actor != party.owner -> NextAction.NONE
            status.canReschedule -> NextAction.RESCHEDULE
            else -> ownerAction(status.stage)
        }
    }

    private fun ownerAction(stage: PartyStage) =
        when (stage) {
            PartyStage.RECRUITING -> NextAction.INVITE
            PartyStage.READY -> NextAction.RECOMMEND
            PartyStage.RECOMMENDED -> NextAction.CHECK_CANDIDATES
            PartyStage.TIED -> NextAction.BREAK_TIE
            PartyStage.SELECTED -> NextAction.BOOK
            else -> NextAction.NONE
        }

    private companion object {
        const val PREVIEW = 3
        const val DEFAULT_PAGE = 20

        // 공통 커서가 다음 페이지 존재 여부를 확인하는 한 건을 포함한다.
        const val MAX_WINDOW = 51
    }
}
