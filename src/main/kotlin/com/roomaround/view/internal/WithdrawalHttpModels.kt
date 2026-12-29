// 회원 탈퇴 사전 확인 응답과 탈퇴 요청의 공개 JSON 형식을 정의한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.annotations.media.Schema
import java.util.UUID

@Schema(name = "WithdrawalPlan", requiredProperties = ["ownedParties", "requiresAction"])
internal data class WithdrawalPlanResponse(
    val ownedParties: List<PartyCardResponse>,
    val requiresAction: Boolean,
)

@Schema(name = "WithdrawalRequest", requiredProperties = ["requestId", "confirmed"])
internal data class WithdrawalRequestBody(
    @field:Schema(description = "작업마다 새로운 UUID를 만듭니다. 같은 요청의 재시도에만 재사용합니다.")
    val requestId: UUID,
    @field:Schema(allowableValues = ["true"])
    val confirmed: Boolean,
)
