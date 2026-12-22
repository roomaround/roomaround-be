// 파티 조건과 참여자 취향으로 후보를 고르고 회차를 테마 카드와 추천 이유로 구성한다.
package com.roomaround.view.internal

import com.roomaround.catalog.Affinity
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeOption
import com.roomaround.catalog.ThemeRanking
import com.roomaround.catalog.ThemeSearch
import com.roomaround.catalog.ThemeViewer
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.party.Ranking
import com.roomaround.party.RecommendationContext
import com.roomaround.party.RoundView
import com.roomaround.view.response
import org.springframework.stereotype.Service
import com.roomaround.catalog.PartyCriteria as RankingCriteria

private const val ANY = "상관없음"
private const val PAGE = 50

@Service
internal class RoundPresenter(
    private val discovery: ThemeDiscovery,
    private val members: Members,
) {
    fun rank(context: RecommendationContext): Ranking {
        val regions =
            context.criteria.regions
                .takeIf { ANY !in it }
                .orEmpty()
        val options = options(ThemeSearch(regions = regions, players = context.size))
        val criteria = criteria(context)
        val picked = ThemeRanking.party(options, criteria, context.shown)
        val exhausted = picked.isEmpty() && ThemeRanking.party(options, criteria).isNotEmpty()
        return Ranking(picked, exhausted)
    }

    fun render(
        actor: MemberId,
        context: RecommendationContext,
        views: List<RoundView>,
    ): List<RoundBody> {
        val viewer = ThemeViewer(actor.value, members.bookmarks(actor))
        val criteria = criteria(context)
        val cards = mutableMapOf<ThemeId, ThemeCard?>()
        return views.map { view ->
            val picks =
                view.candidates.mapNotNull { id ->
                    cards.getOrPut(id) { discovery.detail(id, viewer)?.card }?.let {
                        ThemePickResponse(it.response(), reasons(it, criteria, context.played))
                    }
                }
            RoundBody(
                view.roundId,
                picks,
                view.status,
                view.deadline,
                view.myVote?.value,
                view.totals?.map { it.response() },
                view.leaders.map { it.value },
                view.selectedThemeId?.value,
                view.voteProgress,
            )
        }
    }

    private fun options(search: ThemeSearch): List<ThemeOption> {
        val found = mutableListOf<ThemeOption>()
        var cursor: String? = null
        do {
            val page = discovery.search(search, cursor = cursor, limit = PAGE)
            found += page.items.map { it.option() }
            cursor = page.nextCursor
        } while (cursor != null)
        return found
    }

    private fun criteria(context: RecommendationContext): RankingCriteria =
        RankingCriteria(
            context.size,
            emptySet(),
            affinity(context.criteria.genres.toSet(), context.criteria.difficulties.toSet()),
            context.members.mapNotNull { members.preferences(it) }.map { affinity(it.genres, it.difficulties) },
            context.played,
        )

    private fun reasons(
        card: ThemeCard,
        criteria: RankingCriteria,
        played: Set<ThemeId>,
    ): List<String> {
        val option = card.option()
        val found =
            listOfNotNull(
                "모두 처음 해보는 테마".takeIf { option.id !in played },
                "파티 조건 일치".takeIf { criteria.affinity.score(option) == 1.0 },
                "참여자 취향 일치".takeIf { criteria.memberTastes.any { (it.score(option) ?: 0.0) > 0.0 } },
            )
        return found.ifEmpty { listOf("인원과 지역 조건 일치") }
    }

    private fun affinity(
        genres: Set<String>,
        difficulties: Set<String>,
    ) = Affinity(only(genres), only(difficulties))

    private fun only(values: Set<String>) = if (ANY in values) setOf(ANY) else values
}

private fun ThemeCard.option() =
    ThemeOption(
        data.theme.id,
        venue.region,
        data.players,
        data.genres,
        data.difficulty.orEmpty(),
        data.fear?.rank,
    )
