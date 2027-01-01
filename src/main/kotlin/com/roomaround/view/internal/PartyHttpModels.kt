// 파티 도메인 값을 모바일 요청 및 응답의 공개 JSON 형식으로 변환한다.
package com.roomaround.view.internal

import com.fasterxml.jackson.annotation.JsonProperty
import com.roomaround.member.PublicMemberProfile
import com.roomaround.party.Booking
import com.roomaround.party.PartyConditions
import com.roomaround.party.PartyCriteria
import com.roomaround.party.PartyStage
import com.roomaround.party.PollResult
import com.roomaround.party.VoteProgress
import com.roomaround.view.NextAction
import com.roomaround.view.PartyCard
import com.roomaround.view.PartyDetail
import com.roomaround.view.PartyPreview
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

internal data class PartyInput(
    @param:JsonDeserialize(using = PartyStringDeserializer::class)
    val name: String,
    @param:JsonDeserialize(using = PartyStringDeserializer::class)
    val intro: String,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = PartyCapacityDeserializer::class)
    @field:Schema(minimum = "1", maximum = "4")
    val capacity: Int,
    @param:JsonDeserialize(using = PartyInstantDeserializer::class)
    val expectedAt: Instant,
    @param:JsonDeserialize(using = PartyCriteriaDeserializer::class)
    val criteria: PartyCriteria,
    val requestId: UUID,
) {
    fun conditions() = PartyConditions(name, intro, capacity, expectedAt, criteria)
}

@Schema(requiredProperties = ["name", "intro", "capacity", "expectedAt", "criteria", "invalidateCandidates"])
internal data class PartyEdit(
    @param:JsonDeserialize(using = PartyStringDeserializer::class)
    val name: String,
    @param:JsonDeserialize(using = PartyStringDeserializer::class)
    val intro: String,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = PartyCapacityDeserializer::class)
    @field:Schema(minimum = "1", maximum = "4")
    val capacity: Int,
    @param:JsonDeserialize(using = PartyInstantDeserializer::class)
    val expectedAt: Instant,
    @param:JsonDeserialize(using = PartyCriteriaDeserializer::class)
    val criteria: PartyCriteria,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = PartyConfirmationDeserializer::class)
    val invalidateCandidates: Boolean,
    @field:Schema(description = "무효화 확인 시 화면에서 확인한 최신 회차 ID")
    val confirmedRoundId: UUID? = null,
) {
    fun conditions() = PartyConditions(name, intro, capacity, expectedAt, criteria)

    fun confirmedRound(): UUID? {
        require(invalidateCandidates || confirmedRoundId == null)
        return if (invalidateCandidates) requireNotNull(confirmedRoundId) else null
    }
}

// JSON 문자열과 문자열 배열만 파티 조건 입력으로 허용한다.
internal class PartyStringDeserializer : ValueDeserializer<String>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): String =
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            parser.string
        } else {
            context.reportInputMismatch(this, "string required")
        }
}

internal class PartyInstantDeserializer : ValueDeserializer<Instant>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Instant {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return context.reportInputMismatch(this, "date-time string required")
        }
        return try {
            Instant.parse(parser.string)
        } catch (_: DateTimeParseException) {
            context.reportInputMismatch(this, "date-time string required")
        }
    }
}

internal class PartyCriteriaDeserializer : ValueDeserializer<PartyCriteria>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): PartyCriteria {
        val node = context.readTree(parser)
        return PartyCriteria(
            strings(node, "regions", context),
            strings(node, "genres", context),
            strings(node, "difficulties", context),
        )
    }

    private fun strings(
        node: JsonNode,
        name: String,
        context: DeserializationContext,
    ): List<String> {
        val values = node.path(name)
        if (!values.isArray || values.any { !it.isString }) {
            return context.reportInputMismatch(this, "string array required for %s", name)
        }
        return values
            .iterator()
            .asSequence()
            .map { it.asString() }
            .toList()
    }
}

// 파티 요청에서 숫자 문자열과 소수의 정수 변환을 허용하지 않는다.
internal class PartyCapacityDeserializer : ValueDeserializer<Int>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Int = if (parser.isExpectedNumberIntToken) parser.intValue else invalid(context)

    override fun getNullValue(context: DeserializationContext): Int = invalid(context)

    private fun invalid(context: DeserializationContext): Int = context.reportInputMismatch(this, "integer required")
}

