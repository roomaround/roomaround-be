// 인증된 회원의 방장 위임 요청, 조회, 응답 및 철회 HTTP 경로를 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.party.OwnerRequired
import com.roomaround.party.OwnershipTransfers
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.TransferRecipientRequired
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
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class OwnershipTransferHttpApi(
    private val transfers: OwnershipTransfers,
) {
    @Operation(operationId = "requestTransfer", summary = "방장 위임 요청")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/ownership-transfers", consumes = ["application/json"])
    fun request(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: MemberTargetBody,
    ): TransferResponse = transfers.request(PartyId(partyId), actor(principal), MemberId(body.memberId)).response()

    @Operation(operationId = "currentTransfer", summary = "위임 요청 확인")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/parties/{partyId}/ownership-transfers/current")
    fun current(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
    ): TransferResponse = transfers.current(PartyId(partyId), actor(principal)).response()

    @Operation(operationId = "answerTransfer", summary = "방장 위임 수락 또는 거절")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/parties/{partyId}/ownership-transfers/{transferId}/reply", consumes = ["application/json"])
    fun answer(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable transferId: UUID,
        @RequestBody body: ReplyInputBody,
    ): TransferResponse = transfers.answer(PartyId(partyId), actor(principal), transferId, body.reply).response()

    @Operation(operationId = "cancelTransfer", summary = "방장 위임 요청 철회")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/parties/{partyId}/ownership-transfers/{transferId}")
    fun cancel(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable transferId: UUID,
    ) {
        transfers.cancel(PartyId(partyId), actor(principal), transferId)
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        TransferRecipientRequired::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired, is TransferRecipientRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
