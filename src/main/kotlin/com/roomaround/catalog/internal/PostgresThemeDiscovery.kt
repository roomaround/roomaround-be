// 검증된 테마와 지점을 조건과 커서로 조회하고 공개 후기와 찜을 결합한다.
package com.roomaround.catalog.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.catalog.CatalogFilters
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.ReviewStats
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeDetail
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.ThemeSearch
import com.roomaround.catalog.ThemeViewer
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.catalog.preview
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

private val whitespace = CharRange(Char.MIN_VALUE, Char.MAX_VALUE).filter(Char::isWhitespace).joinToString("")

private const val VERIFIED = """
    from theme t join venue v on v.id=t.venue_id
    where t.verified_at is not null and v.verified_at is not null
      and t.min_players is not null and v.address is not null and t.description is not null
"""
private const val SELECT_THEME = """
    select t.*, v.name as venue_name, v.region_code, v.address, v.booking_url,
           v.source_url as venue_source, v.verified_at as venue_verified
    $VERIFIED
"""

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
internal class PostgresThemeDiscovery(
    private val db: NamedParameterJdbcTemplate,
    private val pages: CursorPages,
    private val reviews: PublicThemeReviews,
) : ThemeDiscovery {
    override fun filters(): CatalogFilters {
        val regions =
            db.jdbcTemplate.query(
                "select code,name,parent_code from region where name is not null order by code",
            ) { row, _ -> RegionInput(row.getString("code"), row.getString("name"), row.getString("parent_code")) }
        val sql = db.jdbcTemplate
        return CatalogFilters(
            regions,
            sql
                .queryForList(
                    "select distinct unnest(t.genres) $VERIFIED order by 1",
                    String::class.java,
                ).filterNotNull(),
            sql
                .queryForList(
                    "select distinct t.difficulty $VERIFIED and t.difficulty is not null order by 1",
                    String::class.java,
                ).filterNotNull(),
            sql.queryForObject("select max(t.max_players) $VERIFIED", Int::class.javaObjectType),
        )
    }

    override fun search(
        search: ThemeSearch,
        viewer: ThemeViewer?,
        cursor: String?,
        limit: Int?,
    ): CursorPage<ThemeCard> {
        val page =
            pages.page(
                CursorRequest(search.scope(viewer?.id), cursor, limit),
                authorize = {},
                fetch = { after, size -> fetch(search, after, size) },
                position = { CursorPosition(emptyList(), it.id.value.toString()) },
            )
        val stats = reviews.stats(page.items.map { it.id }.toSet())
        return CursorPage(page.items.map { it.card(viewer, stats) }, page.nextCursor)
    }

    override fun detail(
        id: ThemeId,
        viewer: ThemeViewer?,
    ): ThemeDetail? {
        val item =
            db
                .query("$SELECT_THEME and t.id=:id", mapOf("id" to id.value)) { row, _ -> row.item() }
                .singleOrNull() ?: return null
        val card = item.card(viewer, reviews.stats(setOf(id)))
        return ThemeDetail(card, item.venue, reviews.preview(id, viewer?.id, pages))
    }

    private fun fetch(
        search: ThemeSearch,
        after: CursorPosition?,
        size: Int,
    ): List<Item> {
        val args = mutableMapOf<String, Any?>("size" to size)
        val sql =
            buildString {
                append(SELECT_THEME)
                search.query?.let {
                    append(" and (strpos(lower(translate(t.name,:whitespace,'')), :q)>0")
                    append(" or strpos(lower(translate(v.name,:whitespace,'')), :q)>0)")
                    args["q"] = it
                    args["whitespace"] = whitespace
                }
                if (search.regions.isNotEmpty()) {
                    append(
                        """
                    and v.region_code in (
                        with recursive area(code) as (
                            select code from region where code in (:regions)
                            union select r.code from region r join area a on r.parent_code=a.code
                        ) select code from area
                    )
                    """.prependIndent(" "),
                    )
                    args["regions"] = search.regions
                }
                if (search.genres.isNotEmpty()) {
                    append(" and exists (select 1 from unnest(t.genres) g where g in (:genres))")
                    args["genres"] = search.genres
                }
                if (search.difficulties.isNotEmpty()) {
                    append(" and t.difficulty in (:levels)")
                    args["levels"] = search.difficulties
                }
                search.players?.let {
                    append(" and :players between t.min_players and t.max_players")
                    args["players"] = it
                }
                search.fearMax?.let {
                    append(" and t.fear<=:fear")
                    args["fear"] = it.rank
                }
                after?.let {
                    append(" and t.id > :id")
                    args["id"] = UUID.fromString(it.id)
                }
                append(" order by t.id limit :size")
            }
        return db.query(sql, args) { row, _ -> row.item() }
    }
}

private data class Item(
    val data: ThemeInput,
    val venue: VenueInput,
) {
    val id = data.theme.id

    fun card(
        viewer: ThemeViewer?,
        stats: Map<ThemeId, ReviewStats>,
    ) = ThemeCard(data, venue.venue, stats[id] ?: ReviewStats(), viewer?.bookmarks?.contains(id))
}

private fun ResultSet.item(): Item {
    val venueId = VenueId(getObject("venue_id", UUID::class.java))
    val venue =
        VenueInput(
            Venue(venueId, getString("venue_name"), getString("region_code")),
            getString("address"),
            VerifiedSource(getString("venue_source"), getTimestamp("venue_verified").toInstant()),
            getString("booking_url"),
        )
    val theme =
        Theme(
            ThemeId(getObject("id", UUID::class.java)),
            venueId,
            getString("name"),
            getObject("duration_seconds", Int::class.javaObjectType),
        )
    val data =
        ThemeInput(
            theme,
            getInt("min_players")..getInt("max_players"),
            VerifiedSource(getString("source_url"), getTimestamp("verified_at").toInstant()),
            (getArray("genres").array as Array<*>).filterIsInstance<String>().toSet(),
            getString("difficulty"),
            FearLevel.entries.singleOrNull { it.rank == getInt("fear") },
            getString("description"),
            getString("image_url"),
        )
    return Item(data, venue)
}
