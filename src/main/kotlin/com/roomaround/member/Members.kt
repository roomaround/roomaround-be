// 소셜 식별자, 공개 프로필, 약관 이력과 개인 취향의 계약을 정의한다.
package com.roomaround.member

import com.roomaround.api.CursorPage
import com.roomaround.catalog.ThemeId
import java.time.Instant

data class BookmarkEntry(
    val themeId: ThemeId,
    val savedAt: Instant,
)

data class Identity(
    val provider: String,
    val subject: String,
) {
    init {
        require(provider.isNotBlank() && subject.isNotBlank())
    }
}

data class Member(
    val id: MemberId,
    val nickname: String,
    val avatar: String? = null,
) {
    init {
        require(nickname.isNotBlank() && nickname == nickname.trim())
    }
}

data class Consent(
    val policy: String,
    val version: String,
    val granted: Boolean,
    val channel: String? = null,
) {
    init {
        require(policy.isNotBlank() && version.isNotBlank())
    }
}

@ConsistentCopyVisibility
data class Preferences private constructor(
    val genres: Set<String>,
    val difficulties: Set<String>,
    val fear: String,
    val regions: Set<String>,
) {
    init {
        require(fear.isNotBlank())
        require(listOf(genres, difficulties, regions).none { "상관없음" in it && it.size > 1 })
        require((genres + difficulties + regions).none { it.isBlank() })
    }

    companion object {
        operator fun invoke(
            genres: Set<String>,
            difficulties: Set<String>,
            fear: String,
            regions: Set<String>,
        ): Preferences =
            Preferences(
                java.util.Set.copyOf(genres),
                java.util.Set.copyOf(difficulties),
                fear,
                java.util.Set.copyOf(regions),
            )
    }
}

interface Members {
    fun register(
        identity: Identity,
        profile: Member,
    )

    fun find(identity: Identity): Member?

    fun recordConsent(
        member: MemberId,
        consent: Consent,
    )

    fun setPreferences(
        member: MemberId,
        preferences: Preferences,
    )

    fun preferences(member: MemberId): Preferences?

    fun bookmark(
        member: MemberId,
        theme: ThemeId,
        saved: Boolean,
    )

    fun bookmarks(member: MemberId): Set<ThemeId>

    fun bookmarkPage(
        member: MemberId,
        cursor: String? = null,
        limit: Int? = null,
    ): CursorPage<BookmarkEntry>
}
