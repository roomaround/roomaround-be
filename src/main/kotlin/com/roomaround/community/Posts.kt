// 게시판과 내 글 조회, 일반 글 및 모집 관리와 공통 삭제의 모듈 경계를 정의한다.
package com.roomaround.community

import com.roomaround.api.CursorPage
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.PartyId
import java.time.Instant
import java.util.UUID

enum class PostCategory {
    GENERAL,
    RECRUITMENT,
    REVIEW,
}

enum class RecruitmentStatus {
    OPEN,
    CLOSED,
    EXPIRED,
}

data class RecruitmentSpec(
    val themeId: ThemeId,
    val expectedAt: Instant,
    val additionalPlayers: Int,
    val partyId: PartyId? = null,
)

data class PostRecruitment(
    val themeId: ThemeId,
    val expectedAt: Instant,
    val additionalPlayers: Int,
    val partyId: PartyId?,
    val status: RecruitmentStatus,
)

data class PostReview(
    val postId: UUID,
    val themeId: ThemeId,
    val halfStars: Int?,
    val partyLinked: Boolean,
)

data class PostSummary(
    val id: UUID,
    val author: MemberId,
    val category: PostCategory,
    val title: String,
    val createdAt: Instant,
    val commentCount: Int,
    val recruitment: PostRecruitment?,
)

data class PostArticle(
    val summary: PostSummary,
    val body: String,
    val review: PostReview?,
)

data class PostQuery(
    val mine: Boolean = false,
    val category: PostCategory? = null,
    val openOnly: Boolean = false,
)

data class PostPublishInput(
    val requestId: UUID,
    val title: String,
    val body: String,
    val recruitment: RecruitmentSpec? = null,
)

data class PostEditInput(
    val title: String,
    val body: String,
    val recruitment: RecruitmentSpec? = null,
)

class PostMissing : NoSuchElementException()

class PostAuthorRequired : RuntimeException()

class PostStateConflict : IllegalStateException()

class InvalidRecruitmentSchedule : IllegalArgumentException()

class InvalidRecruitmentCapacity : IllegalArgumentException()

class InvalidPostRequest : IllegalArgumentException()

class PostCursorInvalid : IllegalArgumentException()

interface Posts {
    fun list(
        actor: MemberId,
        query: PostQuery = PostQuery(),
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PostSummary>

    fun publish(
        actor: MemberId,
        input: PostPublishInput,
    ): PostArticle

    fun get(
        actor: MemberId,
        postId: UUID,
    ): PostArticle

    fun edit(
        actor: MemberId,
        postId: UUID,
        input: PostEditInput,
    ): PostArticle

    fun delete(
        actor: MemberId,
        postId: UUID,
    )

    fun closeRecruitment(
        actor: MemberId,
        postId: UUID,
    )
}
