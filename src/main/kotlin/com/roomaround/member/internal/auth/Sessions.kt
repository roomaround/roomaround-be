// 기기별 세션을 관리하고 소비한 갱신 토큰을 다시 쓰면 같은 계열을 폐기한다.
package com.roomaround.member.internal.auth

import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.security.oauth2.server.resource.introspection.BadOpaqueTokenException
import org.springframework.security.oauth2.server.resource.introspection.OpaqueTokenIntrospector
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.util.UUID

@Service
internal class Sessions(
    private val db: JdbcTemplate,
    private val quota: AuthQuota,
) : OpaqueTokenIntrospector {
    @Transactional
    fun issue(member: UUID): Tokens {
        val id = UUID.randomUUID()
        val access = Secrets.token()
        val refresh = Secrets.token()
        val result =
            db.queryForObject(
                """insert into login_session(id,member_id,access_hash,access_until,expires_at)
                   values (?,?,?,now()+interval '15 minutes',now()+interval '720 hours')
                   returning access_until,expires_at""",
                { row, _ -> row.tokens(access, refresh) },
                id,
                member,
                Secrets.hash(access),
            )
        saveRefresh(id, refresh)
        return checkNotNull(result)
    }

    @Transactional
    fun rotate(token: String): Tokens? {
        val hash = Secrets.hash(token)
        val current =
            db
                .query(
                    """select s.id,t.consumed from refresh_token t join login_session s on s.id=t.session_id
                       join member_account m on m.id=s.member_id
                       where t.token_hash=? and not s.revoked and s.expires_at>clock_timestamp()
                       and m.auth_status='ACTIVE' for update of s,t""",
                    { row, _ -> row.getObject("id", UUID::class.java) to row.getBoolean("consumed") },
                    hash,
                ).singleOrNull() ?: return null
        return renew(hash, current.first, current.second)
    }

    private fun renew(
        hash: String,
        id: UUID,
        consumed: Boolean,
    ): Tokens? {
        if (consumed) {
            logout(id)
            // 실패 응답은 이 트랜잭션 밖에서 만들어 폐기가 롤백되지 않도록 한다.
            return null
        }
        quota.check("refresh:$id", MAX_REFRESH)
        val access = Secrets.token()
        val refresh = Secrets.token()
        val updated =
            db
                .query(
                    """update login_session set access_hash=?,
                       access_until=least(clock_timestamp()+interval '15 minutes',expires_at)
                       where id=? and not revoked and expires_at>clock_timestamp() returning access_until,expires_at""",
                    { row, _ -> row.tokens(access, refresh) },
                    Secrets.hash(access),
                    id,
                ).singleOrNull()
        if (updated != null) {
            db.update("update refresh_token set consumed=true where token_hash=?", hash)
            saveRefresh(id, refresh)
        }
        return updated
    }

    fun logout(id: UUID) {
        db.update("update login_session set revoked=true where id=?", id)
    }

    override fun introspect(token: String): OAuth2AuthenticatedPrincipal =
        db
            .query(
                """select s.id,s.member_id,s.access_until<=clock_timestamp() as expired
                   from login_session s join member_account m on m.id=s.member_id
                   where access_hash=? and m.auth_status='ACTIVE' and not revoked and expires_at>clock_timestamp()""",
                { row, _ ->
                    if (row.getBoolean("expired")) throw BadOpaqueTokenException("ACCESS_EXPIRED")
                    val data = mapOf("sub" to row.getString("member_id"), "session" to row.getString("id"))
                    DefaultOAuth2AuthenticatedPrincipal(data, emptyList())
                },
                Secrets.hash(token),
            ).singleOrNull() ?: throw BadOpaqueTokenException("INVALID_TOKEN")

    fun profile(id: UUID): MyProfile =
        db
            .query(
                "select nickname,email from member_account where id=? and auth_status='ACTIVE'",
                { row, _ -> MyProfile(id, row.getString("nickname"), row.getString("email")) },
                id,
            ).singleOrNull() ?: throw AuthFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")

    private fun saveRefresh(
        session: UUID,
        refresh: String,
    ) {
        db.update("insert into refresh_token(token_hash,session_id) values (?,?)", Secrets.hash(refresh), session)
    }

    private companion object {
        const val MAX_REFRESH = 5
    }

    private fun ResultSet.tokens(
        access: String,
        refresh: String,
    ) = Tokens(access, refresh, getTimestamp("access_until").toInstant(), getTimestamp("expires_at").toInstant())
}
