// 파티 초대 링크 발급, 게스트 미리보기 및 로그인 후 수락 확정 HTTP 경로를 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.InviteLinkExpired
import com.roomaround.party.InviteLinkMissing
import com.roomaround.party.InviteLinks
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyFull
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import io.swagger.v3.oas.annotations.security.SecurityRequirements
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
internal class InviteLinkHttpApi(
    private val inviteLinks: InviteLinks,
    private val screens: PartyScreens,
    profiles: PublicMemberProfiles,
) {
    private val partyProfiles = PartyProfiles(profiles::findAll)

    @Operation(operationId = "issueInviteLink", summary = "참여 링크 발급")
    @SecurityRequirement(name = "serviceToken")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/invite-links")
    fun issueInviteLink(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
    ): LinkResponse = inviteLinks.issue(PartyId(partyId), actor(principal)).toResponse()

    @Operation(operationId = "previewInvite", summary = "참여 전 링크 미리보기")
    @SecurityRequirements(SecurityRequirement(), SecurityRequirement(name = "serviceToken"))
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/invite-links/preview", consumes = ["application/json"])
    fun previewInvite(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: InviteCodeBody,
        request: HttpServletRequest,
    ): InvitePreviewResponse {
        val viewer = principal?.name?.let { MemberId(UUID.fromString(it)) }
        val clientKey = request.remoteAddr ?: "anonymous"
        return inviteLinks.preview(body.token, viewer, clientKey).toResponse()
    }

    @Operation(operationId = "joinWithLink", summary = "링크로 참여 확정")
    @SecurityRequirement(name = "serviceToken")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/invite-links/accept", consumes = ["application/json"])
    @Transactional
    fun joinWithLink(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: InviteCodeBody,
    ): PartyDetailResponse {
        val member = actor(principal)
        val partyId = inviteLinks.accept(body.token, member)
        return screens.detail(member, partyId, partyProfiles).response()
    }

    @ExceptionHandler(
        PartyMissing::class,
        InviteLinkMissing::class,
        InviteLinkExpired::class,
        PartyFull::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing, is InviteLinkMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is PartyFull -> HttpStatus.CONFLICT to "PARTY_FULL"
                is InviteLinkExpired -> HttpStatus.CONFLICT to "INVITE_EXPIRED"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
