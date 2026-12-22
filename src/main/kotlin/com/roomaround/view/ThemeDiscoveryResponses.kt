// 테마 탐색의 HTTP 응답을 도메인 타입과 모바일 계약 사이에서 변환한다.
package com.roomaround.view

import com.roomaround.catalog.CatalogFilterOptions
import com.roomaround.catalog.PublicReview
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.util.UUID
import com.roomaround.catalog.ThemeCard as DomainCard
import com.roomaround.catalog.ThemeDetail as DomainDetail

@Schema(name = "Region", requiredProperties = ["code", "name", "parentCode"])
internal data class DiscoveryRegion(
    val code: String,
    val name: String,
    @field:Schema(types = ["string", "null"])
    val parentCode: String?,
)

@Schema(name = "Filters", requiredProperties = ["regions", "genres", "difficulties", "fearLevels", "maxCapacity"])
internal data class DiscoveryFilters(
    val regions: List<DiscoveryRegion>,
    val genres: List<String>,
    val difficulties: List<String>,
    val fearLevels: List<String>,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val maxCapacity: Int?,
)

internal fun CatalogFilterOptions.response() =
    DiscoveryFilters(
        regions.map { DiscoveryRegion(it.code, it.name, it.parentCode) },
        genres,
        difficulties,
        fearLevels,
        maxCapacity,
    )

@Schema(
    name = "ThemeCard",
    requiredProperties = [
        "id", "name", "venueName", "regionCode", "imageUrl", "genres", "difficulty", "fear",
        "minPlayers", "maxPlayers", "durationSeconds", "averageStars", "reviewCount", "bookmarked",
    ],
)
internal data class DiscoveryCard(
    val id: UUID,
    val name: String,
    val venueName: String,
    val regionCode: String,
    @field:Schema(types = ["string", "null"], format = "uri")
    val imageUrl: String?,
    val genres: Set<String>,
    @field:Schema(types = ["string", "null"])
    val difficulty: String?,
    @field:Schema(types = ["string", "null"])
    val fear: String?,
    val minPlayers: Int,
    val maxPlayers: Int,
    @field:Schema(types = ["integer", "null"])
    val durationSeconds: Int?,
    @field:Schema(types = ["number", "null"])
    val averageStars: Double?,
    val reviewCount: Long,
    @field:Schema(types = ["boolean", "null"])
    val bookmarked: Boolean?,
)

internal fun DomainCard.response() =
    DiscoveryCard(
        data.theme.id.value,
        data.theme.name,
        venue.name,
        venue.region,
        data.imageUrl,
        data.genres,
        data.difficulty,
        data.fear?.label,
        data.players.first,
        data.players.last,
        data.theme.durationSeconds,
        stats.averageStars,
        stats.reviewCount,
        bookmarked,
    )

@Schema(name = "ThemeCardPage", requiredProperties = ["items", "nextCursor"])
internal data class DiscoveryPage(
    val items: List<DiscoveryCard>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@Schema(
    name = "Venue",
    requiredProperties = ["id", "name", "regionCode", "address", "bookingUrl", "sourceUrl", "verifiedAt"],
)
internal data class DiscoveryVenue(
    val id: UUID,
    val name: String,
    val regionCode: String,
    val address: String,
    @field:Schema(types = ["string", "null"], format = "uri")
    val bookingUrl: String?,
    @field:Schema(format = "uri")
    val sourceUrl: String,
    val verifiedAt: Instant,
)

@Schema(name = "PublicReviewAuthor", requiredProperties = ["id", "nickname", "avatarUrl"])
internal data class DiscoveryReviewAuthor(
    val id: UUID,
    val nickname: String,
    @field:Schema(types = ["string", "null"], format = "uri")
    val avatarUrl: String?,
)

@Schema(
    name = "ReviewCard",
    requiredProperties = ["postId", "author", "themeId", "title", "halfStars", "createdAt", "partyLinked"],
)
internal data class DiscoveryReviewCard(
    val postId: UUID,
    val author: DiscoveryReviewAuthor,
    val themeId: UUID,
    val title: String,
    @field:Schema(types = ["integer", "null"], minimum = "1", maximum = "10")
    val halfStars: Int?,
    val createdAt: Instant,
    val partyLinked: Boolean,
)

internal fun PublicReview.response() =
    DiscoveryReviewCard(
        postId,
        DiscoveryReviewAuthor(authorId, authorNickname, authorAvatarUrl),
        themeId.value,
        title,
        halfStars,
        createdAt,
        partyLinked,
    )

@Schema(name = "ReviewPreview", requiredProperties = ["items", "nextCursor"])
internal data class DiscoveryReviewPreview(
    @field:ArraySchema(maxItems = 3)
    val items: List<DiscoveryReviewCard>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@Schema(name = "ThemeDetail")
internal data class DiscoveryDetail(
    val theme: DiscoveryCard,
    val venue: DiscoveryVenue,
    val description: String,
    val sourceUrl: String,
    val verifiedAt: Instant,
    val recentReviews: DiscoveryReviewPreview,
)

internal fun DomainDetail.response(): DiscoveryDetail =
    DiscoveryDetail(
        card.response(),
        DiscoveryVenue(
            venue.venue.id.value,
            venue.venue.name,
            venue.venue.region,
            venue.address,
            venue.bookingUrl,
            venue.source.url,
            venue.source.verifiedAt,
        ),
        card.data.description,
        card.data.source.url,
        card.data.source.verifiedAt,
        DiscoveryReviewPreview(recentReviews.items.map { it.response() }, recentReviews.nextCursor),
    )
