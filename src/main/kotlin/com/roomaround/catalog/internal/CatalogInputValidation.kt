// 입력 묶음의 참조와 값의 의미를 검사하고 부모 지역부터 정렬한다.
package com.roomaround.catalog.internal

import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import java.net.URI
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale

internal object CatalogInputValidation {
    private const val MAX_GENRES = 50
    private const val MAX_LABEL_LENGTH = 64
    private val unknown = setOf("상관없음", "미확인", "알 수 없음", "unknown", "n/a", "null", "-")

    fun orderedRegions(batch: CatalogBatch): List<RegionInput> {
        val regions = batch.regions.associateBy { it.code }
        require(regions.size == batch.regions.size) { "Duplicate region code" }
        val venues = batch.venues.associateBy { it.venue.id }
        require(venues.size == batch.venues.size) { "Duplicate venue ID" }
        require(
            batch.themes
                .map { it.theme.id }
                .toSet()
                .size == batch.themes.size,
        ) { "Duplicate theme ID" }

        val now = Instant.now()
        batch.regions.forEach {
            require(known(it.code) && it.code.length <= MAX_LABEL_LENGTH && known(it.name)) { "Invalid region" }
        }
        batch.venues.forEach {
            require(it.venue.region in regions) { "Missing venue region" }
            validate(it, now)
        }
        batch.themes.forEach {
            require(it.theme.venueId in venues) { "Missing theme venue" }
            validate(it, now)
        }

        val ordered = linkedSetOf<RegionInput>()
        for (region in batch.regions) {
            val path = linkedSetOf<RegionInput>()
            var current = region
            while (current !in ordered) {
                require(path.add(current)) { "Region cycle" }
                val parent = current.parentCode ?: break
                current = requireNotNull(regions[parent]) { "Missing parent region" }
            }
            ordered.addAll(path.reversed())
        }
        val depths = mutableMapOf<String, Int>()
        ordered.forEach { depths[it.code] = it.parentCode?.let { parent -> depths.getValue(parent) + 1 } ?: 0 }
        return ordered.sortedWith(compareBy<RegionInput> { depths.getValue(it.code) }.thenBy { it.code })
    }

    private fun validate(
        input: VenueInput,
        now: Instant,
    ) {
        require(known(input.venue.name) && known(input.address)) { "Invalid venue name or address" }
        input.bookingUrl?.let(::validateUrl)
        validateSource(input.source, now)
    }

    private fun validate(
        input: ThemeInput,
        now: Instant,
    ) {
        require(known(input.theme.name)) { "Invalid theme name" }
        require(!input.players.isEmpty() && input.players.first > 0) { "Invalid player range" }
        require(input.genres.size <= MAX_GENRES && input.genres.all { known(it) && it.length <= MAX_LABEL_LENGTH }) {
            "Invalid genres"
        }
        require(input.difficulty == null || (known(input.difficulty) && input.difficulty.length <= MAX_LABEL_LENGTH)) {
            "Invalid difficulty"
        }
        input.imageUrl?.let(::validateUrl)
        validateSource(input.source, now)
    }

    private fun known(value: String): Boolean =
        value.isNotBlank() && value == value.trim() &&
            value.lowercase(Locale.ROOT) !in unknown && !value.contains('\u0000')

    private fun validateSource(
        source: VerifiedSource,
        now: Instant,
    ) {
        validateUrl(source.url)
        require(!source.verifiedAt.isAfter(now)) { "Verification time is in the future" }
        require(source.verifiedAt == source.verifiedAt.truncatedTo(ChronoUnit.MICROS)) {
            "Unsupported verification precision"
        }
    }

    private fun validateUrl(value: String) {
        val uri = URI.create(value)
        require(uri.scheme in listOf("http", "https") && uri.host != null && uri.userInfo == null) { "Invalid URL" }
    }
}
