// 게시글 댓글과 내 댓글 목록의 조회, 작성, 수정 및 소프트 삭제를 PostgreSQL에서 처리한다.
package com.roomaround.community.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.community.CommentAuthorRequired
import com.roomaround.community.CommentCursorInvalid
import com.roomaround.community.CommentMissing
import com.roomaround.community.InvalidCommentRequest
import com.roomaround.community.PostComment
import com.roomaround.community.PostComments
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeParseException
import java.util.UUID

private const val MAX_COMMENT_BODY = 500

@Service
@Transactional
internal class PostgresPostComments(
    private val db: NamedParameterJdbcTemplate,
    private val pages: CursorPages,
    private val blocks: MemberBlocks,
    private val profiles: PublicMemberProfiles,
) : PostComments {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun list(
        actor: MemberId,
        postId: UUID,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PostComment> {
        requireAccessiblePost(actor, postId)
        val blocked = blocks.blockedRelations(actor)
        val scope =
            CursorScope(
                target = "post-comments",
                viewer = actor.value,
                filters = mapOf("postId" to listOf(postId.toString())),
                sort = "createdAt desc,id desc",
            )
        val page =
            pages.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> fetchPostComments(postId, after, size) },
                position = { CursorPosition(listOf(it.createdAt.toString()), it.id.toString()) },
            )
        val candidateAuthors =
            page.items
                .asSequence()
                .filter { it.deletedAt == null && (it.author == actor || it.author !in blocked) }
                .map { it.author }
                .toSet()
        val activeAuthors = if (candidateAuthors.isEmpty()) emptySet() else profiles.findAll(candidateAuthors).keys
        val items =
            page.items.map { row ->
                val hidden =
                    row.deletedAt != null ||
                        (row.author != actor && row.author in blocked) ||
                        row.author !in activeAuthors
                if (hidden) {
                    PostComment(
                        id = row.id,
                        postId = row.postId,
                        author = null,
                        body = null,
                        createdAt = row.createdAt,
                        mine = false,
                        deleted = true,
                    )
                } else {
                    row.toComment(actor)
                }
            }
        return CursorPage(items, page.nextCursor)
    }

    override fun write(
        actor: MemberId,
        postId: UUID,
        body: String,
    ): PostComment {
        requireAccessiblePost(actor, postId)
        val text = normalizeCommentBody(body)
        val saved =
            db
                .query(
                    """
                    insert into post_comment(author_id, post_id, body)
                    values (:author, :postId, :body)
                    returning id, post_id, author_id, body, created_at, deleted_at
                    """.trimIndent(),
                    mapOf("author" to actor.value, "postId" to postId, "body" to text),
                ) { row, _ -> row.toCommentRow() }
                .single()
        return saved.toComment(actor)
    }

    override fun edit(
        actor: MemberId,
        postId: UUID,
        commentId: Long,
        body: String,
    ): PostComment {
        if (commentId <= 0) throw InvalidCommentRequest()
        requireAccessiblePost(actor, postId)
        val text = normalizeCommentBody(body)
        val existing = loadCommentForUpdate(postId, commentId) ?: throw CommentMissing()
        if (existing.deletedAt != null) throw CommentMissing()
        if (existing.author != actor) throw CommentAuthorRequired()
        val updated =
            db
                .query(
                    """
                    update post_comment
                    set body = :body
                    where id = :commentId and post_id = :postId and deleted_at is null
                    returning id, post_id, author_id, body, created_at, deleted_at
                    """.trimIndent(),
                    mapOf("body" to text, "commentId" to commentId, "postId" to postId),
                ) { row, _ -> row.toCommentRow() }
                .singleOrNull()
                ?: throw CommentMissing()
        return updated.toComment(actor)
    }

    override fun delete(
        actor: MemberId,
        postId: UUID,
        commentId: Long,
    ) {
        if (commentId <= 0) throw InvalidCommentRequest()
        requireAccessiblePost(actor, postId)
        val existing = loadCommentForUpdate(postId, commentId) ?: throw CommentMissing()
        if (existing.deletedAt != null) throw CommentMissing()
        if (existing.author != actor) throw CommentAuthorRequired()
        val updated =
            db.update(
                """
                update post_comment
                set deleted_at = clock_timestamp()
                where id = :commentId and post_id = :postId and deleted_at is null
                """.trimIndent(),
                mapOf("commentId" to commentId, "postId" to postId),
            )
        if (updated == 0) throw CommentMissing()
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun mine(
        actor: MemberId,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PostComment> {
        val blocked = blocks.blockedRelations(actor)
        val scope =
            CursorScope(
                target = "my-comments",
                viewer = actor.value,
                filters = emptyMap(),
                sort = "createdAt desc,id desc",
            )
        val page =
            pages.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> fetchMyComments(actor, blocked, after, size) },
                position = { CursorPosition(listOf(it.createdAt.toString()), it.id.toString()) },
            )
        return CursorPage(page.items.map { it.toComment(actor) }, page.nextCursor)
    }

    private fun requireAccessiblePost(
        actor: MemberId,
        postId: UUID,
    ) {
        val post = db.loadPost(postId, activeOnly = true, lock = false) ?: throw CommentMissing()
        if (post.author != actor && blocks.isBlockedBetween(actor, post.author)) {
            throw CommentMissing()
        }
    }

    private fun loadCommentForUpdate(
        postId: UUID,
        commentId: Long,
    ): CommentRow? =
        db
            .query(
                """
                select id, post_id, author_id, body, created_at, deleted_at
                from post_comment
                where id = :commentId and post_id = :postId
                for update
                """.trimIndent(),
                mapOf("commentId" to commentId, "postId" to postId),
            ) { row, _ -> row.toCommentRow() }
            .singleOrNull()

    private fun fetchPostComments(
        postId: UUID,
        after: CursorPosition?,
        size: Int,
    ): List<CommentRow> {
        val params = mutableMapOf<String, Any>("postId" to postId, "size" to size)
        val sql =
            buildString {
                append(
                    """
                    select id, post_id, author_id, body, created_at, deleted_at
                    from post_comment
                    where post_id = :postId
                    """.trimIndent(),
                )
                after?.let { pos ->
                    val (createdAt, id) = parseCommentCursor(pos)
                    append(" and (created_at, id) < (:cursorCreatedAt, :cursorId)")
                    params["cursorCreatedAt"] = createdAt.atOffset(ZoneOffset.UTC)
                    params["cursorId"] = id
                }
                append(" order by created_at desc, id desc limit :size")
            }
        return db.query(sql, params) { row, _ -> row.toCommentRow() }
    }

    private fun fetchMyComments(
        actor: MemberId,
        blocked: Set<MemberId>,
        after: CursorPosition?,
        size: Int,
    ): List<CommentRow> {
        val params = mutableMapOf<String, Any>("actor" to actor.value, "size" to size)
        val sql =
            buildString {
                append(
                    """
                    select c.id, c.post_id, c.author_id, c.body, c.created_at, c.deleted_at
                    from post_comment c
                    join post p on p.id = c.post_id
                    join public_member_profile pa on pa.id = p.author_id
                    where c.author_id = :actor
                      and c.deleted_at is null
                      and p.deleted_at is null
                      and p.created_at is not null
                    """.trimIndent(),
                )
                if (blocked.isNotEmpty()) {
                    append(" and (p.author_id = :actor or p.author_id not in (:blocked))")
                    params["blocked"] = blocked.map { it.value }
                }
                after?.let { pos ->
                    val (createdAt, id) = parseCommentCursor(pos)
                    append(" and (c.created_at, c.id) < (:cursorCreatedAt, :cursorId)")
                    params["cursorCreatedAt"] = createdAt.atOffset(ZoneOffset.UTC)
                    params["cursorId"] = id
                }
                append(" order by c.created_at desc, c.id desc limit :size")
            }
        return db.query(sql, params) { row, _ -> row.toCommentRow() }
    }
}

