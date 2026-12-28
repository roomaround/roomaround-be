// 게시글 댓글 목록·작성·수정·삭제와 내 댓글 목록 HTTP 요청을 커뮤니티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.community.CommentAuthorRequired
import com.roomaround.community.CommentCursorInvalid
import com.roomaround.community.CommentMissing
import com.roomaround.community.InvalidCommentRequest
import com.roomaround.community.PostComment
import com.roomaround.community.PostComments
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.util.UUID

private val COMMENT_ID_PATTERN = Regex("^[1-9][0-9]*$")

@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PostCommentHttpApi(
    private val comments: PostComments,
    private val profiles: PublicMemberProfiles,
) {
    @Operation(
        operationId = "listComments",
        summary = "댓글 목록",
        parameters = [
            Parameter(
                name = "cursor",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "string", minLength = 1),
            ),
            Parameter(
                name = "limit",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"),
            ),
        ],
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/posts/{postId}/comments")
    fun listComments(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
        request: HttpServletRequest,
    ): CommentPageResponse {
        val actor = commentActor(principal)
        val cursor = request.singleParam("cursor")
        val limit = request.singleParam("limit")?.let { it.toIntOrNull() ?: throw InvalidCommentRequest() }
        val page = comments.list(actor, postId, cursor, limit)
        val authorIds = page.items.mapNotNull { it.author }.toSet()
        val authors = if (authorIds.isEmpty()) emptyMap() else profiles.findAll(authorIds)
        return CommentPageResponse(
            items = page.items.map { it.toResponse(it.author?.let(authors::get)) },
            nextCursor = page.nextCursor,
        )
    }

    @Operation(operationId = "writeComment", summary = "댓글 작성")
    @ApiResponse(responseCode = "201", description = "생성 완료", useReturnTypeSchema = true)
    @PostMapping("/posts/{postId}/comments", consumes = ["application/json"])
    fun writeComment(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
        @RequestBody body: CommentInputBody,
    ): ResponseEntity<CommentResponse> {
        val actor = commentActor(principal)
        val saved = comments.write(actor, postId, body.body)
        val response = toSingleResponse(saved)
        return ResponseEntity
            .created(URI.create("/api/v1/posts/$postId/comments/${saved.id}"))
            .body(response)
    }

    @Operation(operationId = "editComment", summary = "내 댓글 수정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/posts/{postId}/comments/{commentId}", consumes = ["application/json"])
    fun editComment(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
        @Parameter(schema = Schema(type = "string", pattern = "^[1-9][0-9]*$"))
        @PathVariable commentId: String,
        @RequestBody body: CommentInputBody,
    ): CommentResponse {
        val actor = commentActor(principal)
        val updated = comments.edit(actor, postId, parseCommentId(commentId), body.body)
        return toSingleResponse(updated)
    }

    @Operation(operationId = "deleteComment", summary = "내 댓글 삭제")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/posts/{postId}/comments/{commentId}")
    fun deleteComment(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
        @Parameter(schema = Schema(type = "string", pattern = "^[1-9][0-9]*$"))
        @PathVariable commentId: String,
    ) {
        val actor = commentActor(principal)
        comments.delete(actor, postId, parseCommentId(commentId))
    }

    @Operation(
        operationId = "myComments",
        summary = "내 댓글 목록",
        parameters = [
            Parameter(
                name = "cursor",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "string", minLength = 1),
            ),
            Parameter(
                name = "limit",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"),
            ),
        ],
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/members/me/comments")
    fun myComments(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): CommentPageResponse {
        val actor = commentActor(principal)
        val cursor = request.singleParam("cursor")
        val limit = request.singleParam("limit")?.let { it.toIntOrNull() ?: throw InvalidCommentRequest() }
        val page = comments.mine(actor, cursor, limit)
        val authorIds = page.items.mapNotNull { it.author }.toSet()
        val authors = if (authorIds.isEmpty()) emptyMap() else profiles.findAll(authorIds)
        return CommentPageResponse(
            items = page.items.map { it.toResponse(it.author?.let(authors::get)) },
            nextCursor = page.nextCursor,
        )
    }

    @ExceptionHandler(
        CommentMissing::class,
        CommentAuthorRequired::class,
        InvalidCommentRequest::class,
        CommentCursorInvalid::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is CommentMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is CommentAuthorRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvalidCommentRequest -> HttpStatus.BAD_REQUEST to "INVALID_REQUEST"
                is CommentCursorInvalid -> HttpStatus.BAD_REQUEST to "INVALID_CURSOR"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun toSingleResponse(comment: PostComment): CommentResponse {
        val profile = comment.author?.let { profiles.findAll(setOf(it))[it] }
        return comment.toResponse(profile)
    }
}

private fun commentActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
    MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

private fun parseCommentId(raw: String): Long {
    if (!COMMENT_ID_PATTERN.matches(raw)) throw InvalidCommentRequest()
    return raw.toLongOrNull() ?: throw InvalidCommentRequest()
}

private fun HttpServletRequest.singleParam(name: String): String? {
    val values = getParameterValues(name) ?: return null
    if (values.size > 1) throw InvalidCommentRequest()
    return values.singleOrNull()
}
