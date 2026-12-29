// 운영자 통지 채널 확정 전까지 외부 전송 없이 대기 상태를 유지하는 기본 구현이다.
package com.roomaround.community.internal

import com.roomaround.community.OperatorReportAlert
import com.roomaround.community.OperatorReportNotifier
import com.roomaround.community.ReportNotificationOutcome
import org.springframework.stereotype.Component

@Component
internal class UnconfiguredOperatorReportNotifier : OperatorReportNotifier {
    override fun notify(alert: OperatorReportAlert): ReportNotificationOutcome = ReportNotificationOutcome.DEFERRED
}
