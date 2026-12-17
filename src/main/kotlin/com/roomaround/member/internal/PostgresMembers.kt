// 회원 정보를 원자적으로 저장하고 개인 보관함의 중복을 방지한다.
package com.roomaround.member.internal

import com.roomaround.catalog.ThemeId
import com.roomaround.member.Consent
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Nickname
import com.roomaround.member.Preferences
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

@Service
@Transactional
internal class PostgresMembers(
    private val db: JdbcTemplate,
) : Members {
    override fun register(
        identity: Identity,
        profile: Member,
    ) {
        Nickname.validate(profile.nickname)
        db.update(
            "insert into member_account(id,nickname,avatar) values (?,?,?)",
            profile.id.value,
            profile.nickname,
            profile.avatar,
        )
        db.update(
            "insert into social_identity(provider,subject,member_id) values (?,?,?)",
            identity.provider,
            identity.subject,
            profile.id.value,
        )
    }

    override fun find(identity: Identity): Member? =
        db
            .query(
                """select m.* from member_account m join social_identity i on i.member_id=m.id
               where i.provider=? and i.subject=?""",
                { row, _ ->
                    val id = MemberId(row.getObject("id", UUID::class.java))
                    Member(id, row.getString("nickname"), row.getString("avatar"))
                },
                identity.provider,
                identity.subject,
            ).singleOrNull()

    override fun recordConsent(
        member: MemberId,
        consent: Consent,
    ) {
        db.update(
            "insert into consent(member_id,policy,version,channel,granted) values (?,?,?,?,?)",
            member.value,
            consent.policy,
            consent.version,
            consent.channel,
            consent.granted,
        )
    }

    override fun setPreferences(
        member: MemberId,
        preferences: Preferences,
    ) {
        db.update(
            """insert into preference(member_id,genres,difficulties,fear) values (?,?,?,?)
               on conflict (member_id) do update set genres=excluded.genres,
               difficulties=excluded.difficulties, fear=excluded.fear""",
            member.value,
            preferences.genres.toTypedArray(),
            preferences.difficulties.toTypedArray(),
            preferences.fear,
        )
        db.update("delete from preferred_region where member_id=?", member.value)
        (preferences.regions - "상관없음").forEach {
            db.update("insert into preferred_region(member_id,region_code) values (?,?)", member.value, it)
        }
    }

    override fun preferences(member: MemberId): Preferences? =
        db
            .query(
                """select p.*, array(select region_code from preferred_region r where r.member_id=p.member_id) as regions
               from preference p where p.member_id=?""",
                { row, _ ->
                    Preferences(
                        row.values("genres"),
                        row.values("difficulties"),
                        row.getString("fear"),
                        row.values("regions"),
                    )
                },
                member.value,
            ).singleOrNull()

    private fun ResultSet.values(column: String): Set<String> {
        val items = getArray(column).array as Array<*>
        val values = items.filterIsInstance<String>().toSet()
        // V3까지 허용됐던 혼합 선택은 원본을 보존하고 구체적인 선택만 복원한다.
        return if (values.size > 1) values - "상관없음" else values
    }

    override fun bookmark(
        member: MemberId,
        theme: ThemeId,
        saved: Boolean,
    ) {
        val sql =
            if (saved) {
                "insert into bookmark(member_id,theme_id) values (?,?) on conflict do nothing"
            } else {
                "delete from bookmark where member_id=? and theme_id=?"
            }
        db.update(sql, member.value, theme.value)
    }

    override fun bookmarks(member: MemberId): Set<ThemeId> =
        db
            .queryForList("select theme_id from bookmark where member_id=?", UUID::class.java, member.value)
            .map { ThemeId(checkNotNull(it)) }
            .toSet()
}
