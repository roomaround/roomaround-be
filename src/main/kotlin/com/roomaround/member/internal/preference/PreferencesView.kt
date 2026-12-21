// 저장한 취향과 미입력 상태를 동일한 응답 필드에 담는다.
package com.roomaround.member.internal.preference

import com.roomaround.member.Preferences
import com.roomaround.member.internal.auth.Taste
import io.swagger.v3.oas.annotations.media.Schema

internal class PreferencesView(
    preferences: Preferences?,
) {
    @field:Schema(requiredMode = Schema.RequiredMode.REQUIRED, nullable = true)
    val preferences: Taste? = preferences?.let { Taste(it.genres, it.difficulties, it.fear, it.regions) }
}
