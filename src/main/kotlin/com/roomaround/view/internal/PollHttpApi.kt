// 비밀 투표 시작과 표 제출, 일정 재설정 HTTP 경로를 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.AlreadyVoted
import com.roomaround.party.ElectorRequired
import com.roomaround.party.InvalidCandidate
import com.roomaround.party.InvalidSchedule
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PollClosed
import com.roomaround.party.PollOperations
import com.roomaround.party.StaleRound
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.ExceptionHandler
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
internal class PollHttpApi(
    private val polls: PollOperations,
    private val presenter: RoundPresenter,
    private val screens: PartyScreens,
    profiles: PublicMemberProfiles,
) {
    private val partyProfiles = PartyProfiles(profiles::findAll)

    @Operation(operationId = "startPoll", summary = "투표 시작")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/rounds/{roundId}/poll")
    fun startPoll(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable roundId: UUID,
    ): RoundBody {
        val actor = actor(principal)
        val detail = polls.start(PartyId(partyId), actor, roundId)
        return presenter.render(actor, detail.context, listOf(detail.round)).single()
    }

    @Operation(operationId = "castVote", summary = "한 표 제출")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/rounds/{roundId}/ballots", consumes = ["application/json"])
    fun castVote(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable roundId: UUID,
        @RequestBody body: ChooseThemeBody,
    ): RoundBody {
        val actor = actor(principal)
        val detail = polls.vote(PartyId(partyId), actor, roundId, ThemeId(body.themeId))
        return presenter.render(actor, detail.context, listOf(detail.round)).single()
    }

    @Operation(operationId = "reschedulePoll", summary = "투표 개시 전 일정 경과 또는 무효 투표 후 일정 재설정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PutMapping("/parties/{partyId}/reschedule", consumes = ["application/json"])
    @Transactional
    fun reschedulePoll(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: RescheduleBody,
    ): PartyDetailResponse {
        val actor = actor(principal)
        val id = PartyId(partyId)
        polls.reschedule(id, actor, body.roundId, body.expectedAt)
        return screens.detail(actor, id, partyProfiles).response()
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        ElectorRequired::class,
        InvalidCandidate::class,
        InvalidSchedule::class,
        AlreadyVoted::class,
        PollClosed::class,
        StaleRound::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired, is ElectorRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvalidCandidate -> HttpStatus.BAD_REQUEST to "INVALID_CANDIDATE"
                is InvalidSchedule -> HttpStatus.BAD_REQUEST to "INVALID_SCHEDULE"
                is AlreadyVoted -> HttpStatus.CONFLICT to "ALREADY_VOTED"
                is PollClosed -> HttpStatus.CONFLICT to "POLL_CLOSED"
                is StaleRound -> HttpStatus.CONFLICT to "STALE_ROUND"
                is PartyConflict -> HttpStatus.CONFLICT to "STATE_CONFLICT"
                else -> throw failure
            }
        val body = ApiProblem(status.value(), code)
        return ResponseEntity.status(status).headers(body.headers()).body(body)
    }

    private fun actor(principal: OAuth2AuthenticatedPrincipal?): MemberId =
        MemberId(UUID.fromString(principal?.name ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")))
}
