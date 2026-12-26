// 인증 요청의 실제 연결 상대가 지정된 프록시일 때만 전달 주소를 사용한다.
package com.roomaround.member.internal.auth

import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.context.properties.bind.Bindable
import org.springframework.boot.context.properties.bind.Binder
import org.springframework.core.env.Environment
import org.springframework.stereotype.Component
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.Base64
import java.util.Collections

@Component
internal class ClientAddress(
    environment: Environment,
    settings: AuthSettings,
) {
    private val proxy =
        if (environment.matchesProfiles("dev")) {
            validateDevelopment(environment, settings)
            environment.getRequiredProperty("roomaround.proxy.address").also {
                require(isIpv4(it)) { "개발 프록시의 고정 IPv4 주소가 필요합니다." }
            }
        } else {
            null
        }

    fun resolve(request: HttpServletRequest): String {
        if (proxy == null || request.remoteAddr != proxy) return request.remoteAddr
        val value =
            Collections.list(request.getHeaders("X-Forwarded-For")).singleOrNull()?.trim()
                ?: throw IllegalArgumentException("전달 주소가 하나 필요합니다.")
        return if (isIpv4(value)) value else ipv6(value)
    }

    private fun ipv6(value: String): String {
        require(':' in value && IPV6_CHARACTERS.matches(value))
        return try {
            InetAddress.getByName(value).hostAddress
        } catch (_: UnknownHostException) {
            throw IllegalArgumentException("잘못된 전달 주소입니다.")
        }
    }

    private fun isIpv4(value: String): Boolean {
        val parts = value.split('.')
        return parts.size == IPV4_PARTS && parts.all { OCTET.matches(it) && it.toInt() <= MAX_OCTET }
    }

    private fun validateDevelopment(
        env: Environment,
        settings: AuthSettings,
    ) {
        require(env.getProperty("server.forward-headers-strategy") == "none")
        require(env.getProperty("server.tomcat.remoteip.remote-ip-header").isNullOrBlank())
        require(env.getProperty("server.tomcat.remoteip.protocol-header").isNullOrBlank())
        val binder = Binder.get(env)
        val names = Bindable.setOf(String::class.java)
        require(binder.bind("management.endpoints.web.exposure.include", names).orElse(emptySet()) == setOf("health"))
        val excluded = binder.bind("management.endpoints.web.exposure.exclude", names).orElse(null).orEmpty()
        require("health" !in excluded && "*" !in excluded)
        require(env.getProperty("management.endpoint.health.show-details") == "never")
        require(env.getProperty("management.endpoint.health.show-components") == "never")
        require(settings.clients.any { (key, id) -> key in CLIENTS && id.isNotBlank() }) {
            "사용 가능한 로그인 앱을 등록하세요."
        }
        require(settings.termsVersion.isNotBlank() && settings.privacyVersion.isNotBlank()) {
            "가입 정책 버전이 필요합니다."
        }
        if (!settings.clients["apple-ios"].isNullOrBlank()) {
            val size = runCatching { Base64.getDecoder().decode(settings.apple.key).size }.getOrNull()
            val validApple =
                settings.apple.teamId.isNotBlank() &&
                    settings.apple.keyId.isNotBlank() &&
                    AppleClientSecret.signer(settings.apple.privateKey) != null &&
                    size == APPLE_KEY_BYTES
            require(validApple) {
                "Apple 인증 설정을 확인하세요."
            }
        }
    }

    private companion object {
        const val IPV4_PARTS = 4
        const val MAX_OCTET = 255
        const val APPLE_KEY_BYTES = 32
        val OCTET = Regex("0|[1-9][0-9]{0,2}")
        val IPV6_CHARACTERS = Regex("[a-fA-F0-9:.]{2,45}")
        val CLIENTS = setOf("google-android", "google-ios", "kakao-android", "kakao-ios", "apple-ios")
    }
}
