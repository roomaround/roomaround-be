// 게시글과 모집글 레코드의 PostgreSQL 조회·갱신과 행 변환을 담당한다.
package com.roomaround.community.internal

import com.roomaround.api.CursorPosition
import com.roomaround.catalog.ThemeId
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.InvalidRecruitmentCapacity
import com.roomaround.community.PostArticle
import com.roomaround.community.PostCategory
import com.roomaround.community.PostCursorInvalid
import com.roomaround.community.PostRecruitment
import com.roomaround.community.PostReview
import com.roomaround.community.PostStateConflict
import com.roomaround.community.PostSummary
import com.roomaround.community.RecruitmentSpec
import com.roomaround.community.RecruitmentStatus
import com.roomaround.member.MemberId
import com.roomaround.party.PartyId
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import java.sql.ResultSet
import java.sql.Types
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit
import java.util.UUID

internal const val SELECT_POST_COLUMNS = """
    select p.id, p.author_id, p.title, p.body, p.created_at, p.deleted_at,
           r.post_id as review_post_id, r.party_id as review_party_id,
           r.theme_id as review_theme_id, r.half_stars,
           pr.post_id as recruitment_post_id, pr.theme_id as recruitment_theme_id,
           pr.party_id as recruitment_party_id, pr.expected_at,
           pr.additional_players, pr.closed_at
"""

internal const val SELECT_ALL_POSTS = """
    $SELECT_POST_COLUMNS
    from post p
    left join review r on r.post_id = p.id
    left join post_recruitment pr on pr.post_id = p.id
"""

internal const val SELECT_ACTIVE_POSTS = """
    $SELECT_POST_COLUMNS
    from post p
    join public_member_profile a on a.id = p.author_id
    left join review r on r.post_id = p.id
    left join post_recruitment pr on pr.post_id = p.id
    where p.deleted_at is null and p.created_at is not null
"""

internal fun NamedParameterJdbcTemplate.saveRecruitment(
    postId: UUID,
    spec: RecruitmentSpec,
    insert: Boolean,
) {
    val sql =
        if (insert) {
            """
            insert into post_recruitment(post_id, theme_id, party_id, expected_at, additional_players)
            values (:postId, :themeId, :partyId, :expectedAt, :additionalPlayers)
            """.trimIndent()
        } else {
            """
            update post_recruitment
            set theme_id = :themeId, party_id = :partyId, expected_at = :expectedAt,
                additional_players = :additionalPlayers
            where post_id = :postId
            """.trimIndent()
        }
    update(sql, recruitmentParams(postId, spec))
}

private fun recruitmentParams(
    postId: UUID,
    spec: RecruitmentSpec,
): MapSqlParameterSource =
    MapSqlParameterSource()
        .addValue("postId", postId)
        .addValue("themeId", spec.themeId.value)
        .addValue("partyId", spec.partyId?.value, Types.OTHER)
        .addValue("expectedAt", spec.expectedAt.atOffset(ZoneOffset.UTC))
        .addValue("additionalPlayers", spec.additionalPlayers)

internal fun NamedParameterJdbcTemplate.loadPost(
    id: UUID,
    activeOnly: Boolean,
    lock: Boolean,
): PostRow? {
    val base = if (activeOnly) "$SELECT_ACTIVE_POSTS and p.id = :id" else "$SELECT_ALL_POSTS where p.id = :id"
    val suffix = if (lock) " for update of p" else ""
    return query("$base$suffix", mapOf("id" to id)) { row, _ -> row.toPostRow() }.singleOrNull()
}

internal fun NamedParameterJdbcTemplate.postCommentCounts(ids: Set<UUID>): Map<UUID, Int> {
    if (ids.isEmpty()) return emptyMap()
    return query(
        """
        select post_id, count(*) as cnt
        from post_comment
        where post_id in (:ids) and deleted_at is null
        group by post_id
        """.trimIndent(),
        mapOf("ids" to ids),
    ) { row, _ -> row.getObject("post_id", UUID::class.java) to row.getInt("cnt") }.toMap()
}

internal fun NamedParameterJdbcTemplate.clockNow(): Instant =
    checkNotNull(jdbcOperations.queryForObject("select clock_timestamp()", OffsetDateTime::class.java)).toInstant()

internal fun validateEditType(
    existing: PostRow,
    recruitment: RecruitmentSpec?,
): RecruitmentSpec? =
    when (existing.category) {
        PostCategory.REVIEW -> {
            throw PostStateConflict()
        }

        PostCategory.GENERAL -> {
            if (recruitment != null) throw PostStateConflict()
            null
        }

        PostCategory.RECRUITMENT -> {
            if (existing.recruitmentClosedAt != null || recruitment == null) throw PostStateConflict()
            recruitment.normalized()
        }
    }

