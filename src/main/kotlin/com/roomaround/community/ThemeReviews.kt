// 공개 테마 후기 작성·파티 후기 작성·상세·공유 프레임 조회·수정·내 후기 목록의 모듈 경계를 정의한다.
package com.roomaround.community

import com.roomaround.api.CursorPage
import com.roomaround.catalog.PublicReview
import com.roomaround.catalog.ThemeId
import com.roomaround.member.MemberId
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import java.time.Instant
import java.util.UUID

data class ManualReviewInput(
    val requestId: UUID,
    val title: String,
    val body: String,
    val halfStars: Int,
)

data class ReviewEditInput(
    val title: String,
    val body: String,
    val halfStars: Int,
)

data class ReviewEntry(
    val postId: UUID,
    val author: MemberId,
    val themeId: ThemeId,
    val title: String,
    val body: String,
    val halfStars: Int?,
    val createdAt: Instant,
    val partyLinked: Boolean,
    val partyId: PartyId?,
)

data class ReviewFrame(
    val title: String,
    val themeName: String,
    val venueName: String,
    val playedAt: Instant,
    val halfStars: Int,
    val nickname: String,
)

class ReviewAlreadyExists : IllegalStateException()

class ReviewNotFinished : IllegalStateException()

interface ThemeReviews {
    fun writeManual(
        actor: MemberId,
        themeId: ThemeId,
        input: ManualReviewInput,
    ): ReviewEntry

    fun writeParty(
        actor: MemberId,
        ref: BookingRef,
        input: ManualReviewInput,
    ): ReviewEntry

    fun get(
        viewer: MemberId?,
        postId: UUID,
    ): ReviewEntry

    fun frame(
        actor: MemberId,
        postId: UUID,
    ): ReviewFrame

    fun edit(
        actor: MemberId,
        postId: UUID,
        input: ReviewEditInput,
    ): ReviewEntry

    fun myReviews(
        actor: MemberId,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<PublicReview>

    fun myReviewCount(actor: MemberId): Long
}
