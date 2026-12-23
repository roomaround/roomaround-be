// 인증된 회원의 테마 찜 저장, 해제와 최근 저장 순 목록 HTTP 계약을 제공한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeViewer
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.view.DiscoveryPage
import com.roomaround.view.response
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
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/members/me/bookmarks", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class BookmarkHttpApi(
    private val members: Members,
    private val discovery: ThemeDiscovery,
) {
    @Operation(
        operationId = "bookmarks",
        summary = "찜한 테마",
        description = "최근 저장 순으로 표시합니다.",
        parameters = [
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
    fun bookmarks(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): DiscoveryPage {
        val actor = requireActor(principal)
        val cursor = request.single("cursor")?.also { require(it.isNotEmpty()) }
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = members.bookmarkPage(actor, cursor, limit)
        val viewer = ThemeViewer(actor.value, page.items.map { it.themeId }.toSet())
        val cards = page.items.mapNotNull { discovery.detail(it.themeId, viewer)?.card?.response() }
        return DiscoveryPage(cards, page.nextCursor)
    }

    @Operation(
        operationId = "addBookmark",
        summary = "테마 찜",
        description = "이미 저장한 경우에도 성공합니다.",
    )
    @PutMapping("/{themeId}")
    fun addBookmark(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable themeId: String,
    ): ResponseEntity<Void> {
        val actor = requireActor(principal)
        val id = parseThemeId(themeId)
        if (discovery.detail(id) == null) {
            throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
        }
        members.bookmark(actor, id, saved = true)
        return ResponseEntity.noContent().build()
    }

    @Operation(
        operationId = "removeBookmark",
        summary = "테마 찜 해제",
        description = "이미 해제했어도 성공합니다.",
    )
    @DeleteMapping("/{themeId}")
    fun removeBookmark(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable themeId: String,
    ): ResponseEntity<Void> {
        val actor = requireActor(principal)
        val id = parseThemeId(themeId)
        if (discovery.detail(id) == null && id !in members.bookmarks(actor)) {
            throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
        }
        members.bookmark(actor, id, saved = false)
        return ResponseEntity.noContent().build()
    }

    private fun requireActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        principal?.name?.let { MemberId(UUID.fromString(it)) }
            ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")

    private fun parseThemeId(raw: String): ThemeId {
        val id = UUID.fromString(raw)
        require(id.toString().equals(raw, ignoreCase = true))
        return ThemeId(id)
    }

    private fun HttpServletRequest.single(name: String): String? {
        val values = getParameterValues(name) ?: return null
        require(values.size <= 1)
        return values.singleOrNull()
    }
}
