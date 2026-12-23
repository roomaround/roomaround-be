// 예약 확정과 수정 API의 요청 형식을 엄격하게 검증하고 응답 모델로 변환한다.
package com.roomaround.view.internal

import com.roomaround.catalog.VenueId
import com.roomaround.party.Booking
import com.roomaround.party.BookingRequest
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

@JsonDeserialize(using = BookingInputDeserializer::class)
@Schema(
    name = "BookingInput",
    requiredProperties = ["roundId", "venueId", "scheduledAt", "headcount", "requestId"],
)
internal data class BookingInputBody(
    val roundId: UUID,
    val venueId: UUID,
    val scheduledAt: Instant,
    @field:Schema(minimum = "1")
    val headcount: Int,
    @field:Schema(description = "새 확정 또는 수정마다 새 UUID를 생성합니다. 기존 확정 재전송 시에만 같은 값을 사용합니다.")
    val requestId: UUID,
    @field:Schema(
        requiredMode = Schema.RequiredMode.NOT_REQUIRED,
        description = "실제 인원이 파티 인원과 다르면 재확인하고 true를 보냅니다.",
    )
    val mismatchConfirmed: Boolean = false,
) {
    fun request() =
        BookingRequest(
            roundId = roundId,
            venueId = VenueId(venueId),
            scheduledAt = scheduledAt,
            headcount = headcount,
            requestId = requestId,
            mismatchConfirmed = mismatchConfirmed,
        )
}

internal class BookingInputDeserializer : ValueDeserializer<BookingInputBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): BookingInputBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject)
        val names = node.propertyNames()
        require(names.containsAll(REQUIRED_FIELDS) && ALLOWED_FIELDS.containsAll(names))
        val roundId = parseUuid(node["roundId"])
        val venueId = parseUuid(node["venueId"])
        val scheduledAt = parseInstant(node["scheduledAt"])
        val headcount = parseInt(node["headcount"])
        val requestId = parseUuid(node["requestId"])
        val mismatchConfirmed =
            if (node.has("mismatchConfirmed")) {
                val value = node["mismatchConfirmed"]
                require(value != null && value.isBoolean)
                value.asBoolean()
            } else {
                false
            }
        return BookingInputBody(roundId, venueId, scheduledAt, headcount, requestId, mismatchConfirmed)
    }

    private fun parseUuid(node: JsonNode?): UUID {
        require(node != null && node.isString)
        return UUID.fromString(node.asString())
    }

    private fun parseInstant(node: JsonNode?): Instant {
        require(node != null && node.isString)
        return try {
            Instant.parse(node.asString())
        } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("invalid scheduledAt")
        }
    }

    private fun parseInt(node: JsonNode?): Int {
        require(node != null && node.isIntegralNumber && node.canConvertToInt())
        return node.intValue()
    }

    private companion object {
        val REQUIRED_FIELDS = setOf("roundId", "venueId", "scheduledAt", "headcount", "requestId")
        val ALLOWED_FIELDS = REQUIRED_FIELDS + "mismatchConfirmed"
    }
}

internal fun Booking.bookingResponse() =
    BookingResponse(
        partyId.value,
        themeId.value,
        details.venueName,
        details.scheduledAt,
        details.headcount,
        details.durationSeconds,
        details.endsAt,
        revision,
    )
