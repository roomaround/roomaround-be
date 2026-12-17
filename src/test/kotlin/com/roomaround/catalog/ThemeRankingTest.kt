// 추천 조건과 재추천에서 이미 본 테마의 제외 및 빈 결과를 검증한다.
package com.roomaround.catalog

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import java.util.UUID

class ThemeRankingTest {
    private val best = ThemeOption(ThemeId(UUID(0, 1)), "서울", 2..4, setOf("추리"), "중", 2)
    private val other = best.copy(id = ThemeId(UUID(0, 2)), genres = setOf("모험"), fear = 1)
    private val third = best.copy(id = ThemeId(UUID(0, 3)), difficulty = "하", fear = null)
    private val options = listOf(third, other, best)
    private val taste = Affinity(setOf("추리"), setOf("중"))
    private val unset = Affinity(emptySet(), emptySet())

    @Test
    fun `개인은 공포 상한과 지역을 지키고 본인 플레이를 제외하며 두 항목의 가중치가 같다`() {
        val region = setOf("서울")
        assertEquals(null, Affinity(setOf("상관없음"), emptySet()).score(best))
        assertEquals(listOf(other.id), ThemeRanking.personal(options, region, 1, taste, emptySet()))
        assertEquals(emptyList<ThemeId>(), ThemeRanking.personal(options, setOf("대전"), 2, taste, emptySet()))
        assertEquals(listOf(other.id, third.id), ThemeRanking.personal(options, region, null, taste, setOf(best.id)))
    }

    @Test
    fun `파티는 미경험 우선이고 미입력 취향은 제외하며 부족한 후보를 채우지 않는다`() {
        val members = listOf(unset, Affinity(setOf("추리"), emptySet()))
        val criteria = PartyCriteria(3, setOf("서울"), taste, members, setOf(best.id))
        assertEquals(listOf(third.id, other.id, best.id), ThemeRanking.party(options, criteria))
        assertEquals(listOf(best.id), ThemeRanking.party(options, criteria, setOf(other.id, third.id)))
        assertEquals(emptyList<ThemeId>(), ThemeRanking.party(options, criteria.copy(size = 5)))
        assertEquals(emptyList<ThemeId>(), ThemeRanking.party(options, criteria, options.map { it.id }.toSet()))
    }
}
