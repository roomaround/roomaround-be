// 애플 client_secret ES256 JWT 생성과 잘못된 설정 차단을 확인한다.
package com.roomaround.member.internal.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.crypto.ECDSAVerifier
import com.nimbusds.jwt.SignedJWT
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus
import java.security.KeyPair
import java.security.KeyPairGenerator
import java.security.interfaces.ECPublicKey
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64

internal class AppleExchangeTest {
    private val keyPair = generateEcKeyPair("secp256r1")
    private val privateKeyBase64 = Base64.getEncoder().encodeToString(keyPair.private.encoded)
    private val publicKey = keyPair.public as ECPublicKey
    private val validKey = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })

    @Test
    fun `합성 P-256 키로 ES256 client_secret JWT를 생성하고 서명과 클레임을 검증한다`() {
        val now = Instant.parse("2026-12-26T12:00:00Z")
        val settings =
            AppleSettings(
                teamId = "TEAMID1234",
                keyId = "KEYID12345",
                privateKey = privateKeyBase64,
                key = validKey,
            )

        val token = AppleClientSecret.create(settings, "com.example.roomaround", now)
        val signed = SignedJWT.parse(token)

        assertTrue(signed.verify(ECDSAVerifier(publicKey)))
        assertEquals(JWSAlgorithm.ES256, signed.header.algorithm)
        assertEquals("KEYID12345", signed.header.keyID)
        val claims = signed.jwtClaimsSet
        val issuedAt = claims.issueTime.toInstant()
        val expiresAt = claims.expirationTime.toInstant()
        assertEquals("TEAMID1234", claims.issuer)
        assertEquals("com.example.roomaround", claims.subject)
        assertEquals(listOf("https://appleid.apple.com"), claims.audience)
        assertEquals(now.epochSecond, issuedAt.epochSecond)
        assertEquals(300L, expiresAt.epochSecond - issuedAt.epochSecond)
    }

    @Test
    fun `필수 설정 누락과 잘못된 개인키 형식은 PROVIDER_UNAVAILABLE로 실패한다`() {
        val rsaKey =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(2048) }
                .generateKeyPair()
                .private
                .encoded
                .let(Base64.getEncoder()::encodeToString)
        val p384Key =
            generateEcKeyPair("secp384r1")
                .private
                .encoded
                .let(Base64.getEncoder()::encodeToString)

        val invalidSettings =
            listOf(
                AppleSettings(teamId = "", keyId = "KEYID12345", privateKey = privateKeyBase64, key = validKey),
                AppleSettings(teamId = "TEAMID1234", keyId = "   ", privateKey = privateKeyBase64, key = validKey),
                AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = "", key = validKey),
                AppleSettings(
                    teamId = "TEAMID1234",
                    keyId = "KEYID12345",
                    privateKey = "not-base64!!!",
                    key = validKey,
                ),
                AppleSettings(
                    teamId = "TEAMID1234",
                    keyId = "KEYID12345",
                    privateKey = "$privateKeyBase64\n",
                    key = validKey,
                ),
                AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = rsaKey, key = validKey),
                AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = p384Key, key = validKey),
            )

        invalidSettings.forEach { settings ->
            val failure =
                assertThrows(AuthFailure::class.java) {
                    AppleClientSecret.create(settings, "com.example.roomaround")
                }
            assertEquals(HttpStatus.SERVICE_UNAVAILABLE.value(), failure.status)
            assertEquals("PROVIDER_UNAVAILABLE", failure.code)
        }
    }

    private companion object {
        fun generateEcKeyPair(curveName: String): KeyPair =
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(ECGenParameterSpec(curveName)) }
                .generateKeyPair()
    }
}
