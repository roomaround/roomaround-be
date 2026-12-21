// 모바일 로그인부터 가입 및 기기 세션 폐기까지 HTTP와 PostgreSQL 경계를 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.Identity
import com.roomaround.member.Members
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
import org.springframework.transaction.support.TransactionTemplate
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
        "roomaround.auth.policy-publications[0].policy=TERMS",
        "roomaround.auth.policy-publications[0].version=v1",
        "roomaround.auth.policy-publications[0].effective-at=2026-12-01T00:00:00Z",
        "roomaround.auth.policy-publications[0].url=https://example.org/terms/v1",
        "roomaround.auth.policy-publications[1].policy=PRIVACY",
        "roomaround.auth.policy-publications[1].version=v2",
        "roomaround.auth.policy-publications[1].effective-at=2026-12-02T00:00:00Z",
        "roomaround.auth.policy-publications[1].url=https://example.org/privacy/v2",
        "roomaround.auth.policy-publications[2].policy=TERMS",
        "roomaround.auth.policy-publications[2].version=v0",
        "roomaround.auth.policy-publications[2].effective-at=2026-11-01T00:00:00Z",
        "roomaround.auth.policy-publications[2].url=https://example.org/terms/v0",
    ],
)
@AutoConfigureMockMvc
internal class AuthApiTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var quota: AuthQuota

    @Autowired private lateinit var settings: AuthSettings

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var sessions: Sessions

    @Autowired private lateinit var transactions: TransactionTemplate

    private var source = "127.0.0.1"
    private val subject = "M" + UUID.randomUUID().toString().take(13)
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
                    with { it.apply { remoteAddr = source } }
                    contentType = MediaType.APPLICATION_JSON
                    content = mapper.writeValueAsString(value)
                }.andReturn()
                .response
        assertEquals(expected, response.status)
        return mapper.readTree(response.contentAsByteArray)
    }

    @Test
    fun `애플 안드로이드 요청과 형식 오류를 거절하고 영문 대소문자 중복을 막는다`() {
        post("attempts", mapOf("provider" to "APPLE", "platform" to "ANDROID"), BAD)
        val first = signup(login())
        listOf("가", "1234", "_123-", "ab c", "🙂한글", "ㄱㄴ테마", "방".repeat(9)).forEach {
            post("signup", first + ("nickname" to it), BAD)
        }
        val check = first.filterKeys { it in setOf("nickname", "signupToken") }
        assertEquals(true, post("signup/nickname", check)["available"].asBoolean())
        post("signup", first)
        post("signup/nickname", check, BAD)
        val other = signup(login(UUID.randomUUID().toString()))
        val duplicate = mapOf("signupToken" to other["signupToken"], "nickname" to subject.lowercase())
        assertEquals(false, post("signup/nickname", duplicate)["available"].asBoolean())
        val error = post("signup", other + ("nickname" to subject.lowercase()), CONFLICT)
        assertEquals("NICKNAME_TAKEN", error["code"].asString())
        post("signup", other + ("nickname" to "방" + subject))
    }

    private fun attempt(provider: String = "GOOGLE"): JsonNode {
        val platform = if (provider == "APPLE") "IOS" else "ANDROID"
        return post("attempts", mapOf("provider" to provider, "platform" to platform))
    }

    private fun login(user: String = subject): JsonNode {
        val challenge = attempt()
        val token = TestIssuer.sign(challenge["nonce"].asString(), user, email = email)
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
    fun `카카오가 이메일을 주지 않으면 직접 입력받고 주소가 같아도 계정을 합치지 않는다`() {
        val challenge = attempt("KAKAO")
        val idToken = TestIssuer.sign(challenge["nonce"].asString(), subject, "https://kauth.kakao.com")
        val pending = post("login", mapOf("attemptId" to challenge["attemptId"], "idToken" to idToken))
        assertEquals("COMPLETE_SIGNUP", pending["nextStep"].asString())
        assertFalse(pending["signup"].hasNonNull("email"))
        val input = signup(pending)
        post("signup", input - "email", BAD)
        post("signup", input + ("email" to " "), BAD)
        post("signup", input + ("email" to "invalid"), BAD)
        val tokens = post("signup", input)
        mvc.get("/api/v1/members/me") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isOk() }
            jsonPath("$.email") { value(email) }
        }
        val other = login()
        assertEquals("COMPLETE_SIGNUP", other["nextStep"].asString())
        post("signup", signup(other) + ("nickname" to "K" + subject))
        val sql = "select count(distinct id) from member_account where email=?"
        assertEquals(2, db.queryForObject(sql, Int::class.java, email))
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
    fun `비회원은 현행 약관과 등록된 과거 버전을 읽고 없는 게시본과 잘못된 입력은 거절한다`() {
        mvc.get("/api/v1/policies").andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(2) }
            jsonPath("$.items[0].policy") { value("TERMS") }
            jsonPath("$.items[0].version") { value("v1") }
            jsonPath("$.items[0].effectiveAt") { value("2026-12-01T00:00:00Z") }
            jsonPath("$.items[0].url") { value("https://example.org/terms/v1") }
            jsonPath("$.items[0].required") { value(true) }
            jsonPath("$.items[1].policy") { value("PRIVACY") }
            jsonPath("$.items[1].version") { value("v2") }
            jsonPath("$.items[1].url") { value("https://example.org/privacy/v2") }
            jsonPath("$.items[1].required") { value(true) }
        }
        mvc.get("/api/v1/policies/TERMS/versions/v0").andExpect {
            status { isOk() }
            jsonPath("$.version") { value("v0") }
            jsonPath("$.url") { value("https://example.org/terms/v0") }
            jsonPath("$.effectiveAt") { value("2026-11-01T00:00:00Z") }
        }
        listOf("TERMS/versions/v2", "PRIVACY/versions/v0", "MARKETING/versions/v1").forEach { path ->
            mvc.get("/api/v1/policies/$path").andExpect {
                status { isNotFound() }
                content { contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON) }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        }
        listOf("OTHER/versions/v1", "TERMS/versions/" + "v".repeat(65), "TERMS/versions/v 1").forEach { path ->
            mvc.get("/api/v1/policies/$path").andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
        }
        mvc.post("/api/v1/policies").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/policies/TERMS/versions/v1/private").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/members/me").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `이전 로그인에서 받은 약관이 변경되면 다시 로그인하고 현행 게시본에 동의한다`() {
        val oldSettings =
            AuthSettings(
                termsVersion = "v0",
                privacyVersion = "v2",
                policyPublications = settings.policyPublications,
            )
        val oldLogin =
            checkNotNull(
                transactions.execute {
                    Signup(db, members, sessions, oldSettings).begin(Verified(Identity("google", subject), email))
                },
            )
        val oldProgress = checkNotNull(oldLogin.signup)
        val oldInput = signup(mapper.valueToTree(oldLogin))
        val oldConsents = consents + ("termsVersion" to oldProgress.termsVersion)
        mvc.get("/api/v1/policies/TERMS/versions/{version}", oldProgress.termsVersion).andExpect {
            status { isOk() }
            jsonPath("$.url") { value("https://example.org/terms/v0") }
        }
        val error = post("signup", oldInput + ("consents" to oldConsents), CONFLICT)
        assertEquals("POLICY_CHANGED", error["code"].asString())
        val count = "select count(*) from member_account where nickname=?"
        assertEquals(0, db.queryForObject(count, Int::class.java, subject))

        val current = login()
        val progress = current["signup"]
        assertEquals("v1", progress["termsVersion"].asString())
        assertEquals("v2", progress["privacyVersion"].asString())
        mvc.get("/api/v1/policies/TERMS/versions/{version}", progress["termsVersion"].asString()).andExpect {
            status { isOk() }
            jsonPath("$.url") { value("https://example.org/terms/v1") }
        }
        assertEquals("INVALID_SIGNUP", post("signup", oldInput, BAD)["code"].asString())
        val tokens = post("signup", signup(current))
        mvc.get("/api/v1/policies") { header("Authorization", "Bearer " + access(tokens)) }.andExpect {
            status { isOk() }
            jsonPath("$.items[0].version") { value("v1") }
        }
        val saved =
            db.queryForList(
                """select policy || ':' || version from consent
                   join member_account on member_id=member_account.id where nickname=?""",
                String::class.java,
                subject,
            )
        assertEquals(setOf("terms:v1", "privacy:v2"), saved.toSet())
        val active =
            transactions.execute {
                Signup(db, members, sessions, AuthSettings()).begin(Verified(Identity("google", subject), email))
            }
        assertEquals(NextStep.AUTHENTICATED, active.nextStep)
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
        assertEquals(email, pending["signup"]["email"].asString())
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
    fun `애플 코드 교환 결과에만 있는 이메일도 같은 신원이면 가입에 사용한다`() {
        val c = attempt("APPLE")
        val nonce = c["nonce"].asString()
        val token = TestIssuer.sign(nonce, subject, "https://appleid.apple.com")
        val code = TestIssuer.sign(nonce, subject, "https://appleid.apple.com", email)
        val proof = mapOf("attemptId" to c["attemptId"], "idToken" to token, "authorizationCode" to code)
        val pending = post("login", proof)
        assertEquals(email, pending["signup"]["email"].asString())
        db.update("update apple_grant set expires_at=now() where subject=?", subject)
        quota.purge()
        post("signup", signup(pending))
        val sql = "select count(*) from apple_grant where subject=? and expires_at is null"
        assertEquals(1, db.queryForObject(sql, Int::class.java, subject))
    }

    @Test
    fun `애플 철회용 토큰이 없으면 회원과 세션을 만들지 않는다`() {
        val c = attempt("APPLE")
        val token = TestIssuer.sign(c["nonce"].asString(), subject, "https://appleid.apple.com", email)
        val proof = mapOf("attemptId" to c["attemptId"], "idToken" to token, "authorizationCode" to token)
        val input = signup(post("login", proof))
        assertEquals(1, db.update("delete from apple_grant where subject=?", subject))
        assertEquals("INVALID_SIGNUP", post("signup", input, BAD)["code"].asString())
        val sql = "select count(*) from member_account where nickname=?"
        assertEquals(0, db.queryForObject(sql, Int::class.java, subject))
    }

    @Test
    fun `동시 로그인과 가입은 한 번만 성공하고 동시 갱신은 계열을 폐기한다`() {
        val c = attempt()
        val token = TestIssuer.sign(c["nonce"].asString(), subject, email = email)
        val pending = race("login", mapOf("attemptId" to c["attemptId"], "idToken" to token))
        val tokens = race("signup", signup(pending))
        val rotated = race("refresh", refresh(tokens))
        unauthorized(access(rotated))
    }

    @Test
    fun `가입 시 이메일 누락과 변경을 거부하고 미완료 회원 정보는 그대로 보존한다`() {
        val id = UUID.randomUUID()
        val oldNickname = "legacy-" + UUID.randomUUID()
        db.update("insert into member_account(id,nickname) values (?,?)", id, oldNickname)
        db.update("insert into social_identity(provider,subject,member_id) values ('google',?,?)", subject, id)
        db.update("insert into consent(member_id,policy,version,granted) values (?,'terms','v1',true)", id)
        val pending = login()
        assertEquals(oldNickname, pending["signup"]["nickname"].asString())
        val input = signup(pending) + ("nickname" to pending["signup"]["nickname"].asString())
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
    fun `제공자의 이메일 확인 여부와 관계없이 주소를 채우고 소셜 신원으로 가입한다`() {
        val c = attempt("KAKAO")
        val jwt =
            TestIssuer.sign(c["nonce"].asString(), subject, "https://kauth.kakao.com", email) {
                claim("email_verified", false)
            }
        val pending = post("login", mapOf("attemptId" to c["attemptId"], "idToken" to jwt))
        assertEquals("COMPLETE_SIGNUP", pending["nextStep"].asString())
        assertEquals(email, pending["signup"]["email"].asString())
        val input = signup(pending)
        val changed = post("signup", input + ("email" to "other@example.org"), BAD)
        assertEquals("EMAIL_MISMATCH", changed["code"].asString())
        post("signup", input)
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
            val nickname = "$.paths['/api/v1/auth/signup/nickname'].post"
            jsonPath("$nickname.security") { isEmpty() }
            jsonPath("$nickname.responses['400'].description") { value("INVALID_REQUEST, INVALID_SIGNUP") }
            jsonPath("$nickname.responses['429'].headers['Retry-After']") { exists() }
            val errors = "$.paths['/api/v1/auth/signup'].post.responses['400']"
            jsonPath("$errors.content['application/problem+json']") { exists() }
            val ok = "$.paths['/api/v1/auth/signup'].post.responses['200']"
            jsonPath("$ok.content['application/json'].schema") { exists() }
            jsonPath("$.paths['/api/v1/members/me'].get.security[0].serviceToken") { exists() }
            jsonPath("$.paths['/api/v1/members/me'].get.responses['401']") { exists() }
            jsonPath("$.paths['/api/v1/auth/email/send']") { doesNotExist() }
            jsonPath("$.paths['/api/v1/auth/email/verify']") { doesNotExist() }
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
    fun `다시 로그인하면 이전 가입 토큰은 만료되고 잘못된 소셜 주소는 직접 입력으로 대체한다`() {
        val first = signup(login())
        val c = attempt()
        val jwt = TestIssuer.sign(c["nonce"].asString(), subject, email = "invalid")
        val current = post("login", mapOf("attemptId" to c["attemptId"], "idToken" to jwt))
        assertFalse(current["signup"].hasNonNull("email"))
        post("signup", first, BAD)
        post("signup", signup(current) + ("email" to "new@example.org"))
    }

    @Test
    fun `한 IP의 미등록 앱과 잘못된 증빙이 다른 로그인 시도의 교환을 막지 않는다`() {
        source = "192.0.2.10"
        val c = attempt()
        val proof = mapOf("attemptId" to c["attemptId"], "idToken" to "invalid")
        repeat(PROOF_LIMIT) { post("login", proof, BAD) }
        post("login", proof, LIMITED)
        val missing = mapOf("attemptId" to UUID.randomUUID(), "idToken" to "invalid")
        post("login", missing, BAD)
        val sql = "update auth_quota set hits=60 where bucket=?"
        assertEquals(1, db.update(sql, Secrets.hash("invalid-attempt:$source")))
        post("login", missing, LIMITED)
        assertEquals("COMPLETE_SIGNUP", login()["nextStep"].asString())
        post("attempts", mapOf("provider" to "GOOGLE", "platform" to "IOS"), UNAVAILABLE)
        val key = Secrets.hash("start:$source:GOOGLE:ANDROID")
        assertEquals(1, db.update(sql, key))
        post("attempts", mapOf("provider" to "GOOGLE", "platform" to "ANDROID"), LIMITED)
        attempt("KAKAO")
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
        const val PROOF_LIMIT = 10
        const val MAX_ROTATIONS = 5
        const val LIMITED = 429
        const val UNAVAILABLE = 503
        const val OK = 200
        const val BAD = 400
        const val CONFLICT = 409
        const val TIMEOUT = 10L
    }
}
