// 초대 링크 발급, 미리보기와 수락 요청·응답의 JSON 형식을 모바일 OpenAPI 계약에 맞춰 변환한다.
package com.roomaround.view.internal

import com.roomaround.party.InviteLinkIssued
import com.roomaround.party.InviteLinkPreview
import com.roomaround.party.InvitePreviewAvailability
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@Schema(name = "Link", requiredProperties = ["id", "url", "expiresAt"])
internal data class LinkResponse(
    val id: UUID,
    @field:Schema(format = "uri")
    val url: String,
    @field:Schema(format = "date-time")
    val expiresAt: Instant,
)

@JsonDeserialize(using = InviteCodeDeserializer::class)
@Schema(name = "InviteCode", requiredProperties = ["token"])
internal data class InviteCodeBody(
    @field:Schema(minLength = 1, maxLength = 512, description = "공유 링크에서 추출합니다. 로그와 분석 이벤트에 기록하지 않습니다.")
    val token: String,
)

@Schema(name = "InvitePreview", requiredProperties = ["name", "expectedAt", "vacancies", "availability"])
internal data class InvitePreviewResponse(
    @field:Schema(minLength = 1, maxLength = 20)
    val name: String,
    @field:Schema(format = "date-time")
    val expectedAt: Instant,
    @field:Schema(minimum = "0")
    val vacancies: Int,
    val availability: InvitePreviewAvailability,
)

internal fun InviteLinkIssued.toResponse(): LinkResponse = LinkResponse(id = id, url = url, expiresAt = expiresAt)

internal fun InviteLinkPreview.toResponse(): InvitePreviewResponse =
    InvitePreviewResponse(
        name = name,
        expectedAt = expectedAt,
        vacancies = vacancies,
        availability = availability,
    )

internal class InviteCodeDeserializer : ValueDeserializer<InviteCodeBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): InviteCodeBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("token"))
        val token = node["token"]
        require(token != null && token.isString)
        val value = token.asString()
        require(value.isNotBlank() && '\u0000' !in value && value.length <= MAX_TOKEN_LENGTH)
        return InviteCodeBody(value)
    }

    private companion object {
        const val MAX_TOKEN_LENGTH = 512
    }
}
