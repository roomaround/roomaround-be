// 게스트와 인증 회원의 테마 탐색 요청을 공개 조회 서비스에 연결한다.
package com.roomaround.view

import com.roomaround.api.ApiFailure
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeSearch
import com.roomaround.catalog.ThemeViewer
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import jakarta.servlet.http.HttpServletRequest
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
internal class ThemeDiscoveryApi(
    private val discovery: ThemeDiscovery,
    private val members: Members,
) {
    @Operation(
        operationId = "catalogFilters",
        summary = "지역과 필터 목록",
        description = "검증된 인원 상한이 없으면 INTERNAL_ERROR를 반환합니다.",
    )
    @GetMapping("/catalog/filters")
    fun catalogFilters(): DiscoveryFilters = discovery.filters().response()

    @Operation(
        operationId = "themes",
        summary = "테마 검색과 필터",
        parameters = [
            Parameter(
                name = "q",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "string", minLength = 1, maxLength = 100),
            ),
            Parameter(
                name = "regions",
                `in` = ParameterIn.QUERY,
                array =
                    ArraySchema(
                        schema = Schema(type = "string", minLength = 1, maxLength = 64),
                        maxItems = 50,
                        uniqueItems = true,
                    ),
            ),
            Parameter(
                name = "genres",
                `in` = ParameterIn.QUERY,
                array =
                    ArraySchema(
                        schema = Schema(type = "string", minLength = 1, maxLength = 64),
                        maxItems = 50,
                        uniqueItems = true,
                    ),
            ),
            Parameter(
                name = "difficulties",
                `in` = ParameterIn.QUERY,
                array =
                    ArraySchema(
                        schema = Schema(type = "string", minLength = 1, maxLength = 64),
                        maxItems = 50,
                        uniqueItems = true,
                    ),
            ),
            Parameter(
                name = "fearMax",
                `in` = ParameterIn.QUERY,
                schema = Schema(allowableValues = ["낮음", "보통", "높음"]),
            ),
            Parameter(
                name = "players",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "integer", minimum = "1"),
            ),
            Parameter(
                name = "cursor",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "string", minLength = 1),
            ),
            Parameter(
                name = "limit",
                `in` = ParameterIn.QUERY,
                schema = Schema(type = "integer", minimum = "1", maximum = "50"),
            ),
        ],
    )
    @GetMapping("/themes")
    fun themes(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): DiscoveryPage {
        val query =
            ThemeSearch(
                request.single("q"),
                request.values("regions"),
                request.values("genres"),
                request.values("difficulties"),
                request.single("fearMax")?.let { value ->
                    requireNotNull(FearLevel.entries.singleOrNull { it.label == value })
                },
                request.single("players")?.let { requireNotNull(it.toIntOrNull()) },
            )
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = discovery.search(query, viewer(principal), cursor, limit)
        return DiscoveryPage(page.items.map { it.response() }, page.nextCursor)
    }

    private fun HttpServletRequest.values(name: String): List<String> = getParameterValues(name)?.toList().orEmpty()

    private fun HttpServletRequest.single(name: String): String? {
        val values = values(name)
        require(values.size <= 1)
        return values.singleOrNull()
    }

    @Operation(
        operationId = "themeDetail",
        summary = "테마와 지점 상세",
        description = "현재 후기 없는 상세를 조회합니다. 후기 작성일 또는 공개 작성자 확인이 불가능하면 INTERNAL_ERROR입니다.",
    )
    @GetMapping("/themes/{themeId}")
    fun themeDetail(
        @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @Parameter(schema = Schema(type = "string", format = "uuid"))
        @PathVariable themeId: String,
    ): DiscoveryDetail {
        val id = UUID.fromString(themeId)
        require(id.toString().equals(themeId, ignoreCase = true))
        return discovery.detail(ThemeId(id), viewer(principal))?.response()
            ?: throw ApiFailure(HttpStatus.NOT_FOUND.value(), "NOT_FOUND")
    }

    private fun viewer(principal: OAuth2AuthenticatedPrincipal?): ThemeViewer? =
        principal?.let {
            val id = MemberId(UUID.fromString(it.name))
            ThemeViewer(id.value, members.bookmarks(id))
        }
}