internal fun normalizePostText(
    raw: String,
    maxCodePoints: Int,
): String {
    if ('\u0000' in raw) throw InvalidPostRequest()
    val trimmed = raw.trim()
    val count = trimmed.codePointCount(0, trimmed.length)
    if (count !in 1..maxCodePoints) throw InvalidPostRequest()
    return trimmed
}

internal fun RecruitmentSpec.normalized(): RecruitmentSpec {
    if (additionalPlayers < 1) throw InvalidRecruitmentCapacity()
    return copy(expectedAt = expectedAt.truncatedTo(ChronoUnit.MICROS))
}

internal fun parsePostCursor(position: CursorPosition): Pair<Instant, UUID> =
    try {
        if (position.values.size != 1) throw PostCursorInvalid()
        val createdAt = Instant.parse(position.values.single() ?: throw PostCursorInvalid())
        val id = UUID.fromString(position.id)
        createdAt to id
    } catch (_: IllegalArgumentException) {
        throw PostCursorInvalid()
    } catch (_: DateTimeParseException) {
        throw PostCursorInvalid()
    }

internal data class PostRow(
    val id: UUID,
    val author: MemberId,
    val title: String,
    val body: String,
    val createdAt: Instant?,
    val deletedAt: Instant?,
    val reviewPostId: UUID?,
    val reviewPartyId: UUID?,
    val reviewThemeId: UUID?,
    val halfStars: Int?,
    val recruitmentPostId: UUID?,
    val recruitmentThemeId: UUID?,
    val recruitmentPartyId: UUID?,
    val recruitmentExpectedAt: Instant?,
    val recruitmentAdditionalPlayers: Int?,
    val recruitmentClosedAt: Instant?,
) {
    val category: PostCategory =
        when {
            reviewPostId != null -> PostCategory.REVIEW
            recruitmentPostId != null -> PostCategory.RECRUITMENT
            else -> PostCategory.GENERAL
        }

    fun matchesRecruitment(spec: RecruitmentSpec?): Boolean =
        if (spec == null) {
            recruitmentPostId == null
        } else {
            recruitmentPostId != null &&
                recruitmentThemeId == spec.themeId.value &&
                recruitmentPartyId == spec.partyId?.value &&
                recruitmentExpectedAt == spec.expectedAt &&
                recruitmentAdditionalPlayers == spec.additionalPlayers
        }

    fun toSummary(
        commentCount: Int,
        now: Instant,
    ): PostSummary {
        val recruitment =
            if (recruitmentPostId != null) {
                val expectedAt = checkNotNull(recruitmentExpectedAt)
                val status =
                    when {
                        recruitmentClosedAt != null -> RecruitmentStatus.CLOSED
                        expectedAt <= now -> RecruitmentStatus.EXPIRED
                        else -> RecruitmentStatus.OPEN
                    }
                PostRecruitment(
                    ThemeId(checkNotNull(recruitmentThemeId)),
                    expectedAt,
                    checkNotNull(recruitmentAdditionalPlayers),
                    recruitmentPartyId?.let(::PartyId),
                    status,
                )
            } else {
                null
            }
        return PostSummary(id, author, category, title, checkNotNull(createdAt), commentCount, recruitment)
    }

    fun toArticle(
        commentCount: Int,
        now: Instant,
    ): PostArticle {
        val review =
            if (reviewPostId != null) {
                PostReview(
                    postId = id,
                    themeId = ThemeId(checkNotNull(reviewThemeId)),
                    halfStars = halfStars,
                    partyLinked = reviewPartyId != null,
                )
            } else {
                null
            }
        return PostArticle(toSummary(commentCount, now), body, review)
    }
}

internal fun ResultSet.toPostRow(): PostRow =
    PostRow(
        id = getObject("id", UUID::class.java),
        author = MemberId(getObject("author_id", UUID::class.java)),
        title = getString("title"),
        body = getString("body"),
        createdAt = getObject("created_at", OffsetDateTime::class.java)?.toInstant(),
        deletedAt = getObject("deleted_at", OffsetDateTime::class.java)?.toInstant(),
        reviewPostId = getObject("review_post_id", UUID::class.java),
        reviewPartyId = getObject("review_party_id", UUID::class.java),
        reviewThemeId = getObject("review_theme_id", UUID::class.java),
        halfStars = getObject("half_stars", Int::class.javaObjectType),
        recruitmentPostId = getObject("recruitment_post_id", UUID::class.java),
        recruitmentThemeId = getObject("recruitment_theme_id", UUID::class.java),
        recruitmentPartyId = getObject("recruitment_party_id", UUID::class.java),
        recruitmentExpectedAt = getObject("expected_at", OffsetDateTime::class.java)?.toInstant(),
        recruitmentAdditionalPlayers = getObject("additional_players", Int::class.javaObjectType),
        recruitmentClosedAt = getObject("closed_at", OffsetDateTime::class.java)?.toInstant(),
    )
