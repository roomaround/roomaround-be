// 활성 공개 작성자의 후기 별점과 확인된 작성일의 최신 목록을 조회한다.
package com.roomaround.community.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.PublicReview
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.ReviewStats
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.reviewScope
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
internal class PostgresPublicThemeReviews(
    private val db: NamedParameterJdbcTemplate,
    private val catalog: Catalog,
    private val profiles: PublicMemberProfiles,
    private val pages: CursorPages,
) : PublicThemeReviews {
    override fun stats(ids: Set<ThemeId>): Map<ThemeId, ReviewStats> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .query(
                """
                select r.theme_id, count(*) as total, round(avg(r.half_stars))/2.0 as stars
                from review r
                join post p on p.id=r.post_id
                join public_member_profile a on a.id=r.author_id
                where r.theme_id in (:ids) and p.deleted_at is null group by r.theme_id
                """.trimIndent(),
                mapOf("ids" to ids.map { it.value }),
            ) { row, _ ->
                ThemeId(row.getObject("theme_id", UUID::class.java)) to
                    ReviewStats(row.getLong("total"), row.getBigDecimal("stars")?.toDouble())
            }.toMap()
    }

    override fun page(
        id: ThemeId,
        viewer: UUID?,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PublicReview> {
        val page =
            pages.page(
                CursorRequest(reviewScope(id, viewer), cursor, limit),
                authorize = {
                    if (catalog.theme(id) == null) throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
                },
                fetch = { after, size -> fetch(id, after, size) },
                position = { CursorPosition(listOf(it.createdAt.toString()), it.postId.toString()) },
            )
        val authors = profiles.findAll(page.items.map { it.authorId }.toSet())
        return CursorPage(
            page.items.map { row ->
                val author = checkNotNull(authors[row.authorId])
                PublicReview(
                    row.postId,
                    author.id,
                    author.nickname,
                    author.avatarUrl,
                    id,
                    row.title,
                    row.halfStars,
                    row.createdAt,
                    row.partyLinked,
                )
            },
            page.nextCursor,
        )
    }

    private fun fetch(
        id: ThemeId,
        after: CursorPosition?,
        limit: Int,
    ): List<ReviewRow> {
        val params = mutableMapOf<String, Any>("theme" to id.value, "size" to limit)
        val boundary =
            after
                ?.let {
                    params["createdAt"] = Instant.parse(it.values.single()).atOffset(ZoneOffset.UTC)
                    params["postId"] = UUID.fromString(it.id)
                    "and (p.created_at,p.id)<(:createdAt,:postId)"
                }.orEmpty()
        return db.query(
            """
            select p.id,p.author_id,p.title,p.created_at,r.half_stars,(r.party_id is not null) as party_linked
            from review r join post p on p.id=r.post_id join public_member_profile a on a.id=r.author_id
            where r.theme_id=:theme and p.deleted_at is null and p.created_at is not null $boundary
            order by p.created_at desc,p.id desc limit :size
            """.trimIndent(),
            params,
        ) { row, _ -> row.review() }
    }

    private fun ResultSet.review() =
        ReviewRow(
            getObject("id", UUID::class.java),
            MemberId(getObject("author_id", UUID::class.java)),
            getString("title"),
            getObject("half_stars", Int::class.javaObjectType),
            getObject("created_at", OffsetDateTime::class.java).toInstant(),
            getBoolean("party_linked"),
        )

    private data class ReviewRow(
        val postId: UUID,
        val authorId: MemberId,
        val title: String,
        val halfStars: Int?,
        val createdAt: Instant,
        val partyLinked: Boolean,
    )
}
