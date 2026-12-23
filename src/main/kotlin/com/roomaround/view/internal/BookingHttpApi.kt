// 예약 확정, 버전별 수정·취소와 개인 종료 확인 HTTP 요청을 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.party.BookingHeadcountMismatch
import com.roomaround.party.BookingRef
import com.roomaround.party.BookingRequestReused
import com.roomaround.party.Bookings
import com.roomaround.party.InvalidBookingHeadcount
import com.roomaround.party.InvalidBookingVenue
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.StaleBooking
import com.roomaround.party.StaleRound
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
internal class BookingHttpApi(
    private val bookings: Bookings,
) {
    @Operation(operationId = "confirmBooking", summary = "예약 확정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/booking", consumes = ["application/json"])
    fun confirm(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: BookingInputBody,
    ): BookingResponse = bookings.confirm(PartyId(partyId), actor(principal), body.request()).bookingResponse()

    @Operation(operationId = "reviseBooking", summary = "시작 전 예약 수정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/parties/{partyId}/booking/{revision}", consumes = ["application/json"])
    fun revise(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable revision: UUID,
        @RequestBody body: BookingInputBody,
    ): BookingResponse = bookings.revise(PartyId(partyId), actor(principal), revision, body.request()).bookingResponse()

    @Operation(operationId = "cancelBooking", summary = "시작 전 예약 취소")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/parties/{partyId}/booking/{revision}")
    fun cancel(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable revision: UUID,
    ) {
        bookings.cancelBooking(PartyId(partyId), actor(principal), revision)
    }

    @Operation(operationId = "confirmCompletion", summary = "내 플레이 종료 확인")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @PutMapping("/parties/{partyId}/booking/{revision}/completion/me")
    fun confirmCompletion(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable revision: UUID,
    ) {
        bookings.confirmCompletion(BookingRef(PartyId(partyId), revision), actor(principal))
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        InvalidBookingVenue::class,
        InvalidBookingHeadcount::class,
        StaleRound::class,
        BookingHeadcountMismatch::class,
        BookingRequestReused::class,
        StaleBooking::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvalidBookingVenue -> HttpStatus.BAD_REQUEST to "INVALID_VENUE"
                is InvalidBookingHeadcount -> HttpStatus.BAD_REQUEST to "INVALID_HEADCOUNT"
                is StaleRound -> HttpStatus.CONFLICT to "STALE_ROUND"
                is BookingHeadcountMismatch -> HttpStatus.CONFLICT to "HEADCOUNT_MISMATCH"
                is BookingRequestReused -> HttpStatus.CONFLICT to "REQUEST_REUSED"
                is StaleBooking -> HttpStatus.CONFLICT to "STALE_BOOKING"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
