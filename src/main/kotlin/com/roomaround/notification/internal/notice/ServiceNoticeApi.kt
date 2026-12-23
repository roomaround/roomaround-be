// 게스트와 회원이 공개된 서비스 공지 목록과 상세 본문을 조회하는 HTTP 계약을 제공한다.
package com.roomaround.notification.internal.notice

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Content
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import org.springframework.http.HttpStatus
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

@ApiResponse(
    responseCode = "500",
    description = "INTERNAL_ERROR",
    content = [
        Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
    ],
)
@SecurityRequirements
@RestController
@RequestMapping("/api/v1/notices", produces = ["application/json"])
internal class ServiceNoticeApi(
    private val settings: ServiceNoticeSettings,
    private val pages: CursorPages,
) {
    @Operation(
        operationId = "serviceNotices",
        summary = "서비스 공지 목록",
        description = "최근 공지부터 표시합니다. 개인 알림과 구분합니다.\n\n서비스 접근 토큰 불필요.",
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST, INVALID_CURSOR",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @GetMapping
    fun serviceNotices(
        @Parameter(schema = Schema(type = "string", minLength = 1))
        @RequestParam(required = false)
        cursor: String?,
        @Parameter(schema = Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"))
        @RequestParam(required = false)
        limit: Int?,
    ): ServiceNoticeCardPage {
        val page =
            pages.page(
                CursorRequest(NOTICE_SCOPE, cursor, limit),
                authorize = {},
                fetch = { after, size -> settings.publishedAfter(after?.let(::parseKey), size) },
                position = { CursorPosition(listOf(it.publishedAt.toString()), it.id.toString()) },
            )
        return ServiceNoticeCardPage(page.items.map { it.card() }, page.nextCursor)
    }

    @Operation(
        operationId = "noticeDetail",
        summary = "공지 본문",
        description = "앱에서 선택한 공지 한 건입니다.\n\n서비스 접근 토큰 불필요.",
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @ApiResponse(
        responseCode = "400",
        description = "INVALID_REQUEST",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @ApiResponse(
        responseCode = "404",
        description = "NOT_FOUND",
        content = [
            Content(mediaType = "application/problem+json", schema = Schema(implementation = ApiProblem::class)),
        ],
    )
    @GetMapping("/{noticeId}")
    fun noticeDetail(
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable
        noticeId: String,
    ): ServiceNoticeDetail {
        val id = UUID.fromString(noticeId)
        require(id.toString().equals(noticeId, ignoreCase = true))
        val notice = settings.findPublished(id) ?: throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
        return ServiceNoticeDetail(notice.card(), notice.body)
    }

    private fun parseKey(position: CursorPosition): NoticeSortKey {
        val rawTime = position.values.singleOrNull() ?: throw invalidCursor()
        val publishedAt = runCatching { Instant.parse(rawTime) }.getOrNull()
        val id = parseCanonicalUuid(position.id)
        if (publishedAt == null || id == null) throw invalidCursor()
        return NoticeSortKey(publishedAt, id)
    }

    private fun parseCanonicalUuid(raw: String): UUID? =
        runCatching { UUID.fromString(raw) }
            .getOrNull()
            ?.takeIf { it.toString().equals(raw, ignoreCase = true) }

    private fun invalidCursor() = ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")

    private fun ServiceNoticePublication.card() = ServiceNoticeCard(id, title, publishedAt)

    private companion object {
        val NOTICE_SCOPE =
            CursorScope(
                target = "service-notices",
                viewer = null,
                filters = emptyMap(),
                sort = "publishedAt:desc,id:desc",
            )
    }
}

@Schema(name = "NoticeCard", requiredProperties = ["id", "title", "publishedAt"])
internal data class ServiceNoticeCard(
    val id: UUID,
    val title: String,
    val publishedAt: Instant,
)

@Schema(name = "Notice", requiredProperties = ["notice", "body"])
internal data class ServiceNoticeDetail(
    val notice: ServiceNoticeCard,
    val body: String,
)

@Schema(name = "NoticeCardPage", requiredProperties = ["items", "nextCursor"])
internal data class ServiceNoticeCardPage(
    val items: List<ServiceNoticeCard>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)
