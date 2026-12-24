// 인증된 회원의 파티 나가기와 해산 HTTP 경로를 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.party.OwnerActionRequired
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMembership
import com.roomaround.party.PartyMissing
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PartyMembershipHttpApi(
    private val membership: PartyMembership,
) {
    @Operation(operationId = "leaveParty", summary = "파티 나가기")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/parties/{partyId}/members/me")
    fun leave(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
    ) {
        membership.leave(PartyId(partyId), actor(principal))
    }

    @Operation(operationId = "disbandParty", summary = "파티 해산")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/parties/{partyId}")
    fun disband(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
    ) {
        membership.disband(PartyId(partyId), actor(principal))
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        OwnerActionRequired::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is OwnerActionRequired -> HttpStatus.CONFLICT to "OWNER_ACTION_REQUIRED"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
