// 프로필 변경 요청에서 필드 누락과 명시적인 사진 초기화를 구분한다.
package com.roomaround.member.internal.auth

import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.net.URI
import java.util.UUID

@Schema(requiredProperties = ["id", "nickname", "avatarUrl"])
internal class Person(
    val id: UUID,
    val nickname: String,
    @field:Schema(types = ["string", "null"], format = "uri") val avatarUrl: String?,
)

private const val MAX_AVATAR_LENGTH = 2048

@Schema(minProperties = 1, additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
internal class ProfileEdit(
    @field:Schema(minLength = 1, requiredMode = Schema.RequiredMode.NOT_REQUIRED) val nickname: String,
    @field:Schema(types = ["string", "null"], format = "uri", maxLength = MAX_AVATAR_LENGTH) val avatarUrl: String?,
)

@Schema(additionalProperties = Schema.AdditionalPropertiesValue.FALSE)
internal class ProfileNameInput(
    @field:Schema(minLength = 1) val nickname: String,
)

@ApiResponse(
    responseCode = "500",
    description = "INTERNAL_ERROR",
    content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class))],
)
@RestController
@RequestMapping("/api/v1/members", produces = ["application/json"])
internal class ProfileApi(
    private val profiles: Profiles,
    private val names: NicknameLookup,
    private val addresses: ClientAddress,
) {
    @Operation(summary = "공개 프로필 조회", security = [SecurityRequirement(name = "serviceToken")])
    @GetMapping("/{memberId}")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun publicProfile(
        @PathVariable memberId: UUID,
    ): Person = profiles.find(memberId) ?: throw AuthFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")

    @Operation(summary = "프로필용 닉네임 확인", security = [SecurityRequirement(name = "serviceToken")])
    @PostMapping("/me/nickname-check", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun checkMyNickname(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @RequestBody @Schema(implementation = ProfileNameInput::class) body: JsonNode,
        request: HttpServletRequest,
    ): Availability {
        require(body.isObject && body.size() == 1)
        return names.availability(UUID.fromString(principal.name), body.string("nickname"), addresses.resolve(request))
    }

    @Operation(summary = "닉네임과 프로필 변경", security = [SecurityRequirement(name = "serviceToken")])
    @PatchMapping("/me", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun editMyProfile(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
        @RequestBody @Schema(implementation = ProfileEdit::class) body: JsonNode,
    ): Person {
        require(body.isObject && !body.isEmpty && body.propertyNames().all { it == "nickname" || it == "avatarUrl" })
        val nickname = if (body.has("nickname")) body.string("nickname") else null
        val avatar = if (body.hasNonNull("avatarUrl")) body.string("avatarUrl") else null
        avatar?.let {
            require(it.length <= MAX_AVATAR_LENGTH)
            val uri = URI.create(it)
            require(uri.port == -1 || uri.port in 1..MAX_PORT)
            require(uri.scheme.equals("https", true) && uri.host != null && uri.rawUserInfo == null)
        }
        return profiles.edit(UUID.fromString(principal.name), nickname, avatar, body.has("avatarUrl"))
    }

    private fun JsonNode.string(key: String): String {
        require(path(key).isString)
        return path(key).asString()
    }

    private companion object {
        const val MAX_PORT = 65535
    }
}
