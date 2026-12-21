// 인증 필터와 PostgreSQL을 거쳐 프로필 공개 범위와 경합 시 저장 결과를 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.patch
import org.springframework.test.web.servlet.post
import tools.jackson.databind.ObjectMapper
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class ProfileApiTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val sessions: Sessions,
    @Autowired private val db: JdbcTemplate,
    @Autowired private val mapper: ObjectMapper,
) {
    private val path = "/api/v1/members"
    private val image = "https://example.org/avatar.png"

    private fun name() = "A" + UUID.randomUUID().toString().substringBefore('-')

    private fun member(nickname: String = name()): UUID {
        val id = UUID.randomUUID()
        db.update(
            "insert into member_account(id,nickname,email,auth_status) values (?,?,?,'ACTIVE')",
            id,
            nickname,
            "private@example.org",
        )
        return id
    }

    private fun token(id: UUID) = "Bearer " + sessions.issue(id).accessToken

    private fun edit(
        bearer: String,
        body: String,
    ) = mvc.patch("$path/me") {
        header("Authorization", bearer)
        contentType = MediaType.APPLICATION_JSON
        content = body
    }

    private fun checkName(
        bearer: String,
        nickname: String,
        source: String = "127.0.0.1",
    ) = mvc.post("$path/me/nickname-check") {
        header("Authorization", bearer)
        with { it.apply { remoteAddr = source } }
        contentType = MediaType.APPLICATION_JSON
        content = mapper.writeValueAsString(mapOf("nickname" to nickname))
    }

    @Test
    fun `토큰 없이는 프로필 조회 수정과 확인 모두 거절한다`() {
        mvc.get("$path/${UUID.randomUUID()}").andExpect { status { isUnauthorized() } }
        mvc.patch("$path/me").andExpect { status { isUnauthorized() } }
        mvc.post("$path/me/nickname-check").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `다른 회원에게 공개하는 필드를 한정하고 비활성 회원과 없는 회원을 구별하지 않는다`() {
        val viewer = token(member())
        val nickname = name()
        val target = member(nickname)

        fun read(id: String) = mvc.get("$path/$id") { header("Authorization", viewer) }
        val response = read(target.toString()).andExpect { status { isOk() } }.andReturn().response
        val expected = mapOf("id" to target.toString(), "nickname" to nickname, "avatarUrl" to null)
        val publicFields = mapper.readTree(mapper.writeValueAsString(expected))
        assertEquals(publicFields, mapper.readTree(response.contentAsByteArray))
        read("invalid").andExpect { status { isBadRequest() } }
        listOf("PENDING", "BLOCKED", "WITHDRAWN").forEach {
            db.update("update member_account set auth_status=? where id=?", it, target)
            read(target.toString()).andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        }
        read(UUID.randomUUID().toString()).andExpect { status { isNotFound() } }
    }

    @Test
    fun `구버전 이름은 그대로 유지할 수 있고 누락한 사진은 보존하며 null만 초기화한다`() {
        val legacy = "기존 이름 " + name()
        val bearer = token(member(legacy))
        checkName(bearer, legacy).andExpect { jsonPath("$.available") { value(true) } }
        edit(bearer, """{"nickname":"$legacy","avatarUrl":"$image"}""").andExpect { status { isOk() } }
        val next = name()
        edit(bearer, """{"nickname":"$next"}""").andExpect {
            status { isOk() }
            jsonPath("$.avatarUrl") { value(image) }
        }
        edit(bearer, """{"avatarUrl":null}""").andExpect {
            status { isOk() }
            jsonPath("$.nickname") { value(next) }
            jsonPath("$.avatarUrl") { hasJsonPath() }
            jsonPath("$.avatarUrl") { isEmpty() }
        }
        edit(bearer, """{"nickname":"$legacy"}""").andExpect { status { isBadRequest() } }
    }

    @Test
    fun `잘못된 필드와 이름 및 사진 주소를 거절한다`() {
        val bearer = token(member())
        listOf("{}", """{"nickname":null}""", """{"nickname":true}""", """{"email":"abc"}""").forEach {
            edit(bearer, it).andExpect { status { isBadRequest() } }
        }
        listOf("1234", "a bcd", "방".repeat(9)).forEach {
            checkName(bearer, it).andExpect { status { isBadRequest() } }
            edit(bearer, """{"nickname":"$it"}""").andExpect { status { isBadRequest() } }
        }
        val invalid = listOf("", "bad url", "/x", "http://example.org", "https:///x", "https://user@example.org")
        val longUrl = "https://example.org/" + "x".repeat(2048)
        (invalid + "https://example.org:65536/x" + longUrl).forEach {
            edit(bearer, """{"avatarUrl":"$it"}""").andExpect { status { isBadRequest() } }
        }
    }

    @Test
    fun `가입과 같은 주소의 확인 횟수를 공유한다`() {
        val source = "192.0.2.35"
        val bearer = token(member())
        mvc
            .post("/api/v1/auth/signup/nickname") {
                with { it.apply { remoteAddr = source } }
                contentType = MediaType.APPLICATION_JSON
                content = """{"signupToken":"missing","nickname":"방탈"}"""
            }.andExpect { status { isBadRequest() } }
        repeat(59) { checkName(bearer, name(), source).andExpect { status { isOk() } } }
        checkName(bearer, name(), source).andExpect {
            status { isTooManyRequests() }
            header { string("Retry-After", "60") }
            jsonPath("$.code") { value("RATE_LIMITED") }
        }
    }

    @Test
    fun `같은 이름을 동시에 저장하면 한 명만 성공하고 실패한 사진은 유지된다`() {
        val requested = name()
        val barrier = CyclicBarrier(2)
        val candidates = listOf(requested, requested.lowercase())
        val results =
            Executors.newFixedThreadPool(2).use { pool ->
                candidates
                    .map { candidate ->
                        val id = member()
                        val bearer = token(id)
                        checkName(bearer, candidate).andExpect { jsonPath("$.available") { value(true) } }
                        pool.submit<Pair<UUID, Int>> {
                            barrier.await(10, TimeUnit.SECONDS)
                            val body = """{"nickname":"$candidate","avatarUrl":"$image"}"""
                            val response = edit(bearer, body).andReturn().response
                            if (response.status == HttpStatus.CONFLICT.value()) {
                                val error = mapper.readTree(response.contentAsByteArray)
                                assertEquals("NICKNAME_TAKEN", error["code"].asString())
                            }
                            id to response.status
                        }
                    }.map { it.get(15, TimeUnit.SECONDS) }
            }
        assertEquals(listOf(200, 409), results.map { it.second }.sorted())
        results.forEach { (id, status) ->
            val won = status == HttpStatus.OK.value()
            checkName(token(id), requested).andExpect { jsonPath("$.available") { value(won) } }
            val sql = "select avatar from member_account where id=?"
            assertEquals(if (won) image else null, db.queryForObject(sql, String::class.java, id))
        }
    }
}
