// 앱에 전달하는 인증 결과와 서버 내부에서만 사용하는 로그인 증빙을 정의한다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Identity
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.validation.Valid
import jakarta.validation.constraints.Email
import jakarta.validation.constraints.NotBlank
import jakarta.validation.constraints.Size
import org.springframework.http.HttpStatus
import java.time.Instant
import java.util.UUID

internal enum class Provider { GOOGLE, KAKAO, APPLE }

internal enum class Platform { ANDROID, IOS }

internal data class StartLogin(
    val provider: Provider,
    val platform: Platform,
)

internal data class Challenge(
    val attemptId: UUID,
    val nonce: String,
    val expiresAt: Instant,
)

internal class NicknameCheck(
    @field:NotBlank @field:Size(max = 128) val signupToken: String,
    @field:NotBlank val nickname: String,
)

internal data class Availability(
    val available: Boolean,
)

internal class Proof(
    val attemptId: UUID,
    @field:NotBlank @field:Size(max = 16384) val idToken: String,
    @field:Size(max = 4096) val authorizationCode: String? = null,
)

internal class LoginAttempt(
    val client: StartLogin,
    val audience: String,
    val nonceHash: String,
)

internal class Verified(
    val identity: Identity,
    val email: String?,
    val appleGrant: ByteArray? = null,
)

@Schema(requiredProperties = ["signupToken", "nickname", "email", "consents"])
internal class SignupInput(
    @field:NotBlank @field:Size(max = 128) val signupToken: String,
    @field:Schema(description = "신규 닉네임은 한글 2, 영문과 숫자, _, - 각 1로 합계 4~16이며 글자 필수")
    @field:NotBlank val nickname: String,
    @field:Schema(description = "소셜 계정의 이메일이 있으면 해당 주소를 사용하고 없으면 직접 입력")
    @field:NotBlank
    @field:Size(max = 254)
    @field:Email val email: String,
    @field:Valid val consents: RequiredConsents,
    @field:Valid val preferences: Taste? = null,
)

internal class RequiredConsents(
    @field:NotBlank @field:Size(max = 64) val termsVersion: String,
    @field:NotBlank @field:Size(max = 64) val privacyVersion: String,
    val acceptTerms: Boolean,
    val acceptPrivacy: Boolean,
)

internal class Taste(
    @field:Size(max = 50) val genres: Set<
        @NotBlank
        @Size(max = 64)
        String,
    >,
    @field:Size(max = 50) val difficulties: Set<
        @NotBlank
        @Size(max = 64)
        String,
    >,
    @field:NotBlank @field:Size(max = 40) val fear: String,
    @field:Size(max = 50) val regions: Set<
        @NotBlank
        @Size(max = 64)
        String,
    >,
)

internal class RefreshInput(
    @field:NotBlank @field:Size(max = 128) val refreshToken: String,
)

internal class Tokens(
    val accessToken: String,
    val refreshToken: String,
    val expiresAt: Instant,
    val refreshExpiresAt: Instant,
)

internal class SignupProgress(
    val signupToken: String,
    val email: String?,
    val nickname: String?,
    val termsVersion: String,
    val privacyVersion: String,
)

internal enum class NextStep { COMPLETE_SIGNUP, AUTHENTICATED }

internal class LoginResult(
    val nextStep: NextStep,
    val signup: SignupProgress? = null,
    val session: Tokens? = null,
)

internal class MyProfile(
    val id: UUID,
    val nickname: String,
    val email: String,
)

internal class AuthFailure(
    val status: Int,
    val code: String,
) : RuntimeException(code)

internal fun invalidProof(): Nothing = throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_LOGIN_PROOF")

internal fun unavailable(): Nothing = throw AuthFailure(HttpStatus.SERVICE_UNAVAILABLE.value(), "PROVIDER_UNAVAILABLE")
