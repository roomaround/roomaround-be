// 현재 공개 후기의 테마별 평점과 작성일 확인 가능 여부를 조회한다.
package com.roomaround.community.internal

import com.roomaround.catalog.PublicReview
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.ReviewStats
import com.roomaround.catalog.ThemeId
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import java.util.UUID

@Service
internal class PostgresPublicThemeReviews(
    private val db: NamedParameterJdbcTemplate,
) : PublicThemeReviews {
    override fun stats(ids: Set<ThemeId>): Map<ThemeId, ReviewStats> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .query(
                """
                select theme_id, count(*) as total, round(avg(half_stars))/2.0 as stars
                from review where theme_id in (:ids) group by theme_id
                """.trimIndent(),
                mapOf("ids" to ids.map { it.value }),
            ) { row, _ ->
                ThemeId(row.getObject("theme_id", UUID::class.java)) to
                    ReviewStats(row.getLong("total"), row.getBigDecimal("stars")?.toDouble())
            }.toMap()
    }

    override fun latest(
        id: ThemeId,
        limit: Int,
    ): List<PublicReview>? {
        val exists =
            db.queryForObject(
                "select exists(select 1 from review where theme_id=:id)",
                mapOf("id" to id.value),
                Boolean::class.java,
            )
        return if (exists == true) null else emptyList()
    }
}
