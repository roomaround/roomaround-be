// 일정 재설정 요청을 엄격한 JSON 규칙으로 역직렬화한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

@JsonDeserialize(using = RescheduleDeserializer::class)
@Schema(name = "Reschedule", requiredProperties = ["expectedAt", "roundId"])
internal data class RescheduleBody(
    val expectedAt: Instant,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val roundId: UUID?,
)

internal class RescheduleDeserializer : ValueDeserializer<RescheduleBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): RescheduleBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("expectedAt", "roundId"))
        val expectedNode = node["expectedAt"]
        require(expectedNode != null && expectedNode.isString)
        val expectedAt =
            try {
                Instant.parse(expectedNode.asString())
            } catch (_: DateTimeParseException) {
                throw IllegalArgumentException("invalid expectedAt")
            }
        val roundNode = node["roundId"]
        val roundId = if (roundNode.isNull) null else parseUuid(roundNode)
        return RescheduleBody(expectedAt, roundId)
    }
}

private fun parseUuid(node: JsonNode?): UUID {
    require(node != null && node.isString)
    return UUID.fromString(node.asString())
}
