// Docker 없이 댓글 HTTP 컨트롤러의 검증, 오류 매핑과 응답 변환을 단위 검증한다.
package com.roomaround.view

import com.roomaround.api.CursorPage
import com.roomaround.community.CommentAuthorRequired
import com.roomaround.community.CommentCursorInvalid
import com.roomaround.community.CommentMissing
import com.roomaround.community.InvalidCommentRequest
import com.roomaround.community.PostComment
import com.roomaround.community.PostComments
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.view.internal.CommentInputBody
import com.roomaround.view.internal.PostCommentHttpApi
import com.roomaround.view.internal.toResponse
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.mock.web.MockHttpServletRequest
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import java.time.Instant
import java.util.UUID

internal class PostCommentHttpUnitTest {
    private val actorId = UUID.randomUUID()
    private val otherId = UUID.randomUUID()
    private val postId = UUID.randomUUID()
    private val createdAt = Instant.parse("2027-01-03T09:00:00Z")

    private val fakeProfiles =
        object : PublicMemberProfiles {
            override fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile> =
                ids
                    .filter { it.value == actorId }
                    .associateWith { PublicMemberProfile(it.value, "방탈첫날", "https://example.org/avatar.png") }
        }

    @Test
    fun `삭제된 댓글과 프로필 누락 댓글은 작성자와 본문을 숨긴다`() {
        val deleted =
            PostComment(
                id = 10L,
                postId = postId,
                author = null,
                body = null,
                createdAt = createdAt,
                mine = false,
                deleted = true,
            ).toResponse(null)
        assertEquals("10", deleted.id)
        assertTrue(deleted.deleted)
        assertFalse(deleted.mine)
        assertNull(deleted.author)
        assertNull(deleted.body)

        val missingProfile =
            PostComment(
                id = 11L,
                postId = postId,
                author = MemberId(otherId),
                body = "숨겨져야 함",
                createdAt = createdAt,
                mine = false,
                deleted = false,
            ).toResponse(null)
        assertTrue(missingProfile.deleted)
        assertFalse(missingProfile.mine)
        assertNull(missingProfile.author)
        assertNull(missingProfile.body)
    }

    @Test
    fun `작성 성공 시 Location 헤더와 정상 응답을 반환한다`() {
        val api = PostCommentHttpApi(stubComments(), fakeProfiles)
        val response = api.writeComment(principal(actorId), postId, CommentInputBody("참여하고 싶어요."))
        assertEquals(201, response.statusCode.value())
        assertEquals("/api/v1/posts/$postId/comments/45", response.headers.location?.toString())
        assertEquals("45", response.body?.id)
        assertEquals(postId, response.body?.postId)
        assertEquals("방탈첫날", response.body?.author?.nickname)
        assertEquals("참여하고 싶어요.", response.body?.body)
        assertTrue(response.body?.mine == true)
        assertFalse(response.body?.deleted == true)
    }

    @Test
    fun `잘못된 commentId 형식은 도메인 호출 전에 400 예외를 던진다`() {
        val api = PostCommentHttpApi(stubComments(), fakeProfiles)
        for (bad in listOf("0", "-1", "01", "abc", "99999999999999999999")) {
            var editFailed = false
            try {
                api.editComment(principal(actorId), postId, bad, CommentInputBody("수정"))
            } catch (_: InvalidCommentRequest) {
                editFailed = true
            }
            assertTrue(editFailed, "editComment should reject $bad")

            var deleteFailed = false
            try {
                api.deleteComment(principal(actorId), postId, bad)
            } catch (_: InvalidCommentRequest) {
                deleteFailed = true
            }
            assertTrue(deleteFailed, "deleteComment should reject $bad")
        }
    }

    @Test
    fun `쿼리 파라미터 중복과 비정수 limit을 거부한다`() {
        val api = PostCommentHttpApi(stubComments(), fakeProfiles)
        val badLimit = MockHttpServletRequest().apply { setParameter("limit", "abc") }
        var rejectedLimit = false
        try {
            api.listComments(principal(actorId), postId, badLimit)
        } catch (_: InvalidCommentRequest) {
            rejectedLimit = true
        }
        assertTrue(rejectedLimit)

        val duplicateCursor = MockHttpServletRequest().apply { setParameter("cursor", "a", "b") }
        var rejectedDuplicate = false
        try {
            api.myComments(principal(actorId), duplicateCursor)
        } catch (_: InvalidCommentRequest) {
            rejectedDuplicate = true
        }
        assertTrue(rejectedDuplicate)
    }

    @Test
    fun `비즈니스 예외는 지정된 HTTP 상태와 문제 코드로 변환한다`() {
        val api = PostCommentHttpApi(stubComments(), fakeProfiles)
        assertEquals(
            404 to "NOT_FOUND",
            api.businessError(CommentMissing()).let { it.statusCode.value() to it.body?.code },
        )
        assertEquals(
            403 to "FORBIDDEN",
            api.businessError(CommentAuthorRequired()).let { it.statusCode.value() to it.body?.code },
        )
        assertEquals(
            400 to "INVALID_REQUEST",
            api.businessError(InvalidCommentRequest()).let { it.statusCode.value() to it.body?.code },
        )
        assertEquals(
            400 to "INVALID_CURSOR",
            api.businessError(CommentCursorInvalid()).let { it.statusCode.value() to it.body?.code },
        )
    }

    private fun principal(id: UUID): OAuth2AuthenticatedPrincipal =
        DefaultOAuth2AuthenticatedPrincipal(id.toString(), mapOf("sub" to id.toString()), emptyList())

    private fun stubComments(): PostComments =
        object : PostComments {
            override fun list(
                actor: MemberId,
                postId: UUID,
                cursor: String?,
                limit: Int?,
            ): CursorPage<PostComment> = CursorPage(emptyList(), null)

            override fun write(
                actor: MemberId,
                postId: UUID,
                body: String,
            ): PostComment =
                PostComment(
                    id = 45L,
                    postId = postId,
                    author = actor,
                    body = body,
                    createdAt = createdAt,
                    mine = true,
                    deleted = false,
                )

            override fun edit(
                actor: MemberId,
                postId: UUID,
                commentId: Long,
                body: String,
            ): PostComment = write(actor, postId, body).copy(id = commentId)

            override fun delete(
                actor: MemberId,
                postId: UUID,
                commentId: Long,
            ) = Unit

            override fun mine(
                actor: MemberId,
                cursor: String?,
                limit: Int?,
            ): CursorPage<PostComment> = CursorPage(emptyList(), null)
        }
}
