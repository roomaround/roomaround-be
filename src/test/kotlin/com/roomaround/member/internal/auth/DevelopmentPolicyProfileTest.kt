// 개발 프로필 게시본과 외부 설정 우선순위, 다른 프로필의 미등록 동작을 검증한다.
package com.roomaround.member.internal.auth

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.boot.test.context.ConfigDataApplicationContextInitializer
import org.springframework.boot.test.context.runner.ApplicationContextRunner
import java.time.Instant

internal class DevelopmentPolicyProfileTest {
    private val runner =
        ApplicationContextRunner()
            .withInitializer(ConfigDataApplicationContextInitializer())
            .withUserConfiguration(AuthConfiguration::class.java)

    @Test
    fun `개발 프로필은 두 필수 게시본과 동일 버전의 가입 설정을 제공한다`() {
        runner.withPropertyValues("spring.profiles.active=dev").run { context ->
            val settings = context.getBean(AuthSettings::class.java)
            val policies = settings.latestPolicies().items
            assertEquals("dev-v1", settings.termsVersion)
            assertEquals("dev-v1", settings.privacyVersion)
            assertEquals(listOf(PolicyKind.TERMS, PolicyKind.PRIVACY), policies.map { it.policy })
            assertTrue(policies.all { it.required && it.version == "dev-v1" })
            assertTrue(policies.all { it.effectiveAt == Instant.parse("2026-12-21T14:48:00Z") })
            val base = "https://github.com/roomaround/roomaround-be/blob/develop/docs/policies/dev-v1"
            assertEquals("$base/terms.md", settings.policyVersion(PolicyKind.TERMS, "dev-v1").url.toString())
            assertEquals("$base/privacy.md", settings.policyVersion(PolicyKind.PRIVACY, "dev-v1").url.toString())
        }
    }

    @Test
    fun `기본 프로필과 운영 프로필에서는 개발용 게시본이 조회되지 않는다`() {
        listOf("default", "prod").forEach { profile ->
            runner.withPropertyValues("spring.profiles.active=$profile").run { context ->
                val settings = context.getBean(AuthSettings::class.java)
                assertEquals(503, assertThrows(AuthFailure::class.java) { settings.latestPolicies() }.status)
                val missing =
                    assertThrows(AuthFailure::class.java) { settings.policyVersion(PolicyKind.TERMS, "dev-v1") }
                assertEquals(404, missing.status)
            }
        }
    }

    @Test
    fun `외부 인증 설정은 개발용 기본값보다 우선한다`() {
        runner
            .withPropertyValues(
                "spring.profiles.active=dev",
                "roomaround.auth.terms-version=external-v1",
                "roomaround.auth.privacy-version=external-v1",
                "roomaround.auth.policy-publications[0].policy=TERMS",
                "roomaround.auth.policy-publications[0].version=external-v1",
                "roomaround.auth.policy-publications[0].effective-at=2026-12-22T00:00:00Z",
                "roomaround.auth.policy-publications[0].url=https://example.org/terms",
                "roomaround.auth.policy-publications[1].policy=PRIVACY",
                "roomaround.auth.policy-publications[1].version=external-v1",
                "roomaround.auth.policy-publications[1].effective-at=2026-12-22T00:00:00Z",
                "roomaround.auth.policy-publications[1].url=https://example.org/privacy",
            ).run { context ->
                val settings = context.getBean(AuthSettings::class.java)
                assertEquals(listOf("external-v1", "external-v1"), settings.latestPolicies().items.map { it.version })
            }
    }
}
