// 로그인 여부와 관계없이 현행 약관 및 등록된 지정 버전의 게시본을 조회한다.
package com.roomaround.member.internal.auth

import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import jakarta.validation.constraints.Pattern
import jakarta.validation.constraints.Size
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

@ApiResponse(
    responseCode = "500",
    description = "INTERNAL_ERROR",
    content = [
        Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
    ],
)
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/policies", produces = ["application/json"])
internal class PolicyApi(
    private val settings: AuthSettings,
) {
    @Operation(summary = "현행 약관과 개인정보 처리방침")
    @GetMapping
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "503",
        description = "PROVIDER_UNAVAILABLE",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    fun latestPolicies(): Policies = settings.latestPolicies()

    @Operation(summary = "지정 버전 약관")
    @GetMapping("/{policy}/versions/{version}")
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
    fun policyVersion(
        @PathVariable policy: PolicyKind,
        @PathVariable
        @Pattern(regexp = POLICY_VERSION_PATTERN)
        @Size(min = 1, max = POLICY_VERSION_LIMIT)
        version: String,
    ): Policy = settings.policyVersion(policy, version)
}
