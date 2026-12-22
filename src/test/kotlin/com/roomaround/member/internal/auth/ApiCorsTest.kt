// 보안 필터를 포함해 환경별 CORS 사전 요청과 실제 인증 응답을 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpHeaders
import org.springframework.test.context.ActiveProfiles
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.options

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["roomaround.proxy.address=172.28.0.2", "roomaround.auth.clients.google-ios=test"])
@AutoConfigureMockMvc
@ActiveProfiles("dev")
internal class ApiCorsTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `개발 환경에서 허용된 출처는 인증 전 사전 요청에 성공한다`() {
        listOf("https://roomaround.kr", "http://localhost:3000", "http://localhost:5173", "http://127.0.0.1:5173")
            .forEach { origin ->
                mvc
                    .options("/api/v1/members/me") {
                        header(HttpHeaders.ORIGIN, origin)
                        header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "PATCH")
                        header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "authorization,content-type")
                    }.andExpect {
                        status { isOk() }
                        header { string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, origin) }
                        header { string(HttpHeaders.ACCESS_CONTROL_ALLOW_METHODS, containsString("PATCH")) }
                        header { string(HttpHeaders.ACCESS_CONTROL_ALLOW_HEADERS, "authorization, content-type") }
                        header { doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_CREDENTIALS) }
                    }
            }
    }

    @Test
    fun `인증되지 않은 실제 요청에도 CORS 헤더와 인증 오류가 유지된다`() {
        mvc.get("/api/v1/members/me") { header(HttpHeaders.ORIGIN, "https://roomaround.kr") }.andExpect {
            status { isUnauthorized() }
            header { string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://roomaround.kr") }
        }
    }

    @Test
    fun `허용하지 않은 출처와 헤더를 거부한다`() {
        listOf("https://evil.example", "https://roomaround.kr.evil.example", "https://dev.roomaround.kr")
            .forEach { origin ->
                mvc
                    .options("/api/v1/members/me") {
                        header(HttpHeaders.ORIGIN, origin)
                        header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                    }.andExpect {
                        status { isForbidden() }
                        header { doesNotExist(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN) }
                    }
            }
        mvc
            .options("/api/v1/members/me") {
                header(HttpHeaders.ORIGIN, "https://roomaround.kr")
                header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                header(HttpHeaders.ACCESS_CONTROL_REQUEST_HEADERS, "x-unexpected")
            }.andExpect { status { isForbidden() } }
    }
}

@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("prod")
internal class ProductionApiCorsTest(
    @Autowired private val mvc: MockMvc,
) {
    @Test
    fun `운영 환경에서 서비스 도메인만 허용하고 로컬 출처는 거부한다`() {
        mvc
            .options("/api/v1/members/me") {
                header(HttpHeaders.ORIGIN, "https://roomaround.kr")
                header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
            }.andExpect {
                status { isOk() }
                header { string(HttpHeaders.ACCESS_CONTROL_ALLOW_ORIGIN, "https://roomaround.kr") }
            }
        listOf("http://localhost:5173", "http://127.0.0.1:5173").forEach { origin ->
            mvc
                .options("/api/v1/members/me") {
                    header(HttpHeaders.ORIGIN, origin)
                    header(HttpHeaders.ACCESS_CONTROL_REQUEST_METHOD, "POST")
                }.andExpect { status { isForbidden() } }
        }
    }
}
