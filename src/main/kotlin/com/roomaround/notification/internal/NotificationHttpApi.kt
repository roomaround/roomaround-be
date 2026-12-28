// 인증된 회원의 초대 및 투표 알림 조회, 미확인 수와 읽음 처리 HTTP 계약을 제공한다.
package com.roomaround.notification.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.member.MemberId
import com.roomaround.notification.Inbox
import com.roomaround.notification.NotificationCursorKey
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.time.Instant
import java.util.UUID

@RestController
@RequestMapping("/api/v1/notifications", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class NotificationHttpApi(
    private val inbox: Inbox,
    private val pages: CursorPages,
) {
    @Operation(
        operationId = "notifications",
        summary = "내 알림 목록",
        description = "초대는 invitationId, 투표 시작은 roundId로 최신 상태를 가져옵니다. 상대 시각은 앱에서 변환합니다.",
        parameters = [
            Parameter(
                name = "unreadOnly",
                `in` = ParameterIn.QUERY,
                description = "미확인만 조회",
                schema = Schema(type = "boolean"),
            ),
            Parameter(
                name = "cursor",
                `in` = ParameterIn.QUERY,
                description = "첫 요청에는 생략합니다. 같은 조건과 정렬을 유지하세요.",
                schema = Schema(type = "string", minLength = 1),
            ),
            Parameter(
                name = "limit",
                `in` = ParameterIn.QUERY,
                description = "한 페이지의 최대 개수입니다.",
                schema = Schema(type = "integer", minimum = "1", maximum = "50", defaultValue = "20"),
            ),
        ],
    )
    @GetMapping
    fun notifications(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): NotificationPageResponse {
        val actor = requireActor(principal)
        val unreadOnly = parseBoolean(request.single("unreadOnly"))
        val cursor = request.single("cursor")?.also { require(it.isNotEmpty()) }
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val scope =
            CursorScope(
                target = "notifications",
                viewer = actor.value,
                filters = mapOf("unreadOnly" to listOf(unreadOnly.toString())),
                sort = "createdAt:desc,id:desc",
            )
        val page =
            pages.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size -> inbox.listPage(actor, unreadOnly, after?.let(::parseKey), size) },
                position = { CursorPosition(listOf(it.createdAt.toString()), it.id.toString()) },
            )
        return NotificationPageResponse(page.items.map { it.toResponse() }, page.nextCursor)
    }

    @Operation(
        operationId = "unreadCount",
        summary = "읽지 않은 알림 수",
        description = "앱 배지 표시용입니다.",
    )
    @GetMapping("/unread-count")
    fun unreadCount(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
    ): UnreadCountResponse {
        val actor = requireActor(principal)
        return UnreadCountResponse(inbox.unreadCount(actor))
    }

    @Operation(
        operationId = "readNotification",
        summary = "알림 한 건 읽기",
        description = "본인 알림만 처리하고 최초 읽은 시각을 유지합니다.",
    )
    @PutMapping("/{notificationId}/read")
    fun readNotification(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable notificationId: String,
    ): ResponseEntity<Void> {
        val actor = requireActor(principal)
        val id =
            parseCanonicalUuid(notificationId)
                ?: throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST")
        if (!inbox.markRead(actor, id)) {
            throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
        }
        return ResponseEntity.noContent().build()
    }

    @Operation(
        operationId = "readAll",
        summary = "전체 읽음",
        description = "현재 회원의 미확인 알림만 처리합니다.",
    )
    @PutMapping("/read-all")
    fun readAll(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
    ): ResponseEntity<Void> {
        val actor = requireActor(principal)
        inbox.readAll(actor)
        return ResponseEntity.noContent().build()
    }

    private fun requireActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        principal?.name?.let { MemberId(UUID.fromString(it)) }
            ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")

    private fun parseBoolean(raw: String?): Boolean =
        when (raw) {
            null, "false" -> false
            "true" -> true
            else -> throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST")
        }

    private fun parseKey(position: CursorPosition): NotificationCursorKey {
        val rawTime = position.values.singleOrNull() ?: throw invalidCursor()
        val createdAt = runCatching { Instant.parse(rawTime) }.getOrNull()
        val id = parseCanonicalUuid(position.id)
        if (createdAt == null || id == null) throw invalidCursor()
        return NotificationCursorKey(createdAt, id)
    }

    private fun parseCanonicalUuid(raw: String): UUID? =
        runCatching { UUID.fromString(raw) }
            .getOrNull()
            ?.takeIf { it.toString().equals(raw, ignoreCase = true) }

    private fun invalidCursor() = ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")

    private fun HttpServletRequest.single(name: String): String? {
        val values = getParameterValues(name) ?: return null
        require(values.size <= 1)
        return values.singleOrNull()
    }
}
