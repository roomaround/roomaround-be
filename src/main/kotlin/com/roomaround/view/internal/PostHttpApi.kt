// 게시판 조회, 일반 글·모집글 작성·수정·마감과 공통 삭제 HTTP 요청을 커뮤니티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeViewer
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.InvalidRecruitmentCapacity
import com.roomaround.community.InvalidRecruitmentSchedule
import com.roomaround.community.PostArticle
import com.roomaround.community.PostAuthorRequired
import com.roomaround.community.PostCategory
import com.roomaround.community.PostCursorInvalid
import com.roomaround.community.PostMissing
import com.roomaround.community.PostQuery
import com.roomaround.community.PostStateConflict
import com.roomaround.community.Posts
import com.roomaround.member.MemberId
import com.roomaround.member.Members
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

@RestController
@RequestMapping("/api/v1/posts", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PostHttpApi(
    private val posts: Posts,
    private val profiles: PublicMemberProfiles,
    private val discovery: ThemeDiscovery,
    private val members: Members,
) {
    @Operation(
        operationId = "listPosts",
        summary = "게시판, 내 글과 모집 탐색",
        parameters = [
            Parameter(
                name = "mine",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "boolean", defaultValue = "false"),
            ),
            Parameter(
                name = "category",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "string", allowableValues = ["GENERAL", "RECRUITMENT", "REVIEW"]),
            ),
            Parameter(
                name = "openOnly",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "boolean"),
            ),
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
    @GetMapping
    fun listPosts(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): PostCardPageResponse {
        val actor = actor(principal)
        val mine = request.single("mine")?.let(::parseBoolean) ?: false
        val category = request.single("category")?.let(::parseCategory)
        val openOnly = request.single("openOnly")?.let(::parseBoolean) ?: false
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = posts.list(actor, PostQuery(mine, category, openOnly), cursor, limit)
        val authors = profiles.findAll(page.items.map { it.author }.toSet())
        val themeIds = page.items.mapNotNull { it.recruitment?.themeId }.toSet()
        val themes = loadThemes(actor, themeIds)
        val items = page.items.map { it.toResponse(checkNotNull(authors[it.author]), themes) }
        return PostCardPageResponse(items, page.nextCursor)
    }

    @Operation(operationId = "publishPost", summary = "일반글 또는 모집글 작성")
    @ApiResponse(responseCode = "201", description = "생성 완료", useReturnTypeSchema = true)
    @PostMapping(consumes = ["application/json"])
    fun publishPost(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: PostInputBody,
    ): ResponseEntity<PostDetailResponse> {
        val actor = actor(principal)
        val article = posts.publish(actor, body.toInput())
        val response = toDetail(actor, article)
        return ResponseEntity.created(URI.create("/api/v1/posts/${article.summary.id}")).body(response)
    }

    @Operation(operationId = "getPost", summary = "게시글과 모집 상태")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/{postId}")
    fun getPost(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
    ): PostDetailResponse {
        val actor = actor(principal)
        return toDetail(actor, posts.get(actor, postId))
    }

    @Operation(operationId = "editPost", summary = "일반글 또는 모집글 수정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/{postId}", consumes = ["application/json"])
    fun editPost(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
        @RequestBody body: PostEditBody,
    ): PostDetailResponse {
        val actor = actor(principal)
        return toDetail(actor, posts.edit(actor, postId, body.toInput()))
    }

    @Operation(operationId = "deletePost", summary = "내 일반 글, 모집글 또는 후기 삭제")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/{postId}")
    fun deletePost(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
    ) {
        posts.delete(actor(principal), postId)
    }

    @Operation(operationId = "closeRecruitment", summary = "모집 마감")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PutMapping("/{postId}/closure")
    fun closeRecruitment(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable postId: UUID,
    ) {
        posts.closeRecruitment(actor(principal), postId)
    }

    @ExceptionHandler(
        PostMissing::class,
        PostAuthorRequired::class,
        PostStateConflict::class,
        InvalidRecruitmentSchedule::class,
        InvalidRecruitmentCapacity::class,
        InvalidPostRequest::class,
        PostCursorInvalid::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PostMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is PostAuthorRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is PostStateConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                is InvalidRecruitmentSchedule -> HttpStatus.BAD_REQUEST to "INVALID_SCHEDULE"
                is InvalidRecruitmentCapacity -> HttpStatus.BAD_REQUEST to "INVALID_CAPACITY"
                is InvalidPostRequest -> HttpStatus.BAD_REQUEST to "INVALID_REQUEST"
                is PostCursorInvalid -> HttpStatus.BAD_REQUEST to "INVALID_CURSOR"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun toDetail(
        actor: MemberId,
        article: PostArticle,
    ): PostDetailResponse {
        val author = checkNotNull(profiles.findAll(setOf(article.summary.author))[article.summary.author])
        val themeIds = setOfNotNull(article.summary.recruitment?.themeId)
        val themes = loadThemes(actor, themeIds)
        return article.toResponse(actor.value, author, themes)
    }

    private fun loadThemes(
        actor: MemberId,
        themeIds: Set<ThemeId>,
    ): Map<ThemeId, ThemeCard> {
        if (themeIds.isEmpty()) return emptyMap()
        val viewer = ThemeViewer(actor.value, members.bookmarks(actor))
        return themeIds.mapNotNull { id -> discovery.detail(id, viewer)?.card?.let { id to it } }.toMap()
    }
}

private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
    MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

private fun HttpServletRequest.single(name: String): String? {
    val values = getParameterValues(name) ?: return null
    require(values.size <= 1)
    return values.singleOrNull()
}

private fun parseBoolean(raw: String): Boolean = raw.toBooleanStrictOrNull() ?: throw InvalidPostRequest()

private fun parseCategory(raw: String): PostCategory =
    PostCategory.entries.singleOrNull { it.name == raw }
        ?: throw InvalidPostRequest()
