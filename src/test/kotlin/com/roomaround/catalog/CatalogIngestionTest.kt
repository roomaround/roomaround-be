// 합성 기준 데이터의 최초 적재, 갱신, 실패와 기존 도메인 참조를 검증한다.
package com.roomaround.catalog

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.party.BookingRequest
import com.roomaround.party.Bookings
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PollResult
import com.roomaround.party.Reply
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.time.OffsetDateTime
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest
class CatalogIngestionTest {
    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var manager: PlatformTransactionManager

    private val source = VerifiedSource("https://example.org/synthetic", Instant.parse("2026-01-01T00:00:00Z"))

    private fun fixture(key: String): CatalogBatch {
        val region = RegionInput("SYNTH-$key", "합성 지역")
        val district = RegionInput("${region.code}-DISTRICT", "합성 구", region.code)
        val venues =
            (1..2).map { number ->
                VenueInput(
                    Venue(
                        VenueId(UUID.nameUUIDFromBytes("$key-venue-$number".toByteArray())),
                        "합성 지점 $number",
                        district.code,
                    ),
                    "합성 주소 $number",
                    source,
                    "https://example.org/reserve/$number",
                )
            }
        val themes =
            venues.mapIndexed { index, venue ->
                ThemeInput(
                    Theme(
                        ThemeId(UUID.nameUUIDFromBytes("$key-theme-$index".toByteArray())),
                        venue.venue.id,
                        "합성 테마",
                        3600,
                    ),
                    2..5,
                    source,
                    setOf("추리", "모험"),
                    "보통",
                    FearLevel.LOW,
                    "합성 설명",
                    "https://example.org/image.png",
                )
            }
        return CatalogBatch(listOf(district, region), venues, themes)
    }

