// 활성 회원의 공개 프로필만 일괄 조회한다.
package com.roomaround.member.internal

import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
@Transactional(readOnly = true)
internal class PostgresPublicMemberProfiles(
    private val db: NamedParameterJdbcTemplate,
) : PublicMemberProfiles {
    override fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile> {
        if (ids.isEmpty()) return emptyMap()
        return db
            .query(
                "select id,nickname,avatar from member_account where auth_status='ACTIVE' and id in (:ids)",
                mapOf("ids" to ids.map { it.value }),
            ) { row, _ ->
                val id = MemberId(row.getObject("id", UUID::class.java))
                id to PublicMemberProfile(id.value, row.getString("nickname"), row.getString("avatar"))
            }.toMap()
    }
}
