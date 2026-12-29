// 애플의 일회용 코드를 서버에서 교환하고 철회용 토큰을 회원 신원에 묶어 암호화한다.
package com.roomaround.member.internal.auth

import com.fasterxml.jackson.annotation.JsonProperty
import com.nimbusds.jose.JOSEException
import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.ECDSASigner
import com.nimbusds.jose.jwk.Curve
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.http.MediaType
import org.springframework.stereotype.Component
import org.springframework.util.LinkedMultiValueMap
import org.springframework.web.client.HttpClientErrorException
import org.springframework.web.client.RestClient
import org.springframework.web.client.RestClientException
import java.security.KeyFactory
import java.security.interfaces.ECPrivateKey
import java.security.spec.PKCS8EncodedKeySpec
import java.time.Instant
import java.util.Base64
import java.util.Date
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

internal fun interface AppleRevoker {
    fun revoke(
        clientId: String,
        refreshToken: String,
    )
}

internal object AppleClientSecret {
    private const val AUDIENCE = "https://appleid.apple.com"
    private const val SECRET_LIFETIME_SECONDS = 300L
    private const val P256_BITS = 256

    fun signer(encodedPrivateKey: String): ECDSASigner? =
        encodedPrivateKey
            .takeIf { it.isNotBlank() }
            ?.let { runCatching { Base64.getDecoder().decode(it) }.getOrNull() }
            ?.let { bytes ->
                runCatching {
                    KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(bytes)) as? ECPrivateKey
                }.getOrNull()
            }?.takeIf { key ->
                key.params.order.bitLength() == P256_BITS &&
                    Curve.forECParameterSpec(key.params) == Curve.P_256
            }?.let { key -> runCatching { ECDSASigner(key) }.getOrNull() }

    fun create(
        settings: AppleSettings,
        clientId: String,
        now: Instant = Instant.now(),
    ): String {
        if (settings.teamId.isBlank() || settings.keyId.isBlank() || settings.privateKey.isBlank()) {
            unavailable()
        }
        val signer = signer(settings.privateKey) ?: unavailable()
        val header = JWSHeader.Builder(JWSAlgorithm.ES256).keyID(settings.keyId).build()
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(settings.teamId)
                .subject(clientId)
                .audience(AUDIENCE)
                .issueTime(Date.from(now))
                .expirationTime(Date.from(now.plusSeconds(SECRET_LIFETIME_SECONDS)))
                .build()
        return try {
            SignedJWT(header, claims)
                .apply { sign(signer) }
                .serialize()
        } catch (_: JOSEException) {
            unavailable()
        }
    }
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
        val secret = AppleClientSecret.create(settings.apple, attempt.audience)
        val form = LinkedMultiValueMap<String, String>()
        form.add("client_id", attempt.audience)
        form.add("client_secret", secret)
        form.add("grant_type", "authorization_code")
        form.add("code", code)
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

    fun decrypt(
        subject: String,
        encryptedToken: ByteArray,
    ): String {
        val key = runCatching { Base64.getDecoder().decode(settings.apple.key) }.getOrNull()
        if (key == null || key.size != KEY_SIZE) unavailable()
        require(encryptedToken.size > IV_SIZE) { "Encrypted token is too short" }
        val iv = encryptedToken.copyOfRange(0, IV_SIZE)
        val ciphertext = encryptedToken.copyOfRange(IV_SIZE, encryptedToken.size)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(key, "AES"), GCMParameterSpec(TAG_BITS, iv))
        cipher.updateAAD(subject.toByteArray())
        return String(cipher.doFinal(ciphertext), Charsets.UTF_8)
    }

    private companion object {
        const val KEY_SIZE = 32
        const val IV_SIZE = 12
        const val TAG_BITS = 128
    }
}

@Component
internal class AppleTokenRevoker(
    private val settings: AuthSettings,
) : AppleRevoker {
    private val client = RestClient.builder().requestFactory(authHttpFactory()).build()

    override fun revoke(
        clientId: String,
        refreshToken: String,
    ) {
        val secret = AppleClientSecret.create(settings.apple, clientId)
        val form = LinkedMultiValueMap<String, String>()
        form.add("client_id", clientId)
        form.add("client_secret", secret)
        form.add("token", refreshToken)
        form.add("token_type_hint", "refresh_token")
        try {
            client
                .post()
                .uri("https://appleid.apple.com/auth/revoke")
                .contentType(MediaType.APPLICATION_FORM_URLENCODED)
                .body(form)
                .retrieve()
                .toBodilessEntity()
        } catch (_: RestClientException) {
            unavailable()
        }
    }
}
