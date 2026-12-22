// 인증된 회원의 파티 명령과 조회를 연결하고 공통 커서 및 오류 응답을 사용한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.CatalogFilterProvider
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.CandidateConfirmationRequired
import com.roomaround.party.InvalidCapacity
import com.roomaround.party.InvalidRegion
import com.roomaround.party.InvalidSchedule
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyFilters
import com.roomaround.party.PartyId
import com.roomaround.party.PartyManagement
import com.roomaround.party.PartyMissing
import com.roomaround.party.PartyStage
import com.roomaround.view.PartyCursorInvalid
import com.roomaround.view.PartyPosition
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import jakarta.validation.Valid
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.PutMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.net.URI
import java.time.Instant
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class PartyHttpApi(
    private val management: PartyManagement,
    private val screens: PartyScreens,
    profiles: PublicMemberProfiles,
    private val filters: CatalogFilterProvider,
    private val cursors: CursorPages,
) {
    private val partyProfiles = PartyProfiles(profiles::findAll)

    private fun currentFilters(): PartyFilters =
        filters.filters().let { PartyFilters(it.maxCapacity, it.regions.map { region -> region.code }.toSet()) }

    @Operation(operationId = "createParty", summary = "파티 만들기")
    @ApiResponse(responseCode = "201", description = "생성 완료", useReturnTypeSchema = true)
    @PostMapping("/parties", consumes = ["application/json"])
    @Transactional
    fun create(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestBody body: PartyInput,
    ): ResponseEntity<PartyDetailResponse> {
        val actor = actor(principal)
        val id = management.create(actor, body.requestId, body.conditions(), currentFilters())
        val response = screens.detail(actor, id, partyProfiles).response()
        return ResponseEntity.created(URI.create("/api/v1/parties/${id.value}")).body(response)
    }

    @Operation(operationId = "myParties", summary = "내 파티 목록")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/members/me/parties")
    fun mine(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @RequestParam(required = false) stage: PartyStage?,
        @RequestParam(required = false) cursor: String?,
        @Parameter(schema = Schema(minimum = "1", maximum = "50", defaultValue = "20"))
        @RequestParam(required = false) limit: Int?,
    ): PartyCardPage {
        val actor = actor(principal)
        val stageFilter = stage?.let { mapOf("stage" to listOf(it.name)) }.orEmpty()
        val scope = CursorScope("myParties", actor.value, stageFilter, SORT)
        val page =
            cursors.page(
                CursorRequest(scope, cursor, limit),
                authorize = {},
                fetch = { after, size ->
                    screens.mine(actor, partyProfiles, size, after?.partyPosition(), stage).items
                },
                position = { it.position.cursorPosition() },
            )
        return PartyCardPage(page.items.map { it.response() }, page.nextCursor)
    }

    @Operation(operationId = "getParty", summary = "파티 상세")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/parties/{partyId}")
    fun detail(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
    ): PartyDetailResponse = screens.detail(actor(principal), PartyId(partyId), partyProfiles).response()

    @Operation(operationId = "editParty", summary = "파티 조건과 일정 변경")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/parties/{partyId}", consumes = ["application/json"])
    @Transactional
    fun edit(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @Valid @RequestBody body: PartyEdit,
    ): PartyDetailResponse {
        val actor = actor(principal)
        val id = PartyId(partyId)
        management.edit(id, actor, body.conditions(), currentFilters(), body.confirmedRound())
        return screens.detail(actor, id, partyProfiles).response()
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        InvalidCapacity::class,
        InvalidSchedule::class,
        InvalidRegion::class,
        PartyConflict::class,
        CandidateConfirmationRequired::class,
        PartyCursorInvalid::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvalidCapacity -> HttpStatus.BAD_REQUEST to "INVALID_CAPACITY"
                is InvalidSchedule -> HttpStatus.BAD_REQUEST to "INVALID_SCHEDULE"
                is InvalidRegion -> HttpStatus.BAD_REQUEST to "INVALID_REGION"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                is CandidateConfirmationRequired -> HttpStatus.CONFLICT to "CONFIRM_INVALIDATION"
                is PartyCursorInvalid -> HttpStatus.BAD_REQUEST to "INVALID_CURSOR"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))

    private companion object {
        const val SORT = "action,expectedAt,createdAt-desc,id"
    }
}

private fun PartyPosition.cursorPosition() =
    CursorPosition(listOf(noAction.toString(), expectedAt?.toString(), createdAt.toString()), id.value.toString())

private const val POSITION_FIELDS = 3

private fun CursorPosition.partyPosition(): PartyPosition =
    try {
        require(values.size == POSITION_FIELDS)
        PartyPosition(
            requireNotNull(values[0]).toBooleanStrict(),
            values[1]?.let(Instant::parse),
            Instant.parse(requireNotNull(values[2])),
            PartyId(UUID.fromString(id)),
        )
    } catch (_: IllegalArgumentException) {
        throw PartyCursorInvalid()
    } catch (_: java.time.format.DateTimeParseException) {
        throw PartyCursorInvalid()
    }
