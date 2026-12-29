// 인증된 회원의 탈퇴 사전 확인과 탈퇴 실행 HTTP 경로를 제공한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.member.WithdrawalForbidden
import com.roomaround.member.WithdrawalStateConflict
import com.roomaround.party.OwnerActionRequired
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import tools.jackson.databind.JsonNode
import java.util.UUID

@RestController
@RequestMapping("/api/v1/members/me", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class WithdrawalHttpApi(
    private val orchestrator: WithdrawalOrchestrator,
) {
    @Operation(operationId = "withdrawalPlan", summary = "회원 탈퇴 전 확인")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/withdrawal")
    fun withdrawalPlan(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
    ): WithdrawalPlanResponse {
        val owned = orchestrator.plan(actor(principal)).map { it.response() }
        return WithdrawalPlanResponse(ownedParties = owned, requiresAction = owned.isNotEmpty())
    }

    @Operation(operationId = "withdraw", summary = "회원 탈퇴")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PostMapping("/withdrawal", consumes = ["application/json"])
    fun withdraw(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody @Schema(implementation = WithdrawalRequestBody::class) body: JsonNode,
    ) {
        val requestId = parseWithdrawalRequest(body)
        orchestrator.withdraw(actor(principal), requestId)
    }

    @ExceptionHandler(
        OwnerActionRequired::class,
        WithdrawalStateConflict::class,
        WithdrawalForbidden::class,
        IllegalArgumentException::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is OwnerActionRequired -> HttpStatus.CONFLICT to "OWNER_ACTION_REQUIRED"
                is WithdrawalStateConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                is WithdrawalForbidden -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is IllegalArgumentException -> HttpStatus.BAD_REQUEST to "INVALID_REQUEST"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun parseWithdrawalRequest(body: JsonNode): UUID {
        require(body.isObject && body.size() == 2 && body.has("requestId") && body.has("confirmed"))
        val requestIdNode = body.path("requestId")
        val confirmedNode = body.path("confirmed")
        require(requestIdNode.isString && confirmedNode.isBoolean && confirmedNode.asBoolean())
        return UUID.fromString(requestIdNode.asString())
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
