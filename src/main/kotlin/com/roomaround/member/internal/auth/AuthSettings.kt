// 배포 환경이 허용한 앱 ID와 가입 정책만 인증에 사용한다.
package com.roomaround.member.internal.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import org.springframework.http.HttpStatus
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthSettings::class)
internal class AuthConfiguration

@ConfigurationProperties("roomaround.auth")
@Suppress("LongParameterList")
internal class AuthSettings(
    val clients: Map<String, String> = emptyMap(),
    val googlePresenters: Map<String, Set<String>> = emptyMap(),
    val apple: AppleSettings = AppleSettings(),
    val termsVersion: String = "",
    val privacyVersion: String = "",
    val marketingVersion: String = "",
    val policyPublications: List<Policy> = emptyList(),
) {
    private val publications = policyPublications.associateBy { it.policy to it.version }

    init {
        require(publications.size == policyPublications.size) { "중복 약관 게시본을 확인하세요." }
    }

    fun audience(client: StartLogin): String {
        require(client.provider != Provider.APPLE || client.platform == Platform.IOS)
        val key = client.provider.name.lowercase() + "-" + client.platform.name.lowercase()
        return clients[key]?.takeIf { it.isNotBlank() } ?: unavailable()
    }

    fun latestPolicies(): Policies {
        val terms = publications[PolicyKind.TERMS to termsVersion] ?: unavailable()
        val privacy = publications[PolicyKind.PRIVACY to privacyVersion] ?: unavailable()
        return Policies(listOf(terms, privacy))
    }

    fun policyVersion(
        policy: PolicyKind,
        version: String,
    ): Policy = publications[policy to version] ?: throw AuthFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")

    fun currentMarketingPolicy(): Policy =
        marketingVersion
            .takeIf { it.isNotBlank() }
            ?.let { publications[PolicyKind.MARKETING to it] }
            ?: throw AuthFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
}

internal class AppleSettings(
    val teamId: String = "",
    val keyId: String = "",
    val privateKey: String = "",
    val key: String = "",
)

internal object Secrets {
    private val random = SecureRandom()
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private const val TOKEN_LENGTH = 32

    fun token(): String = encoder.encodeToString(bytes(TOKEN_LENGTH))

    fun bytes(size: Int): ByteArray = ByteArray(size).also(random::nextBytes)

    fun hash(value: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(value.toByteArray())
        return encoder.encodeToString(digest)
    }
}
