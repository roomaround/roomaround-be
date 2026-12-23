// 회원 차단과 해제 및 내 차단 목록 HTTP 계약의 정상·거부 응답과 보안을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.MemberTestSessions
import org.hamcrest.Matchers.containsString
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.put
import tools.jackson.databind.ObjectMapper
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class MemberBlockHttpTest(
    @Autowired private val mvc: MockMvc,
    @Autowired private val sessions: MemberTestSessions,
    @Autowired private val db: JdbcTemplate,
    @Autowired private val mapper: ObjectMapper,
) {
    private val basePath = "/api/v1/members/me/blocks"

    private fun member(
        status: String = "ACTIVE",
        avatar: String? = null,
    ): Pair<UUID, String> {
        val id = UUID.randomUUID()
        val nickname = "M" + id.toString().substringBefore('-')
        db.update(
            "insert into member_account(id,nickname,avatar,email,auth_status) values (?,?,?,?,?)",
            id,
            nickname,
            avatar,
            "private-$nickname@example.org",
            status,
        )
        return id to nickname
    }

    private fun bearer(id: UUID) = "Bearer " + sessions.accessToken(id)

    @Test
    fun `토큰 없이는 차단 목록 조회, 차단 등록과 해제 모두 401로 거절한다`() {
        val target = UUID.randomUUID()
        mvc.get(basePath).andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.put("$basePath/$target").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.delete("$basePath/$target").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc.get(basePath) { header("Authorization", "Bearer invalid-token") }.andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("INVALID_TOKEN") }
        }
    }

    @Test
    fun `회원 차단과 해제는 멱등 처리되고 타인 목록과 상대방 세션에 영향을 주지 않는다`() {
        val (alice, _) = member()
        val (bob, _) = member(avatar = "https://example.org/bob.png")
        val (other, _) = member()

        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)
        val otherToken = bearer(other)

        mvc.get(basePath) { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            header { string("Cache-Control", containsString("no-store")) }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.nextCursor") { isEmpty() }
        }

        mvc.put("$basePath/$bob") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
            content { string("") }
        }
        mvc.put("$basePath/$bob") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
        }
        mvc.get(basePath) { header("Authorization", bobToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
        }
        mvc.get(basePath) { header("Authorization", otherToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
        }

        mvc.delete("$basePath/$bob") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
            content { string("") }
        }
        mvc.delete("$basePath/$bob") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
        }
        mvc.delete("$basePath/${UUID.randomUUID()}") { header("Authorization", aliceToken) }.andExpect {
            status { isNoContent() }
        }
        mvc.get(basePath) { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
        }
    }

    @Test
    fun `내 차단 목록은 최근 차단 순 커서로 페이지네이션하고 공개 필드만 반환한다`() {
        val (alice, _) = member()
        val (bob, bobName) = member(avatar = "https://example.org/bob.png")
        val (carol, carolName) = member()
        val (other, _) = member()

        val aliceToken = bearer(alice)
        val otherToken = bearer(other)

        mvc.put("$basePath/$bob") { header("Authorization", aliceToken) }.andExpect { status { isNoContent() } }
        mvc.put("$basePath/$carol") { header("Authorization", aliceToken) }.andExpect { status { isNoContent() } }

        val page1Body =
            mvc
                .get("$basePath?limit=1") { header("Authorization", aliceToken) }
                .andExpect {
                    status { isOk() }
                    header { string("Cache-Control", containsString("no-store")) }
                    jsonPath("$.items.length()") { value(1) }
                    jsonPath("$.items[0].id") { value(carol.toString()) }
                    jsonPath("$.items[0].nickname") { value(carolName) }
                    jsonPath("$.items[0].avatarUrl") { isEmpty() }
                    jsonPath("$.nextCursor") { isString() }
                }.andReturn()
                .response
                .contentAsByteArray
        val page1Json = mapper.readTree(page1Body)
        assertEquals(setOf("id", "nickname", "avatarUrl"), page1Json["items"][0].propertyNames().toSet())
        val nextCursor = page1Json["nextCursor"].asString()
        assertTrue(nextCursor.isNotBlank())

        mvc.get("$basePath?cursor=$nextCursor&limit=1") { header("Authorization", otherToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_CURSOR") }
        }

        mvc.get("$basePath?cursor=$nextCursor&limit=1") { header("Authorization", aliceToken) }.andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(1) }
            jsonPath("$.items[0].id") { value(bob.toString()) }
            jsonPath("$.items[0].nickname") { value(bobName) }
            jsonPath("$.items[0].avatarUrl") { value("https://example.org/bob.png") }
            jsonPath("$.nextCursor") { isEmpty() }
        }
    }

    @Test
    fun `본인 차단, 비활성 및 없는 회원 차단, 잘못된 경로와 커서 요청을 거절한다`() {
        val (alice, _) = member()
        val aliceToken = bearer(alice)

        // 본인 차단 400 SELF_BLOCK
        mvc.put("$basePath/$alice") { header("Authorization", aliceToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("SELF_BLOCK") }
        }

        // 없는 회원 및 비활성 회원 404 NOT_FOUND
        mvc.put("$basePath/${UUID.randomUUID()}") { header("Authorization", aliceToken) }.andExpect {
            status { isNotFound() }
            jsonPath("$.code") { value("NOT_FOUND") }
        }
        listOf("PENDING", "BLOCKED", "WITHDRAWN").forEach { status ->
            val (inactive, _) = member(status = status)
            mvc.put("$basePath/$inactive") { header("Authorization", aliceToken) }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        }

        // 잘못된 UUID
        mvc.put("$basePath/not-a-uuid") { header("Authorization", aliceToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_REQUEST") }
        }
        mvc.delete("$basePath/not-a-uuid") { header("Authorization", aliceToken) }.andExpect {
            status { isBadRequest() }
            jsonPath("$.code") { value("INVALID_REQUEST") }
        }

        // 잘못된 커서와 limit
        listOf("?cursor=", "?cursor=tampered.cursor").forEach { query ->
            mvc.get("$basePath$query") { header("Authorization", aliceToken) }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
        }
        listOf("?limit=0", "?limit=51", "?limit=abc", "?limit=1&limit=2", "?cursor=a&cursor=b").forEach { query ->
            mvc.get("$basePath$query") { header("Authorization", aliceToken) }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
        }
    }
}
