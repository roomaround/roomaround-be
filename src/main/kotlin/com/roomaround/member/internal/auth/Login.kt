// 로그인 시도를 한 번만 선점하고 검증된 신원을 가입 또는 기존 회원 세션으로 연결한다.
package com.roomaround.member.internal.auth

import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.stereotype.Service
import java.util.UUID

@Service
internal class Login(
    private val db: JdbcTemplate,
    private val settings: AuthSettings,
    private val proofs: SocialProofs,
    private val apple: AppleGrant,
    private val signup: Signup,
) {
    fun start(input: StartLogin): Challenge {
        val audience = settings.audience(input)
        val id = UUID.randomUUID()
        val nonce = Secrets.token()
        return checkNotNull(
            db.queryForObject(
                """insert into login_attempt(id,provider,platform,audience,nonce_hash)
                   values (?,?,?,?,?) returning expires_at""",
                { row, _ -> Challenge(id, nonce, row.getTimestamp("expires_at").toInstant()) },
                id,
                input.provider.name,
                input.platform.name,
                audience,
                Secrets.hash(nonce),
            ),
        )
    }

    fun exchange(proof: Proof): LoginResult {
        val attempt =
            db
                .query(
                    "select * from login_attempt where id=? and expires_at>clock_timestamp()",
                    { row, _ ->
                        val provider = Provider.valueOf(row.getString("provider"))
                        val client = StartLogin(provider, Platform.valueOf(row.getString("platform")))
                        LoginAttempt(client, row.getString("audience"), row.getString("nonce_hash"))
                    },
                    proof.attemptId,
                ).singleOrNull() ?: invalidProof()
        val user = proofs.verify(attempt, proof.idToken)
        val claimed =
            db.update("delete from login_attempt where id=? and expires_at>clock_timestamp()", proof.attemptId)
        if (claimed != 1) invalidProof()
        val verified = if (attempt.client.provider == Provider.APPLE) apple.exchange(attempt, proof, user) else user
        return signup.begin(verified)
    }
}
