// 공개 테마 후기 조회·직접 작성·수정과 내 후기 목록 HTTP 요청을 도메인 서비스에 연결한다.
package com.roomaround.community.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.ThemeId
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.PostAuthorRequired
import com.roomaround.community.PostMissing
import com.roomaround.community.PostStateConflict
import com.roomaround.community.ReviewAlreadyExists
import com.roomaround.community.ReviewEntry
import com.roomaround.community.ReviewNotFinished
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.StaleBooking
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.util.UUID

@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
internal class ReviewHttpApi(
    private val publicReviews: PublicThemeReviews,
    private val themeReviews: ThemeReviews,
    private val profiles: PublicMemberProfiles,
) {
    @Operation(
        operationId = "themeReviews",
        summary = "테마별 후기 미리보기",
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
    @GetMapping("/themes/{themeId}/reviews")
    fun themeReviews(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable themeId: String,
        request: HttpServletRequest,
    ): ReviewCardPageResponse {
        val id = parseCanonicalUuid(themeId)
        val viewer = optionalViewer(principal)?.value
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = publicReviews.page(ThemeId(id), viewer, cursor, limit)
        return ReviewCardPageResponse(page.items.map { it.toCardResponse() }, page.nextCursor)
    }

    @Operation(operationId = "writeManualReview", summary = "테마 후기 직접 작성")
    @ApiResponse(responseCode = "201", description = "생성 완료", useReturnTypeSchema = true)
    @PostMapping("/themes/{themeId}/reviews", consumes = ["application/json"])
    fun writeManualReview(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable themeId: String,
        @RequestBody body: ReviewInputBody,
    ): ResponseEntity<ReviewDetailResponse> {
        val actor = requiredActor(principal)
        val id = parseCanonicalUuid(themeId)
        val saved = themeReviews.writeManual(actor, ThemeId(id), body.toInput())
        return ResponseEntity
            .created(URI.create("/api/v1/reviews/${saved.postId}"))
            .body(saved.toResponse(actor.value))
    }

    @Operation(operationId = "writePartyReview", summary = "파티 후기 작성")
    @ApiResponse(responseCode = "201", description = "생성 완료", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/booking/{revision}/reviews", consumes = ["application/json"])
    fun writePartyReview(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable partyId: String,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable revision: String,
        @RequestBody body: ReviewInputBody,
    ): ResponseEntity<ReviewDetailResponse> {
        val actor = requiredActor(principal)
        val parsedPartyId = PartyId(parseCanonicalUuid(partyId))
        val parsedRevision = parseCanonicalUuid(revision)
        val saved = themeReviews.writeParty(actor, BookingRef(parsedPartyId, parsedRevision), body.toInput())
        return ResponseEntity
            .created(URI.create("/api/v1/reviews/${saved.postId}"))
            .body(saved.toResponse(actor.value))
    }

    @Operation(operationId = "review", summary = "후기 상세")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/reviews/{postId}")
    fun review(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable postId: String,
    ): ReviewDetailResponse {
        val viewer = optionalViewer(principal)
        val id = parseCanonicalUuid(postId)
        val entry = themeReviews.get(viewer, id)
        return entry.toResponse(viewer?.value)
    }

    @Operation(operationId = "reviewFrame", summary = "후기 공유 이미지용 정보")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/reviews/{postId}/frame")
    fun reviewFrame(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable postId: String,
    ): ReviewFrameResponse {
        val actor = requiredActor(principal)
        val id = parseCanonicalUuid(postId)
        return themeReviews.frame(actor, id).toResponse()
    }

    @Operation(operationId = "editReview", summary = "내 후기 수정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/reviews/{postId}", consumes = ["application/json"])
    fun editReview(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable postId: String,
        @RequestBody body: ReviewTextBody,
    ): ReviewDetailResponse {
        val actor = requiredActor(principal)
        val id = parseCanonicalUuid(postId)
        val updated = themeReviews.edit(actor, id, body.toInput())
        return updated.toResponse(actor.value)
    }

    @Operation(
        operationId = "myReviews",
        summary = "내 후기 목록",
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
    @GetMapping("/members/me/reviews")
    fun myReviews(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): ReviewCardPageResponse {
        val actor = requiredActor(principal)
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = themeReviews.myReviews(actor, cursor, limit)
        return ReviewCardPageResponse(page.items.map { it.toCardResponse() }, page.nextCursor)
    }

    @ExceptionHandler(
        PostMissing::class,
        PartyMissing::class,
        PostAuthorRequired::class,
        PostStateConflict::class,
        ReviewAlreadyExists::class,
        ReviewNotFinished::class,
        StaleBooking::class,
        InvalidPostRequest::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PostMissing, is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is PostAuthorRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is ReviewAlreadyExists -> HttpStatus.CONFLICT to "REVIEW_EXISTS"
                is ReviewNotFinished -> HttpStatus.CONFLICT to "NOT_FINISHED"
                is StaleBooking -> HttpStatus.CONFLICT to "STALE_BOOKING"
                is PostStateConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                is InvalidPostRequest -> HttpStatus.BAD_REQUEST to "INVALID_REQUEST"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun ReviewEntry.toResponse(viewerId: UUID?): ReviewDetailResponse {
        val authorProfile = checkNotNull(profiles.findAll(setOf(author))[author])
        return toDetailResponse(viewerId, authorProfile)
    }
}

private fun requiredActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
    optionalViewer(principal) ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")

private fun optionalViewer(principal: OAuth2AuthenticatedPrincipal?): MemberId? {
    val name = principal?.name ?: return null
    return MemberId(UUID.fromString(name))
}

private fun parseCanonicalUuid(raw: String): UUID {
    val parsed = UUID.fromString(raw)
    require(parsed.toString().equals(raw, ignoreCase = true))
    return parsed
}

private fun HttpServletRequest.single(name: String): String? {
    val values = getParameterValues(name) ?: return null
    require(values.size <= 1)
    return values.singleOrNull()
}
