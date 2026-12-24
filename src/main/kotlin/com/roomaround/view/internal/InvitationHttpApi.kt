// 인증된 회원의 닉네임 초대 대상 검색, 지명 초대, 목록·상세 조회 및 응답 HTTP 경로를 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.AlreadyJoined
import com.roomaround.party.DirectInvitations
import com.roomaround.party.InvitationAccessDenied
import com.roomaround.party.InvitationAlreadyPending
import com.roomaround.party.InvitationCursorInvalid
import com.roomaround.party.InvitationExpired
import com.roomaround.party.InvitationMissing
import com.roomaround.party.InvitationRecipientRequired
import com.roomaround.party.InvitationView
import com.roomaround.party.InviteeMissing
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyFull
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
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
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class InvitationHttpApi(
    private val invitations: DirectInvitations,
    private val profiles: PublicMemberProfiles,
) {
    @Operation(operationId = "findInvitee", summary = "닉네임으로 초대 대상 확인")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/invitees/search", consumes = ["application/json"])
    fun findInvitee(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: NameInputBody,
    ): PersonResponse = invitations.findInvitee(PartyId(partyId), actor(principal), body.nickname).toPersonResponse()

    @Operation(operationId = "inviteMember", summary = "회원 지명 초대")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/invitations", consumes = ["application/json"])
    fun inviteMember(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: MemberTargetBody,
    ): InviteResponse = present(invitations.invite(PartyId(partyId), actor(principal), MemberId(body.memberId)))

    @Operation(
        operationId = "partyInvitations",
        summary = "발송한 초대 목록",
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
    @GetMapping("/parties/{partyId}/invitations")
    fun partyInvitations(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        request: HttpServletRequest,
    ): InvitePageResponse {
        val cursor = request.single("cursor")
        val limit = request.single("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = invitations.listForParty(PartyId(partyId), actor(principal), cursor, limit)
        val memberIds = page.items.flatMap { listOf(it.sender, it.recipient) }.toSet()
        val people = profiles.findAll(memberIds)
        return InvitePageResponse(page.items.map { it.toResponse(people) }, page.nextCursor)
    }

    @Operation(operationId = "invitation", summary = "초대 상태 조회")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/invitations/{invitationId}")
    fun invitation(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable invitationId: UUID,
    ): InviteResponse = present(invitations.get(invitationId, actor(principal)))

    @Operation(operationId = "replyInvitation", summary = "지명 초대 수락 또는 거절")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/invitations/{invitationId}/reply", consumes = ["application/json"])
    fun replyInvitation(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable invitationId: UUID,
        @RequestBody body: ReplyInputBody,
    ): InviteResponse = present(invitations.reply(invitationId, actor(principal), body.reply))

    @ExceptionHandler(
        PartyMissing::class,
        InvitationMissing::class,
        InviteeMissing::class,
        OwnerRequired::class,
        InvitationRecipientRequired::class,
        InvitationAccessDenied::class,
        InvitationAlreadyPending::class,
        PartyFull::class,
        AlreadyJoined::class,
        InvitationExpired::class,
        PartyConflict::class,
        InvitationCursorInvalid::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing, is InvitationMissing, is InviteeMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvitationRecipientRequired, is InvitationAccessDenied -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvitationAlreadyPending -> HttpStatus.CONFLICT to "INVITE_PENDING"
                is PartyFull -> HttpStatus.CONFLICT to "PARTY_FULL"
                is AlreadyJoined -> HttpStatus.CONFLICT to "ALREADY_JOINED"
                is InvitationExpired -> HttpStatus.CONFLICT to "INVITE_EXPIRED"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                is InvitationCursorInvalid -> HttpStatus.BAD_REQUEST to "INVALID_CURSOR"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun present(view: InvitationView): InviteResponse {
        val people = profiles.findAll(setOf(view.sender, view.recipient))
        return view.toResponse(people)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

    private fun HttpServletRequest.single(name: String): String? {
        val values = getParameterValues(name) ?: return null
        require(values.size <= 1)
        return values.singleOrNull()
    }
}
