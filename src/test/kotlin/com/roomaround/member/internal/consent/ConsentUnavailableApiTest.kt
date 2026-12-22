// 현행 마케팅 약관 게시본이 없을 때 마케팅 동의 변경이 404 NOT_FOUND를 반환하는지 검증한다.
package com.roomaround.member.internal.consent

import com.roomaround.member.internal.auth.TestIssuer
import com.roomaround.member.internal.auth.TestProviders
import com.roomaround.member.internal.preference.PreferencesServiceTest
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Import(PreferencesServiceTest.Database::class, TestProviders::class)
@SpringBootTest(
    properties = [
        "roomaround.auth.clients.google-android=test-client",
        "roomaround.auth.terms-version=v1",
        "roomaround.auth.privacy-version=v2",
        "roomaround.auth.policy-publications[0].policy=TERMS",
        "roomaround.auth.policy-publications[0].version=v1",
        "roomaround.auth.policy-publications[0].effective-at=2026-12-01T00:00:00Z",
        "roomaround.auth.policy-publications[0].url=https://example.org/terms/v1",
        "roomaround.auth.policy-publications[1].policy=PRIVACY",
        "roomaround.auth.policy-publications[1].version=v2",
        "roomaround.auth.policy-publications[1].effective-at=2026-12-02T00:00:00Z",
        "roomaround.auth.policy-publications[1].url=https://example.org/privacy/v2",
    ],
)
@AutoConfigureMockMvc
internal class ConsentUnavailableApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    private fun post(
        action: String,
        body: Any,
    ): JsonNode =
        mapper.readTree(
            mvc
                .post("/api/v1/auth/$action") {
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(body)
                }.andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsByteArray,
        )

    @Test
    fun `마케팅 게시본 설정이 없으면 404 NOT_FOUND를 반환한다`() {
        val name = "U" + UUID.randomUUID().toString().take(13)
        val email = "$name@example.org"
        val challenge = post("attempts", mapOf("provider" to "GOOGLE", "platform" to "ANDROID"))
        val proof = TestIssuer.sign(challenge["nonce"].asString(), name, email = email)
        val login = post("login", mapOf("attemptId" to challenge["attemptId"], "idToken" to proof))
        val tokens =
            post(
                "signup",
                mapOf(
                    "signupToken" to login["signup"]["signupToken"],
                    "email" to email,
                    "nickname" to name,
                    "consents" to
                        mapOf(
                            "termsVersion" to "v1",
                            "privacyVersion" to "v2",
                            "acceptTerms" to true,
                            "acceptPrivacy" to true,
                        ),
                ),
            )
        val token = tokens["accessToken"].asString()
        mvc
            .put("/api/v1/members/me/marketing/EMAIL") {
                header("Authorization", "Bearer $token")
                contentType = MediaType.APPLICATION_JSON
                content = mapper.writeValueAsString(mapOf("version" to "m1", "granted" to true))
            }.andExpect {
                status { isNotFound() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
    }
}
