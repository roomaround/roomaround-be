// 신고 운영자 통지를 원자적으로 선점하고 실패 격리 및 중복 통지 차단을 수행한다.
package com.roomaround.community.internal

import com.roomaround.community.OperatorReportAlert
import com.roomaround.community.OperatorReportNotifier
import com.roomaround.community.ReportNotificationOutcome
import com.roomaround.community.ReportTargetType
import org.slf4j.LoggerFactory
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.support.TransactionTemplate
import java.sql.ResultSet
import java.time.OffsetDateTime
import java.util.UUID

@Service
internal class ReportNotificationDispatcher(
    private val db: NamedParameterJdbcTemplate,
    private val transactions: TransactionTemplate,
    private val notifier: OperatorReportNotifier,
) {
    private val log = LoggerFactory.getLogger(ReportNotificationDispatcher::class.java)

    fun dispatch(receiptId: UUID) {
        val alert = claim(receiptId) ?: return
        deliver(alert)
    }

    fun retryPending(limit: Int = DEFAULT_RETRY_LIMIT): Int {
        require(limit > 0)
        val candidates =
            db.queryForList(
                """
                select receipt_id
                from report
                where notification_status in ('PENDING', 'FAILED')
                order by created_at asc, id asc
                limit :limit
                """.trimIndent(),
                mapOf("limit" to limit),
                UUID::class.java,
            )
        var dispatched = 0
        for (receiptId in candidates) {
            val alert = claim(checkNotNull(receiptId)) ?: continue
            deliver(alert)
            dispatched++
        }
        return dispatched
    }

    private fun claim(receiptId: UUID): OperatorReportAlert? =
        transactions.execute {
            db
                .query(
                    """
                    update report
                    set notification_status = 'SENDING',
                        notification_attempts = notification_attempts + 1
                    where receipt_id = :receiptId
                      and notification_status in ('PENDING', 'FAILED')
                    returning receipt_id, post_id, comment_id, member_id, party_id, created_at
                    """.trimIndent(),
                    mapOf("receiptId" to receiptId),
                ) { row, _ -> row.toOperatorAlert() }
                .singleOrNull()
        }

    @Suppress("TooGenericExceptionCaught")
    private fun deliver(alert: OperatorReportAlert) {
        // 외부 통지 채널 구현체가 던지는 모든 예외를 격리해 신고 접수 성공을 보장한다.
        val outcome =
            try {
                notifier.notify(alert)
            } catch (failure: Exception) {
                log.warn(
                    "Operator report notification failed for reportId={} errorType={}",
                    alert.reportId,
                    failure.javaClass.simpleName,
                )
                markStatus(alert.reportId, STATUS_FAILED)
                return
            }
        when (outcome) {
            ReportNotificationOutcome.SENT -> markSent(alert.reportId)
            ReportNotificationOutcome.DEFERRED -> markStatus(alert.reportId, STATUS_PENDING)
        }
    }

    private fun markSent(receiptId: UUID) {
        transactions.executeWithoutResult {
            db.update(
                """
                update report
                set notification_status = 'SENT',
                    notified_at = clock_timestamp()
                where receipt_id = :receiptId
                """.trimIndent(),
                mapOf("receiptId" to receiptId),
            )
        }
    }

    private fun markStatus(
        receiptId: UUID,
        status: String,
    ) {
        transactions.executeWithoutResult {
            db.update(
                """
                update report
                set notification_status = :status
                where receipt_id = :receiptId
                """.trimIndent(),
                mapOf("receiptId" to receiptId, "status" to status),
            )
        }
    }

    private fun ResultSet.toOperatorAlert(): OperatorReportAlert {
        val postId = getObject("post_id", UUID::class.java)
        val commentId = getObject("comment_id", java.lang.Long::class.java)?.toLong()
        val memberId = getObject("member_id", UUID::class.java)
        val partyId = getObject("party_id", UUID::class.java)
        val (type, targetId) =
            when {
                postId != null -> ReportTargetType.POST to postId.toString()
                commentId != null -> ReportTargetType.COMMENT to commentId.toString()
                memberId != null -> ReportTargetType.MEMBER to memberId.toString()
                partyId != null -> ReportTargetType.PARTY to partyId.toString()
                else -> error("Report row has no target")
            }
        return OperatorReportAlert(
            reportId = getObject("receipt_id", UUID::class.java),
            targetType = type,
            targetId = targetId,
            receivedAt = getObject("created_at", OffsetDateTime::class.java).toInstant(),
        )
    }

    private companion object {
        const val DEFAULT_RETRY_LIMIT = 50
        const val STATUS_PENDING = "PENDING"
        const val STATUS_FAILED = "FAILED"
    }
}
