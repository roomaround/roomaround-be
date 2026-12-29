// 인증된 회원의 신고 접수 HTTP 요청을 커뮤니티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.community.InvalidReportRequest
import com.roomaround.community.ReportTargetMissing
import com.roomaround.community.Reports
import com.roomaround.member.MemberId
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@RestController
@RequestMapping("/api/v1/reports", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class ReportHttpApi(
    private val reports: Reports,
) {
    @Operation(
        operationId = "report",
        summary = "신고 접수",
        description = "게시글, 댓글, 회원, 파티를 신고합니다. 같은 대상의 중복 접수는 합치며 운영자 통지 결과는 응답에 노출하지 않습니다.",
    )
    @ApiResponse(responseCode = "202", description = "처리 접수", useReturnTypeSchema = true)
    @ResponseStatus(HttpStatus.ACCEPTED)
    @PostMapping(consumes = ["application/json"])
    fun report(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: ReportInputBody,
    ): ReceiptResponse = reports.submit(reportActor(principal), body.toSubmission()).toResponse()

    @ExceptionHandler(InvalidReportRequest::class, ReportTargetMissing::class)
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is InvalidReportRequest -> HttpStatus.BAD_REQUEST to "INVALID_REQUEST"
                is ReportTargetMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }
}

private fun reportActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
    MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
