// 지명 초대 검색, 발송, 조회와 응답의 JSON 형식을 모바일 OpenAPI 계약에 맞춰 변환한다.
package com.roomaround.view.internal

import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.party.InvitationExpiresReason
import com.roomaround.party.InvitationStatus
import com.roomaround.party.InvitationView
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@JsonDeserialize(using = NameInputDeserializer::class)
@Schema(name = "NameInput", requiredProperties = ["nickname"])
internal data class NameInputBody(
    @field:Schema(minLength = 1, maxLength = 16)
    val nickname: String,
)

@Schema(
    name = "Invite",
    requiredProperties = [
        "id",
        "partyId",
        "sender",
        "recipient",
        "status",
        "expiresReason",
        "partyName",
        "expectedAt",
        "vacancies",
    ],
)
internal data class InviteResponse(
    val id: UUID,
    val partyId: UUID,
    val sender: PersonResponse,
    val recipient: PersonResponse,
    val status: InvitationStatus,
    val expiresReason: InvitationExpiresReason?,
    @field:Schema(minLength = 1, maxLength = 20)
    val partyName: String,
    @field:Schema(types = ["string", "null"], format = "date-time")
    val expectedAt: Instant?,
    @field:Schema(minimum = "0")
    val vacancies: Int,
)

@Schema(name = "InvitePage", requiredProperties = ["items", "nextCursor"])
internal data class InvitePageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<InviteResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

internal fun PublicMemberProfile.toPersonResponse(): PersonResponse = PersonResponse(id, nickname, avatarUrl)

internal fun InvitationView.toResponse(profiles: Map<MemberId, PublicMemberProfile>): InviteResponse =
    InviteResponse(
        id = id,
        partyId = party.value,
        sender = profiles[sender]?.toPersonResponse() ?: fallbackPerson(sender),
        recipient = profiles[recipient]?.toPersonResponse() ?: fallbackPerson(recipient),
        status = status,
        expiresReason = expiresReason,
        partyName = partyName,
        expectedAt = expectedAt,
        vacancies = vacancies,
    )

private fun fallbackPerson(memberId: MemberId): PersonResponse = PersonResponse(memberId.value, "알 수 없는 회원", null)

internal class NameInputDeserializer : ValueDeserializer<NameInputBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): NameInputBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("nickname"))
        val nickname = node["nickname"]
        require(nickname != null && nickname.isString)
        val value = nickname.asString()
        require(value.isNotBlank() && '\u0000' !in value && value.length <= MAX_NICKNAME_LENGTH)
        return NameInputBody(value)
    }

    private companion object {
        const val MAX_NICKNAME_LENGTH = 16
    }
}