internal class PartyConfirmationDeserializer : ValueDeserializer<Boolean>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Boolean =
        when (parser.currentToken()) {
            JsonToken.VALUE_TRUE -> true
            JsonToken.VALUE_FALSE -> false
            else -> invalid(context)
        }

    override fun getNullValue(context: DeserializationContext): Boolean = invalid(context)

    private fun invalid(context: DeserializationContext): Boolean =
        context.reportInputMismatch(this, "invalidateCandidates must be a boolean")
}

@Schema(name = "Person", requiredProperties = ["id", "nickname", "avatarUrl"])
internal data class PersonResponse(
    val id: UUID,
    val nickname: String,
    @field:Schema(types = ["string", "null"], format = "uri") val avatarUrl: String?,
)

private fun PublicMemberProfile.response() = PersonResponse(id, nickname, avatarUrl)

@Schema(name = "PartyCard", requiredProperties = ["expectedAt", "voteProgress"])
internal data class PartyCardResponse(
    val id: UUID,
    val name: String,
    val ownerId: UUID,
    val memberCount: Int,
    val capacity: Int,
    val expectedAt: Instant?,
    val stage: PartyStage,
    val nextAction: NextAction,
    val voteProgress: VoteProgress?,
)

internal fun PartyCard.response() =
    PartyCardResponse(id.value, name, owner.value, memberCount, capacity, expectedAt, stage, nextAction, voteProgress)

@Schema(name = "PartyPreview", requiredProperties = ["expectedAt", "voteProgress"])
internal data class PartyPreviewResponse(
    val id: UUID,
    val name: String,
    val ownerId: UUID,
    val memberCount: Int,
    val capacity: Int,
    val expectedAt: Instant?,
    val stage: PartyStage,
    val nextAction: NextAction,
    val voteProgress: VoteProgress?,
    val memberPreview: List<PersonResponse>,
)

internal fun PartyPreview.response(): PartyPreviewResponse {
    val card = card.response()
    return PartyPreviewResponse(
        card.id,
        card.name,
        card.ownerId,
        card.memberCount,
        card.capacity,
        card.expectedAt,
        card.stage,
        card.nextAction,
        card.voteProgress,
        memberPreview.map { it.response() },
    )
}

@Schema(requiredProperties = ["items", "nextCursor"])
internal data class PartyCardPage(
    val items: List<PartyPreviewResponse>,
    val nextCursor: String?,
)

@Schema(name = "Booking", requiredProperties = ["headcount", "durationSeconds", "endsAt"])
internal data class BookingResponse(
    val partyId: UUID,
    val themeId: UUID,
    val venueName: String,
    val scheduledAt: Instant,
    val headcount: Int?,
    val durationSeconds: Int?,
    val endsAt: Instant?,
    val revision: UUID,
)

private fun Booking.response() =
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

internal enum class PartyRole { OWNER, MEMBER }

@Schema(name = "PartyDetail", requiredProperties = ["roundId", "selectedThemeId", "votingDeadline", "booking"])
internal data class PartyDetailResponse(
    val party: PartyCardResponse,
    val intro: String,
    val criteria: PartyCriteria,
    val members: List<PersonResponse>,
    val myRole: PartyRole,
    val roundId: UUID?,
    val selectedThemeId: UUID?,
    val votingDeadline: Instant?,
    val needsVote: Boolean,
    val canReview: Boolean,
    val needsReview: Boolean,
    val hasRecord: Boolean,
    val canReschedule: Boolean,
    val booking: BookingResponse?,
)

internal fun PartyDetail.response(): PartyDetailResponse {
    val status = snapshot.status
    return PartyDetailResponse(
        card.response(),
        snapshot.intro,
        snapshot.criteria,
        members.map { it.response() },
        if (isOwner) PartyRole.OWNER else PartyRole.MEMBER,
        status.recommendation?.roundId,
        (status.result as? PollResult.Selected)?.themeId?.value,
        status.votingDeadline,
        status.needsVote,
        status.canReview,
        needsReview,
        hasRecord,
        status.canReschedule,
        status.booking?.response(),
    )
}