private data class CommentRow(
    val id: Long,
    val postId: UUID,
    val author: MemberId,
    val body: String,
    val createdAt: Instant,
    val deletedAt: Instant?,
) {
    fun toComment(actor: MemberId): PostComment =
        PostComment(
            id = id,
            postId = postId,
            author = author,
            body = body,
            createdAt = createdAt,
            mine = author == actor,
            deleted = false,
        )
}

private fun ResultSet.toCommentRow(): CommentRow =
    CommentRow(
        id = getLong("id"),
        postId = getObject("post_id", UUID::class.java),
        author = MemberId(getObject("author_id", UUID::class.java)),
        body = getString("body"),
        createdAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        deletedAt = getObject("deleted_at", OffsetDateTime::class.java)?.toInstant(),
    )

private fun normalizeCommentBody(raw: String): String {
    if ('\u0000' in raw) throw InvalidCommentRequest()
    val trimmed = raw.trim()
    val count = trimmed.codePointCount(0, trimmed.length)
    if (count !in 1..MAX_COMMENT_BODY) throw InvalidCommentRequest()
    return trimmed
}

private fun parseCommentCursor(position: CursorPosition): Pair<Instant, Long> =
    try {
        if (position.values.size != 1) throw CommentCursorInvalid()
        val createdAt = Instant.parse(position.values.single() ?: throw CommentCursorInvalid())
        val id = position.id.toLong()
        if (id <= 0) throw CommentCursorInvalid()
        createdAt to id
    } catch (_: IllegalArgumentException) {
        throw CommentCursorInvalid()
    } catch (_: DateTimeParseException) {
        throw CommentCursorInvalid()
    }
