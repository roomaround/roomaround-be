// 외부 계정이나 메일 발송 없이 서명 검증과 애플 코드 교환을 시험한다.
package com.roomaround.member.internal.auth

import com.nimbusds.jose.JWSAlgorithm
import com.nimbusds.jose.JWSHeader
import com.nimbusds.jose.crypto.RSASSASigner
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator
import com.nimbusds.jwt.JWTClaimsSet
import com.nimbusds.jwt.SignedJWT
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Primary
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder
import java.time.Instant
import java.util.Date
import java.util.concurrent.ConcurrentHashMap

@TestConfiguration(proxyBeanMethods = false)
internal class TestProviders {
    @Bean
    @Primary
    fun keys(): SigningKeys {
        val decoder = NimbusJwtDecoder.withPublicKey(TestIssuer.key.toRSAPublicKey()).build().requireIssuedAt()
        return SigningKeys { decoder }
    }

    @Bean
    @Primary
    fun apple(): AppleClient = AppleClient { _, code -> AppleTokens(code, "synthetic-refresh") }

    @Bean
    @Primary
    fun mail(): VerificationMail = VerificationMail { email, code -> TestIssuer.sent[email] = code }
}

internal object TestIssuer {
    private const val BITS = 2048
    private const val LIFETIME = 300L
    val key = RSAKeyGenerator(BITS).generate()
    val sent = ConcurrentHashMap<String, String>()

    fun sign(
        nonce: String,
        subject: String,
        issuer: String = "https://accounts.google.com",
        email: String? = null,
        change: JWTClaimsSet.Builder.() -> Unit = {},
    ): String {
        val claims =
            JWTClaimsSet
                .Builder()
                .issuer(issuer)
                .audience("test-client")
                .subject(subject)
                .issueTime(Date())
                .expirationTime(Date.from(Instant.now().plusSeconds(LIFETIME)))
                .claim("nonce", nonce)
                .claim("email", email)
                .claim("email_verified", true)
                .apply(change)
                .build()
        val jwt = SignedJWT(JWSHeader(JWSAlgorithm.RS256), claims)
        jwt.sign(RSASSASigner(key))
        return jwt.serialize()
    }
}
