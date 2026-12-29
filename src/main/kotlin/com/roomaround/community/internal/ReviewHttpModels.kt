// 공개 테마 후기 HTTP 요청·응답 모델과 엄격한 역직렬화 및 도메인 변환을 정의한다.
package com.roomaround.community.internal

import com.fasterxml.jackson.annotation.JsonProperty
import com.roomaround.catalog.PublicReview
import com.roomaround.community.ManualReviewInput
import com.roomaround.community.ReviewEditInput
import com.roomaround.community.ReviewEntry
import com.roomaround.community.ReviewFrame
import com.roomaround.member.PublicMemberProfile
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@Schema(name = "ReviewInput", requiredProperties = ["title", "body", "halfStars", "requestId"])
internal data class ReviewInputBody(
    @param:JsonDeserialize(using = ReviewStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    @param:JsonDeserialize(using = ReviewStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = ReviewIntDeserializer::class)
    @field:Schema(minimum = "1", maximum = "10")
    val halfStars: Int,
    val requestId: UUID,
) {
    fun toInput(): ManualReviewInput = ManualReviewInput(requestId, title, body, halfStars)
}

@Schema(name = "ReviewText", requiredProperties = ["title", "body", "halfStars"])
internal data class ReviewTextBody(
    @param:JsonDeserialize(using = ReviewStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    @param:JsonDeserialize(using = ReviewStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = ReviewIntDeserializer::class)
    @field:Schema(minimum = "1", maximum = "10")
    val halfStars: Int,
) {
    fun toInput(): ReviewEditInput = ReviewEditInput(title, body, halfStars)
}

internal class ReviewStringDeserializer : ValueDeserializer<String>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): String =
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            parser.string
        } else {
            context.reportInputMismatch(this, "string required")
        }
}

internal class ReviewIntDeserializer : ValueDeserializer<Int>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Int = if (parser.isExpectedNumberIntToken) parser.intValue else invalid(context)

    override fun getNullValue(context: DeserializationContext): Int = invalid(context)

    private fun invalid(context: DeserializationContext): Int = context.reportInputMismatch(this, "integer required")
}

@Schema(name = "PublicReviewAuthor", requiredProperties = ["id", "nickname", "avatarUrl"])
internal data class ReviewAuthorResponse(
    val id: UUID,
    val nickname: String,
    @field:Schema(types = ["string", "null"], format = "uri")
    val avatarUrl: String?,
)

@Schema(
    name = "ReviewCard",
    requiredProperties = ["postId", "author", "themeId", "title", "halfStars", "createdAt", "partyLinked"],
)
internal data class ReviewCardResponse(
    val postId: UUID,
    val author: ReviewAuthorResponse,
    val themeId: UUID,
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    @field:Schema(types = ["integer", "null"], minimum = "1", maximum = "10")
    val halfStars: Int?,
    val createdAt: Instant,
    val partyLinked: Boolean,
)

@Schema(name = "ReviewCardPage", requiredProperties = ["items", "nextCursor"])
internal data class ReviewCardPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<ReviewCardResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@Schema(name = "Review", requiredProperties = ["review", "body", "mine", "partyId"])
internal data class ReviewDetailResponse(
    val review: ReviewCardResponse,
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    val mine: Boolean,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val partyId: UUID?,
)

internal fun PublicReview.toCardResponse(): ReviewCardResponse =
    ReviewCardResponse(
        postId = postId,
        author = ReviewAuthorResponse(authorId, authorNickname, authorAvatarUrl),
        themeId = themeId.value,
        title = title,
        halfStars = halfStars,
        createdAt = createdAt,
        partyLinked = partyLinked,
    )

internal fun ReviewEntry.toDetailResponse(
    viewerId: UUID?,
    authorProfile: PublicMemberProfile,
): ReviewDetailResponse =
    ReviewDetailResponse(
        review =
            ReviewCardResponse(
                postId = postId,
                author = ReviewAuthorResponse(authorProfile.id, authorProfile.nickname, authorProfile.avatarUrl),
                themeId = themeId.value,
                title = title,
                halfStars = halfStars,
                createdAt = createdAt,
                partyLinked = partyLinked,
            ),
        body = body,
        mine = viewerId != null && author.value == viewerId,
        partyId = partyId?.value,
    )

@Schema(
    name = "ReviewFrame",
    requiredProperties = ["title", "themeName", "venueName", "playedAt", "halfStars", "nickname"],
)
internal data class ReviewFrameResponse(
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    val themeName: String,
    val venueName: String,
    val playedAt: Instant,
    @field:Schema(minimum = "1", maximum = "10")
    val halfStars: Int,
    val nickname: String,
)

internal fun ReviewFrame.toResponse(): ReviewFrameResponse =
    ReviewFrameResponse(
        title = title,
        themeName = themeName,
        venueName = venueName,
        playedAt = playedAt,
        halfStars = halfStars,
        nickname = nickname,
    )
