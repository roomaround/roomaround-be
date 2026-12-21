// 인증된 회원의 취향 조회와 전체 교체 HTTP 계약을 제공한다.
package com.roomaround.member.internal.preference

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController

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
@RequestMapping("/api/v1/members/me/preferences", produces = ["application/json"])
internal class PreferencesApi(
    private val preferences: PreferencesService,
) {
    @Operation(summary = "내 취향 조회", security = [SecurityRequirement(name = "serviceToken")])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping
    fun myPreferences(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
    ): PreferencesView = PreferencesView(preferences.myPreferences(principal))

    @Operation(summary = "취향 전체 저장", security = [SecurityRequirement(name = "serviceToken")])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST, INVALID_REGION",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @PutMapping(consumes = ["application/json"])
    fun savePreferences(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @RequestBody input: PreferenceInput,
    ): PreferencesView =
        try {
            PreferencesView(preferences.savePreferences(principal, input))
        } catch (_: InvalidPreferenceRegion) {
            throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REGION")
        }
}
