// 게시글과 테마 후기의 공개 조회, 댓글 작성과 신고 접수를 정의한다.
package com.roomaround.community

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import java.util.UUID

data class PostDraft(
    val requestId: UUID,
    val title: String,
    val body: String,
    val halfStars: Int? = null,
    val manualTheme: ThemeId? = null,
) {
    init {
        require(title.trim().let { it.codePointCount(0, it.length) in 1..MAX_TITLE })
        require(body.trim().let { it.codePointCount(0, it.length) in 1..MAX_BODY })
        require(halfStars == null || halfStars in 1..MAX_HALF_STARS)
    }

    private companion object {
        const val MAX_TITLE = 80
        const val MAX_BODY = 3000
        const val MAX_HALF_STARS = 10
    }
}

data class Post(
    val id: UUID,
    val author: MemberId,
    val title: String,
    val body: String,
    val party: PartyId?,
    val theme: ThemeId?,
    val halfStars: Int?,
)

sealed interface ReportTarget {
    data class Article(
        val postId: UUID,
    ) : ReportTarget

    data class User(
        val member: MemberId,
    ) : ReportTarget
}

interface Community {
    fun publish(
        actor: MemberId,
        draft: PostDraft,
        ref: BookingRef? = null,
    ): Post

    fun find(id: UUID): Post?

    fun reviews(theme: ThemeId): List<Post>

    fun averageStars(theme: ThemeId): Double?

    fun reviewed(
        actor: MemberId,
        party: PartyId,
    ): Boolean

    fun reviewedParties(
        actor: MemberId,
        parties: Set<PartyId>,
    ): Set<PartyId>

    fun comment(
        actor: MemberId,
        postId: UUID,
        body: String,
    )

    fun report(
        actor: MemberId,
        target: ReportTarget,
        reason: String,
    )
}
