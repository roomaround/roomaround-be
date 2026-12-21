// 검증된 테마 기준으로 지역, 분류, 인원 상한을 조회한다.
package com.roomaround.catalog.internal

import com.roomaround.catalog.CatalogFilterOptions
import com.roomaround.catalog.CatalogFilterProvider
import com.roomaround.catalog.RegionInput
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Isolation
import org.springframework.transaction.annotation.Transactional

internal const val VERIFIED_CATALOG = """
    from theme t join venue v on v.id=t.venue_id
    where t.verified_at is not null and v.verified_at is not null
      and t.min_players is not null and v.address is not null and t.description is not null
"""

@Service
@Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
internal class PostgresCatalogFilterProvider(
    private val db: JdbcTemplate,
) : CatalogFilterProvider {
    override fun filters(): CatalogFilterOptions {
        val regions =
            db.query(
                "select code,name,parent_code from region where name is not null order by code",
            ) { row, _ -> RegionInput(row.getString("code"), row.getString("name"), row.getString("parent_code")) }
        return CatalogFilterOptions(
            regions,
            db
                .queryForList(
                    "select distinct unnest(t.genres) $VERIFIED_CATALOG order by 1",
                    String::class.java,
                ).filterNotNull(),
            db
                .queryForList(
                    "select distinct t.difficulty $VERIFIED_CATALOG and t.difficulty is not null order by 1",
                    String::class.java,
                ).filterNotNull(),
            db.queryForObject("select max(t.max_players) $VERIFIED_CATALOG", Int::class.javaObjectType),
        )
    }
}
