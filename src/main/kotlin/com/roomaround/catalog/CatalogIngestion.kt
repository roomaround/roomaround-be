// 승인된 자료를 기준 데이터 묶음으로 전달하는 적재 계약을 정의한다.
package com.roomaround.catalog

import java.time.Instant

data class RegionInput(
    val code: String,
    val name: String,
    val parentCode: String? = null,
)

data class VerifiedSource(
    val url: String,
    val verifiedAt: Instant,
)

data class VenueInput(
    val venue: Venue,
    val address: String,
    val source: VerifiedSource,
    val bookingUrl: String? = null,
)

@Suppress("MagicNumber")
enum class FearLevel(
    val rank: Int,
    val label: String,
) {
    LOW(1, "낮음"),
    MEDIUM(2, "보통"),
    HIGH(3, "높음"),
}

data class ThemeInput(
    val theme: Theme,
    val players: IntRange,
    val source: VerifiedSource,
    val genres: Set<String> = emptySet(),
    val difficulty: String? = null,
    val fear: FearLevel? = null,
    val description: String = "",
    val imageUrl: String? = null,
)

data class CatalogBatch(
    val regions: List<RegionInput>,
    val venues: List<VenueInput>,
    val themes: List<ThemeInput>,
)

interface CatalogIngestion {
    fun upsert(batch: CatalogBatch)
}
