// 게시본 설정의 중복 및 형식 오류와 미설정 현행 버전의 실패를 검증한다.
package com.roomaround.member.internal.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import java.net.URI
import java.time.Instant

internal class PolicySettingsTest {
    private fun terms(
        version: String = "v1",
        url: String = "https://example.org/terms/v1",
    ) = Policy(PolicyKind.TERMS, version, Instant.EPOCH, URI(url))

    @Test
    fun `현행 버전 중 게시본이 없는 정책은 조회할 수 없다`() {
        val settings = AuthSettings(termsVersion = "v1", privacyVersion = "v2", policyPublications = listOf(terms()))
        val missing = assertThrows(AuthFailure::class.java) { settings.latestPolicies() }
        assertEquals(503, missing.status)
        assertEquals("PROVIDER_UNAVAILABLE", missing.code)
        assertEquals("v1", settings.policyVersion(PolicyKind.TERMS, "v1").version)
        val unknown = assertThrows(AuthFailure::class.java) { settings.policyVersion(PolicyKind.PRIVACY, "v2") }
        assertEquals(404, unknown.status)
    }

    @Test
    fun `중복 게시본과 조회할 수 없는 버전 및 공개 HTTPS URL 형식 오류를 거부한다`() {
        assertThrows(IllegalArgumentException::class.java) {
            AuthSettings(policyPublications = listOf(terms(), terms()))
        }
        listOf("", " ", ".", "..", "v/1", "v\\1", "v1;final", "v1%final", "v".repeat(65)).forEach {
            assertThrows(IllegalArgumentException::class.java) { terms(version = it) }
        }
        listOf("/terms", "http://example.org/terms", "https:/terms", "https://user@example.org/terms").forEach {
            assertThrows(IllegalArgumentException::class.java) { terms(url = it) }
        }
    }
}
