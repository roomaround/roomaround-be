// 방장의 예약 안내문 초안 추출 HTTP 요청을 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.party.BookingPreviews
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyId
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
@SecurityRequirement(name = "serviceToken")
internal class BookingPreviewHttpApi(
    private val previews: BookingPreviews,
) {
    @Operation(
        operationId = "parseBooking",
        summary = "예약 안내문에서 초안 추출",
        description = "방장만 가능합니다. 입력 문자열에서 지점, 한국 시각과 인원을 추출합니다. 누락값은 수기로 채우며 이 요청으로 예약되지 않습니다.",
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/booking/preview", consumes = ["application/json"])
    fun preview(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: BookingTextBody,
    ): BookingDraftBody = previews.preview(PartyId(partyId), actor(principal), body.text).response()

    @ExceptionHandler(PartyMissing::class, OwnerRequired::class)
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
