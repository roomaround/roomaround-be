// 인증된 회원의 마이페이지 공개 프로필과 활동 통계 요약을 한 번에 조회한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.PartySnapshots
import com.roomaround.party.PartyStage
import com.roomaround.play.PlayRecords
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(
    name = "MySummary",
    requiredProperties = ["profile", "plays", "escaped", "reviews", "bookmarks", "activeParties"],
)
internal data class MySummaryResponse(
    val profile: PersonResponse,
    @field:Schema(minimum = "0")
    val plays: Long,
    @field:Schema(minimum = "0")
    val escaped: Long,
    @field:Schema(minimum = "0")
    val reviews: Long,
    @field:Schema(minimum = "0")
    val bookmarks: Long,
    @field:Schema(minimum = "0")
    val activeParties: Long,
)

@RestController
@RequestMapping("/api/v1/members/me", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class MySummaryHttpApi(
    private val profiles: PublicMemberProfiles,
    private val members: Members,
    private val playRecords: PlayRecords,
    private val themeReviews: ThemeReviews,
    private val partySnapshots: PartySnapshots,
) {
    @Operation(
        operationId = "mySummary",
        summary = "마이페이지 요약",
        description = "직접 입력한 기록과 실패를 포함합니다. 개인 기록과 공개 후기는 별도로 집계합니다.",
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @GetMapping("/summary")
    fun mySummary(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
    ): MySummaryResponse {
        val actor =
            principal?.name?.let { MemberId(UUID.fromString(it)) }
                ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")
        val profile =
            profiles.findAll(setOf(actor))[actor]
                ?: throw ApiFailure(HttpStatus.FORBIDDEN.value(), "FORBIDDEN")
        val playSummary = playRecords.summary(actor)
        val reviews = themeReviews.myReviewCount(actor)
        val bookmarks = members.bookmarks(actor).size.toLong()
        val activeParties =
            partySnapshots
                .participating(actor)
                .count { it.status.stage != PartyStage.DISBANDED }
                .toLong()
        return MySummaryResponse(
            profile = PersonResponse(profile.id, profile.nickname, profile.avatarUrl),
            plays = playSummary.plays,
            escaped = playSummary.escaped,
            reviews = reviews,
            bookmarks = bookmarks,
            activeParties = activeParties,
        )
    }
}
