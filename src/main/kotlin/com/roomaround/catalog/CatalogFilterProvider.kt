// 탐색과 회원 취향 등에서 공유할 확인된 카탈로그 필터 조회를 정의한다.
package com.roomaround.catalog

data class CatalogFilterOptions(
    val regions: List<RegionInput>,
    val genres: List<String>,
    val difficulties: List<String>,
    val maxCapacity: Int?,
    val fearLevels: List<String> = FearLevel.entries.map { it.label },
)

interface CatalogFilterProvider {
    fun filters(): CatalogFilterOptions
}
