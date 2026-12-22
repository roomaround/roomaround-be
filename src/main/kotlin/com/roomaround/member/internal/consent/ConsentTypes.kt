// 동의 이력과 채널별 마케팅 동의 변경의 요청·응답 모델을 정의한다.
package com.roomaround.member.internal.consent

import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant

internal enum class ConsentPolicy { TERMS, PRIVACY, MARKETING }

internal enum class MarketingChannel { EMAIL, PUSH }

@Schema(name = "Consent", requiredProperties = ["policy", "version", "channel", "granted", "recordedAt"])
internal data class ConsentView(
    val policy: ConsentPolicy,
    @field:Schema(minLength = 1, maxLength = 64)
    val version: String,
    @field:Schema(types = ["string", "null"], allowableValues = ["EMAIL", "PUSH"])
    val channel: MarketingChannel?,
    val granted: Boolean,
    val recordedAt: Instant,
)

@Schema(name = "ConsentPage", requiredProperties = ["items", "nextCursor"])
internal data class ConsentPageView(
    @field:ArraySchema(maxItems = 50)
    val items: List<ConsentView>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@Schema(requiredProperties = ["version", "granted"], additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
internal class MarketingInput(
    @field:Schema(minLength = 1, maxLength = 64)
    val version: String,
    val granted: Boolean,
)
