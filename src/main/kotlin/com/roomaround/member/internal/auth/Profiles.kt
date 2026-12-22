// 활성 회원의 공개 필드만 읽고 같은 회원의 부분 변경을 직렬화한다.
package com.roomaround.member.internal.auth

import com.roomaround.member.Nickname
import org.springframework.dao.DuplicateKeyException
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.util.UUID

@Service
internal class Profiles(
    private val db: JdbcTemplate,
) {
    fun find(
        id: UUID,
        lock: Boolean = false,
    ): Person? =
        db
            .query(
                "select nickname,avatar from member_account where id=? and auth_status='ACTIVE'" +
                    if (lock) " for update" else "",
                { row, _ -> Person(id, row.getString("nickname"), row.getString("avatar")) },
                id,
            ).singleOrNull()

    @Transactional
    fun edit(
        id: UUID,
        requestedName: String?,
        requestedAvatar: String?,
        changeAvatar: Boolean,
    ): Person {
        val current = find(id, lock = true) ?: throw AuthFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
        val nickname = requestedName ?: current.nickname
        if (nickname != current.nickname) Nickname.validate(nickname)
        val avatar = if (changeAvatar) requestedAvatar else current.avatarUrl
        try {
            db.update("update member_account set nickname=?,avatar=? where id=?", nickname, avatar, id)
        } catch (failure: DuplicateKeyException) {
            throw failure.asSignupConflict()
        }
        return Person(id, nickname, avatar)
    }
}
