// 실제 가입 및 서비스 토큰으로 취향 HTTP 요청과 오류 계약을 검증한다.
package com.roomaround.member.internal.preference

import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.internal.auth.Secrets
import com.roomaround.member.internal.auth.TestIssuer
import com.roomaround.member.internal.auth.TestProviders
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

@Import(PreferencesServiceTest.Database::class, TestProviders::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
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
internal class PreferencesApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var catalog: Catalog

    private val path = "/api/v1/members/me/preferences"
    private val input = PreferenceInput(listOf("추리"), listOf("보통"), "낮음", listOf("SEOUL-MAPO"))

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

    private fun signup(preferences: PreferenceInput? = null): JsonNode {
        val name = "M" + UUID.randomUUID().toString().take(13)
        val email = "$name@example.org"
        val challenge = post("attempts", mapOf("provider" to "GOOGLE", "platform" to "ANDROID"))
        val proof = TestIssuer.sign(challenge["nonce"].asString(), name, email = email)
        val login = post("login", mapOf("attemptId" to challenge["attemptId"], "idToken" to proof))
        return post(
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
                "preferences" to preferences,
            ),
        )
    }

    private fun JsonNode.access() = get("accessToken").asString()

    private fun get(token: String): JsonNode =
        mapper.readTree(
            mvc
                .get(path) { header("Authorization", "Bearer $token") }
                .andExpect { status { isOk() } }
                .andReturn()
                .response.contentAsByteArray,
        )

    private fun put(
        token: String,
        body: Any,
        expected: Int = 200,
    ): JsonNode =
        mapper.readTree(
            mvc
                .put(path) {
                    header("Authorization", "Bearer $token")
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(body)
                }.andExpect { status { isEqualTo(expected) } }
                .andReturn()
                .response.contentAsByteArray,
        )

    private fun registerRegion() {
        catalog.register(Venue(VenueId(UUID.randomUUID()), "지점", "SEOUL-MAPO"))
    }

    @Test
    fun `가입에서 건너뛴 취향은 null이며 두 회원의 저장 결과가 독립적이다`() {
        val me = signup().access()
        val other = signup().access()
        registerRegion()
        assertEquals(true, get(me)["preferences"].isNull)
        assertEquals("낮음", put(other, input)["preferences"]["fear"].asString())
        assertEquals(true, get(me)["preferences"].isNull)
        put(me, input)
        val replacement = input.copy(genres = listOf("상관없음"), regions = listOf("상관없음"), difficulties = emptyList())
        val saved = put(me, replacement)
        assertEquals(0, saved["preferences"]["regions"].size())
        assertEquals(saved, get(me))
        assertEquals("추리", get(other)["preferences"]["genres"][0].asString())
    }

    @Test
    fun `잘못된 입력은 공통 오류를 반환하며 저장을 롤백한다`() {
        val me = signup().access()
        registerRegion()
        val before = put(me, input)
        assertEquals("INVALID_REGION", put(me, input.copy(regions = listOf("NO-REGION")), 400)["code"].asString())
        val valid =
            mapOf(
                "genres" to listOf("추리"),
                "difficulties" to listOf("보통"),
                "fear" to "낮음",
                "regions" to emptyList<String>(),
            )
        val invalid =
            listOf(
                input.copy(genres = listOf("상관없음", "추리")),
                input.copy(regions = listOf("SEOUL-MAPO", "SEOUL-MAPO")),
                input.copy(genres = listOf(null)),
                input.copy(fear = "매우 높음"),
                mapOf("genres" to emptyList<String>()),
                valid + ("genres" to listOf(123, true)),
                valid + ("difficulties" to listOf(false)),
                valid + ("regions" to listOf(123)),
                valid + ("fear" to 123),
            )
        invalid.forEach { body ->
            assertEquals("INVALID_REQUEST", put(me, body, 400)["code"].asString())
        }
        assertEquals(before, get(me))
    }

    @Test
    fun `기존 가입에서 저장한 비표준 공포도는 같은 값의 재저장이 가능하다`() {
        registerRegion()
        val legacy = input.copy(fear = "매우 높음")
        val me = signup(legacy).access()
        assertEquals(legacy.fear, get(me)["preferences"]["fear"].asString())
        assertEquals(legacy.fear, put(me, legacy.copy(genres = listOf("코미디")))["preferences"]["fear"].asString())
        put(me, input)
        assertEquals("INVALID_REQUEST", put(me, legacy, 400)["code"].asString())
    }

    @Test
    fun `접근 토큰 없이 또는 갱신 만료 폐기 토큰으로는 읽거나 쓸 수 없다`() {
        val tokens = signup()
        val token = tokens.access()
        val denied = listOf(null to "AUTH_REQUIRED", tokens["refreshToken"].asString() to "INVALID_TOKEN")
        denied.forEach { (bearer, code) -> reject(bearer, code) }
        db.update(
            "update login_session set access_until=now()-interval '1 second' where access_hash=?",
            Secrets.hash(token),
        )
        reject(token, "ACCESS_EXPIRED")
        val active = signup().access()
        mvc
            .post("/api/v1/auth/logout") { header("Authorization", "Bearer $active") }
            .andExpect { status { isNoContent() } }
        reject(active, "INVALID_TOKEN")
    }

    private fun reject(
        token: String?,
        code: String,
    ) {
        mvc
            .get(path) {
                token?.let { header("Authorization", "Bearer $it") }
            }.andExpect {
                status { isUnauthorized() }
                header { exists("WWW-Authenticate") }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value(code) }
            }
        mvc
            .put(path) {
                token?.let { header("Authorization", "Bearer $it") }
                contentType = MediaType.APPLICATION_JSON
                content = mapper.writeValueAsString(input)
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.code") { value(code) }
            }
    }

    @Test
    fun `springdoc에서 실제 취향 API 계약을 추출한다`() {
        val response =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val output = Path.of("build/test-results/test/preferences-api.json")
        Files.createDirectories(output.parent)
        Files.write(output, response.contentAsByteArray)
    }
}
