// 실제 가입 및 서비스 토큰으로 동의 이력 조회와 채널별 마케팅 동의 변경을 검증한다.
package com.roomaround.member.internal.consent

import com.roomaround.member.internal.auth.Secrets
import com.roomaround.member.internal.auth.TestIssuer
import com.roomaround.member.internal.auth.TestProviders
import com.roomaround.member.internal.preference.PreferencesServiceTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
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
import java.time.Instant
import java.util.UUID

@Import(PreferencesServiceTest.Database::class, TestProviders::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "roomaround.auth.clients.google-android=test-client",
        "roomaround.auth.terms-version=v1",
        "roomaround.auth.privacy-version=v2",
        "roomaround.auth.marketing-version=m1",
        "roomaround.auth.policy-publications[0].policy=TERMS",
        "roomaround.auth.policy-publications[0].version=v1",
        "roomaround.auth.policy-publications[0].effective-at=2026-12-01T00:00:00Z",
        "roomaround.auth.policy-publications[0].url=https://example.org/terms/v1",
        "roomaround.auth.policy-publications[1].policy=PRIVACY",
        "roomaround.auth.policy-publications[1].version=v2",
        "roomaround.auth.policy-publications[1].effective-at=2026-12-02T00:00:00Z",
        "roomaround.auth.policy-publications[1].url=https://example.org/privacy/v2",
        "roomaround.auth.policy-publications[2].policy=MARKETING",
        "roomaround.auth.policy-publications[2].version=m1",
        "roomaround.auth.policy-publications[2].effective-at=2026-12-03T00:00:00Z",
        "roomaround.auth.policy-publications[2].url=https://example.org/marketing/m1",
        "roomaround.auth.policy-publications[3].policy=MARKETING",
        "roomaround.auth.policy-publications[3].version=m0",
        "roomaround.auth.policy-publications[3].effective-at=2026-11-01T00:00:00Z",
        "roomaround.auth.policy-publications[3].url=https://example.org/marketing/m0",
    ],
)
@AutoConfigureMockMvc
internal class ConsentApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    private val consentsPath = "/api/v1/members/me/consents"
    private val marketingPath = "/api/v1/members/me/marketing"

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

    private fun signup(): JsonNode {
        val name = "C" + UUID.randomUUID().toString().take(13)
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
            ),
        )
    }

    private fun JsonNode.access() = get("accessToken").asString()

    private fun listConsents(
        token: String,
        cursor: String? = null,
        limit: Int? = null,
        expected: Int = 200,
    ): JsonNode =
        mapper.readTree(
            mvc
                .get(consentsPath) {
                    header("Authorization", "Bearer $token")
                    cursor?.let { param("cursor", it) }
                    limit?.let { param("limit", it.toString()) }
                }.andExpect { status { isEqualTo(expected) } }
                .andReturn()
                .response.contentAsByteArray,
        )

    private fun updateMarketing(
        token: String,
        channel: String,
        body: Any,
        expected: Int = 200,
    ): JsonNode =
        mapper.readTree(
            mvc
                .put("$marketingPath/$channel") {
                    header("Authorization", "Bearer $token")
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(body)
                }.andExpect { status { isEqualTo(expected) } }
                .andReturn()
                .response.contentAsByteArray,
        )

    @Test
    fun `필수 약관 채널은 null이며 마케팅 변경 전후 이력이 모두 최신순으로 조회된다`() {
        val token = signup().access()
        val emailGranted = updateMarketing(token, "EMAIL", mapOf("version" to "m1", "granted" to true))
        assertEquals("MARKETING", emailGranted["policy"].asString())
        assertEquals("m1", emailGranted["version"].asString())
        assertEquals("EMAIL", emailGranted["channel"].asString())
        assertTrue(emailGranted["granted"].asBoolean())
        Instant.parse(emailGranted["recordedAt"].asString())

        val pushGranted = updateMarketing(token, "PUSH", mapOf("version" to "m1", "granted" to true))
        assertEquals("PUSH", pushGranted["channel"].asString())

        val emailRevoked = updateMarketing(token, "EMAIL", mapOf("version" to "m1", "granted" to false))
        assertEquals("EMAIL", emailRevoked["channel"].asString())
        assertFalse(emailRevoked["granted"].asBoolean())

        val history = listConsents(token)
        assertTrue(history["nextCursor"].isNull)
        val items = history["items"]
        assertEquals(5, items.size())
        assertEquals(
            "MARKETING:EMAIL:false",
            "${items[0]["policy"].asString()}:${items[0]["channel"].asString()}:${items[0]["granted"].asBoolean()}",
        )
        assertEquals(
            "MARKETING:PUSH:true",
            "${items[1]["policy"].asString()}:${items[1]["channel"].asString()}:${items[1]["granted"].asBoolean()}",
        )
        assertEquals(
            "MARKETING:EMAIL:true",
            "${items[2]["policy"].asString()}:${items[2]["channel"].asString()}:${items[2]["granted"].asBoolean()}",
        )
        assertEquals("PRIVACY", items[3]["policy"].asString())
        assertTrue(items[3]["channel"].isNull)
        assertEquals("v2", items[3]["version"].asString())
        assertTrue(items[3]["granted"].asBoolean())
        assertEquals("TERMS", items[4]["policy"].asString())
        assertTrue(items[4]["channel"].isNull)
        assertEquals("v1", items[4]["version"].asString())
        assertTrue(items[4]["granted"].asBoolean())
    }

    @Test
    fun `같은 버전과 상태로 중복 요청해도 이력이 추가되지 않는다`() {
        val token = signup().access()
        val first = updateMarketing(token, "EMAIL", mapOf("version" to "m1", "granted" to true))
        val second = updateMarketing(token, "EMAIL", mapOf("version" to "m1", "granted" to true))
        assertEquals(first, second)
        assertEquals(3, listConsents(token)["items"].size())
    }

    @Test
    fun `커서 페이지네이션은 동일 시각 이력도 누락 없이 나누고 타인 커서와 변조 커서를 거절한다`() {
        val me = signup().access()
        val other = signup().access()
        val myId =
            db.queryForObject(
                "select member_id from login_session where access_hash=?",
                UUID::class.java,
                Secrets.hash(me),
            )
        // 동일 시각의 행을 삽입해 id tie-breaker까지 검증한다.
        val sameTime = "2026-12-20T09:00:00Z"
        val insertSql =
            """insert into consent(member_id,policy,version,channel,granted,recorded_at)
               values (?,'marketing','m1',?,?,?::timestamptz)"""
        db.update(insertSql, myId, "EMAIL", true, sameTime)
        db.update(insertSql, myId, "PUSH", false, sameTime)
        // limit=3으로 동일 시각 두 행(PUSH, EMAIL) 사이에 커서 경계를 건다.
        val first = listConsents(me, limit = 3)
        assertEquals(3, first["items"].size())
        assertEquals("PUSH", first["items"][2]["channel"].asString())
        val cursor = first["nextCursor"].asString()
        val second = listConsents(me, cursor = cursor, limit = 3)
        assertEquals(1, second["items"].size())
        assertEquals("EMAIL", second["items"][0]["channel"].asString())
        assertEquals(first["items"][2]["recordedAt"], second["items"][0]["recordedAt"])
        assertTrue(second["nextCursor"].isNull)

        // 타인의 커서 사용 거절
        val crossUser = listConsents(other, cursor = cursor, limit = 3, expected = 400)
        assertEquals("INVALID_CURSOR", crossUser["code"].asString())
        // 변조된 커서 거절
        val tampered = listConsents(me, cursor = cursor + "x", limit = 3, expected = 400)
        assertEquals("INVALID_CURSOR", tampered["code"].asString())
        // 범위 밖 limit 거절
        assertEquals("INVALID_REQUEST", listConsents(me, limit = 0, expected = 400)["code"].asString())
        assertEquals("INVALID_REQUEST", listConsents(me, limit = 51, expected = 400)["code"].asString())
    }

    @Test
    fun `다른 회원의 동의 이력은 보이지 않으며 마케팅 변경도 서로 독립적이다`() {
        val me = signup().access()
        val other = signup().access()
        updateMarketing(other, "EMAIL", mapOf("version" to "m1", "granted" to true))
        val myItems = listConsents(me)["items"]
        assertEquals(2, myItems.size())
        assertTrue(myItems.none { it["policy"].asString() == "MARKETING" })
    }

    @Test
    fun `미지원 채널과 잘못된 본문 및 버전 충돌을 거절한다`() {
        val token = signup().access()
        // SMS 및 소문자 채널 거절
        assertEquals(
            "INVALID_REQUEST",
            updateMarketing(token, "SMS", mapOf("version" to "m1", "granted" to true), 400)["code"].asString(),
        )
        assertEquals(
            "INVALID_REQUEST",
            updateMarketing(token, "email", mapOf("version" to "m1", "granted" to true), 400)["code"].asString(),
        )
        // 이전/불일치 정책 버전은 409 POLICY_CHANGED
        assertEquals(
            "POLICY_CHANGED",
            updateMarketing(token, "EMAIL", mapOf("version" to "m0", "granted" to true), 409)["code"].asString(),
        )
        assertEquals(
            "POLICY_CHANGED",
            updateMarketing(token, "PUSH", mapOf("version" to "m99", "granted" to true), 409)["code"].asString(),
        )
        // 잘못된 본문 필드/타입/여분 필드 거절
        val invalidBodies =
            listOf(
                mapOf("version" to "", "granted" to true),
                mapOf("version" to "   ", "granted" to true),
                mapOf("version" to "a".repeat(65), "granted" to true),
                mapOf("version" to "m1", "granted" to "true"),
                mapOf("version" to "m1"),
                mapOf("granted" to true),
                mapOf("version" to "m1", "granted" to true, "extra" to 1),
            )
        invalidBodies.forEach { body ->
            assertEquals("INVALID_REQUEST", updateMarketing(token, "EMAIL", body, 400)["code"].asString())
        }
        assertEquals(2, listConsents(token)["items"].size())
    }

    @Test
    fun `접근 토큰 없이 또는 갱신 만료 폐기 토큰으로는 조회하거나 변경할 수 없다`() {
        val tokens = signup()
        val token = tokens.access()
        reject(null, "AUTH_REQUIRED")
        reject(tokens["refreshToken"].asString(), "INVALID_TOKEN")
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
            .get(consentsPath) {
                token?.let { header("Authorization", "Bearer $it") }
            }.andExpect {
                status { isUnauthorized() }
                header { exists("WWW-Authenticate") }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value(code) }
            }
        mvc
            .put("$marketingPath/EMAIL") {
                token?.let { header("Authorization", "Bearer $it") }
                contentType = MediaType.APPLICATION_JSON
                content = mapper.writeValueAsString(mapOf("version" to "m1", "granted" to true))
            }.andExpect {
                status { isUnauthorized() }
                header { exists("WWW-Authenticate") }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value(code) }
            }
    }

    @Test
    fun `springdoc에서 실제 동의 API 계약을 추출한다`() {
        val response =
            mvc
                .get("/v3/api-docs")
                .andExpect { status { isOk() } }
                .andReturn()
                .response
        val api = mapper.readTree(response.contentAsByteArray)
        val paths = api["paths"]
        val consentsSchema =
            paths["/api/v1/members/me/consents"]["get"]["responses"]["200"]["content"]["application/json"]["schema"]
        assertEquals("#/components/schemas/ConsentPage", consentsSchema["\$ref"].asString())
        val marketingSchema =
            paths["/api/v1/members/me/marketing/{channel}"]["put"]["responses"]["200"]["content"]["application/json"]
                .path("schema")
        assertEquals("#/components/schemas/Consent", marketingSchema["\$ref"].asString())
        val channelAnyOf = api["components"]["schemas"]["Consent"]["properties"]["channel"]["anyOf"]
        assertEquals(2, channelAnyOf.size())
        assertEquals("string", channelAnyOf[0]["type"].asString())
        val enumNode = channelAnyOf[0]["enum"]
        assertEquals(listOf("EMAIL", "PUSH"), (0 until enumNode.size()).map { enumNode[it].asString() })
        assertEquals("null", channelAnyOf[1]["type"].asString())

        val output = Path.of("build/test-results/test/consent-api.json")
        Files.createDirectories(output.parent)
        Files.write(output, response.contentAsByteArray)
    }
}
