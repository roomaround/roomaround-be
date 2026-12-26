// 인증 경로의 전달 헤더 신뢰 경계와 개발 설정 오류를 확인한다.
package com.roomaround.member.internal.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import org.springframework.core.env.MapPropertySource
import org.springframework.mock.env.MockEnvironment
import org.springframework.mock.web.MockHttpServletRequest
import java.security.KeyPairGenerator
import java.security.spec.ECGenParameterSpec
import java.util.Base64

internal class ClientAddressTest {
    private val env =
        MockEnvironment()
            .withProperty("server.forward-headers-strategy", "none")
            .withProperty("management.endpoints.web.exposure.include", "health")
            .withProperty("management.endpoint.health.show-details", "never")
            .withProperty("management.endpoint.health.show-components", "never")
            .withProperty("roomaround.proxy.address", PROXY)
            .apply { setActiveProfiles("dev") }
    private val clients = mapOf("google-ios" to "test")
    private val settings = AuthSettings(clients, termsVersion = "1", privacyVersion = "1")

    private fun request(vararg headers: String): MockHttpServletRequest =
        MockHttpServletRequest().apply {
            remoteAddr = PROXY
            headers.forEach { addHeader("X-Forwarded-For", it) }
            addHeader("Forwarded", "for=192.0.2.99")
            addHeader("X-Real-IP", "192.0.2.99")
        }

    @Test
    fun `직접 연결과 개발 외 프로필의 전달 헤더는 무시한다`() {
        val direct = request("192.0.2.1").apply { remoteAddr = "192.0.2.2" }
        assertEquals("192.0.2.2", ClientAddress(env, settings).resolve(direct))
        assertEquals(PROXY, ClientAddress(MockEnvironment(), AuthSettings()).resolve(request("192.0.2.1")))
    }

    @Test
    fun `단일 전달 주소만 허용하고 같은 IPv6 표기는 하나로 합친다`() {
        val addresses = ClientAddress(env, settings)
        assertEquals("192.0.2.1", addresses.resolve(request("192.0.2.1")))
        assertEquals(addresses.resolve(request("2001:db8::1")), addresses.resolve(request("2001:DB8:0:0:0:0:0:1")))
        listOf(
            request(),
            request("192.0.2.1", "192.0.2.2"),
            request("192.0.2.1, 192.0.2.2"),
            request("192.0.2.1:80"),
            request("192.0.2.01"),
            request("localhost"),
            request("fe80::1%eth0"),
        ).forEach { assertThrows(IllegalArgumentException::class.java) { addresses.resolve(it) } }
    }

    @Test
    fun `개발 환경에 필수 설정이 없거나 자동 헤더 처리와 상세 상태가 켜지면 시작하지 않는다`() {
        listOf(
            AuthSettings(termsVersion = "1", privacyVersion = "1"),
            AuthSettings(clients),
            AuthSettings(mapOf("apple-ios" to "test"), termsVersion = "1", privacyVersion = "1"),
        ).forEach { assertThrows(IllegalArgumentException::class.java) { ClientAddress(env, it) } }
        mapOf(
            "roomaround.proxy.address" to "0.0.0.0/0",
            "server.forward-headers-strategy" to "framework",
            "server.tomcat.remoteip.remote-ip-header" to "X-Forwarded-For",
            "server.tomcat.remoteip.protocol-header" to "X-Forwarded-Proto",
            "management.endpoints.web.exposure.include" to "*",
            "management.endpoint.health.show-details" to "always",
            "management.endpoint.health.show-components" to "always",
        ).forEach { (key, value) ->
            val previous = env.getProperty(key).orEmpty()
            env.setProperty(key, value)
            assertThrows(IllegalArgumentException::class.java) { ClientAddress(env, settings) }
            env.setProperty(key, previous)
        }
    }

    @Test
    fun `상위 설정에서 배열로 관리 경로를 추가하거나 health를 제외할 수 없다`() {
        val key = "management.endpoints.web.exposure"
        val override = MapPropertySource("override", mapOf("$key.include[0]" to "health", "$key.include[1]" to "env"))
        env.propertySources.addFirst(override)
        assertThrows(IllegalArgumentException::class.java) { ClientAddress(env, settings) }
        env.propertySources.remove("override")
        env.setProperty("$key.exclude", "*")
        assertThrows(IllegalArgumentException::class.java) { ClientAddress(env, settings) }
    }

    @Test
    fun `apple-ios 설정은 유효한 P-256 개인키와 32바이트 저장 키가 모두 있어야 시작한다`() {
        val validPrivateKey =
            KeyPairGenerator
                .getInstance("EC")
                .apply { initialize(ECGenParameterSpec("secp256r1")) }
                .generateKeyPair()
                .private
                .encoded
                .let(Base64.getEncoder()::encodeToString)
        val validKey = Base64.getEncoder().encodeToString(ByteArray(32) { 1 })
        val appleClients = mapOf("apple-ios" to "com.example.roomaround")
        val validApple =
            AppleSettings(
                teamId = "TEAMID1234",
                keyId = "KEYID12345",
                privateKey = validPrivateKey,
                key = validKey,
            )

        assertEquals(
            "192.0.2.1",
            ClientAddress(
                env,
                AuthSettings(appleClients, apple = validApple, termsVersion = "1", privacyVersion = "1"),
            ).resolve(request("192.0.2.1")),
        )

        val rsaKey =
            KeyPairGenerator
                .getInstance("RSA")
                .apply { initialize(2048) }
                .generateKeyPair()
                .private
                .encoded
                .let(Base64.getEncoder()::encodeToString)
        val shortKey = Base64.getEncoder().encodeToString(ByteArray(16) { 1 })

        listOf(
            AppleSettings(teamId = "", keyId = "KEYID12345", privateKey = validPrivateKey, key = validKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "", privateKey = validPrivateKey, key = validKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = "", key = validKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = "invalid!!!", key = validKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = rsaKey, key = validKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = validPrivateKey, key = shortKey),
            AppleSettings(teamId = "TEAMID1234", keyId = "KEYID12345", privateKey = validPrivateKey, key = ""),
        ).forEach { invalidApple ->
            val failure =
                assertThrows(IllegalArgumentException::class.java) {
                    ClientAddress(
                        env,
                        AuthSettings(appleClients, apple = invalidApple, termsVersion = "1", privacyVersion = "1"),
                    )
                }
            assertEquals("Apple 인증 설정을 확인하세요.", failure.message)
        }
    }

    private companion object {
        const val PROXY = "172.28.0.2"
    }
}
