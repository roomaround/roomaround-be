// 지역, 지점과 테마를 한 트랜잭션에서 안정적인 식별자로 갱신한다.
package com.roomaround.catalog.internal

import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.VenueInput
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.time.ZoneOffset

@Service
@Transactional
internal class PostgresCatalogIngestion(
    private val db: JdbcTemplate,
) : CatalogIngestion {
    override fun upsert(batch: CatalogBatch) {
        val snapshot =
            CatalogBatch(
                batch.regions.toList(),
                batch.venues.toList(),
                batch.themes.map { it.copy(genres = it.genres.toSet()) },
            )
        val regions = CatalogInputValidation.orderedRegions(snapshot)
        regions.forEach(::upsertRegion)
        snapshot.venues.sortedBy { it.venue.id.value }.forEach(::upsertVenue)
        snapshot.themes.sortedBy { it.theme.id.value }.forEach(::upsertTheme)
    }

    private fun upsertRegion(region: RegionInput) {
        val written =
            db.update(
                """insert into region(code,name,parent_code) values (?,?,?)
                   on conflict(code) do update set name=excluded.name,parent_code=excluded.parent_code
                   where region.parent_code is not distinct from excluded.parent_code
                      or (region.name is null and region.parent_code is null)""",
                region.code,
                region.name,
                region.parentCode,
            )
        require(written == 1) { "Region parent changed" }
    }

    private fun upsertVenue(input: VenueInput) {
        val venue = input.venue
        val written =
            db.update(
                """insert into venue(id,name,region_code,address,booking_url,source_url,verified_at) values (?,?,?,?,?,?,?)
                   on conflict(id) do update set name=excluded.name,region_code=excluded.region_code,
                     address=excluded.address,booking_url=excluded.booking_url,source_url=excluded.source_url,
                     verified_at=excluded.verified_at
                   where venue.verified_at is null or venue.verified_at <= excluded.verified_at""",
                venue.id.value,
                venue.name,
                venue.region,
                input.address,
                input.bookingUrl,
                input.source.url,
                input.source.verifiedAt.atOffset(ZoneOffset.UTC),
            )
        require(written == 1) { "Older venue verification" }
    }

    private fun upsertTheme(input: ThemeInput) {
        val theme = input.theme
        val written =
            db.update(
                """insert into theme(id,venue_id,name,duration_seconds,description,image_url,genres,difficulty,fear,
                     min_players,max_players,source_url,verified_at) values (?,?,?,?,?,?,?,?,?,?,?,?,?)
                   on conflict(id) do update set name=excluded.name,duration_seconds=excluded.duration_seconds,
                     description=excluded.description,image_url=excluded.image_url,genres=excluded.genres,
                     difficulty=excluded.difficulty,fear=excluded.fear,min_players=excluded.min_players,
                     max_players=excluded.max_players,source_url=excluded.source_url,verified_at=excluded.verified_at
                   where theme.venue_id=excluded.venue_id
                     and (theme.verified_at is null or theme.verified_at <= excluded.verified_at)""",
                theme.id.value,
                theme.venueId.value,
                theme.name,
                theme.durationSeconds,
                input.description,
                input.imageUrl,
                input.genres.sorted().toTypedArray(),
                input.difficulty,
                input.fear?.rank,
                input.players.first,
                input.players.last,
                input.source.url,
                input.source.verifiedAt.atOffset(ZoneOffset.UTC),
            )
        require(written == 1) { "Theme venue changed or verification is older" }
    }
}
