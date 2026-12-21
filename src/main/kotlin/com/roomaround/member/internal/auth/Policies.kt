// 설정에 등록된 약관 게시본과 현행 목록의 응답을 정의한다.
package com.roomaround.member.internal.auth

import io.swagger.v3.oas.annotations.media.Schema
import java.net.URI
import java.time.Instant

internal enum class PolicyKind { TERMS, PRIVACY, MARKETING }

internal const val POLICY_VERSION_LIMIT = 64
internal const val POLICY_VERSION_PATTERN = "^(?!\\.{1,2}$)[a-zA-Z0-9._~-]{1,64}$"

@Schema(requiredProperties = ["policy", "version", "effectiveAt", "url", "required"])
internal class Policy(
    val policy: PolicyKind,
    @field:Schema(minLength = 1, maxLength = POLICY_VERSION_LIMIT, pattern = POLICY_VERSION_PATTERN)
    val version: String,
    val effectiveAt: Instant,
    val url: URI,
) {
    val required: Boolean get() = policy != PolicyKind.MARKETING

    init {
        require(POLICY_VERSION_PATTERN.toRegex().matches(version)) {
            "약관 버전은 URL 경로에서 조회할 수 있어야 합니다."
        }
        require(url.scheme.equals("https", ignoreCase = true) && url.host != null && url.userInfo == null) {
            "약관에는 공개 HTTPS URL이 필요합니다."
        }
    }
}

internal class Policies(
    val items: List<Policy>,
)
