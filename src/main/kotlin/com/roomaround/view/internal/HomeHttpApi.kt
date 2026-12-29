// 홈 화면에서 개인별 파티 할 일, 상위 추천, 모집 중인 글과 미확인 알림 수를 한 번에 조회한다.
package com.roomaround.view.internal

import com.roomaround.api.ApiFailure
import com.roomaround.catalog.ThemeDiscovery
import com.roomaround.catalog.ThemeViewer
import com.roomaround.community.PostCategory
import com.roomaround.community.PostQuery
import com.roomaround.community.Posts
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.notification.Inbox
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import io.swagger.v3.oas.annotations.Operation
import io.swagger.v3.oas.annotations.Parameter
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import io.swagger.v3.oas.annotations.responses.ApiResponse
import io.swagger.v3.oas.annotations.security.SecurityRequirement
import org.springframework.http.HttpStatus
import org.springframework.security.core.annotation.AuthenticationPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional
import org.springframework.web.bind.annotation.GetMapping
import org.springframework.web.bind.annotation.RequestMapping
import org.springframework.web.bind.annotation.RestController
import java.util.UUID

@Schema(
    name = "Home",
    requiredProperties = ["parties", "recommendations", "recruitments", "unreadCount"],
)
internal data class HomeResponse(
    val parties: List<PartyPreviewResponse>,
    @field:ArraySchema(maxItems = HOME_RECOMMENDATION_LIMIT)
    val recommendations: List<ThemePickResponse>,
    val recruitments: List<PostCardResponse>,
    @field:Schema(minimum = "0")
    val unreadCount: Long,
)

private const val HOME_PARTY_LIMIT = 20
private const val HOME_RECOMMENDATION_LIMIT = 2
private const val HOME_RECRUITMENT_LIMIT = 10

@Service
internal class HomeRecruitments(
    private val posts: Posts,
    private val profiles: PublicMemberProfiles,
    private val discovery: ThemeDiscovery,
    private val members: Members,
) {
    fun list(actor: MemberId): List<PostCardResponse> {
        val page =
            posts.list(
                actor = actor,
                query = PostQuery(mine = false, category = PostCategory.RECRUITMENT, openOnly = true),
                cursor = null,
                limit = HOME_RECRUITMENT_LIMIT,
            )
        if (page.items.isEmpty()) return emptyList()
        val authors = profiles.findAll(page.items.map { it.author }.toSet())
        val themeIds = page.items.mapNotNull { it.recruitment?.themeId }.toSet()
        val themes =
            if (themeIds.isEmpty()) {
                emptyMap()
            } else {
                discovery.cards(themeIds, ThemeViewer(actor.value, members.bookmarks(actor)))
            }
        return page.items.map { it.toResponse(checkNotNull(authors[it.author]), themes) }
    }
}

@RestController
@RequestMapping("/api/v1", produces = ["application/json"])
@SecurityRequirement(name = "serviceToken")
internal class HomeHttpApi(
    private val partyScreens: PartyScreens,
    private val recommendations: PersonalRecommendations,
    private val recruitments: HomeRecruitments,
    private val inbox: Inbox,
    profiles: PublicMemberProfiles,
) {
    private val partyProfiles = PartyProfiles(profiles::findAll)

    @Operation(
        operationId = "home",
        summary = "홈 화면 요약",
        description =
            "내 행동이 필요한 파티와 가까운 일정을 우선합니다. 추천은 개인 추천 상위 최대 두 개입니다. " +
                "모집 중인 글과 읽지 않은 알림 수를 함께 표시합니다. " +
                "각 카드의 memberPreview와 voteProgress로 명단 미리보기와 투표 현황을 표시합니다. " +
                "상세를 파티별로 요청할 필요가 없습니다.",
    )
    @ApiResponse(responseCode = "200", description = "성공", useReturnTypeSchema = true)
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    @GetMapping("/home")
    fun home(
        @Parameter(hidden = true) @AuthenticationPrincipal principal: OAuth2AuthenticatedPrincipal?,
    ): HomeResponse {
        val actor =
            principal?.name?.let { MemberId(UUID.fromString(it)) }
                ?: throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "AUTH_REQUIRED")
        val parties = partyScreens.mine(actor, partyProfiles, limit = HOME_PARTY_LIMIT).items.map { it.response() }
        val picks = recommendations.page(actor, cursor = null, limit = HOME_RECOMMENDATION_LIMIT).items
        return HomeResponse(
            parties = parties,
            recommendations = picks,
            recruitments = recruitments.list(actor),
            unreadCount = inbox.unreadCount(actor),
        )
    }
}
