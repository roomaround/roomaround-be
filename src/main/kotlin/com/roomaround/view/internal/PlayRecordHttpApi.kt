// 파티 연동 및 직접 입력 비공개 플레이 기록의 생성, 조회, 수정과 삭제 HTTP 경로를 제공한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.member.MemberId
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.StaleBooking
import com.roomaround.play.FuturePlayTime
import com.roomaround.play.InvalidPerformance
import com.roomaround.play.PlayRecordAlreadyExists
import com.roomaround.play.PlayRecordConflict
import com.roomaround.play.PlayRecordManagement
import com.roomaround.play.PlayRecordMissing
import com.roomaround.play.PlayRecordNotFinished
import com.roomaround.play.PossibleDuplicateRecord
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.enums.ParameterIn
import io.swagger.v3.oas.annotations.headers.Header
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.servlet.http.HttpServletRequest
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.CacheControl
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.DeleteMapping
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PatchMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.ResponseStatus
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PlayRecordHttpApi(
    private val records: PlayRecordManagement,
) {
    @Operation(operationId = "writePartyRecord", summary = "파티 플레이 기록 저장")
    @ApiResponse(
        responseCode = "201",
        description = "생성 완료",
        useReturnTypeSchema = true,
        headers = [
            Header(
                name = "Location",
                description = "생성된 리소스 경로",
                schema = Schema(type = "string"),
            ),
        ],
    )
    @PostMapping("/parties/{partyId}/booking/{revision}/records", consumes = ["application/json"])
    fun writePartyRecord(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable revision: UUID,
        @RequestBody body: RecordInputBody,
    ): ResponseEntity<PlayRecordResponse> {
        val saved =
            records.recordParty(
                actor = requireRecordActor(principal),
                ref = BookingRef(PartyId(partyId), revision),
                requestId = body.requestId,
                performance = body.performance.toPerformance(),
            )
        return createdRecordResponse(saved.toResponse())
    }

    @Operation(operationId = "recordManual", summary = "내 기록 직접 등록")
    @ApiResponse(
        responseCode = "201",
        description = "생성 완료",
        useReturnTypeSchema = true,
        headers = [
            Header(
                name = "Location",
                description = "생성된 리소스 경로",
                schema = Schema(type = "string"),
            ),
        ],
    )
    @PostMapping("/members/me/records", consumes = ["application/json"])
    fun recordManual(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: ManualRecordInputBody,
    ): ResponseEntity<PlayRecordResponse> {
        val saved = records.recordManual(requireRecordActor(principal), body.toCommand())
        return createdRecordResponse(saved.toResponse())
    }

    @Operation(
        operationId = "myRecords",
        summary = "내 플레이 기록 목록",
        parameters = [
            Parameter(
                name = "escaped",
                `in` = ParameterIn.QUERY,
                description = "성공 또는 실패. 생략하면 전체입니다.",
                schema = Schema(type = "boolean"),
            ),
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
    @GetMapping("/members/me/records")
    fun myRecords(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        request: HttpServletRequest,
    ): ResponseEntity<PlayRecordPageResponse> {
        val escaped = request.singleQueryParam("escaped")?.let(::parseStrictBoolean)
        val cursor = request.singleQueryParam("cursor")
        val limit = request.singleQueryParam("limit")?.let { requireNotNull(it.toIntOrNull()) }
        val page = records.page(requireRecordActor(principal), escaped, cursor, limit).toPlayRecordPage()
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(page)
    }

    @Operation(operationId = "getRecord", summary = "내 플레이 기록 상세")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/members/me/records/{recordId}")
    fun getRecord(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable recordId: UUID,
    ): ResponseEntity<PlayRecordResponse> {
        val record = records.get(requireRecordActor(principal), recordId).toResponse()
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(record)
    }

    @Operation(operationId = "editRecord", summary = "내 기록 수정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PatchMapping("/members/me/records/{recordId}", consumes = ["application/json"])
    fun editRecord(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable recordId: UUID,
        @RequestBody body: RecordEditBody,
    ): PlayRecordResponse = records.edit(requireRecordActor(principal), recordId, body.toCommand()).toResponse()

    @Operation(operationId = "deleteRecord", summary = "내 기록 삭제")
    @ApiResponse(responseCode = "204", description = "완료, 본문 없음")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @DeleteMapping("/members/me/records/{recordId}")
    fun deleteRecord(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable recordId: UUID,
    ) {
        records.delete(requireRecordActor(principal), recordId)
    }

    @ExceptionHandler(
        InvalidPerformance::class,
        FuturePlayTime::class,
        PartyMissing::class,
        PlayRecordMissing::class,
        StaleBooking::class,
        PlayRecordNotFinished::class,
        PlayRecordAlreadyExists::class,
        PossibleDuplicateRecord::class,
        PlayRecordConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is InvalidPerformance -> HttpStatus.BAD_REQUEST to "INVALID_PERFORMANCE"
                is FuturePlayTime -> HttpStatus.BAD_REQUEST to "FUTURE_PLAY"
                is PartyMissing, is PlayRecordMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is StaleBooking -> HttpStatus.CONFLICT to "STALE_BOOKING"
                is PlayRecordNotFinished -> HttpStatus.CONFLICT to "NOT_FINISHED"
                is PlayRecordAlreadyExists -> HttpStatus.CONFLICT to "RECORD_EXISTS"
                is PossibleDuplicateRecord -> HttpStatus.CONFLICT to "POSSIBLE_DUPLICATE"
                is PlayRecordConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }
}

private fun createdRecordResponse(body: PlayRecordResponse): ResponseEntity<PlayRecordResponse> =
    ResponseEntity
        .created(URI.create("/api/v1/members/me/records/${body.id}"))
        .cacheControl(CacheControl.noStore())
        .body(body)

private fun requireRecordActor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
    MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

private fun HttpServletRequest.singleQueryParam(name: String): String? {
    val values = getParameterValues(name) ?: return null
    require(values.size <= 1)
    return values.singleOrNull()
}

private fun parseStrictBoolean(raw: String): Boolean =
    when (raw) {
        "true" -> true
        "false" -> false
        else -> throw IllegalArgumentException("invalid boolean")
    }
