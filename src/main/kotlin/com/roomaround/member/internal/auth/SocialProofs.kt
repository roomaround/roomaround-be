// 신뢰하는 발급자의 공개키와 로그인 시도에 묶인 클레임을 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Identity
import jakarta.validation.Validator
import org.springframework.http.client.SimpleClientHttpRequestFactory
import org.springframework.security.oauth2.jose.jws.SignatureAlgorithm
import org.springframework.security.oauth2.jwt.BadJwtException
import org.springframework.security.oauth2.jwt.Jwt
import org.springframework.security.oauth2.jwt.JwtDecoder
import org.springframework.security.oauth2.jwt.JwtException
import org.springframework.security.oauth2.jwt.MappedJwtClaimSetConverter
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import org.springframework.stereotype.Component
import org.springframework.web.client.RestTemplate
import java.time.Duration
import java.time.Instant

internal fun interface SigningKeys {
    fun decoder(provider: Provider): JwtDecoder
}

@Component
internal class ProviderKeys : SigningKeys {
    private val clients =
        mapOf(
            Provider.GOOGLE to "https://www.googleapis.com/oauth2/v3/certs",
            Provider.KAKAO to "https://kauth.kakao.com/.well-known/jwks.json",
            Provider.APPLE to "https://appleid.apple.com/auth/keys",
        ).mapValues { (_, uri) ->
            NimbusJwtDecoder
                .withJwkSetUri(uri)
                .jwsAlgorithm(SignatureAlgorithm.RS256)
                .restOperations(RestTemplate(authHttpFactory()))
                .build()
                .requireIssuedAt()
        }

    override fun decoder(provider: Provider): JwtDecoder = clients.getValue(provider)
}

// 기본 변환기가 발급 시각을 추정하기 전에 원본 필드를 확인한다.
internal fun NimbusJwtDecoder.requireIssuedAt(): NimbusJwtDecoder =
    apply {
        val defaults = MappedJwtClaimSetConverter.withDefaults(emptyMap())
        setClaimSetConverter { claims ->
            if (claims["iat"] == null) throw BadJwtException("Missing iat")
            defaults.convert(claims)
        }
    }

private const val CONNECT_SECONDS = 3L
private const val READ_SECONDS = 5L

internal fun authHttpFactory() =
    SimpleClientHttpRequestFactory().apply {
        setConnectTimeout(Duration.ofSeconds(CONNECT_SECONDS))
        setReadTimeout(Duration.ofSeconds(READ_SECONDS))
    }

@Component
internal class SocialProofs(
    private val keys: SigningKeys,
    private val settings: AuthSettings,
    private val validator: Validator,
) {
    fun verify(
        attempt: LoginAttempt,
        token: String,
    ): Verified {
        val provider = attempt.client.provider
        val jwt = decode(provider, token)
        val now = Instant.now()
        val subject = jwt.claims["sub"] as? String ?: invalidProof()
        if (subject.isBlank() || subject.length > MAX_SUBJECT) invalidProof()
        if (jwt.expiresAt?.isAfter(now) != true) invalidProof()
        if (jwt.issuedAt?.isBefore(now.plusSeconds(CLOCK_SKEW)) != true) invalidProof()
        if (jwt.notBefore?.isAfter(now) == true) invalidProof()
        val nonce = jwt.claims["nonce"] as? String ?: invalidProof()
        if (Secrets.hash(nonce) != attempt.nonceHash) invalidProof()
        validateClient(attempt, jwt)
        return Verified(Identity(provider.name.lowercase(), subject), trustedEmail(provider, jwt))
    }

    private fun validateClient(
        attempt: LoginAttempt,
        jwt: Jwt,
    ) {
        val provider = attempt.client.provider
        val issuer = jwt.claims["iss"]?.toString()
        if (issuer !in ISSUERS.getValue(provider)) invalidProof()
        if (settings.audience(attempt.client) != attempt.audience) invalidProof()
        if (jwt.audience != listOf(attempt.audience)) invalidProof()
        if (provider == Provider.GOOGLE) {
            val presenters =
                settings.googlePresenters[
                    attempt.client.platform.name
                        .lowercase(),
                ].orEmpty()
            val azp = jwt.claims["azp"]
            if (presenters.isNotEmpty() && azp !in presenters) invalidProof()
            if (presenters.isEmpty() && azp != null && azp != attempt.audience) invalidProof()
        }
    }

    private fun trustedEmail(
        provider: Provider,
        jwt: Jwt,
    ): String? {
        val email = jwt.claims["email"] as? String ?: return null
        val verified = jwt.claims["email_verified"] in listOf(true, "true")
        val valid = validator.validateValue(SendEmail::class.java, "email", email).isEmpty()
        val hosted = !(jwt.claims["hd"] as? String).isNullOrBlank() || email.endsWith("@gmail.com", true)
        return email.takeIf { verified && valid && (provider != Provider.GOOGLE || hosted) }
    }

    private fun decode(
        provider: Provider,
        token: String,
    ): Jwt =
        try {
            keys.decoder(provider).decode(token)
        } catch (_: BadJwtException) {
            invalidProof()
        } catch (_: JwtException) {
            unavailable()
        } catch (_: IllegalArgumentException) {
            invalidProof()
        }

    private companion object {
        const val CLOCK_SKEW = 60L
        const val MAX_SUBJECT = 255
        val ISSUERS =
            mapOf(
                Provider.GOOGLE to setOf("accounts.google.com", "https://accounts.google.com"),
                Provider.KAKAO to setOf("https://kauth.kakao.com"),
                Provider.APPLE to setOf("https://appleid.apple.com"),
            )
    }
}
