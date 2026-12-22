// 방장의 추천과 재추천, 참여자의 회차 이력 조회와 단일·동률 후보 확정 요청을 파티 도메인에 연결한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.InvalidCandidate
import com.roomaround.party.OwnerRequired
import com.roomaround.party.PartyConflict
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMissing
import com.roomaround.party.PartyRounds
import com.roomaround.party.RecommendationContext
import com.roomaround.party.RecommendationOutcome
import com.roomaround.party.StaleRound
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.boot.autoconfigure.condition.ConditionalOnExpression
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.PathVariable
import org.springframework.web.bind.annotation.PostMapping
import org.springframework.web.bind.annotation.RequestBody
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RequestParam
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@ConditionalOnExpression("\${roomaround.party.http-enabled:\${spring.flyway.enabled:true}}")
@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class RoundHttpApi(
    private val rounds: PartyRounds,
    private val presenter: RoundPresenter,
    private val cursors: CursorPages,
) {
    @Operation(operationId = "recommendThemes", summary = "추천과 재추천")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/rounds", consumes = ["application/json"])
    fun recommend(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestBody body: RoundRequestBody,
    ): RoundResponseBody {
        val actor = actor(principal)
        val outcome = rounds.recommend(PartyId(partyId), actor, body.requestId, body.previousRoundId, presenter::rank)
        return when (outcome) {
            is RecommendationOutcome.Created -> {
                RoundResponseBody(presenter.render(actor, outcome.context, listOf(outcome.round)).single(), null)
            }

            is RecommendationOutcome.Empty -> {
                RoundResponseBody(null, if (outcome.exhausted) RoundReason.EXHAUSTED else RoundReason.NO_MATCH)
            }
        }
    }

    @Operation(operationId = "roundHistory", summary = "이전 추천 회차")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/parties/{partyId}/rounds")
    fun history(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @RequestParam(required = false) cursor: String?,
        @Parameter(schema = Schema(minimum = "1", maximum = "50", defaultValue = "20"))
        @RequestParam(required = false) limit: Int?,
    ): RoundPageBody {
        val actor = actor(principal)
        val id = PartyId(partyId)
        val scope = CursorScope("rounds/$partyId", actor.value, emptyMap(), "revision-desc")
        var context: RecommendationContext? = null
        val page =
            cursors.page(
                CursorRequest(scope, cursor, limit),
                authorize = { rounds.verifyMember(id, actor) },
                fetch = { after, size ->
                    val fetched = rounds.history(id, actor, after?.id?.let(UUID::fromString), size)
                    context = fetched.context
                    fetched.rounds
                },
                position = { CursorPosition(emptyList(), it.roundId.toString()) },
            )
        val items =
            if (page.items.isEmpty()) {
                emptyList()
            } else {
                presenter.render(actor, checkNotNull(context), page.items)
            }
        return RoundPageBody(items, page.nextCursor)
    }

    @Operation(operationId = "roundDetail", summary = "후보와 투표 결과")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @GetMapping("/parties/{partyId}/rounds/{roundId}")
    fun detail(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable roundId: UUID,
    ): RoundBody {
        val actor = actor(principal)
        val detail = rounds.round(PartyId(partyId), actor, roundId)
        return presenter.render(actor, detail.context, listOf(detail.round)).single()
    }

    @Operation(operationId = "selectTheme", summary = "단독 후보 또는 동률 후보 확정")
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @PostMapping("/parties/{partyId}/rounds/{roundId}/selection", consumes = ["application/json"])
    fun select(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
        @PathVariable partyId: UUID,
        @PathVariable roundId: UUID,
        @RequestBody body: ChooseThemeBody,
    ): RoundBody {
        val actor = actor(principal)
        val detail = rounds.select(PartyId(partyId), actor, roundId, ThemeId(body.themeId))
        return presenter.render(actor, detail.context, listOf(detail.round)).single()
    }

    @ExceptionHandler(
        PartyMissing::class,
        OwnerRequired::class,
        InvalidCandidate::class,
        StaleRound::class,
        PartyConflict::class,
    )
    fun businessError(failure: Exception): ResponseEntity<ApiProblem> {
        val (status, code) =
            when (failure) {
                is PartyMissing -> HttpStatus.NOT_FOUND to "NOT_FOUND"
                is OwnerRequired -> HttpStatus.FORBIDDEN to "FORBIDDEN"
                is InvalidCandidate -> HttpStatus.BAD_REQUEST to "INVALID_CANDIDATE"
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