    private fun member(): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "M" + id.value.toString().take(14)))
        return id
    }

    private fun updated(batch: CatalogBatch): CatalogBatch {
        val changedTheme =
            batch.themes
                .first()
                .theme
                .copy(name = "변경한 합성 테마", durationSeconds = 4200)
        val changedVenue =
            batch.venues
                .first()
                .venue
                .copy(name = "변경한 합성 지점")
        return batch.copy(
            venues =
                listOf(
                    batch.venues.first().copy(venue = changedVenue, bookingUrl = null),
                    batch.venues.last(),
                ),
            themes =
                listOf(
                    batch.themes.first().copy(
                        theme = changedTheme,
                        difficulty = null,
                        fear = null,
                        genres = emptySet(),
                    ),
                    batch.themes.last(),
                ),
        )
    }

    private fun assertUpdatedAttributes(batch: CatalogBatch) {
        val selected = batch.themes.first().theme
        val venue = batch.venues.first().venue
        val data = db.queryForMap("select * from theme where id=?", selected.id.value)
        assertEquals(2, data["min_players"])
        assertEquals(5, data["max_players"])
        assertEquals(source.url, data["source_url"])
        assertNull(data["difficulty"])
        assertNull(data["fear"])
        assertEquals(
            0,
            db.queryForObject("select cardinality(genres) from theme where id=?", Int::class.java, selected.id.value),
        )
        assertNull(db.queryForMap("select booking_url from venue where id=?", venue.id.value)["booking_url"])
        assertEquals(
            batch.regions.last().code,
            db.queryForObject("select parent_code from region where code=?", String::class.java, venue.region),
        )
    }

    private fun assertDistinctThemes(batch: CatalogBatch) {
        val themes = batch.themes.map { it.theme }
        val selected = themes.first()
        val venue = batch.venues.first().venue
        assertEquals(selected, catalog.theme(selected.id))
        assertEquals(batch.venues.last().venue, catalog.venueFor(themes.last().id))
        assertEquals(
            2,
            db.queryForObject(
                "select count(*) from theme where venue_id in (?,?)",
                Int::class.java,
                venue.id.value,
                batch.venues
                    .last()
                    .venue.id.value,
            ),
        )
    }

    @Test
    fun `합성 명부 재적재와 갱신은 검색 후보 및 투표와 예약의 테마 식별자를 보존한다`() {
        val batch = fixture("reference")
        ingestion.upsert(batch)
        ingestion.upsert(batch)
        val themes = batch.themes.map { it.theme }
        val selected = themes.first()
        val venue = batch.venues.first().venue
        assertDistinctThemes(batch)
        val candidateIds = themes.map { it.id }
        val owner = member()
        val guest = member()
        members.bookmark(owner, selected.id, true)
        val future = Instant.parse("2100-01-01T00:00:00Z")
        val party = parties.create(owner, 2, future)
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        val round = parties.recommend(party, owner, candidateIds)
        parties.startVote(party, owner, round.roundId)
        parties.vote(party, owner, round.roundId, selected.id)

        val updated = updated(batch)
        val changedTheme = updated.themes.first().theme
        val changedVenue = updated.venues.first().venue
        ingestion.upsert(updated)
        ingestion.upsert(updated)
        assertEquals(changedTheme, catalog.theme(selected.id))
        assertEquals(changedVenue, catalog.venueFor(selected.id))
        assertUpdatedAttributes(updated)
        assertEquals(setOf(selected.id), members.bookmarks(owner))
        assertEquals(
            candidateIds,
            parties
                .status(party, owner)
                .recommendation
                ?.candidates
                ?.toList(),
        )
        assertEquals(PollResult.Selected(selected.id), parties.vote(party, guest, round.roundId, selected.id))
        val booking =
            bookings.confirm(party, owner, BookingRequest(round.roundId, venue.id, future, 2, UUID.randomUUID()))
        assertEquals(changedVenue.name, booking.details.venueName)
        assertEquals(changedTheme.durationSeconds, booking.details.durationSeconds)
        val newer = source.copy(verifiedAt = source.verifiedAt.plusSeconds(86400))
        ingestion.upsert(
            batch.copy(
                venues = batch.venues.map { it.copy(source = newer) },
                themes = batch.themes.map { it.copy(source = newer) },
            ),
        )
        assertEquals(selected, catalog.theme(selected.id))
        assertEquals(booking, parties.status(party, owner).booking)
    }

    private fun assertRankable(batch: CatalogBatch) {
        val venue = batch.venues.first()
        val candidates =
            db.query(
                """select t.id,v.region_code,t.min_players,t.max_players,t.genres,t.difficulty,t.fear
                   from theme t join venue v on v.id=t.venue_id where v.region_code=?""",
                { result, _ ->
                    ThemeOption(
                        ThemeId(result.getObject("id", UUID::class.java)),
                        result.getString("region_code"),
                        result.getInt("min_players")..result.getInt("max_players"),
                        (result.getArray("genres").array as Array<*>).map { it as String }.toSet(),
                        result.getString("difficulty"),
                        result.getInt("fear"),
                    )
                },
                venue.venue.region,
            )
        assertEquals(
            batch.themes.map { it.theme.id }.toSet(),
            ThemeRanking
                .personal(
                    candidates,
                    setOf(venue.venue.region),
                    1,
                    Affinity(setOf("추리"), setOf("보통")),
                    emptySet(),
                ).toSet(),
        )
    }

    @Test
    fun `동시 재실행과 순서가 다른 입력에서 확인한 상세 값 및 추천 후보가 유지된다`() {
        val batch = fixture("concurrent")
        Executors.newFixedThreadPool(2).use { executor ->
            val first = executor.submit { ingestion.upsert(batch) }
            val second =
                executor.submit {
                    ingestion.upsert(
                        CatalogBatch(batch.regions.reversed(), batch.venues.reversed(), batch.themes.reversed()),
                    )
                }
            first.get(10, TimeUnit.SECONDS)
            second.get(10, TimeUnit.SECONDS)
        }
        val input = batch.themes.first()
        val venue = batch.venues.first()
        val row = db.queryForMap("select * from theme where id=?", input.theme.id.value)
        assertEquals(input.description, row["description"])
        assertEquals(input.imageUrl, row["image_url"])
        assertEquals(input.difficulty, row["difficulty"])
        assertEquals(input.fear?.rank, (row["fear"] as Number).toInt())
        val genres =
            db.queryForObject("select genres from theme where id=?", java.sql.Array::class.java, input.theme.id.value)
        assertEquals(input.genres, (checkNotNull(genres).array as Array<*>).toSet())
        val verifiedAt =
            db.queryForObject(
                "select verified_at from theme where id=?",
                OffsetDateTime::class.java,
                input.theme.id.value,
            )
        assertEquals(input.source.verifiedAt, verifiedAt?.toInstant())
        val venueRow = db.queryForMap("select * from venue where id=?", venue.venue.id.value)
        assertEquals(venue.address, venueRow["address"])
        assertEquals(venue.bookingUrl, venueRow["booking_url"])
        assertEquals(venue.source.url, venueRow["source_url"])
        assertEquals(
            batch.regions.first().name,
            db.queryForObject("select name from region where code=?", String::class.java, venue.venue.region),
        )
        assertRankable(batch)
    }

    @Test
    fun `예약 트랜잭션이 테마와 지점을 읽을 때 동시 갱신은 중간에 커밋하지 못한다`() {
        val batch = fixture("booking-lock")
        ingestion.upsert(batch)
        val theme = batch.themes.first().theme
        val venue = batch.venues.first().venue
        val updated = updated(batch)
        Executors.newSingleThreadExecutor().use { pool ->
            val pending =
                TransactionTemplate(manager).execute {
                    assertEquals(theme, catalog.theme(theme.id))
                    val refresh = pool.submit { ingestion.upsert(updated) }
                    await().pollInSameThread().atMost(10, TimeUnit.SECONDS).until {
                        db.queryForObject(
                            """select exists(select 1 from pg_locks
                               where not granted and pg_backend_pid()=any(pg_blocking_pids(pid)))""",
                            Boolean::class.java,
                        ) == true
                    }
                    assertEquals(venue, catalog.venueFor(theme.id))
                    refresh
                }
            checkNotNull(pending).get(10, TimeUnit.SECONDS)
        }
        val readOnly = TransactionTemplate(manager).apply { isReadOnly = true }
        assertEquals(updated.themes.first().theme, readOnly.execute { catalog.theme(theme.id) })
        assertEquals(updated.venues.first().venue, catalog.venueFor(theme.id))
    }

    @Test
    fun `유효하지 않은 명부는 적재 전에 거절한다`() {
        val batch = fixture("invalid")
        val theme = batch.themes.first()
        val venue = batch.venues.first()
        val region = batch.regions.first()
        val invalid =
            listOf(
                batch.copy(regions = listOf(region)),
                batch.copy(
                    regions = listOf(RegionInput("R".repeat(65), "합성 지역")),
                    venues = emptyList(),
                    themes = emptyList(),
                ),
                batch.copy(regions = listOf(region, batch.regions.last().copy(parentCode = region.code))),
                batch.copy(venues = listOf(venue, venue)),
                batch.copy(themes = listOf(theme, theme)),
                batch.copy(venues = listOf(batch.venues.last())),
                batch.copy(themes = listOf(theme.copy(players = IntRange.EMPTY))),
                batch.copy(themes = listOf(theme.copy(players = 0..4))),
                batch.copy(themes = listOf(theme.copy(genres = setOf("미확인")))),
                batch.copy(themes = listOf(theme.copy(difficulty = "상관없음"))),
                batch.copy(
                    themes = listOf(theme.copy(source = source.copy(verifiedAt = Instant.now().plusSeconds(60)))),
                ),
                batch.copy(
                    themes = listOf(theme.copy(source = source.copy(verifiedAt = source.verifiedAt.plusNanos(400)))),
                ),
                batch.copy(venues = listOf(venue.copy(bookingUrl = "file:///tmp/invalid"), batch.venues.last())),
                batch.copy(themes = listOf(theme.copy(source = source.copy(url = "https://user@example.org/theme")))),
            )
        invalid.forEach { assertThrows<IllegalArgumentException> { ingestion.upsert(it) } }
        assertNull(catalog.theme(theme.theme.id))
        assertEquals(0, db.queryForObject("select count(*) from region where code=?", Int::class.java, region.code))
    }

    @Test
    fun `기존 지점으로 다른 테마를 재지정하거나 오래된 자료를 적재하면 앞선 갱신도 취소한다`() {
        val batch = fixture("rollback")
        ingestion.upsert(batch)
        val theme = batch.themes.first()
        val venue = batch.venues.first()
        val changed =
            batch.copy(venues = listOf(venue.copy(venue = venue.venue.copy(name = "실패 갱신")), batch.venues.last()))
        val moved =
            theme.copy(
                theme =
                    theme.theme.copy(
                        venueId =
                            batch.venues
                                .last()
                                .venue.id,
                    ),
            )
        val older = theme.copy(source = source.copy(verifiedAt = source.verifiedAt.minusSeconds(1)))
        for (invalid in listOf(moved, older)) {
            assertThrows<IllegalArgumentException> { ingestion.upsert(changed.copy(themes = listOf(invalid))) }
            assertEquals(venue.venue, catalog.venueFor(theme.theme.id))
            assertEquals(theme.theme, catalog.theme(theme.theme.id))
        }
    }

    @Test
    fun `기존 Catalog 등록 행에 같은 UUID로 확인한 속성을 채운다`() {
        val batch = fixture("legacy")
        batch.venues.forEach { catalog.register(it.venue) }
        batch.themes.forEach { catalog.register(it.theme) }
        ingestion.upsert(batch)
        val theme = batch.themes.first()
        assertEquals(theme.theme, catalog.theme(theme.theme.id))
        assertEquals(
            theme.source.url,
            db.queryForObject("select source_url from theme where id=?", String::class.java, theme.theme.id.value),
        )
    }
}
