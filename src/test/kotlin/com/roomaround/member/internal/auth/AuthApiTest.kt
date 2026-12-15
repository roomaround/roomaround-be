// 모바일 로그인부터 가입 및 기기 세션 폐기까지 HTTP와 PostgreSQL 경계를 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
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
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Date
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class, TestProviders::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "roomaround.auth.clients.google-android=test-client",
        "roomaround.auth.clients.kakao-android=test-client",
        "roomaround.auth.clients.apple-ios=test-client",
        "roomaround.auth.apple.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "roomaround.auth.terms-version=v1",
        "roomaround.auth.privacy-version=v2",
    ],
)
@AutoConfigureMockMvc
internal class AuthApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    private val subject = UUID.randomUUID().toString()
    private val email = "$subject@example.org"
    private val consents =
        mapOf("termsVersion" to "v1", "privacyVersion" to "v2", "acceptTerms" to true, "acceptPrivacy" to true)

    private fun post(
        path: String,
        value: Any,
        expected: Int = OK,
    ): JsonNode {
        val response =
            mvc
                .post("/api/v1/auth/$path") {
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(value)
                }.andReturn()
                .response
        assertEquals(expected, response.status)
        return mapper.readTree(response.contentAsByteArray)
    }

    private fun attempt(provider: String = "GOOGLE"): JsonNode {
        val platform = if (provider == "APPLE") "IOS" else "ANDROID"
        return post("attempts", mapOf("provider" to provider, "platform" to platform))
    }

    private fun login(user: String = subject): JsonNode {
        val challenge = attempt()
        val token = TestIssuer.sign(challenge["nonce"].asString(), user, email = email) { claim("hd", "example.org") }
        return post("login", mapOf("attemptId" to challenge["attemptId"], "idToken" to token))
    }

    private fun signup(login: JsonNode): Map<String, Any> =
        mapOf(
            "signupToken" to login["signup"]["signupToken"],
            "email" to email,
            "nickname" to subject,
            "consents" to consents,
        )

    private fun access(tokens: JsonNode): String = tokens["accessToken"].asString()

    private fun refresh(tokens: JsonNode): Map<String, JsonNode> = mapOf("refreshToken" to tokens["refreshToken"])

    private fun unauthorized(token: String) {
        mvc
            .get("/api/v1/members/me") { header("Authorization", "Bearer $token") }
            .andExpect {
                status { isUnauthorized() }
                header { exists("WWW-Authenticate") }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
            }
    }

    @Test
    fun `프로필은 서비스 접근 토큰만 받고 로그아웃하면 해당 기기만 막힌다`() {
        val first = login()
        assertEquals("COMPLETE_SIGNUP", first["nextStep"].asString())
        unauthorized(first["signup"]["signupToken"].asString())
        val tokens = post("signup", signup(first))
        unauthorized(tokens["refreshToken"].asString())
        val again = login()["session"]
        mvc.get("/api/v1/members/me") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isOk() }
            jsonPath("$.nickname") { value(subject) }
            jsonPath("$.email") { value(email) }
            header { string("Cache-Control", org.hamcrest.Matchers.containsString("no-store")) }
        }
        mvc.post("/api/v1/auth/logout") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isNoContent() }
        }
        unauthorized(access(tokens))
        post("refresh", refresh(tokens), BAD)
        val rotated = post("refresh", refresh(again))
        unauthorized(access(again))
        post("refresh", refresh(again), BAD)
        unauthorized(access(rotated))
    }

    @Test
    fun `카카오 이메일이 없으면 인증 코드가 일치한 주소만 가입할 수 있다`() {
        val challenge = attempt("KAKAO")
        val idToken = TestIssuer.sign(challenge["nonce"].asString(), subject, "https://kauth.kakao.com")
        val pending = post("login", mapOf("attemptId" to challenge["attemptId"], "idToken" to idToken))
        assertEquals("VERIFY_EMAIL", pending["nextStep"].asString())
        val input = signup(pending)
        assertEquals("EMAIL_VERIFICATION_REQUIRED", post("signup", input, BAD)["code"].asString())
        val token = input.getValue("signupToken")
        post("email/send", mapOf("signupToken" to token, "email" to email), NO_CONTENT)
        val code = TestIssuer.sent.getValue(email)
        val valid = mapOf("signupToken" to token, "code" to code)
        post("email/verify", valid + ("code" to "xxxxxxxx"), BAD)
        post("email/verify", valid, NO_CONTENT)
        post("email/verify", valid, BAD)
        post("signup", input + ("email" to "other@example.org"), BAD)
        post("signup", input)
        assertEquals("COMPLETE_SIGNUP", login()["nextStep"].asString())
    }

    @Test
    fun `필수 동의 누락과 잘못된 지역은 저장하지 않고 취향 없이 재시도한다`() {
        val input = signup(login())
        post("signup", input + ("consents" to (consents + ("acceptPrivacy" to false))), BAD)
        post("signup", input + ("consents" to (consents + ("termsVersion" to "old"))), CONFLICT)
        val taste = Taste(emptySet(), emptySet(), "낮음", setOf(subject))
        assertEquals("INVALID_REGION", post("signup", input + ("preferences" to taste), BAD)["code"].asString())
        val sql = "select count(*) from member_account where nickname=?"
        assertEquals(0, db.queryForObject(sql, Int::class.java, subject))
        post("signup", input)
        post("signup", input, BAD)
        val other = signup(login(UUID.randomUUID().toString()))
        assertEquals("NICKNAME_TAKEN", post("signup", other, CONFLICT)["code"].asString())
    }

    @Test
    fun `구글의 다른 앱과 만료 또는 다른 시도에 발급한 토큰을 거절한다`() {
        val c = attempt()
        val nonce = c["nonce"].asString()
        val proofs =
            listOf(
                TestIssuer.sign("other", subject),
                TestIssuer.sign(nonce, subject, "https://kauth.kakao.com"),
                TestIssuer.sign(nonce, subject) { audience("other") },
                TestIssuer.sign(nonce, subject) { claim("azp", "other") },
                TestIssuer.sign(nonce, subject) { expirationTime(Date.from(Instant.EPOCH)) },
                TestIssuer.sign(nonce, subject) {
                    issueTime(null)
                    expirationTime(Date.from(Instant.now().plusSeconds(30L)))
                },
                TestIssuer.sign(nonce, subject).dropLast(8) + "AAAAAAAA",
            )
        proofs.forEach {
            val error = post("login", mapOf("attemptId" to c["attemptId"], "idToken" to it), BAD)
            assertEquals("INVALID_LOGIN_PROOF", error["code"].asString())
            assertFalse(error.toString().contains(it))
        }
        val token = TestIssuer.sign(nonce, subject, email = email)
        val pending = post("login", mapOf("attemptId" to c["attemptId"], "idToken" to token))
        assertEquals("VERIFY_EMAIL", pending["nextStep"].asString())
    }

    @Test
    fun `애플 코드 교환의 주체가 다르면 거절하고 일치하면 토큰을 암호화한다`() {
        fun exchange(other: String): Map<String, Any> {
            val c = attempt("APPLE")
            val nonce = c["nonce"].asString()
            val jwt = TestIssuer.sign(nonce, subject, "https://appleid.apple.com", email)
            val code = TestIssuer.sign(nonce, other, "https://appleid.apple.com")
            return mapOf("attemptId" to c["attemptId"], "idToken" to jwt, "authorizationCode" to code)
        }
        val mismatch = exchange("other")
        post("login", mismatch, BAD)
        post("login", mismatch, BAD)
        val tokens = post("signup", signup(post("login", exchange(subject))))
        val select = "select encrypted_token from apple_grant where subject=?"
        val bytes = db.queryForObject(select, ByteArray::class.java, subject)
        assertFalse(checkNotNull(bytes).decodeToString().contains("synthetic-refresh"))
        db.update("update member_account set auth_status='BLOCKED' where nickname=?", subject)
        unauthorized(access(tokens))
        post("refresh", refresh(tokens), BAD)
    }

    @Test
    fun `동시 로그인과 가입은 한 번만 성공하고 동시 갱신은 계열을 폐기한다`() {
        val c = attempt()
        val token = TestIssuer.sign(c["nonce"].asString(), subject, email = email) { claim("hd", "example.org") }
        val pending = race("login", mapOf("attemptId" to c["attemptId"], "idToken" to token))
        val tokens = race("signup", signup(pending))
        val rotated = race("refresh", refresh(tokens))
        unauthorized(access(rotated))
    }

    @Test
    fun `가입 시 이메일 누락과 변경을 거부하고 미완료 회원 정보는 그대로 보존한다`() {
        val id = UUID.randomUUID()
        val oldNickname = "legacy-$subject"
        db.update("insert into member_account(id,nickname) values (?,?)", id, oldNickname)
        db.update("insert into social_identity(provider,subject,member_id) values ('google',?,?)", subject, id)
        db.update("insert into consent(member_id,policy,version,granted) values (?,'terms','v1',true)", id)
        val input = signup(login()) + ("nickname" to oldNickname)
        post("signup", input - "email", BAD)
        post("signup", input + ("email" to ""), BAD)
        post("signup", input + ("email" to "new@example.org"), BAD)
        post("signup", input + ("nickname" to "other"), CONFLICT)
        val taste = Taste(setOf("추리"), emptySet(), "낮음", emptySet())
        val tokens = post("signup", input + ("preferences" to taste))
        mvc.get("/api/v1/members/me") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isOk() }
            jsonPath("$.id") { value(id.toString()) }
        }
        val count = db.queryForObject("select count(*) from consent where member_id=?", Int::class.java, id)
        assertEquals(2, count)
        assertEquals("낮음", db.queryForObject("select fear from preference where member_id=?", String::class.java, id))
    }

    @Test
    fun `인증되지 않은 이메일에 재발송과 시도 횟수 및 확인 기한을 적용한다`() {
        val c = attempt("KAKAO")
        val jwt =
            TestIssuer.sign(c["nonce"].asString(), subject, "https://kauth.kakao.com", email) {
                claim("email_verified", false)
            }
        val pending = post("login", mapOf("attemptId" to c["attemptId"], "idToken" to jwt))
        assertEquals("VERIFY_EMAIL", pending["nextStep"].asString())
        val token = pending["signup"]["signupToken"]
        val request = mapOf("signupToken" to token, "email" to email)
        post("email/send", request, NO_CONTENT)
        post("email/send", request, LIMITED)
        repeat(MAX_FAILURES) { post("email/verify", mapOf("signupToken" to token, "code" to "xxxxxxxx"), BAD) }
        post("email/verify", mapOf("signupToken" to token, "code" to TestIssuer.sent.getValue(email)), BAD)
        db.update("update signup set code_expires_at=now() where subject=?", subject)
        post("email/send", request, NO_CONTENT)
        db.update("update signup set code_expires_at=now() where subject=?", subject)
        post("email/verify", mapOf("signupToken" to token, "code" to TestIssuer.sent.getValue(email)), BAD)
        post("signup", signup(pending), BAD)
    }

    @Test
    fun `접근 토큰 만료는 갱신할 수 있고 차단 해제 이후에는 재로그인한다`() {
        val tokens = post("signup", signup(login()))
        db.update("update login_session set access_until=now() where access_hash=?", Secrets.hash(access(tokens)))
        mvc.get("/api/v1/members/me") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("ACCESS_EXPIRED") }
        }
        val rotated = post("refresh", refresh(tokens))
        db.update("update member_account set auth_status='BLOCKED' where nickname=?", subject)
        db.update("update member_account set auth_status='ACTIVE' where nickname=?", subject)
        unauthorized(access(rotated))
        post("refresh", refresh(rotated), BAD)
    }

    @Test
    fun `실제 OpenAPI에 이메일 필수 조건과 Bearer 보호 및 오류를 표시한다`() {
        mvc.get("/v3/api-docs").andExpect {
            status { isOk() }
            jsonPath("$.components.schemas.SignupInput.required") { value(org.hamcrest.Matchers.hasItem("email")) }
            jsonPath("$.components.schemas.ApiProblem.properties.code") { exists() }
            jsonPath("$.paths['/api/v1/auth/signup'].post.security") { isEmpty() }
            val errors = "$.paths['/api/v1/auth/signup'].post.responses['400']"
            jsonPath("$errors.content['application/problem+json']") { exists() }
            val ok = "$.paths['/api/v1/auth/signup'].post.responses['200']"
            jsonPath("$ok.content['application/json'].schema") { exists() }
            jsonPath("$.paths['/api/v1/members/me'].get.security[0].serviceToken") { exists() }
            jsonPath("$.paths['/api/v1/members/me'].get.responses['401']") { exists() }
            jsonPath("$.paths['/api/v1/auth/email/send'].post.responses['204']") { exists() }
        }
        mvc.get("/api/v1/members/me").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        post("attempts", mapOf("provider" to "GOOGLE", "platform" to "IOS"), UNAVAILABLE)
    }

    @Test
    fun `갱신 제한을 넘겨도 이전 토큰의 재사용은 세션을 폐기한다`() {
        val first = post("signup", signup(login()))
        var current = first
        repeat(MAX_ROTATIONS) { current = post("refresh", refresh(current)) }
        post("refresh", refresh(current), LIMITED)
        post("refresh", refresh(first), BAD)
        unauthorized(access(current))
    }

    @Test
    fun `지원하지 않는 미디어 타입은 갱신을 소비하기 전에 거절한다`() {
        val tokens = post("signup", signup(login()))
        val body = mapper.writeValueAsString(refresh(tokens))
        mvc
            .post("/api/v1/auth/refresh") {
                contentType = MediaType.APPLICATION_JSON
                accept = MediaType.TEXT_PLAIN
                content = body
            }.andExpect { status { isNotAcceptable() } }
        mvc
            .post("/api/v1/auth/refresh") {
                contentType = MediaType.TEXT_PLAIN
                content = body
            }.andExpect { status { isUnsupportedMediaType() } }
        post("refresh", refresh(tokens))
    }

    @Test
    fun `로그인을 다시 해도 메일 재전송 대기 시간이 유지되고 이전 코드와 가입 토큰은 무효다`() {
        val first = signup(login())
        val original = first.getValue("signupToken")
        post("email/send", mapOf("signupToken" to original, "email" to email), NO_CONTENT)
        val current = signup(login())
        val token = current.getValue("signupToken")
        val code = TestIssuer.sent.getValue(email)
        post("email/send", mapOf("signupToken" to token, "email" to email), LIMITED)
        post("email/verify", mapOf("signupToken" to token, "code" to code), BAD)
        post("signup", first, BAD)
        post("signup", current)
    }

    private fun race(
        path: String,
        payload: Any,
    ): JsonNode {
        val barrier = CyclicBarrier(2)
        Executors.newFixedThreadPool(2).use { pool ->
            val calls =
                List(2) {
                    pool.submit<Pair<Int, JsonNode>> {
                        barrier.await(TIMEOUT, TimeUnit.SECONDS)
                        val result =
                            mvc
                                .post("/api/v1/auth/$path") {
                                    contentType = MediaType.APPLICATION_JSON
                                    content = mapper.writeValueAsString(payload)
                                }.andReturn()
                                .response
                        result.status to mapper.readTree(result.contentAsByteArray)
                    }
                }
            val results = calls.map { it.get(TIMEOUT, TimeUnit.SECONDS) }
            assertEquals(listOf(OK, BAD), results.map { it.first }.sorted())
            return results.single { it.first == OK }.second
        }
    }

    private companion object {
        const val MAX_ROTATIONS = 5
        const val MAX_FAILURES = 5
        const val LIMITED = 429
        const val UNAVAILABLE = 503
        const val OK = 200
        const val BAD = 400
        const val CONFLICT = 409
        const val NO_CONTENT = 204
        const val TIMEOUT = 10L
    }
}
