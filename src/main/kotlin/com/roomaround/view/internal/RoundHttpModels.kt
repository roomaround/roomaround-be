// 추천 회차의 요청과 응답을 모바일 계약의 필드와 개인별 공개 범위에 맞춰 변환한다.
package com.roomaround.view.internal

import com.roomaround.party.RoundStatus
import com.roomaround.party.RoundTally
import com.roomaround.party.VoteProgress
import com.roomaround.view.DiscoveryCard
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@JsonDeserialize(using = RoundRequestDeserializer::class)
@Schema(name = "RoundRequest", requiredProperties = ["requestId", "previousRoundId"])
internal data class RoundRequestBody(
    val requestId: UUID,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val previousRoundId: UUID?,
)

@JsonDeserialize(using = ChooseThemeDeserializer::class)
@Schema(name = "ChooseTheme", requiredProperties = ["themeId"])
internal data class ChooseThemeBody(
    val themeId: UUID,
)

internal class RoundRequestDeserializer : ValueDeserializer<RoundRequestBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): RoundRequestBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("requestId", "previousRoundId"))
        val requestId = uuid(node["requestId"])
        val previous = node["previousRoundId"]
        val previousRoundId = if (previous.isNull) null else uuid(previous)
        return RoundRequestBody(requestId, previousRoundId)
    }
}

internal class ChooseThemeDeserializer : ValueDeserializer<ChooseThemeBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): ChooseThemeBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("themeId"))
        return ChooseThemeBody(uuid(node["themeId"]))
    }
}

private fun uuid(node: JsonNode?): UUID {
    require(node != null && node.isString)
    return UUID.fromString(node.asString())
}

@Schema(name = "Tally", requiredProperties = ["themeId", "votes"])
internal data class TallyResponse(
    val themeId: UUID,
    val votes: Int,
)

internal fun RoundTally.response() = TallyResponse(themeId.value, votes)

@Schema(name = "ThemePick", requiredProperties = ["theme", "reasons"])
internal data class ThemePickResponse(
    val theme: DiscoveryCard,
    val reasons: List<String>,
)

@Schema(
    name = "Round",
    requiredProperties = [
        "id", "candidates", "status", "deadline", "myVote", "totals", "leaders", "selectedThemeId", "voteProgress",
    ],
)
internal data class RoundBody(
    val id: UUID,
    val candidates: List<ThemePickResponse>,
    val status: RoundStatus,
    @field:Schema(types = ["string", "null"], format = "date-time")
    val deadline: Instant?,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val myVote: UUID?,
    val totals: List<TallyResponse>?,
    val leaders: List<UUID>,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val selectedThemeId: UUID?,
    val voteProgress: VoteProgress?,
)

@Schema(name = "RoundResponse", requiredProperties = ["round", "reason"])
internal data class RoundResponseBody(
    val round: RoundBody?,
    val reason: RoundReason?,
)

internal enum class RoundReason { NO_MATCH, EXHAUSTED }

@Schema(name = "RoundPage", requiredProperties = ["items", "nextCursor"])
internal data class RoundPageBody(
    val items: List<RoundBody>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)
