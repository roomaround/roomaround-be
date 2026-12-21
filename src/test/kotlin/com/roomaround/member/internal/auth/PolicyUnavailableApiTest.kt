// 게시본 미설정 상태에서 가상 약관을 반환하거나 가입 완료를 허용하지 않는지 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
@AutoConfigureMockMvc
internal class PolicyUnavailableApiTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `게시본을 설정하기 전에는 현행 약관과 가입을 503으로 거절한다`() {
        mvc.get("/api/v1/policies").andExpect {
            status { isServiceUnavailable() }
            content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
            jsonPath("$.code") { value("PROVIDER_UNAVAILABLE") }
        }
        mvc.get("/api/v1/policies/TERMS/versions/v1").andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
        mvc
            .post("/api/v1/auth/signup") {
                contentType = MediaType.APPLICATION_JSON
                content =
                    """
                    {"signupToken":"synthetic","email":"test@example.org","nickname":"test",
                    "consents":{"termsVersion":"v1","privacyVersion":"v2","acceptTerms":true,"acceptPrivacy":true}}
                    """.trimIndent()
            }.andExpect {
                status { isServiceUnavailable() }
                jsonPath("$.code") { value("PROVIDER_UNAVAILABLE") }
            }
    }
}
