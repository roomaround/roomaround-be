// 방장 위임 요청과 응답의 JSON 형식을 모바일 OpenAPI 계약에 맞춰 변환한다.
package com.roomaround.view.internal

import com.roomaround.party.OwnershipTransfer
import com.roomaround.party.OwnershipTransferStatus
import com.roomaround.party.Reply
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.util.UUID

@JsonDeserialize(using = MemberTargetDeserializer::class)
@Schema(name = "MemberTarget", requiredProperties = ["memberId"])
internal data class MemberTargetBody(
    val memberId: UUID,
)

@JsonDeserialize(using = ReplyInputDeserializer::class)
@Schema(name = "ReplyInput", requiredProperties = ["reply"])
internal data class ReplyInputBody(
    val reply: Reply,
)

@Schema(name = "Transfer", requiredProperties = ["id", "partyId", "fromMemberId", "toMemberId", "status"])
internal data class TransferResponse(
    val id: UUID,
    val partyId: UUID,
    val fromMemberId: UUID,
    val toMemberId: UUID,
    val status: OwnershipTransferStatus,
)

internal fun OwnershipTransfer.response() = TransferResponse(id, party.value, fromMember.value, toMember.value, status)

internal class MemberTargetDeserializer : ValueDeserializer<MemberTargetBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): MemberTargetBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("memberId"))
        val memberId = node["memberId"]
        require(memberId != null && memberId.isString)
        return MemberTargetBody(UUID.fromString(memberId.asString()))
    }
}

internal class ReplyInputDeserializer : ValueDeserializer<ReplyInputBody>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): ReplyInputBody {
        val node = parser.readValueAsTree<JsonNode>()
        require(node.isObject && node.propertyNames() == setOf("reply"))
        val reply = node["reply"]
        require(reply != null && reply.isString)
        return ReplyInputBody(Reply.valueOf(reply.asString()))
    }
}
