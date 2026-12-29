// 공개 테마 후기 작성·파티 후기 작성·상세·공유 프레임 조회·수정과 내 후기 목록을 PostgreSQL에서 처리한다.
package com.roomaround.community.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.PublicReview
import com.roomaround.catalog.ThemeId
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.ManualReviewInput
import com.roomaround.community.PostAuthorRequired
import com.roomaround.community.PostMissing
import com.roomaround.community.PostStateConflict
import com.roomaround.community.ReviewAlreadyExists
import com.roomaround.community.ReviewEditInput
import com.roomaround.community.ReviewEntry
import com.roomaround.community.ReviewFrame
import com.roomaround.community.ReviewNotFinished
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.Booking
import com.roomaround.party.BookingRef
import com.roomaround.party.Bookings
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PartySnapshots
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

private const val MAX_REVIEW_TITLE = 80
private const val MAX_REVIEW_BODY = 3000
private const val MIN_HALF_STARS = 1
private const val MAX_HALF_STARS = 10

@Service
@Transactional
internal class PostgresThemeReviews(
    private val db: NamedParameterJdbcTemplate,
    private val catalog: Catalog,
    private val profiles: PublicMemberProfiles,
    private val pages: CursorPages,
    private val parties: PartySnapshots,
    private val bookings: Bookings,
) : ThemeReviews {
    override fun writeManual(
        actor: MemberId,
        themeId: ThemeId,
        input: ManualReviewInput,
    ): ReviewEntry {
        val title = normalizePostText(input.title, MAX_REVIEW_TITLE)
        val body = normalizePostText(input.body, MAX_REVIEW_BODY)
        if (input.halfStars !in MIN_HALF_STARS..MAX_HALF_STARS) throw InvalidPostRequest()
        if (catalog.theme(themeId) == null) throw PostMissing()

        val id = UUID.randomUUID()
        val inserted =
            db.update(
                """
                insert into post(id, author_id, request_id, title, body)
                values (:id, :author, :requestId, :title, :body)
                on conflict (author_id, request_id) do nothing
                """.trimIndent(),
                mapOf(
                    "id" to id,
                    "author" to actor.value,
                    "requestId" to input.requestId,
                    "title" to title,
                    "body" to body,
                ),
            )
        if (inserted == 0) {
            return replayOrConflict(actor, themeId, input.copy(title = title, body = body))
        }
        db.update(
            """
            insert into review(post_id, author_id, party_id, theme_id, half_stars)
            values (:postId, :author, null, :themeId, :halfStars)
            """.trimIndent(),
            mapOf(
                "postId" to id,
                "author" to actor.value,
                "themeId" to themeId.value,
                "halfStars" to input.halfStars,
            ),
        )
        val saved = checkNotNull(db.loadPost(id, activeOnly = false, lock = false))
        return saved.toReviewEntry(visiblePartyId = null)
    }

    override fun writeParty(
        actor: MemberId,
        ref: BookingRef,
        input: ManualReviewInput,
    ): ReviewEntry {
        val title = normalizePostText(input.title, MAX_REVIEW_TITLE)
        val body = normalizePostText(input.body, MAX_REVIEW_BODY)
        if (input.halfStars !in MIN_HALF_STARS..MAX_HALF_STARS) throw InvalidPostRequest()
        val booking = bookings.loadReviewableBooking(ref, actor)

        val id = UUID.randomUUID()
        val inserted =
            db.update(
                """
                insert into post(id, author_id, request_id, title, body)
                values (:id, :author, :requestId, :title, :body)
                on conflict (author_id, request_id) do nothing
                """.trimIndent(),
                mapOf(
                    "id" to id,
                    "author" to actor.value,
                    "requestId" to input.requestId,
                    "title" to title,
                    "body" to body,
                ),
            )
        if (inserted == 0) {
            return replayOrConflict(
                actor = actor,
                partyId = ref.partyId,
                themeId = booking.themeId,
                input = input.copy(title = title, body = body),
            )
        }
        val reviewInserted =
            db.update(
                """
                insert into review(post_id, author_id, party_id, theme_id, half_stars)
                values (:postId, :author, :partyId, :themeId, :halfStars)
                on conflict (author_id, party_id) do nothing
                """.trimIndent(),
                mapOf(
                    "postId" to id,
                    "author" to actor.value,
                    "partyId" to ref.partyId.value,
                    "themeId" to booking.themeId.value,
                    "halfStars" to input.halfStars,
                ),
            )
        if (reviewInserted == 0) {
            throw ReviewAlreadyExists()
        }
        val saved = checkNotNull(db.loadPost(id, activeOnly = false, lock = false))
        return saved.toReviewEntry(visiblePartyId = ref.partyId)
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun frame(
        actor: MemberId,
        postId: UUID,
    ): ReviewFrame {
        val row = db.loadPost(postId, activeOnly = true, lock = false) ?: throw PostMissing()
        if (row.reviewPostId == null) throw PostMissing()
        if (row.author != actor) throw PostAuthorRequired()
        val rawPartyId = row.reviewPartyId ?: throw PostStateConflict()
        val halfStars = row.halfStars ?: throw PostStateConflict()
        val themeId = ThemeId(row.reviewThemeId ?: throw PostStateConflict())
        val booking =
            parties
                .participating(actor, PartyId(rawPartyId))
                .singleOrNull()
                ?.status
                ?.booking
                ?: throw PostStateConflict()
        val theme = catalog.theme(themeId) ?: throw PostStateConflict()
        val author = profiles.findAll(setOf(actor))[actor] ?: throw PostStateConflict()
        return ReviewFrame(
            title = row.title,
            themeName = theme.name,
            venueName = booking.details.venueName,
            playedAt = booking.details.scheduledAt,
            halfStars = halfStars,
            nickname = author.nickname,
        )
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun get(
        viewer: MemberId?,
        postId: UUID,
    ): ReviewEntry {
        val row = db.loadPost(postId, activeOnly = true, lock = false) ?: throw PostMissing()
        if (row.reviewPostId == null) throw PostMissing()
        val visiblePartyId =
            row.reviewPartyId?.let { rawPartyId ->
                val partyId = PartyId(rawPartyId)
                when {
                    viewer == null -> null
                    viewer == row.author -> partyId
                    parties.participating(viewer, partyId).isNotEmpty() -> partyId
                    else -> null
                }
            }
        return row.toReviewEntry(visiblePartyId)
    }

    override fun edit(
        actor: MemberId,
        postId: UUID,
        input: ReviewEditInput,
    ): ReviewEntry {
        val title = normalizePostText(input.title, MAX_REVIEW_TITLE)
        val body = normalizePostText(input.body, MAX_REVIEW_BODY)
        if (input.halfStars !in MIN_HALF_STARS..MAX_HALF_STARS) throw InvalidPostRequest()

        val existing = db.loadPost(postId, activeOnly = true, lock = true) ?: throw PostMissing()
        if (existing.author != actor) throw PostAuthorRequired()
        if (existing.reviewPostId == null) throw PostStateConflict()

        db.update(
            "update post set title = :title, body = :body where id = :id",
            mapOf("title" to title, "body" to body, "id" to postId),
        )
        db.update(
            "update review set half_stars = :halfStars where post_id = :id",
            mapOf("halfStars" to input.halfStars, "id" to postId),
        )
        val updated = checkNotNull(db.loadPost(postId, activeOnly = true, lock = false))
        return updated.toReviewEntry(visiblePartyId = updated.reviewPartyId?.let(::PartyId))
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun myReviews(
        actor: MemberId,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PublicReview> {
        val scope = CursorScope("myReviews", actor.value, emptyMap(), "createdAt desc,postId desc")
        val page =
            pages.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> fetchMyReviews(actor, after, size) },
                position = { CursorPosition(listOf(it.createdAt.toString()), it.postId.toString()) },
            )
        val authors = profiles.findAll(page.items.map { it.authorId }.toSet())
        return CursorPage(
            page.items.map { row ->
                val author = checkNotNull(authors[row.authorId])
                PublicReview(
                    postId = row.postId,
                    authorId = author.id,
                    authorNickname = author.nickname,
                    authorAvatarUrl = author.avatarUrl,
                    themeId = row.themeId,
                    title = row.title,
                    halfStars = row.halfStars,
                    createdAt = row.createdAt,
                    partyLinked = row.partyLinked,
                )
            },
            page.nextCursor,
        )
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun myReviewCount(actor: MemberId): Long =
        db.queryForObject(
            """
            select count(*)
            from review r
            join post p on p.id = r.post_id
            join public_member_profile a on a.id = p.author_id
            where p.author_id = :actor and p.deleted_at is null and p.created_at is not null
            """.trimIndent(),
            mapOf("actor" to actor.value),
            Long::class.java,
        ) ?: 0L

    private fun replayOrConflict(
        actor: MemberId,
        themeId: ThemeId,
        input: ManualReviewInput,
        partyId: PartyId? = null,
    ): ReviewEntry {
        val existing =
            db
                .query(
                    "$SELECT_ALL_POSTS where p.author_id = :author and p.request_id = :requestId",
                    mapOf("author" to actor.value, "requestId" to input.requestId),
                ) { row, _ -> row.toPostRow() }
                .singleOrNull()
        val matches =
            existing != null &&
                existing.deletedAt == null &&
                existing.createdAt != null &&
                existing.reviewPostId != null &&
                existing.reviewPartyId == partyId?.value &&
                existing.reviewThemeId == themeId.value &&
                existing.title == input.title &&
                existing.body == input.body &&
                existing.halfStars == input.halfStars
        if (!matches) throw PostStateConflict()
        return checkNotNull(existing).toReviewEntry(visiblePartyId = partyId)
    }

    private fun fetchMyReviews(
        actor: MemberId,
        after: CursorPosition?,
        limit: Int,
    ): List<PostgresThemeReviewsMyReviewRow> {
        val params = mutableMapOf<String, Any>("actor" to actor.value, "size" to limit)
        val boundary =
            after
                ?.let {
                    params["createdAt"] = Instant.parse(it.values.single()).atOffset(ZoneOffset.UTC)
                    params["postId"] = UUID.fromString(it.id)
                    "and (p.created_at, p.id) < (:createdAt, :postId)"
                }.orEmpty()
        return db.query(
            """
            select p.id, p.author_id, p.title, p.created_at, r.theme_id, r.half_stars,
                   (r.party_id is not null) as party_linked
            from review r
            join post p on p.id = r.post_id
            join public_member_profile a on a.id = p.author_id
            where p.author_id = :actor and p.deleted_at is null and p.created_at is not null $boundary
            order by p.created_at desc, p.id desc
            limit :size
            """.trimIndent(),
            params,
        ) { row, _ -> row.toMyReviewRow() }
    }
}

private fun Bookings.loadReviewableBooking(
    ref: BookingRef,
    actor: MemberId,
): Booking =
    try {
        reviewBooking(ref, actor)
    } catch (_: PartyConflict) {
        throw ReviewNotFinished()
    } catch (failure: PartyMissing) {
        throw failure
    } catch (_: IllegalArgumentException) {
        throw PartyMissing()
    }

private fun PostRow.toReviewEntry(visiblePartyId: PartyId?): ReviewEntry =
    ReviewEntry(
        postId = id,
        author = author,
        themeId = ThemeId(checkNotNull(reviewThemeId)),
        title = title,
        body = body,
        halfStars = halfStars,
        createdAt = checkNotNull(createdAt),
        partyLinked = reviewPartyId != null,
        partyId = visiblePartyId,
    )

private fun ResultSet.toMyReviewRow(): PostgresThemeReviewsMyReviewRow =
    PostgresThemeReviewsMyReviewRow(
        postId = getObject("id", UUID::class.java),
        authorId = MemberId(getObject("author_id", UUID::class.java)),
        themeId = ThemeId(getObject("theme_id", UUID::class.java)),
        title = getString("title"),
        halfStars = getObject("half_stars", Int::class.javaObjectType),
        createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        partyLinked = getBoolean("party_linked"),
    )

private data class PostgresThemeReviewsMyReviewRow(
    val postId: UUID,
    val authorId: MemberId,
    val themeId: ThemeId,
    val title: String,
    val halfStars: Int?,
    val createdAt: Instant,
    val partyLinked: Boolean,
)
