// 모바일 취향 선택을 검증하고 중복 없는 회원 취향으로 변환한다.
package com.roomaround.member.internal.preference

import com.roomaround.catalog.FearLevel
import com.roomaround.member.Preferences

private const val ANY = "상관없음"
private const val MAX_CHOICES = 50
private const val MAX_LENGTH = 64
private val unknown = setOf("미확인", "알 수 없음", "unknown", "n/a", "null", "-")

internal data class PreferenceInput(
    val genres: List<String>,
    val difficulties: List<String>,
    val fear: String,
    val regions: List<String>,
) {
    fun validated(): Preferences {
        require(fear == ANY || FearLevel.entries.any { it.label == fear })
        return Preferences(genres.choices(), difficulties.choices(), fear, regions.choices())
    }

    private fun List<String>.choices(): Set<String> {
        require(size <= MAX_CHOICES)
        forEach {
            require(it.isNotBlank() && it.length <= MAX_LENGTH && it == it.trim())
            require('\u0000' !in it && it.lowercase() !in unknown)
        }
        return toSet().also { require(it.size == size) }
    }
}
