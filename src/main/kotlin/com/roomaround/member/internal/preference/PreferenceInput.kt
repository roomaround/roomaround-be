// 모바일 취향 선택을 검증하고 중복 없는 회원 취향으로 변환한다.
package com.roomaround.member.internal.preference

import com.roomaround.catalog.FearLevel
import com.roomaround.member.Preferences
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.core.JsonParser
import tools.jackson.core.JsonToken
import tools.jackson.databind.DeserializationContext
import tools.jackson.databind.ValueDeserializer
import tools.jackson.databind.annotation.JsonDeserialize

private const val ANY = "상관없음"
private const val MAX_CHOICES = 50
private const val MAX_LENGTH = 64
private val unknown = setOf("미확인", "알 수 없음", "unknown", "n/a", "null", "-")

internal data class PreferenceInput(
    @field:ArraySchema(
        uniqueItems = true,
        maxItems = MAX_CHOICES,
        schema = Schema(minLength = 1, maxLength = MAX_LENGTH),
    )
    @field:JsonDeserialize(contentUsing = PreferenceStringDeserializer::class)
    val genres: List<String?>,
    @field:ArraySchema(
        uniqueItems = true,
        maxItems = MAX_CHOICES,
        schema = Schema(minLength = 1, maxLength = MAX_LENGTH),
    )
    @field:JsonDeserialize(contentUsing = PreferenceStringDeserializer::class)
    val difficulties: List<String?>,
    @field:Schema(minLength = 1, maxLength = 40)
    @field:JsonDeserialize(using = PreferenceStringDeserializer::class)
    val fear: String,
    @field:ArraySchema(
        uniqueItems = true,
        maxItems = MAX_CHOICES,
        schema = Schema(minLength = 1, maxLength = MAX_LENGTH),
    )
    @field:JsonDeserialize(contentUsing = PreferenceStringDeserializer::class)
    val regions: List<String?>,
) {
    fun validated(previousFear: String? = null): Preferences {
        require(fear == ANY || FearLevel.entries.any { it.label == fear } || fear == previousFear)
        return Preferences(genres.choices(), difficulties.choices(), fear, regions.choices())
    }

    private fun List<String?>.choices(): Set<String> {
        require(size <= MAX_CHOICES)
        forEach {
            require(it != null && it.isNotBlank() && it.length <= MAX_LENGTH && it == it.trim())
            require('\u0000' !in it && it.lowercase() !in unknown)
        }
        return filterNotNull().toSet().also { require(it.size == size) }
    }
}

internal class PreferenceStringDeserializer : ValueDeserializer<String>() {
    override fun deserialize(
        parser: JsonParser,
        context: DeserializationContext,
    ): String =
        if (parser.hasToken(JsonToken.VALUE_STRING)) {
            parser.string
        } else {
            context.reportInputMismatch(String::class.java, "Expected a string preference")
        }
}
