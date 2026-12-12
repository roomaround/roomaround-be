// 게시글과 테마 후기의 공개 조회, 댓글 작성과 신고 접수를 정의한다.
package com.roomaround.community

import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.PartyId
import java.util.UUID

data class PostDraft(
    val requestId: UUID,
    val title: String,
    val body: String,
) {
    init {
        require(title.isNotBlank() && body.isNotBlank())
    }
}

data class Post(
    val id: UUID,
    val author: MemberId,
    val title: String,
    val body: String,
    val party: PartyId?,
    val theme: ThemeId?,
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
        party: PartyId? = null,
    ): Post

    fun find(id: UUID): Post?

    fun reviews(theme: ThemeId): List<Post>

    fun reviewed(
        actor: MemberId,
        party: PartyId,
    ): Boolean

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
