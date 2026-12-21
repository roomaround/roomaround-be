// 앱의 소셜 로그인, 가입 완료와 기기 세션 API를 제공한다.
package com.roomaround.member.internal.auth

import com.roomaround.api.ApiProblem
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import jakarta.validation.Valid
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@ApiResponse(
    responseCode = "500",
    description = "INTERNAL_ERROR",
    content = [Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class))],
)
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
internal class AuthApi(
    private val login: Login,
    private val signup: Signup,
    private val names: NicknameLookup,
    private val sessions: Sessions,
    private val addresses: ClientAddress,
) {
    @Operation(summary = "5분간 유효한 로그인 시도와 SDK에 전달할 nonce 발급")
    @PostMapping("/auth/attempts", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun start(
        @Valid @RequestBody body: StartLogin,
        request: HttpServletRequest,
    ): Challenge = login.start(body, addresses.resolve(request))

    @Operation(summary = "ID 토큰 검증 후 가입 단계 또는 기기 세션 발급")
    @PostMapping("/auth/login", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun exchange(
        @Valid @RequestBody body: Proof,
        request: HttpServletRequest,
    ): LoginResult = login.exchange(body, addresses.resolve(request))

    @Operation(summary = "가입 도중 닉네임 사용 가능 여부 확인")
    @PostMapping("/auth/signup/nickname", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun nickname(
        @Valid @RequestBody body: NicknameCheck,
        request: HttpServletRequest,
    ): Availability = names.availability(body, addresses.resolve(request))

    @Operation(summary = "이메일, 닉네임과 필수 동의로 가입 완료 또는 재개")
    @PostMapping("/auth/signup", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun complete(
        @Valid @RequestBody body: SignupInput,
    ): Tokens = signup.complete(body)

    @Operation(summary = "기기 세션의 접근 토큰과 갱신 토큰을 한 번에 교체")
    @PostMapping("/auth/refresh", consumes = ["application/json"])
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun refresh(
        @Valid @RequestBody body: RefreshInput,
    ): Tokens {
        val next = sessions.rotate(body.refreshToken)
        return next ?: throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REFRESH")
    }

    @Operation(summary = "현재 기기 세션 폐기", security = [SecurityRequirement(name = "serviceToken")])
    @PostMapping("/auth/logout")
    @ApiResponse(responseCode = "204", description = "처리 완료")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    fun logout(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
    ) = sessions.logout(UUID.fromString(principal.getAttribute("session")))

    @Operation(summary = "로그인한 회원의 프로필 조회", security = [SecurityRequirement(name = "serviceToken")])
    @GetMapping("/members/me")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    fun me(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal,
    ): MyProfile = sessions.profile(UUID.fromString(principal.name))
}
