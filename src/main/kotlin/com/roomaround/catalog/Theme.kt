// 테마와 지점을 구분하고 추천에 포함할 실제 테마의 식별자를 정의한다.
package com.roomaround.catalog

import java.util.UUID

@JvmInline
value class ThemeId(
    val value: UUID,
)

@JvmInline
value class VenueId(
    val value: UUID,
)

data class Venue(
    val id: VenueId,
    val name: String,
    val region: String,
) {
    init {
        require(name.isNotBlank() && region.isNotBlank())
    }
}

data class Theme(
    val id: ThemeId,
    val venueId: VenueId,
    val name: String,
    val durationSeconds: Int? = null,
) {
    init {
        require(durationSeconds == null || durationSeconds > 0)
        require(name.isNotBlank())
    }
}
