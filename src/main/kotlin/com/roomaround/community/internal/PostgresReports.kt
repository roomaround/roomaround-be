// 신고 대상 검증, 동일 대상 중복 병합과 요청 키 멱등 저장 후 운영자 통지를 분리 실행한다.
package com.roomaround.community.internal

import com.roomaround.api.ApiFailure
import com.roomaround.community.InvalidReportRequest
import com.roomaround.community.ReportReceipt
import com.roomaround.community.ReportReceiptStatus
import com.roomaround.community.ReportSubmission
import com.roomaround.community.ReportTargetMissing
import com.roomaround.community.ReportTargetType
import com.roomaround.community.Reports
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.PartyId
import com.roomaround.party.PartySnapshots
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.sql.Types
import java.util.UUID

private const val MAX_REASON_CODE_POINTS = 500
private const val UUID_LENGTH = 36
private val COMMENT_ID_PATTERN = Regex("^[1-9][0-9]*$")

@Service
internal class PostgresReports(
    private val db: NamedParameterJdbcTemplate,
    private val transactions: TransactionTemplate,
    private val blocks: MemberBlocks,
    private val profiles: PublicMemberProfiles,
    private val parties: PartySnapshots,
    private val dispatcher: ReportNotificationDispatcher,
) : Reports {
    override fun submit(
        actor: MemberId,
        input: ReportSubmission,
    ): ReportReceipt {
        val reason = normalizeReason(input.reason)
        val target = parseTarget(input.targetType, input.targetId)
        val result =
            checkNotNull(
                transactions.execute {
                    recordReport(actor, target, reason, input.requestId)
                },
            )
        if (result.created) {
            dispatcher.dispatch(result.receiptId)
        }
        return ReportReceipt(result.receiptId, ReportReceiptStatus.RECEIVED)
    }

    private fun recordReport(
        actor: MemberId,
        target: ParsedTarget,
        reason: String,
        requestId: UUID,
    ): RecordResult {
        if (profiles.findAll(setOf(actor)).isEmpty()) {
            throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
        }
        val byRequest = findByRequestId(actor, requestId)
        return if (byRequest != null) {
            ensureMatches(byRequest, target, reason)
            RecordResult(byRequest.receiptId, created = false)
        } else {
            verifyTargetAccessible(actor, target)
            recordNewOrMerged(actor, target, reason, requestId)
        }
    }

    private fun recordNewOrMerged(
        actor: MemberId,
        target: ParsedTarget,
        reason: String,
        requestId: UUID,
    ): RecordResult {
        val byTarget = findByTarget(actor, target)
        return if (byTarget != null) {
            RecordResult(byTarget.receiptId, created = false)
        } else {
            val insertedReceiptId = insertIfAbsent(actor, target, reason, requestId)
            if (insertedReceiptId != null) {
                RecordResult(insertedReceiptId, created = true)
            } else {
                resolveConflict(actor, target, reason, requestId)
            }
        }
    }

    private fun resolveConflict(
        actor: MemberId,
        target: ParsedTarget,
        reason: String,
        requestId: UUID,
    ): RecordResult {
        val byRequest = findByRequestId(actor, requestId)
        return if (byRequest != null) {
            ensureMatches(byRequest, target, reason)
            RecordResult(byRequest.receiptId, created = false)
        } else {
            RecordResult(checkNotNull(findByTarget(actor, target)).receiptId, created = false)
        }
    }

    private fun verifyTargetAccessible(
        actor: MemberId,
        target: ParsedTarget,
    ) {
        if (target is ParsedTarget.MemberTarget && actor.value == target.memberId) {
            throw InvalidReportRequest()
        }
        val accessible =
            when (target) {
                is ParsedTarget.PostTarget -> {
                    val post = db.loadPost(target.postId, activeOnly = true, lock = false)
                    post != null && (post.author == actor || !blocks.isBlockedBetween(actor, post.author))
                }

                is ParsedTarget.CommentTarget -> {
                    isCommentAccessible(actor, target.commentId)
                }

                is ParsedTarget.MemberTarget -> {
                    profiles.findAll(setOf(MemberId(target.memberId))).isNotEmpty()
                }

                is ParsedTarget.PartyTarget -> {
                    parties.participating(actor, PartyId(target.partyId)).isNotEmpty()
                }
            }
        if (!accessible) throw ReportTargetMissing()
    }

    private fun isCommentAccessible(
        actor: MemberId,
        commentId: Long,
    ): Boolean {
        val row =
            db
                .query(
                    """
                    select c.author_id as comment_author_id,
                           p.author_id as post_author_id
                    from post_comment c
                    join public_member_profile ca on ca.id = c.author_id
                    join post p on p.id = c.post_id
                    join public_member_profile pa on pa.id = p.author_id
                    where c.id = :commentId
                      and c.deleted_at is null
                      and p.deleted_at is null
                      and p.created_at is not null
                    """.trimIndent(),
                    mapOf("commentId" to commentId),
                ) { rs, _ ->
                    MemberId(rs.getObject("comment_author_id", UUID::class.java)) to
                        MemberId(rs.getObject("post_author_id", UUID::class.java))
                }.singleOrNull()
                ?: return false
        val (commentAuthor, postAuthor) = row
        val postBlocked = postAuthor != actor && blocks.isBlockedBetween(actor, postAuthor)
        val commentBlocked = commentAuthor != actor && blocks.isBlockedBetween(actor, commentAuthor)
        return !postBlocked && !commentBlocked
    }

    private fun findByRequestId(
        actor: MemberId,
        requestId: UUID,
    ): ExistingReport? =
        db
            .query(
                """
                select receipt_id, post_id, comment_id, member_id, party_id, reason
                from report
                where reporter_id = :reporter and request_id = :requestId
                """.trimIndent(),
                mapOf("reporter" to actor.value, "requestId" to requestId),
            ) { row, _ -> row.toExistingReport() }
            .singleOrNull()

    private fun findByTarget(
        actor: MemberId,
        target: ParsedTarget,
    ): ExistingReport? {
        val (column, value) = target.columnAndValue()
        return db
            .query(
                """
                select receipt_id, post_id, comment_id, member_id, party_id, reason
                from report
                where reporter_id = :reporter
                  and request_id is not null
                  and $column = :targetId
                """.trimIndent(),
                mapOf("reporter" to actor.value, "targetId" to value),
            ) { row, _ -> row.toExistingReport() }
            .singleOrNull()
    }

    private fun insertIfAbsent(
        actor: MemberId,
        target: ParsedTarget,
        reason: String,
        requestId: UUID,
    ): UUID? {
        val receiptId = UUID.randomUUID()
        val params =
            MapSqlParameterSource()
                .addValue("receiptId", receiptId)
                .addValue("reporter", actor.value)
                .addValue("requestId", requestId)
                .addValue("postId", (target as? ParsedTarget.PostTarget)?.postId, Types.OTHER)
                .addValue("commentId", (target as? ParsedTarget.CommentTarget)?.commentId, Types.BIGINT)
                .addValue("memberId", (target as? ParsedTarget.MemberTarget)?.memberId, Types.OTHER)
                .addValue("partyId", (target as? ParsedTarget.PartyTarget)?.partyId, Types.OTHER)
                .addValue("reason", reason)
        val inserted =
            db.update(
                """
                insert into report(
                    receipt_id, reporter_id, request_id, post_id, comment_id, member_id, party_id, reason
                )
                values (
                    :receiptId, :reporter, :requestId, :postId, :commentId, :memberId, :partyId, :reason
                )
                on conflict do nothing
                """.trimIndent(),
                params,
            )
        return if (inserted == 1) receiptId else null
    }
}

