// 게시글 댓글과 내 댓글의 조회, 작성, 수정 및 삭제 모듈 경계를 정의한다.
package com.roomaround.community

import com.roomaround.api.CursorPage
import com.roomaround.member.MemberId
import java.time.Instant
import java.util.UUID

data class PostComment(
    val id: Long,
    val postId: UUID,
    val author: MemberId?,
    val body: String?,
    val createdAt: Instant,
    val mine: Boolean,
    val deleted: Boolean,
)

class CommentMissing : NoSuchElementException()

class CommentAuthorRequired : RuntimeException()

class InvalidCommentRequest : IllegalArgumentException()

class CommentCursorInvalid : IllegalArgumentException()

interface PostComments {
    fun list(
        actor: MemberId,
        postId: UUID,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PostComment>

    fun write(
        actor: MemberId,
        postId: UUID,
        body: String,
    ): PostComment

    fun edit(
        actor: MemberId,
        postId: UUID,
        commentId: Long,
        body: String,
    ): PostComment

    fun delete(
        actor: MemberId,
        postId: UUID,
        commentId: Long,
    )

    fun mine(
        actor: MemberId,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PostComment>
}
