// 실제 인증 요청과 DB 할당량을 통해 프록시 뒤 사용자별 제한을 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post

@Import(TestcontainersConfiguration::class)
@SpringBootTest(
    properties = [
        "roomaround.proxy.address=172.28.0.2",
        "roomaround.auth.clients.google-ios=test",
        "roomaround.auth.terms-version=1",
        "roomaround.auth.privacy-version=1",
    ],
)
@ActiveProfiles("dev")
@AutoConfigureMockMvc
internal class ProxyQuotaTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var db: JdbcTemplate

    private fun attempt(
        forwarded: String,
        peer: String = "172.28.0.2",
    ) = mvc.post("/api/v1/auth/attempts") {
        with { it.apply { remoteAddr = peer } }
        header("X-Forwarded-For", forwarded)
        contentType = MediaType.APPLICATION_JSON
        content = """{"provider":"GOOGLE","platform":"IOS"}"""
    }

    @Test
    fun `같은 IP의 61번째 요청만 거절하고 임의 헤더로 제한을 회피하지 못한다`() {
        repeat(60) { attempt("192.0.2.21").andExpect { status { isOk() } } }
        attempt("192.0.2.21").andExpect {
            status { isTooManyRequests() }
            header { string("Retry-After", "60") }
            jsonPath("$.code") { value("RATE_LIMITED") }
        }
        attempt("192.0.2.22", peer = "192.0.2.21").andExpect { status { isTooManyRequests() } }
        attempt("192.0.2.22").andExpect { status { isOk() } }
        attempt("192.0.2.21, 192.0.2.22").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `유효하지 않은 시도와 닉네임 조회도 전달 주소의 한도를 따른다`() {
        listOf("invalid-attempt", "nickname").forEach { bucket ->
            db.update(
                "insert into auth_quota(bucket,hits,expires_at) values (?,60,now()+interval '1 minute')",
                Secrets.hash("$bucket:192.0.2.31"),
            )
        }
        mapOf(
            "login" to """{"attemptId":"00000000-0000-0000-0000-000000000000","idToken":"test"}""",
            "signup/nickname" to """{"signupToken":"test","nickname":"테스트"}""",
        ).forEach { (path, body) ->
            val result =
                mvc.post("/api/v1/auth/$path") {
                    with { it.apply { remoteAddr = "172.28.0.2" } }
                    header("X-Forwarded-For", "192.0.2.31")
                    contentType = MediaType.APPLICATION_JSON
                    content = body
                }
            result.andExpect { status { isTooManyRequests() } }
        }
    }

    @Test
    fun `상태 응답은 상세 구성과 환경 변수를 노출하지 않는다`() {
        mvc.get("/actuator/health").andExpect {
            status { isOk() }
            jsonPath("$.status") { value("UP") }
            jsonPath("$.components") { doesNotExist() }
            jsonPath("$.details") { doesNotExist() }
        }
        mvc.get("/actuator/env").andExpect { status { isUnauthorized() } }
    }
}
