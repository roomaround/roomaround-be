// 비공개 플레이 기록 HTTP 요청 본문의 JSON 필드와 타입을 엄격하게 역직렬화한다.
package com.roomaround.view.internal

import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

internal class RecordInputDeserializer : ValueDeserializer<RecordInputBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): RecordInputBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject)
        require(node.propertyNames() == ALLOWED_FIELDS)
        return RecordInputBody(
            requestId = PlayRecordJson.uuid(node["requestId"]),
            performance = PlayRecordJson.performance(node["performance"]),
        )
    }

    private companion object {
        val ALLOWED_FIELDS = setOf("requestId", "performance")
    }
}

internal class ManualRecordInputDeserializer : ValueDeserializer<ManualRecordInputBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): ManualRecordInputBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject)
        val names = node.propertyNames()
        require(names.containsAll(REQUIRED_FIELDS) && ALLOWED_FIELDS.containsAll(names))
        return ManualRecordInputBody(
            themeId = PlayRecordJson.nullableUuid(node["themeId"]),
            themeName = PlayRecordJson.text(node["themeName"]),
            venueName = PlayRecordJson.text(node["venueName"]),
            playedAt = PlayRecordJson.instant(node["playedAt"]),
            headcount = PlayRecordJson.nullableInt(node["headcount"]),
            durationSeconds = PlayRecordJson.nullableInt(node["durationSeconds"]),
            performance = PlayRecordJson.performance(node["performance"]),
            requestId = PlayRecordJson.uuid(node["requestId"]),
            duplicateConfirmed = PlayRecordJson.optionalBoolean(node, "duplicateConfirmed"),
        )
    }

    private companion object {
        val REQUIRED_FIELDS =
            setOf(
                "themeId",
                "themeName",
                "venueName",
                "playedAt",
                "headcount",
                "durationSeconds",
                "performance",
                "requestId",
            )
        val ALLOWED_FIELDS = REQUIRED_FIELDS + "duplicateConfirmed"
    }
}

internal class RecordEditDeserializer : ValueDeserializer<RecordEditBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): RecordEditBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject)
        val names = node.propertyNames()
        require(names.contains("performance") && ALLOWED_FIELDS.containsAll(names))
        val manualDetails =
            if (node.has("manualDetails")) {
                PlayRecordJson.manualDetails(node["manualDetails"])
            } else {
                null
            }
        return RecordEditBody(
            performance = PlayRecordJson.performance(node["performance"]),
            manualDetails = manualDetails,
            duplicateConfirmed = PlayRecordJson.optionalBoolean(node, "duplicateConfirmed"),
        )
    }

    private companion object {
        val ALLOWED_FIELDS = setOf("performance", "manualDetails", "duplicateConfirmed")
    }
}

private object PlayRecordJson {
    private val MANUAL_DETAIL_FIELDS =
        setOf("themeId", "themeName", "venueName", "playedAt", "headcount", "durationSeconds")
    private val PERFORMANCE_FIELDS = setOf("escaped", "hints", "elapsedSeconds", "remainingSeconds")

    fun manualDetails(node: JsonNode?): ManualDetailsBody {
        require(node != null && node.isObject && node.propertyNames() == MANUAL_DETAIL_FIELDS)
        return ManualDetailsBody(
            themeId = nullableUuid(node["themeId"]),
            themeName = text(node["themeName"]),
            venueName = text(node["venueName"]),
            playedAt = instant(node["playedAt"]),
            headcount = nullableInt(node["headcount"]),
            durationSeconds = nullableInt(node["durationSeconds"]),
        )
    }

    fun performance(node: JsonNode?): PerformanceInput {
        require(node != null && node.isObject)
        val names = node.propertyNames()
        require(names.contains("escaped") && names.contains("hints") && PERFORMANCE_FIELDS.containsAll(names))
        val escapedNode = node["escaped"]
        require(escapedNode != null && escapedNode.isBoolean)
        val hasElapsed = node.has("elapsedSeconds")
        val hasRemaining = node.has("remainingSeconds")
        val elapsed = if (hasElapsed) nullableInt(node["elapsedSeconds"]) else null
        val remaining = if (hasRemaining) nullableInt(node["remainingSeconds"]) else null
        val hasNullTime = (hasElapsed && elapsed == null) || (hasRemaining && remaining == null)
        return PerformanceInput(
            escaped = escapedNode.asBoolean(),
            hints = int(node["hints"]),
            elapsedSeconds = elapsed,
            remainingSeconds = remaining,
            hasTimeField = hasElapsed || hasRemaining,
            hasNullTimeField = hasNullTime,
        )
    }

    fun uuid(node: JsonNode?): UUID {
        require(node != null && node.isString)
        val raw = node.asString()
        val parsed = UUID.fromString(raw)
        require(parsed.toString().equals(raw, ignoreCase = true))
        return parsed
    }

    fun nullableUuid(node: JsonNode?): UUID? {
        require(node != null)
        return if (node.isNull) null else uuid(node)
    }

    fun text(node: JsonNode?): String {
        require(node != null && node.isString)
        return node.asString()
    }

    fun instant(node: JsonNode?): Instant {
        require(node != null && node.isString)
        return try {
            Instant.parse(node.asString())
        } catch (_: DateTimeParseException) {
            throw IllegalArgumentException("invalid playedAt")
        }
    }

    fun int(node: JsonNode?): Int {
        require(node != null && node.isIntegralNumber && node.canConvertToInt())
        return node.intValue()
    }

    fun nullableInt(node: JsonNode?): Int? {
        require(node != null)
        return if (node.isNull) null else int(node)
    }

    fun optionalBoolean(
        parent: JsonNode,
        field: String,
    ): Boolean {
        if (!parent.has(field)) return false
        val value = parent[field]
        require(value != null && value.isBoolean)
        return value.asBoolean()
    }
}
