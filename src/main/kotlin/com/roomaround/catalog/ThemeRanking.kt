// 검증된 후보에서 지역과 인원 조건을 먼저 적용하고 동점은 테마 ID로 해소한다.
package com.roomaround.catalog

private fun Set<String>.hasChoice() = isNotEmpty() && "상관없음" !in this

data class ThemeOption(
    val id: ThemeId,
    val region: String,
    val players: IntRange,
    val genres: Set<String>,
    val difficulty: String,
    val fear: Int?,
) {
    init {
        require(region.isNotBlank() && !players.isEmpty() && players.first > 0)
    }
}

data class Affinity(
    val genres: Set<String>,
    val difficulties: Set<String>,
) {
    init {
        require(listOf(genres, difficulties).none { "상관없음" in it && it.size > 1 })
    }

    fun score(theme: ThemeOption): Double? {
        val matches =
            listOfNotNull(
                genres.takeIf { it.hasChoice() }?.let { it.any(theme.genres::contains) },
                difficulties.takeIf { it.hasChoice() }?.contains(theme.difficulty),
            )
        return if (matches.isEmpty()) null else matches.count { it }.toDouble() / matches.size
    }
}

data class PartyCriteria(
    val size: Int,
    val regions: Set<String>,
    val affinity: Affinity,
    val memberTastes: List<Affinity>,
    val playedByAnyMember: Set<ThemeId>,
)

object ThemeRanking {
    private const val ROUND_SIZE = 3

    fun personal(
        options: Collection<ThemeOption>,
        regions: Set<String>,
        fearLimit: Int?,
        taste: Affinity,
        played: Set<ThemeId>,
    ): List<ThemeId> =
        options
            .filter { !regions.hasChoice() || it.region in regions }
            .filter { fearLimit == null || (it.fear != null && it.fear <= fearLimit) }
            .filterNot { it.id in played }
            .sortedWith(compareByDescending<ThemeOption> { taste.score(it) }.thenBy { it.id.value.toString() })
            .map { it.id }
            .distinct()

    fun party(
        options: Collection<ThemeOption>,
        criteria: PartyCriteria,
        alreadyShown: Set<ThemeId> = emptySet(),
    ): List<ThemeId> {
        require(criteria.size > 0)
        val eligible =
            options
                .filter { criteria.size in it.players && it.id !in alreadyShown }
                .filter { !criteria.regions.hasChoice() || it.region in criteria.regions }
                .map { theme ->
                    val scores = criteria.memberTastes.mapNotNull { it.score(theme) }
                    Ranked(theme.id, criteria.affinity.score(theme), scores.takeIf { it.isNotEmpty() }?.average())
                }
        val order =
            compareBy<Ranked> { it.id in criteria.playedByAnyMember }
                .thenByDescending { it.party }
                .thenByDescending { it.members }
                .thenBy { it.id.value.toString() }
        return eligible
            .sortedWith(order)
            .map { it.id }
            .distinct()
            .take(ROUND_SIZE)
    }

    private data class Ranked(
        val id: ThemeId,
        val party: Double?,
        val members: Double?,
    )
}
