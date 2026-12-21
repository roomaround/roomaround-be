// 지점과 같은 이름의 다른 지점 테마를 구분해 저장한다.
package com.roomaround.catalog.internal

import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import org.springframework.transaction.support.TransactionSynchronizationManager
import java.util.UUID

@Service
@Transactional
internal class PostgresCatalog(
    private val db: JdbcTemplate,
) : Catalog {
    override fun register(venue: Venue) {
        db.update("insert into region(code) values (?) on conflict do nothing", venue.region)
        db.update("insert into venue(id,name,region_code) values (?,?,?)", venue.id.value, venue.name, venue.region)
    }

    override fun register(theme: Theme) {
        db.update(
            "insert into theme(id,venue_id,name,duration_seconds) values (?,?,?,?)",
            theme.id.value,
            theme.venueId.value,
            theme.name,
            theme.durationSeconds,
        )
    }

    @Transactional(readOnly = true)
    override fun theme(id: ThemeId): Theme? {
        // 예약 쓰기 중 테마와 지점을 읽는 사이에 두 행의 갱신이 커밋되지 않게 한다.
        val lock = if (TransactionSynchronizationManager.isCurrentTransactionReadOnly()) "" else " for share"
        return db
            .query(
                "select venue_id,name,duration_seconds from theme where id=?$lock",
                { row, _ ->
                    Theme(
                        id,
                        VenueId(row.getObject("venue_id", UUID::class.java)),
                        row.getString("name"),
                        row.getObject("duration_seconds", Int::class.javaObjectType),
                    )
                },
                id.value,
            ).singleOrNull()
    }

    override fun venueFor(theme: ThemeId): Venue? =
        db
            .query(
                "select v.id,v.name,v.region_code from venue v join theme t on t.venue_id=v.id where t.id=?",
                { row, _ ->
                    val id = VenueId(row.getObject("id", UUID::class.java))
                    Venue(id, row.getString("name"), row.getString("region_code"))
                },
                theme.value,
            ).singleOrNull()
}
