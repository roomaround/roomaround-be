// 인증된 회원의 차단 등록, 해제와 내 차단 목록 조회 HTTP 경로를 회원 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.api.CursorPage
import com.roomaround.member.BlockedMemberMissing
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.SelfBlockNotAllowed
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.ArraySchema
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
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(name = "PersonPage", requiredProperties = ["items", "nextCursor"])
internal data class PersonPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<PersonResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

private fun CursorPage<PublicMemberProfile>.toPersonPage(): PersonPageResponse =
    PersonPageResponse(
        items = items.map { PersonResponse(it.id, it.nickname, it.avatarUrl) },
        nextCursor = nextCursor,
    )

@RestController
@RequestMapping("/api/v1/members/me/blocks", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class MemberBlockHttpApi(
    private val blocks: MemberBlocks,
) {
    @Operation(
        operationId = "blockedMembers",
        summary = "차단 목록",
        description = "내가 차단한 회원만 반환합니다.",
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
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping
    fun blockedMembers(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): PersonPageResponse {
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        return blocks.blockedMembers(actor(principal), cursor, limit).toPersonPage()
    }

    @Operation(
        operationId = "blockMember",
        summary = "회원 차단",
        description = "본인은 차단할 수 없습니다. 상대방에게 알림을 보내지 않습니다.",
    )
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PutMapping("/{memberId}")
    fun blockMember(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable memberId: UUID,
    ) {
        blocks.block(actor(principal), MemberId(memberId))
    }

    @Operation(
        operationId = "unblockMember",
        summary = "차단 해제",
        description = "이미 해제했거나 대상 회원이 없거나 탈퇴한 경우에도 204로 성공합니다.",
    )
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/{memberId}")
    fun unblockMember(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable memberId: UUID,
    ) {
        blocks.unblock(actor(principal), MemberId(memberId))
    }

    @ExceptionHandler(SelfBlockNotAllowed::class, BlockedMemberMissing::class)
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is SelfBlockNotAllowed -> HttpStatus.BAD_REQUEST to "SELF_BLOCK"
                is BlockedMemberMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

    private fun HttpServletRequest.single(name: String): String? {
        val values = getParameterValues(name) ?: return null
        require(values.size <= 1)
        return values.singleOrNull()
    }
}
