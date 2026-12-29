// 신고 접수·중복 방지·요청 키 멱등성과 운영자 통지 추상화의 모듈 경계를 정의한다.
package com.roomaround.community

import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

enum class ReportTargetType {
    POST,
    COMMENT,
    MEMBER,
    PARTY,
}

enum class ReportReceiptStatus {
    RECEIVED,
}

enum class ReportNotificationOutcome {
    SENT,
    DEFERRED,
}

data class ReportSubmission(
    val targetType: ReportTargetType,
    val targetId: String,
    val reason: String,
    val requestId: UUID,
)

data class ReportReceipt(
    val id: UUID,
    val status: ReportReceiptStatus = ReportReceiptStatus.RECEIVED,
)

data class OperatorReportAlert(
    val reportId: UUID,
    val targetType: ReportTargetType,
    val targetId: String,
    val receivedAt: Instant,
)

class InvalidReportRequest : IllegalArgumentException()

class ReportTargetMissing : NoSuchElementException()

interface OperatorReportNotifier {
    fun notify(alert: OperatorReportAlert): ReportNotificationOutcome
}

interface Reports {
    fun submit(
        actor: MemberId,
        input: ReportSubmission,
    ): ReportReceipt
}
