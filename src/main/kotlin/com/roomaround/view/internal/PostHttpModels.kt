// 게시판 요청·응답 JSON 모델과 엄격한 역직렬화 및 도메인 변환을 정의한다.
package com.roomaround.view.internal

import com.fasterxml.jackson.annotation.JsonProperty
import com.roomaround.catalog.ThemeCard
import com.roomaround.catalog.ThemeId
import com.roomaround.community.PostArticle
import com.roomaround.community.PostCategory
import com.roomaround.community.PostEditInput
import com.roomaround.community.PostPublishInput
import com.roomaround.community.PostSummary
import com.roomaround.community.RecruitmentSpec
import com.roomaround.community.RecruitmentStatus
import com.roomaround.member.PublicMemberProfile
import com.roomaround.party.PartyId
import com.roomaround.view.DiscoveryCard
import com.roomaround.view.DiscoveryReviewAuthor
import com.roomaround.view.DiscoveryReviewCard
import com.roomaround.view.response
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.UUID

@Schema(name = "RecruitmentInput", requiredProperties = ["themeId", "expectedAt", "additionalPlayers"])
internal data class RecruitmentInputBody(
    val themeId: UUID,
    @param:JsonDeserialize(using = PostInstantDeserializer::class)
    val expectedAt: Instant,
    @param:JsonProperty(required = true)
    @param:JsonDeserialize(using = PostIntDeserializer::class)
    @field:Schema(minimum = "1")
    val additionalPlayers: Int,
    val partyId: UUID? = null,
) {
    fun toSpec(): RecruitmentSpec =
        RecruitmentSpec(
            themeId = ThemeId(themeId),
            expectedAt = expectedAt,
            additionalPlayers = additionalPlayers,
            partyId = partyId?.let(::PartyId),
        )
}

@Schema(name = "PostInput", requiredProperties = ["title", "body", "requestId"])
internal data class PostInputBody(
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    val requestId: UUID,
    val recruitment: RecruitmentInputBody? = null,
) {
    fun toInput(): PostPublishInput = PostPublishInput(requestId, title, body, recruitment?.toSpec())
}

@Schema(name = "PostEdit", requiredProperties = ["title", "body"])
internal data class PostEditBody(
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    @param:JsonDeserialize(using = PostStringDeserializer::class)
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    val recruitment: RecruitmentInputBody? = null,
) {
    fun toInput(): PostEditInput = PostEditInput(title, body, recruitment?.toSpec())
}

internal class PostStringDeserializer : ValueDeserializer<String>() {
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

internal class PostInstantDeserializer : ValueDeserializer<Instant>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Instant {
        if (!parser.hasToken(JsonToken.VALUE_STRING)) {
            return context.reportInputMismatch(this, "date-time string required")
        }
        return try {
            Instant.parse(parser.string)
        } catch (_: DateTimeParseException) {
            context.reportInputMismatch(this, "date-time string required")
        }
    }
}

internal class PostIntDeserializer : ValueDeserializer<Int>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): Int = if (parser.isExpectedNumberIntToken) parser.intValue else invalid(context)

    override fun getNullValue(context: DeserializationContext): Int = invalid(context)

    private fun invalid(context: DeserializationContext): Int = context.reportInputMismatch(this, "integer required")
}

@Schema(name = "Recruitment", requiredProperties = ["theme", "expectedAt", "additionalPlayers", "status"])
internal data class RecruitmentResponse(
    val theme: DiscoveryCard,
    val expectedAt: Instant,
    @field:Schema(minimum = "1")
    val additionalPlayers: Int,
    val status: RecruitmentStatus,
)

@Schema(
    name = "PostCard",
    requiredProperties = ["id", "author", "category", "title", "createdAt", "commentCount", "recruitment"],
)
internal data class PostCardResponse(
    val id: UUID,
    val author: PersonResponse,
    val category: PostCategory,
    @field:Schema(minLength = 1, maxLength = 80)
    val title: String,
    val createdAt: Instant,
    @field:Schema(minimum = "0")
    val commentCount: Int,
    val recruitment: RecruitmentResponse?,
)

@Schema(name = "PostDetail", requiredProperties = ["post", "body", "mine", "review"])
internal data class PostDetailResponse(
    val post: PostCardResponse,
    @field:Schema(minLength = 1, maxLength = 3000)
    val body: String,
    val mine: Boolean,
    val review: DiscoveryReviewCard?,
)

@Schema(name = "PostCardPage", requiredProperties = ["items", "nextCursor"])
internal data class PostCardPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<PostCardResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

internal fun PostSummary.toResponse(
    authorProfile: PublicMemberProfile,
    themes: Map<ThemeId, ThemeCard>,
): PostCardResponse {
    val recruitmentResponse =
        recruitment?.let { rec ->
            val theme = checkNotNull(themes[rec.themeId])
            RecruitmentResponse(theme.response(), rec.expectedAt, rec.additionalPlayers, rec.status)
        }
    return PostCardResponse(
        id = id,
        author = PersonResponse(authorProfile.id, authorProfile.nickname, authorProfile.avatarUrl),
        category = category,
        title = title,
        createdAt = createdAt,
        commentCount = commentCount,
        recruitment = recruitmentResponse,
    )
}

internal fun PostArticle.toResponse(
    actorId: UUID,
    authorProfile: PublicMemberProfile,
    themes: Map<ThemeId, ThemeCard>,
): PostDetailResponse {
    val card = summary.toResponse(authorProfile, themes)
    val reviewCard =
        review?.let { rev ->
            DiscoveryReviewCard(
                postId = rev.postId,
                author = DiscoveryReviewAuthor(authorProfile.id, authorProfile.nickname, authorProfile.avatarUrl),
                themeId = rev.themeId.value,
                title = summary.title,
                halfStars = rev.halfStars,
                createdAt = summary.createdAt,
                partyLinked = rev.partyLinked,
            )
        }
    return PostDetailResponse(
        post = card,
        body = body,
        mine = summary.author.value == actorId,
        review = reviewCard,
    )
}
