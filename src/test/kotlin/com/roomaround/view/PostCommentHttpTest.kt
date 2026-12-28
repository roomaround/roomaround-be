// 게시글 댓글 목록·작성·수정·삭제와 내 댓글 목록의 HTTP 계약 및 도메인 규칙을 검증한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Import
import org.springframework.http.MediaType
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.delete
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import tools.jackson.databind.ObjectMapper
import java.sql.Timestamp
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class, MemberTestSessions::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class PostCommentHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var blocks: MemberBlocks

    @Test
    fun `인증 토큰 없이는 5개 댓글 경로 모두 401로 거절한다`() {
        val postId = UUID.randomUUID()
        mvc.get("/api/v1/posts/$postId/comments").andExpect {
            status { isUnauthorized() }
            header { string("WWW-Authenticate", "Bearer") }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
        mvc
            .post("/api/v1/posts/$postId/comments") {
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "댓글"))
            }.andExpect { status { isUnauthorized() } }
        mvc
            .put("/api/v1/posts/$postId/comments/1") {
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "수정"))
            }.andExpect { status { isUnauthorized() } }
        mvc.delete("/api/v1/posts/$postId/comments/1").andExpect { status { isUnauthorized() } }
        mvc.get("/api/v1/members/me/comments").andExpect { status { isUnauthorized() } }
    }

    @Test
    fun `댓글을 최신순 커서로 페이지네이션한다`() {
        val alice = member(avatar = "https://example.org/alice.png")
        val bob = member()
        val aliceToken = bearer(alice)
        val postId = createPost(alice)

        val firstId = writeComment(aliceToken, postId, "  첫 댓글  ")
        val secondId = writeComment(bearer(bob), postId, "두 번째 댓글")
        val thirdId = writeComment(aliceToken, postId, "세 번째 댓글")

        val baseTime = Instant.parse("2027-01-03T09:00:00Z")
        setCommentCreatedAt(firstId, baseTime)
        setCommentCreatedAt(secondId, baseTime.plusSeconds(10))
        setCommentCreatedAt(thirdId, baseTime.plusSeconds(20))

        val page1 =
            mvc
                .get("/api/v1/posts/$postId/comments?limit=2") { header("Authorization", aliceToken) }
                .andExpect { status { isOk() } }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray) }
        val items1 = page1["items"]
        assertEquals(2, items1.size())
        assertEquals(thirdId, items1[0]["id"].asString())
        assertEquals(true, items1[0]["mine"].asBoolean())
        assertEquals(false, items1[0]["deleted"].asBoolean())
        assertEquals(secondId, items1[1]["id"].asString())
        assertEquals(false, items1[1]["mine"].asBoolean())

        val cursor = page1["nextCursor"].asString()
        val page2 =
            mvc
                .get("/api/v1/posts/$postId/comments?limit=2&cursor=$cursor") { header("Authorization", aliceToken) }
                .andExpect { status { isOk() } }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray) }
        assertEquals(1, page2["items"].size())
        assertEquals(firstId, page2["items"][0]["id"].asString())
        assertEquals("첫 댓글", page2["items"][0]["body"].asString())
        assertTrue(page2["nextCursor"].isNull)
    }

    @Test
    fun `본인만 댓글을 수정·삭제하고 삭제 표시 시 작성자와 본문을 숨긴다`() {
        val alice = member(avatar = "https://example.org/alice.png")
        val bob = member()
        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)
        val postId = createPost(alice)
        val firstId = writeComment(aliceToken, postId, "첫 댓글")
        writeComment(bobToken, postId, "두 번째 댓글")

        mvc
            .put("/api/v1/posts/$postId/comments/$firstId") {
                header("Authorization", bobToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "타인 수정 시도"))
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN") }
            }
        mvc
            .put("/api/v1/posts/$postId/comments/$firstId") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "  수정된 첫 댓글  "))
            }.andExpect {
                status { isOk() }
                jsonPath("$.id") { value(firstId) }
                jsonPath("$.body") { value("수정된 첫 댓글") }
                jsonPath("$.mine") { value(true) }
                jsonPath("$.deleted") { value(false) }
            }
        assertDeleteAndHiddenState(postId, firstId, aliceToken, bobToken)
    }

    @Test
    fun `본문 길이·공백과 잘못된 댓글 ID 형식을 거부한다`() {
        val alice = member()
        val aliceToken = bearer(alice)
        val post1 = createPost(alice)

        for (invalid in listOf("", "   ", "가".repeat(501), "abc\u0000def")) {
            mvc
                .post("/api/v1/posts/$post1/comments") {
                    header("Authorization", aliceToken)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(mapOf("body" to invalid))
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_REQUEST") }
                }
        }
        writeComment(aliceToken, post1, "가".repeat(500))

        for (badId in listOf("0", "-1", "01", "abc", "99999999999999999999")) {
            mvc
                .put("/api/v1/posts/$post1/comments/$badId") {
                    header("Authorization", aliceToken)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(mapOf("body" to "수정"))
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_REQUEST") }
                }
            mvc
                .delete("/api/v1/posts/$post1/comments/$badId") { header("Authorization", aliceToken) }
                .andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_REQUEST") }
                }
        }
    }

    @Test
    fun `다른 게시글의 댓글 ID 조합과 다른 게시글 커서 재사용을 거부한다`() {
        val alice = member()
        val aliceToken = bearer(alice)
        val post1 = createPost(alice)
        val post2 = createPost(alice)
        val commentOnPost1 = writeComment(aliceToken, post1, "정상 댓글")
        writeComment(aliceToken, post1, "둘째 댓글")

        mvc
            .put("/api/v1/posts/$post2/comments/$commentOnPost1") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "교차 수정"))
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
        mvc
            .delete("/api/v1/posts/$post2/comments/$commentOnPost1") { header("Authorization", aliceToken) }
            .andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }

        val cursor =
            mvc
                .get("/api/v1/posts/$post1/comments?limit=1") { header("Authorization", aliceToken) }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray)["nextCursor"].asString() }
        mvc
            .get("/api/v1/posts/$post2/comments?cursor=$cursor") { header("Authorization", aliceToken) }
            .andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
    }

    private fun assertDeleteAndHiddenState(
        postId: UUID,
        commentId: String,
        aliceToken: String,
        bobToken: String,
    ) {
        mvc
            .delete("/api/v1/posts/$postId/comments/$commentId") { header("Authorization", bobToken) }
            .andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN") }
            }
        mvc
            .delete("/api/v1/posts/$postId/comments/$commentId") { header("Authorization", aliceToken) }
            .andExpect { status { isNoContent() } }

        val afterDelete =
            mvc
                .get("/api/v1/posts/$postId/comments?limit=10") { header("Authorization", bobToken) }
                .andExpect { status { isOk() } }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray)["items"] }
        val deletedNode = afterDelete.first { it["id"].asString() == commentId }
        assertTrue(deletedNode["deleted"].asBoolean())
        assertFalse(deletedNode["mine"].asBoolean())
        assertTrue(deletedNode["author"].isNull)
        assertTrue(deletedNode["body"].isNull)

        mvc
            .put("/api/v1/posts/$postId/comments/$commentId") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "재수정"))
            }.andExpect { status { isNotFound() } }
        mvc
            .delete("/api/v1/posts/$postId/comments/$commentId") { header("Authorization", aliceToken) }
            .andExpect { status { isNotFound() } }
        mvc
            .get("/api/v1/posts/$postId") { header("Authorization", aliceToken) }
            .andExpect {
                status { isOk() }
                jsonPath("$.post.commentCount") { value(1) }
            }
    }

    @Test
    fun `내 댓글은 접근 가능한 원문만 반환하고 차단 및 삭제된 원문을 제외한다`() {
        val alice = member()
        val bob = member()
        val charlie = member()
        val aliceToken = bearer(alice)
        val bobToken = bearer(bob)

        val bobPost = createPost(bob)
        val charliePost = createPost(charlie)
        val deletedPost = createPost(bob)

        val onBobPost = writeComment(aliceToken, bobPost, "밥 글 댓글")
        val onCharliePost = writeComment(aliceToken, charliePost, "찰리 글 댓글")
        writeComment(aliceToken, deletedPost, "삭제될 글 댓글")
        val bobCommentOnBobPost = writeComment(bobToken, bobPost, "밥 자기 글 댓글")

        // deletedPost 삭제
        db.update("update post set deleted_at = clock_timestamp() where id = ?", deletedPost)
        // alice가 charlie 차단
        blocks.block(MemberId(alice), MemberId(charlie))

        // 내 댓글에는 bobPost에 단 댓글만 남아야 함
        val mine =
            mvc
                .get("/api/v1/members/me/comments") { header("Authorization", aliceToken) }
                .andExpect { status { isOk() } }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray) }
        assertEquals(1, mine["items"].size())
        assertEquals(onBobPost, mine["items"][0]["id"].asString())
        assertEquals(bobPost.toString(), mine["items"][0]["postId"].asString())
        assertTrue(mine["nextCursor"].isNull)

        // 차단된 작성자의 게시글 댓글 목록/작성은 404
        mvc
            .get("/api/v1/posts/$charliePost/comments") { header("Authorization", aliceToken) }
            .andExpect { status { isNotFound() } }
        mvc
            .post("/api/v1/posts/$charliePost/comments") {
                header("Authorization", aliceToken)
                contentType = MediaType.APPLICATION_JSON
                content = json(mapOf("body" to "차단됨"))
            }.andExpect { status { isNotFound() } }
        // 차단된 작성자의 게시글에 내가 예전에 단 댓글 수정/삭제도 404
        mvc
            .delete("/api/v1/posts/$charliePost/comments/$onCharliePost") { header("Authorization", aliceToken) }
            .andExpect { status { isNotFound() } }

        // bobPost에 alice가 단 댓글은 bob이 charlie를 차단하지 않았으므로 그대로 보임
        // charlie가 alice의 댓글이 있는 bobPost를 조회할 때 alice의 댓글은 숨김 처리
        val charlieView =
            mvc
                .get("/api/v1/posts/$bobPost/comments") { header("Authorization", bearer(charlie)) }
                .andExpect { status { isOk() } }
                .andReturn()
                .let { mapper.readTree(it.response.contentAsByteArray)["items"] }
        val hiddenAliceComment = charlieView.first { it["id"].asString() == onBobPost }
        assertTrue(hiddenAliceComment["deleted"].asBoolean())
        assertNull(hiddenAliceComment["author"]?.let { if (it.isNull) null else it.asString() })
        assertTrue(hiddenAliceComment["body"].isNull)

        val visibleBobComment = charlieView.first { it["id"].asString() == bobCommentOnBobPost }
        assertFalse(visibleBobComment["deleted"].asBoolean())
        assertEquals("밥 자기 글 댓글", visibleBobComment["body"].asString())
    }

    private fun writeComment(
        token: String,
        postId: UUID,
        body: String,
    ): String {
        val result =
            mvc
                .post("/api/v1/posts/$postId/comments") {
                    header("Authorization", token)
                    contentType = MediaType.APPLICATION_JSON
                    content = json(mapOf("body" to body))
                }.andExpect {
                    status { isCreated() }
                    jsonPath("$.postId") { value(postId.toString()) }
                    jsonPath("$.mine") { value(true) }
                    jsonPath("$.deleted") { value(false) }
                }.andReturn()
        val id = mapper.readTree(result.response.contentAsByteArray)["id"].asString()
        assertEquals("/api/v1/posts/$postId/comments/$id", result.response.getHeader("Location"))
        return id
    }

    private fun createPost(author: UUID): UUID {
        val id = UUID.randomUUID()
        db.update(
            """
            insert into post(id, author_id, request_id, title, body, created_at)
            values (?, ?, ?, '테스트 제목', '테스트 본문', clock_timestamp())
            """.trimIndent(),
            id,
            author,
            UUID.randomUUID(),
        )
        return id
    }

    private fun setCommentCreatedAt(
        commentId: String,
        instant: Instant,
    ) {
        db.update(
            "update post_comment set created_at = ? where id = ?",
            Timestamp.from(instant),
            commentId.toLong(),
        )
    }

    private fun member(avatar: String? = null): UUID =
        UUID.randomUUID().also {
            db.update(
                "insert into member_account(id, nickname, email, avatar, auth_status) values (?, ?, ?, ?, 'ACTIVE')",
                it,
                "user-${it.toString().take(8)}",
                "$it@example.org",
                avatar,
            )
        }

    private fun bearer(memberId: UUID): String = "Bearer ${sessions.accessToken(memberId)}"

    private fun json(value: Any): String = mapper.writeValueAsString(value)
}
