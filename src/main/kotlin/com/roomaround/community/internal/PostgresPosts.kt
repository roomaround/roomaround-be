// 게시판·내 글 조회, 일반 글 및 모집글 작성·수정·마감과 공통 삭제를 PostgreSQL에서 처리한다.
package com.roomaround.community.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.InvalidRecruitmentCapacity
import com.roomaround.community.InvalidRecruitmentSchedule
import com.roomaround.community.PostArticle
import com.roomaround.community.PostAuthorRequired
import com.roomaround.community.PostCategory
import com.roomaround.community.PostEditInput
import com.roomaround.community.PostMissing
import com.roomaround.community.PostPublishInput
import com.roomaround.community.PostQuery
import com.roomaround.community.PostStateConflict
import com.roomaround.community.PostSummary
import com.roomaround.community.Posts
import com.roomaround.community.RecruitmentSpec
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.party.PartySnapshots
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID

private const val MAX_TITLE = 80
private const val MAX_BODY = 3000
private val MAX_EXPECTED_AT: Instant = Instant.parse("9999-12-31T23:59:59.999999Z")

@Service
@Transactional
internal class PostgresPosts(
    private val db: NamedParameterJdbcTemplate,
    private val pages: CursorPages,
    private val blocks: MemberBlocks,
    private val discovery: ThemeDiscovery,
    private val parties: PartySnapshots,
) : Posts {
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun list(
        actor: MemberId,
        query: PostQuery,
        cursor: String?,
        limit: Int?,
    ): CursorPage<PostSummary> {
        val now = db.clockNow()
        val scope =
            CursorScope(
                target = "posts",
                viewer = actor.value,
                filters =
                    mapOf(
                        "mine" to listOf(query.mine.toString()),
                        "category" to listOfNotNull(query.category?.name),
                        "openOnly" to listOf(query.openOnly.toString()),
                    ),
                sort = "createdAt desc,id desc",
            )
        val page =
            pages.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> fetchPage(actor, query, after, size, now) },
                position = { CursorPosition(listOf(checkNotNull(it.createdAt).toString()), it.id.toString()) },
            )
        val counts = db.postCommentCounts(page.items.map { it.id }.toSet())
        return CursorPage(page.items.map { it.toSummary(counts[it.id] ?: 0, now) }, page.nextCursor)
    }

    override fun publish(
        actor: MemberId,
        input: PostPublishInput,
    ): PostArticle {
        val title = normalizePostText(input.title, MAX_TITLE)
        val body = normalizePostText(input.body, MAX_BODY)
        val spec = input.recruitment?.normalized()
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
            return replayOrConflict(actor, input.requestId, title, body, spec)
        }
        val now = db.clockNow()
        if (spec != null) {
            validateRecruitment(actor, spec, now)
            db.saveRecruitment(id, spec, insert = true)
        }
        val saved = checkNotNull(db.loadPost(id, activeOnly = false, lock = false))
        return saved.toArticle(0, now)
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    override fun get(
        actor: MemberId,
        postId: UUID,
    ): PostArticle {
        val row = db.loadPost(postId, activeOnly = true, lock = false) ?: throw PostMissing()
        if (row.author != actor && blocks.isBlockedBetween(actor, row.author)) {
            throw PostMissing()
        }
        val counts = db.postCommentCounts(setOf(row.id))
        return row.toArticle(counts[row.id] ?: 0, db.clockNow())
    }

    override fun edit(
        actor: MemberId,
        postId: UUID,
        input: PostEditInput,
    ): PostArticle {
        val existing = loadOwnedActive(actor, postId)
        val title = normalizePostText(input.title, MAX_TITLE)
        val body = normalizePostText(input.body, MAX_BODY)
        val spec = validateEditType(existing, input.recruitment)
        val now = db.clockNow()
        if (spec != null) {
            validateRecruitment(actor, spec, now)
            db.saveRecruitment(postId, spec, insert = false)
        }
        db.update(
            "update post set title = :title, body = :body where id = :id",
            mapOf("title" to title, "body" to body, "id" to postId),
        )
        val updated = checkNotNull(db.loadPost(postId, activeOnly = true, lock = false))
        val counts = db.postCommentCounts(setOf(postId))
        return updated.toArticle(counts[postId] ?: 0, now)
    }

    override fun delete(
        actor: MemberId,
        postId: UUID,
    ) {
        val existing = loadOwnedActive(actor, postId)
        db.update(
            "update post set deleted_at = clock_timestamp() where id = :id and deleted_at is null",
            mapOf("id" to postId),
        )
        if (existing.category == PostCategory.REVIEW) {
            db.update("delete from review where post_id = :id", mapOf("id" to postId))
        }
    }

    override fun closeRecruitment(
        actor: MemberId,
        postId: UUID,
    ) {
        val existing = loadOwnedActive(actor, postId)
        if (existing.category != PostCategory.RECRUITMENT) throw PostStateConflict()
        db.update(
            "update post_recruitment set closed_at = coalesce(closed_at, clock_timestamp()) where post_id = :id",
            mapOf("id" to postId),
        )
    }

    private fun fetchPage(
        actor: MemberId,
        query: PostQuery,
        after: CursorPosition?,
        size: Int,
        now: Instant,
    ): List<PostRow> {
        if (query.openOnly && (query.category == PostCategory.GENERAL || query.category == PostCategory.REVIEW)) {
            return emptyList()
        }
        val blocked = if (query.mine) emptySet() else blocks.blockedRelations(actor)
        val params = mutableMapOf<String, Any>("size" to size)
        val sql =
            buildString {
                append(SELECT_ACTIVE_POSTS)
                if (query.mine) {
                    append(" and p.author_id = :actor")
                    params["actor"] = actor.value
                } else if (blocked.isNotEmpty()) {
                    append(" and p.author_id not in (:blocked)")
                    params["blocked"] = blocked.map { it.value }
                }
                when (query.category) {
                    PostCategory.GENERAL -> append(" and r.post_id is null and pr.post_id is null")
                    PostCategory.RECRUITMENT -> append(" and pr.post_id is not null")
                    PostCategory.REVIEW -> append(" and r.post_id is not null")
                    null -> Unit
                }
                if (query.openOnly) {
                    append(" and pr.post_id is not null and pr.closed_at is null and pr.expected_at > :now")
                    params["now"] = now.atOffset(ZoneOffset.UTC)
                }
                after?.let { pos ->
                    val (createdAt, id) = parsePostCursor(pos)
                    append(" and (p.created_at, p.id) < (:cursorCreatedAt, :cursorId)")
                    params["cursorCreatedAt"] = createdAt.atOffset(ZoneOffset.UTC)
                    params["cursorId"] = id
                }
                append(" order by p.created_at desc, p.id desc limit :size")
            }
        return db.query(sql, params) { row, _ -> row.toPostRow() }
    }

    private fun replayOrConflict(
        actor: MemberId,
        requestId: UUID,
        title: String,
        body: String,
        spec: RecruitmentSpec?,
    ): PostArticle {
        val existing =
            db
                .query(
                    "$SELECT_ALL_POSTS where p.author_id = :author and p.request_id = :requestId",
                    mapOf("author" to actor.value, "requestId" to requestId),
                ) { row, _ -> row.toPostRow() }
                .singleOrNull()
        val conflict =
            existing == null ||
                existing.createdAt == null ||
                existing.deletedAt != null ||
                existing.category == PostCategory.REVIEW ||
                existing.title != title ||
                existing.body != body ||
                !existing.matchesRecruitment(spec)
        if (conflict) throw PostStateConflict()
        val matched = checkNotNull(existing)
        val counts = db.postCommentCounts(setOf(matched.id))
        return matched.toArticle(counts[matched.id] ?: 0, db.clockNow())
    }

    private fun loadOwnedActive(
        actor: MemberId,
        postId: UUID,
    ): PostRow {
        val existing = db.loadPost(postId, activeOnly = true, lock = true) ?: throw PostMissing()
        if (existing.author != actor) {
            throw if (blocks.isBlockedBetween(actor, existing.author)) PostMissing() else PostAuthorRequired()
        }
        return existing
    }

    private fun validateRecruitment(
        actor: MemberId,
        spec: RecruitmentSpec,
        now: Instant,
    ) {
        val failure =
            if (spec.expectedAt <= now || spec.expectedAt > MAX_EXPECTED_AT) {
                InvalidRecruitmentSchedule()
            } else if (spec.additionalPlayers < 1) {
                InvalidRecruitmentCapacity()
            } else {
                val theme = discovery.detail(spec.themeId)
                if (theme == null) {
                    InvalidPostRequest()
                } else if (spec.partyId != null) {
                    val party = parties.participating(actor, spec.partyId).singleOrNull()
                    when {
                        party == null -> PostAuthorRequired()
                        spec.additionalPlayers > party.capacity - party.members.size -> InvalidRecruitmentCapacity()
                        else -> null
                    }
                } else if (spec.additionalPlayers > theme.card.data.players.last) {
                    InvalidRecruitmentCapacity()
                } else {
                    null
                }
            }
        if (failure != null) throw failure
    }
}
