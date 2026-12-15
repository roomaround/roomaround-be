// 애플의 일회용 코드를 서버에서 교환하고 철회용 토큰을 회원 신원에 묶어 암호화한다.
package com.roomaround.member.internal.auth

import com.fasterxml.jackson.annotation.JsonProperty
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

internal class AppleTokens(
    @param:JsonProperty("id_token") val idToken: String,
    @param:JsonProperty("refresh_token") val refreshToken: String,
)

internal fun interface AppleClient {
    fun exchange(
        attempt: LoginAttempt,
        code: String,
    ): AppleTokens
}

@Component
internal class AppleExchange(
    private val settings: AuthSettings,
) : AppleClient {
    private val client = RestClient.builder().requestFactory(authHttpFactory()).build()

    override fun exchange(
        attempt: LoginAttempt,
        code: String,
    ): AppleTokens {
        val platform =
            attempt.client.platform.name
                .lowercase()
        val secret = settings.apple.secrets[platform]?.takeIf { it.isNotBlank() } ?: unavailable()
        val form = LinkedMultiValueMap<String, String>()
        form.add("client_id", attempt.audience)
        form.add("client_secret", secret)
        form.add("grant_type", "authorization_code")
        form.add("code", code)
        if (attempt.client.platform == Platform.ANDROID) {
            form.add("redirect_uri", settings.apple.redirect.takeIf { it.isNotBlank() } ?: unavailable())
        }
        return try {
            client
                .post()
                .uri("https://appleid.apple.com/auth/token")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .body(AppleTokens::class.java) ?: unavailable()
        } catch (e: HttpClientErrorException) {
            if (e.responseBodyAsString.contains("invalid_grant")) invalidProof()
            unavailable()
        } catch (_: RestClientException) {
            unavailable()
        }
    }
}

@Component
internal class AppleGrant(
    private val settings: AuthSettings,
    private val client: AppleClient,
    private val proofs: SocialProofs,
) {
    fun exchange(
        attempt: LoginAttempt,
        proof: Proof,
        user: Verified,
    ): Verified {
        val code = proof.authorizationCode?.takeIf { it.isNotBlank() } ?: invalidProof()
        val key = runCatching { Base64.getDecoder().decode(settings.apple.key) }.getOrNull()
        if (key == null || key.size != KEY_SIZE) unavailable()
        val tokens = client.exchange(attempt, code)
        val checked = proofs.verify(attempt, tokens.idToken)
        if (checked.identity != user.identity || tokens.refreshToken.isBlank()) invalidProof()
        val iv = Secrets.bytes(IV_SIZE)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(user.identity.subject.toByteArray())
        val grant = iv + cipher.doFinal(tokens.refreshToken.toByteArray())
        return Verified(user.identity, user.email ?: checked.email, grant)
    }

    private companion object {
        const val KEY_SIZE = 32
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}
