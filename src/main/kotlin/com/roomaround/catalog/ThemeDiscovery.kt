// 공개 테마 조회 조건과 지점, 회원별 찜, 공개 후기 읽기 경계를 정의한다.
package com.roomaround.catalog

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorScope
import java.time.Instant
import java.util.UUID

private const val MAX_VALUES = 50
private const val MAX_LABEL = 64
private const val MAX_QUERY = 100

data class ThemeSearch(
    val q: String? = null,
    val regions: List<String> = emptyList(),
    val genres: List<String> = emptyList(),
    val difficulties: List<String> = emptyList(),
    val fearMax: FearLevel? = null,
    val players: Int? = null,
) {
    internal val query = q?.filterNot(Char::isWhitespace)?.lowercase()

    init {
        require(q == null || (q.valid(MAX_QUERY) && !query.isNullOrEmpty()))
        require(players == null || players > 0)
        listOf(regions, genres, difficulties).forEach { values ->
            require(values.size <= MAX_VALUES && values.distinct().size == values.size)
            require(values.all { it.valid(MAX_LABEL) })
        }
    }

    private fun String.valid(max: Int) = isNotBlank() && '\u0000' !in this && codePointCount(0, length) <= max

    internal fun scope(viewer: UUID?) =
        CursorScope(
            "themes",
            viewer,
            mapOf(
                "q" to listOfNotNull(query),
                "regions" to regions.sorted(),
                "genres" to genres.sorted(),
                "difficulties" to difficulties.sorted(),
                "fearMax" to listOfNotNull(fearMax?.label),
                "players" to listOfNotNull(players?.toString()),
            ),
            "id asc",
        )
}

data class ThemeViewer(
    val id: UUID,
    val bookmarks: Set<ThemeId>,
)

data class ReviewStats(
    val reviewCount: Long = 0,
    val averageStars: Double? = null,
)

data class PublicReview(
    val postId: UUID,
    val authorId: UUID,
    val authorNickname: String,
    val authorAvatarUrl: String?,
    val themeId: ThemeId,
    val title: String,
    val halfStars: Int?,
    val createdAt: Instant,
    val partyLinked: Boolean,
)

interface PublicThemeReviews {
    fun stats(ids: Set<ThemeId>): Map<ThemeId, ReviewStats>

    // 확인된 작성일의 공개 후기를 조회하며 상세 미리보기와 이어보기의 범위를 공유한다.
    fun page(
        id: ThemeId,
        viewer: UUID?,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PublicReview>
}

fun reviewScope(
    id: ThemeId,
    viewer: UUID?,
) = CursorScope("themeReviews/${id.value}", viewer, emptyMap(), "createdAt desc,postId desc")

private const val PREVIEW_SIZE = 3

internal fun PublicThemeReviews.preview(
    id: ThemeId,
    viewer: UUID?,
): CursorPage<PublicReview> = page(id, viewer, limit = PREVIEW_SIZE)

data class ThemeCard(
    val data: ThemeInput,
    val venue: Venue,
    val stats: ReviewStats,
    val bookmarked: Boolean?,
)

data class ThemeDetail(
    val card: ThemeCard,
    val venue: VenueInput,
    val recentReviews: CursorPage<PublicReview>,
)

interface ThemeDiscovery {
    fun filters(): CatalogFilterOptions

    fun search(
        search: ThemeSearch,
        viewer: ThemeViewer? = null,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<ThemeCard>

    fun cards(
        ids: Set<ThemeId>,
        viewer: ThemeViewer? = null,
    ): Map<ThemeId, ThemeCard>

    fun detail(
        id: ThemeId,
        viewer: ThemeViewer? = null,
    ): ThemeDetail?
}
