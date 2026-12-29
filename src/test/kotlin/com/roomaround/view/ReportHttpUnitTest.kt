// Docker 없이 신고 HTTP 컨트롤러의 응답·오류 매핑·역직렬화와 통지 모델의 정보 비노출을 단위 검증한다.
package com.roomaround.view

import com.roomaround.api.ApiFailure
import com.roomaround.community.InvalidReportRequest
import com.roomaround.community.OperatorReportAlert
import com.roomaround.community.ReportNotificationOutcome
import com.roomaround.community.ReportReceipt
import com.roomaround.community.ReportReceiptStatus
import com.roomaround.community.ReportSubmission
import com.roomaround.community.ReportTargetMissing
import com.roomaround.community.ReportTargetType
import com.roomaround.community.Reports
import com.roomaround.community.internal.UnconfiguredOperatorReportNotifier
import com.roomaround.member.MemberId
import com.roomaround.view.internal.ReportHttpApi
import com.roomaround.view.internal.ReportInputBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import tools.jackson.databind.json.JsonMapper
import java.time.Instant
import java.util.UUID

internal class ReportHttpUnitTest {
    private val actorId = UUID.randomUUID()
    private val targetId = UUID.randomUUID()
    private val requestId = UUID.randomUUID()
    private val receiptId = UUID.randomUUID()
    private val mapper = JsonMapper.builder().build()

    @Test
    fun `신고 접수 성공 시 최소 영수증 정보만 반환한다`() {
        val captured = mutableListOf<Pair<MemberId, ReportSubmission>>()
        val api =
            ReportHttpApi(
                object : Reports {
                    override fun submit(
                        actor: MemberId,
                        input: ReportSubmission,
                    ): ReportReceipt {
                        captured += actor to input
                        return ReportReceipt(receiptId, ReportReceiptStatus.RECEIVED)
                    }
                },
            )
        val input = ReportInputBody(ReportTargetType.POST, targetId.toString(), "스포일러가 포함되어 있어요.", requestId)
        val response = api.report(principal(actorId), input)

        assertEquals(receiptId, response.id)
        assertEquals(ReportReceiptStatus.RECEIVED, response.status)
        assertEquals(1, captured.size)
        assertEquals(MemberId(actorId), captured.single().first)
        assertEquals(ReportTargetType.POST, captured.single().second.targetType)
        assertEquals(targetId.toString(), captured.single().second.targetId)
        assertEquals(requestId, captured.single().second.requestId)

        val json = mapper.writeValueAsString(response)
        val node = mapper.readTree(json)
        assertEquals(setOf("id", "status"), node.propertyNames().toSet())
    }

    @Test
    fun `미인증 요청은 401 AUTH_REQUIRED 예외를 던진다`() {
        val api =
            ReportHttpApi(
                object : Reports {
                    override fun submit(
                        actor: MemberId,
                        input: ReportSubmission,
                    ): ReportReceipt = error("should not be called")
                },
            )
        val input = ReportInputBody(ReportTargetType.POST, targetId.toString(), "신고 사유", requestId)
        val failure = assertThrows(ApiFailure::class.java) { api.report(null, input) }
        assertEquals(401, failure.status)
        assertEquals("AUTH_REQUIRED", failure.code)
    }

    @Test
    fun `도메인 예외를 계약에 맞는 Problem 응답으로 변환한다`() {
        val api =
            ReportHttpApi(
                object : Reports {
                    override fun submit(
                        actor: MemberId,
                        input: ReportSubmission,
                    ): ReportReceipt = error("not used")
                },
            )
        val invalid = api.businessError(InvalidReportRequest())
        assertEquals(400, invalid.statusCode.value())
        assertEquals("INVALID_REQUEST", invalid.body?.code)
        assertEquals("application/problem+json", invalid.headers.contentType?.toString())

        val missing = api.businessError(ReportTargetMissing())
        assertEquals(404, missing.statusCode.value())
        assertEquals("NOT_FOUND", missing.body?.code)
        assertEquals("application/problem+json", missing.headers.contentType?.toString())
    }

    @Test
    fun `요청 본문 역직렬화는 잘못된 targetType과 비문자열 필드를 거부한다`() {
        val badType =
            """{"targetType":"UNKNOWN","targetId":"$targetId","reason":"사유","requestId":"$requestId"}"""
        assertThrows(Exception::class.java) {
            mapper.readValue(badType, ReportInputBody::class.java)
        }

        val numericTargetId =
            """{"targetType":"COMMENT","targetId":123,"reason":"사유","requestId":"$requestId"}"""
        assertThrows(Exception::class.java) {
            mapper.readValue(numericTargetId, ReportInputBody::class.java)
        }

        val numericReason =
            """{"targetType":"POST","targetId":"$targetId","reason":123,"requestId":"$requestId"}"""
        assertThrows(Exception::class.java) {
            mapper.readValue(numericReason, ReportInputBody::class.java)
        }
    }

    @Test
    fun `운영자 통지 기본 구현은 대기 상태를 반환하고 알림 모델에 신고자 정보를 담지 않는다`() {
        val notifier = UnconfiguredOperatorReportNotifier()
        val alert =
            OperatorReportAlert(
                reportId = receiptId,
                targetType = ReportTargetType.COMMENT,
                targetId = "42",
                receivedAt = Instant.parse("2026-12-29T05:00:00Z"),
            )
        assertEquals(ReportNotificationOutcome.DEFERRED, notifier.notify(alert))

        val propertyNames =
            alert.javaClass.declaredFields
                .map { it.name }
                .toSet()
        assertFalse(propertyNames.any { it.contains("reporter", ignoreCase = true) })
        assertFalse(propertyNames.any { it.contains("reason", ignoreCase = true) })
        assertTrue(propertyNames.containsAll(setOf("reportId", "targetType", "targetId", "receivedAt")))
    }

    private fun principal(id: UUID): OAuth2AuthenticatedPrincipal =
        DefaultOAuth2AuthenticatedPrincipal(
            id.toString(),
            mapOf("sub" to id.toString()),
            emptyList(),
        )
}
