// 신고 접수 요청·응답 JSON 모델과 엄격한 역직렬화 및 도메인 변환을 정의한다.
package com.roomaround.view.internal

import com.roomaround.community.ReportReceipt
import com.roomaround.community.ReportReceiptStatus
import com.roomaround.community.ReportSubmission
import com.roomaround.community.ReportTargetType
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.util.UUID

@Schema(name = "ReportInput", requiredProperties = ["targetType", "targetId", "reason", "requestId"])
internal data class ReportInputBody(
    @param:JsonDeserialize(using = ReportTargetTypeDeserializer::class)
    val targetType: ReportTargetType,
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(description = "댓글은 10진수 문자열, 나머지는 UUID입니다.")
    val targetId: String,
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 500)
    val reason: String,
    @field:Schema(format = "uuid", description = "작업마다 새로운 UUID를 만듭니다. 같은 요청의 재시도에만 재사용합니다.")
    val requestId: UUID,
) {
    fun toSubmission(): ReportSubmission =
        ReportSubmission(
            targetType = targetType,
            targetId = targetId,
            reason = reason,
            requestId = requestId,
        )
}

@Schema(name = "Receipt", requiredProperties = ["id", "status"])
internal data class ReceiptResponse(
    @field:Schema(format = "uuid")
    val id: UUID,
    val status: ReportReceiptStatus,
)

internal fun ReportReceipt.toResponse(): ReceiptResponse = ReceiptResponse(id = id, status = status)

internal class ReportTargetTypeDeserializer : ValueDeserializer<ReportTargetType>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): ReportTargetType {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return context.reportInputMismatch(this, "targetType string required")
        }
        return try {
            ReportTargetType.valueOf(parser.string)
        } catch (_: IllegalArgumentException) {
            context.reportInputMismatch(this, "unknown targetType")
        }
    }
}
