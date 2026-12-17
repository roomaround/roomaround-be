// 배포 환경이 허용한 앱 ID와 가입 정책만 인증에 사용한다.
package com.roomaround.member.internal.auth

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(AuthSettings::class)
internal class AuthConfiguration

@ConfigurationProperties("roomaround.auth")
internal class AuthSettings(
    val clients: Map<String, String> = emptyMap(),
    val googlePresenters: Map<String, Set<String>> = emptyMap(),
    val apple: AppleSettings = AppleSettings(),
    val termsVersion: String = "",
    val privacyVersion: String = "",
) {
    fun audience(client: StartLogin): String {
        require(client.provider != Provider.APPLE || client.platform == Platform.IOS)
        val key = client.provider.name.lowercase() + "-" + client.platform.name.lowercase()
        return clients[key]?.takeIf { it.isNotBlank() } ?: unavailable()
    }

    fun requirePolicy() {
        if (termsVersion.isBlank() || privacyVersion.isBlank()) unavailable()
    }
}

internal class AppleSettings(
    val secrets: Map<String, String> = emptyMap(),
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
