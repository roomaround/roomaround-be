// 개인 취향과 플레이 이력을 기존 추천 순위에 연결해 안정적으로 페이징된 추천 목록을 만든다.
package com.roomaround.view.internal

import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.Affinity
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeOption
import com.roomaround.catalog.ThemeRanking
import com.roomaround.catalog.ThemeSearch
import com.roomaround.catalog.ThemeViewer
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.play.PlayRecords
import com.roomaround.view.response
import org.springframework.stereotype.Service

private const val ANY = "상관없음"
private const val CATALOG_PAGE_SIZE = 50

@Service
internal class PersonalRecommendations(
    private val discovery: ThemeDiscovery,
    private val members: Members,
    private val playRecords: PlayRecords,
    private val cursors: CursorPages,
) {
    fun page(
        actor: MemberId,
        cursor: String?,
        limit: Int?,
    ): ThemePickPageResponse {
        val preferences = members.preferences(actor)
        val genres = only(preferences?.genres.orEmpty())
        val difficulties = only(preferences?.difficulties.orEmpty())
        val regions = only(preferences?.regions.orEmpty()).filterNot { it == ANY }.toSet()
        val fearLevel = preferences?.fear?.let { label -> FearLevel.entries.singleOrNull { it.label == label } }
        val taste = Affinity(genres, difficulties)
        val viewer = ThemeViewer(actor.value, members.bookmarks(actor))
        val scope =
            CursorScope(
                target = "personalPicks",
                viewer = actor.value,
                filters =
                    mapOf(
                        "regions" to regions.sorted(),
                        "genres" to genres.sorted(),
                        "difficulties" to difficulties.sorted(),
                        "fear" to listOfNotNull(fearLevel?.label),
                    ),
                sort = "score desc,id asc",
            )
        val criteria = QueryCriteria(taste, regions, fearLevel, viewer, actor)
        val paged =
            cursors.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> fetchRanked(criteria, after, size) },
                position = { CursorPosition(listOf(it.score?.toString()), it.idText) },
            )
        return ThemePickPageResponse(
            paged.items.map {
                ThemePickResponse(
                    it.card.response(),
                    reasons(it.card, genres, difficulties, regions, fearLevel),
                )
            },
            paged.nextCursor,
        )
    }

    private fun fetchRanked(
        criteria: QueryCriteria,
        after: CursorPosition?,
        size: Int,
    ): List<RankedPick> {
        val search = ThemeSearch(regions = criteria.regions.toList(), fearMax = criteria.fearLevel)
        val cards = loadCards(search, criteria.viewer)
        val byId = cards.associateBy { it.data.theme.id }
        val options = cards.map { it.toOption() }
        val played = playRecords.playedThemes(criteria.actor)
        val rankedIds = ThemeRanking.personal(options, emptySet(), criteria.fearLevel?.rank, criteria.taste, played)
        return rankedIds
            .mapNotNull { id -> byId[id]?.let { RankedPick(it, criteria.taste.score(it.toOption())) } }
            .filter { after == null || isAfter(it.score, it.idText, after) }
            .take(size)
    }

    private fun loadCards(
        search: ThemeSearch,
        viewer: ThemeViewer,
    ): List<ThemeCard> {
        val found = mutableListOf<ThemeCard>()
        var cursor: String? = null
        do {
            val page = discovery.search(search, viewer = viewer, cursor = cursor, limit = CATALOG_PAGE_SIZE)
            found += page.items
            cursor = page.nextCursor
        } while (cursor != null)
        return found
    }

    private fun isAfter(
        candidateScore: Double?,
        candidateId: String,
        after: CursorPosition,
    ): Boolean {
        val afterScore = after.values.singleOrNull()?.toDoubleOrNull()
        val order =
            when {
                candidateScore == afterScore -> 0
                candidateScore == null -> 1
                afterScore == null -> -1
                else -> afterScore.compareTo(candidateScore)
            }
        return order > 0 || (order == 0 && candidateId > after.id)
    }

    private fun reasons(
        card: ThemeCard,
        genres: Set<String>,
        difficulties: Set<String>,
        regions: Set<String>,
        fearLevel: FearLevel?,
    ): List<String> {
        val matched =
            listOfNotNull(
                "선호 장르 일치".takeIf { genres.hasChoice() && genres.any(card.data.genres::contains) },
                "선호 난이도 일치".takeIf { difficulties.hasChoice() && card.data.difficulty in difficulties },
                "선호 지역 일치".takeIf { regions.isNotEmpty() },
                "공포도 한도 이내".takeIf { fearLevel != null },
            )
        return matched.ifEmpty { listOf("아직 플레이하지 않은 테마") }
    }

    private fun only(values: Set<String>): Set<String> = if (values.size > 1) values - ANY else values

    private fun Set<String>.hasChoice(): Boolean = isNotEmpty() && ANY !in this

    private fun ThemeCard.toOption() =
        ThemeOption(
            data.theme.id,
            venue.region,
            data.players,
            data.genres,
            data.difficulty.orEmpty(),
            data.fear?.rank,
        )

    private data class QueryCriteria(
        val taste: Affinity,
        val regions: Set<String>,
        val fearLevel: FearLevel?,
        val viewer: ThemeViewer,
        val actor: MemberId,
    )

    private data class RankedPick(
        val card: ThemeCard,
        val score: Double?,
    ) {
        val idText: String =
            card.data.theme.id.value
                .toString()
    }
}
