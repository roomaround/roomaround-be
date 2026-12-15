// 지점과 테마를 식별자로 등록하고 조회한다.
package com.roomaround.catalog

interface Catalog {
    fun register(venue: Venue)

    fun register(theme: Theme)

    fun theme(id: ThemeId): Theme?

    fun venueFor(theme: ThemeId): Venue?
}
