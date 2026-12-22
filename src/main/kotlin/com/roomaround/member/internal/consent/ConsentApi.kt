// 인증된 회원의 동의 이력 조회와 채널별 마케팅 동의 변경 HTTP 계약을 제공한다.
package com.roomaround.member.internal.consent

import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import io.swagger.v3.oas.models.media.Schema as OpenApiSchema

@ApiResponse(
    responseCode = "401",
    description = "AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN",
    headers = [Header(name = "WWW-Authenticate", schema = Schema(type = "string"))],
    content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class))],
)
@ApiResponse(
    responseCode = "403",
    description = "FORBIDDEN",
    content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class))],
)
@ApiResponse(
    responseCode = "500",
    description = "INTERNAL_ERROR",
    content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class))],
)
@RestController
@RequestMapping("/api/v1/members/me", produces = ["application/json"])
internal class ConsentApi(
    private val consents: ConsentService,
) {
    @Operation(summary = "동의와 철회 이력", security = [SecurityRequirement(name = "serviceToken")])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST, INVALID_CURSOR",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @GetMapping("/consents")
    fun consents(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @RequestParam(required = false) cursor: String?,
        @RequestParam(required = false) limit: Int?,
    ): ConsentPageView = consents.listConsents(principal, cursor, limit)

    @Operation(summary = "채널별 마케팅 동의 또는 철회", security = [SecurityRequirement(name = "serviceToken")])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @ApiResponse(
        responseCode = "404",
        description = "NOT_FOUND",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @ApiResponse(
        responseCode = "409",
        description = "POLICY_CHANGED",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @PutMapping("/marketing/{channel}", consumes = ["application/json"])
    fun updateMarketing(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @PathVariable channel: MarketingChannel,
        @RequestBody @Schema(implementation = MarketingInput::class) body: JsonNode,
    ): ConsentView {
        require(body.isObject && body.size() == 2 && body.has("version") && body.has("granted"))
        val versionNode = body.path("version")
        val grantedNode = body.path("granted")
        require(versionNode.isString && grantedNode.isBoolean)
        val version = versionNode.asString()
        require(version.isNotBlank() && version.length <= MAX_VERSION_LENGTH)
        return consents.updateMarketing(principal, channel, version, grantedNode.asBoolean())
    }

    private companion object {
        const val MAX_VERSION_LENGTH = 64
    }
}

@Configuration(proxyBeanMethods = false)
internal class ConsentContract {
    @Bean
    fun nullableConsentChannel(): OpenApiCustomizer =
        OpenApiCustomizer { api ->
            val consent = api.components?.schemas?.get("ConsentView") ?: return@OpenApiCustomizer
            val channel = OpenApiSchema<Any>()
            channel.anyOf =
                listOf(
                    OpenApiSchema<String>().apply {
                        types = setOf("string")
                        enum = MarketingChannel.entries.map { it.name }
                    },
                    OpenApiSchema<Any>().apply { types = setOf("null") },
                )
            consent.properties["channel"] = channel
        }
}
