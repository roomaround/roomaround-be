// 예약 안내문 초안 추출 API의 요청과 응답 형식을 엄격하게 검증하고 OpenAPI 모델로 노출한다.
package com.roomaround.view.internal

import com.roomaround.party.BookingDraft
import com.roomaround.party.BookingDraftField
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant

@JsonDeserialize(using = BookingTextDeserializer::class)
@Schema(name = "BookingText", description = "예약자 연락처와 결제 정보는 제거합니다.", requiredProperties = ["text"])
internal data class BookingTextBody(
    @field:Schema(minLength = 1, maxLength = 3000)
    val text: String,
)

internal class BookingTextDeserializer : ValueDeserializer<BookingTextBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): BookingTextBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("text"))
        val value = node["text"]
        require(value != null && value.isString)
        return BookingTextBody(value.asString())
    }
}

@Schema(name = "BookingDraft", requiredProperties = ["venueName", "scheduledAt", "headcount", "missing"])
internal data class BookingDraftBody(
    @field:Schema(types = ["string", "null"])
    val venueName: String?,
    @field:Schema(types = ["string", "null"], format = "date-time")
    val scheduledAt: Instant?,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val headcount: Int?,
    val missing: List<BookingDraftField>,
)

internal fun BookingDraft.response() = BookingDraftBody(venueName, scheduledAt, headcount, missing)
