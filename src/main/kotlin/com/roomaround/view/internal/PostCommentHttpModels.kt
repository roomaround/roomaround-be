// 게시글 댓글 요청·응답 JSON 모델과 엄격한 역직렬화 및 도메인 변환을 정의한다.
package com.roomaround.view.internal

import com.roomaround.community.PostComment
import com.roomaround.member.PublicMemberProfile
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@Schema(name = "CommentInput", requiredProperties = ["body"])
internal data class CommentInputBody(
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 500)
    val body: String,
)

@Schema(
    name = "Comment",
    requiredProperties = ["id", "postId", "author", "body", "createdAt", "mine", "deleted"],
)
internal data class CommentResponse(
    @field:Schema(pattern = "^[1-9][0-9]*$")
    val id: String,
    val postId: UUID,
    val author: PersonResponse?,
    @field:Schema(minLength = 1, maxLength = 500, types = ["string", "null"])
    val body: String?,
    val createdAt: Instant,
    val mine: Boolean,
    val deleted: Boolean,
)

@Schema(name = "CommentPage", requiredProperties = ["items", "nextCursor"])
internal data class CommentPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<CommentResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

internal fun PostComment.toResponse(authorProfile: PublicMemberProfile?): CommentResponse {
    val visibleBody = body
    if (deleted || authorProfile == null || visibleBody == null) {
        return hiddenCommentResponse()
    }
    return CommentResponse(
        id = id.toString(),
        postId = postId,
        author = PersonResponse(authorProfile.id, authorProfile.nickname, authorProfile.avatarUrl),
        body = visibleBody,
        createdAt = createdAt,
        mine = mine,
        deleted = false,
    )
}

private fun PostComment.hiddenCommentResponse(): CommentResponse =
    CommentResponse(
        id = id.toString(),
        postId = postId,
        author = null,
        body = null,
        createdAt = createdAt,
        mine = false,
        deleted = true,
    )