private data class RecordResult(
    val receiptId: UUID,
    val created: Boolean,
)

private data class ExistingReport(
    val receiptId: UUID,
    val target: ParsedTarget,
    val reason: String,
)

private sealed interface ParsedTarget {
    fun columnAndValue(): Pair<String, Any>

    data class PostTarget(
        val postId: UUID,
    ) : ParsedTarget {
        override fun columnAndValue(): Pair<String, Any> = "post_id" to postId
    }

    data class CommentTarget(
        val commentId: Long,
    ) : ParsedTarget {
        override fun columnAndValue(): Pair<String, Any> = "comment_id" to commentId
    }

    data class MemberTarget(
        val memberId: UUID,
    ) : ParsedTarget {
        override fun columnAndValue(): Pair<String, Any> = "member_id" to memberId
    }

    data class PartyTarget(
        val partyId: UUID,
    ) : ParsedTarget {
        override fun columnAndValue(): Pair<String, Any> = "party_id" to partyId
    }
}

private fun ensureMatches(
    existing: ExistingReport,
    target: ParsedTarget,
    reason: String,
) {
    if (existing.target != target || existing.reason != reason) {
        throw InvalidReportRequest()
    }
}

private fun ResultSet.toExistingReport(): ExistingReport {
    val postId = getObject("post_id", UUID::class.java)
    val commentId = getObject("comment_id", java.lang.Long::class.java)?.toLong()
    val memberId = getObject("member_id", UUID::class.java)
    val partyId = getObject("party_id", UUID::class.java)
    val target =
        when {
            postId != null -> ParsedTarget.PostTarget(postId)
            commentId != null -> ParsedTarget.CommentTarget(commentId)
            memberId != null -> ParsedTarget.MemberTarget(memberId)
            partyId != null -> ParsedTarget.PartyTarget(partyId)
            else -> error("Report row has no target")
        }
    return ExistingReport(
        receiptId = getObject("receipt_id", UUID::class.java),
        target = target,
        reason = getString("reason"),
    )
}

private fun parseTarget(
    type: ReportTargetType,
    rawId: String,
): ParsedTarget {
    if ('\u0000' in rawId) throw InvalidReportRequest()
    return when (type) {
        ReportTargetType.POST -> ParsedTarget.PostTarget(parseUuid(rawId))
        ReportTargetType.MEMBER -> ParsedTarget.MemberTarget(parseUuid(rawId))
        ReportTargetType.PARTY -> ParsedTarget.PartyTarget(parseUuid(rawId))
        ReportTargetType.COMMENT -> ParsedTarget.CommentTarget(parseCommentId(rawId))
    }
}

private fun parseUuid(raw: String): UUID {
    val parsed =
        try {
            UUID.fromString(raw)
        } catch (_: IllegalArgumentException) {
            throw InvalidReportRequest()
        }
    if (raw.length != UUID_LENGTH || !parsed.toString().equals(raw, ignoreCase = true)) {
        throw InvalidReportRequest()
    }
    return parsed
}

private fun parseCommentId(raw: String): Long {
    if (!COMMENT_ID_PATTERN.matches(raw)) throw InvalidReportRequest()
    return raw.toLongOrNull() ?: throw InvalidReportRequest()
}

private fun normalizeReason(raw: String): String {
    if ('\u0000' in raw) throw InvalidReportRequest()
    val trimmed = raw.trim()
    val count = trimmed.codePointCount(0, trimmed.length)
    if (count !in 1..MAX_REASON_CODE_POINTS) throw InvalidReportRequest()
    return trimmed
}
