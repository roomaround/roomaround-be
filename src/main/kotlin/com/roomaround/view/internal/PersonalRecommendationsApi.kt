// 인증된 회원의 개인 추천 목록 HTTP 요청을 검증하고 응답 모델로 반환한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.member.MemberId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(name = "ThemePickPage", requiredProperties = ["items", "nextCursor"])
internal data class ThemePickPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<ThemePickResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PersonalRecommendationsApi(
    private val recommendations: PersonalRecommendations,
) {
    @Operation(
        operationId = "personalPicks",
        summary = "개인 추천 목록",
        description = "지역과 공포도 한도 적용 후 내 플레이 이력을 제외합니다. 장르와 난이도에 같은 비중을 주며 빈자리를 임의로 채우지 않습니다.",
        parameters = [
            Parameter(
                name = "cursor",
                `in` = ParameterIn.QUERY,
                description = "첫 요청에는 생략합니다. 같은 조건과 정렬을 유지하세요.",
                schema = Schema(type = "string", minLength = 1),
            ),
            Parameter(
                name = "limit",
                `in` = ParameterIn.QUERY,
                description = "한 페이지의 최대 개수입니다.",
                schema = Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"),
            ),
        ],
    )
    @GetMapping("/members/me/recommendations")
    fun personalPicks(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): ThemePickPageResponse {
        val actor =
            principal?.name?.let { MemberId(UUID.fromString(it)) }
                ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")
        val cursor = request.single("cursor")?.also { require(it.isNotEmpty()) }
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        return recommendations.page(actor, cursor, limit)
    }

    private fun HttpServletRequest.single(name: String): String? {
        val values = getParameterValues(name) ?: return null
        require(values.size <= 1)
        return values.singleOrNull()
    }
}
