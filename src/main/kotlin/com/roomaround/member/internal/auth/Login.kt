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
    private val quota: AuthQuota,
) {
    fun start(
        input: StartLogin,
        source: String,
    ): Challenge {
        val audience = settings.audience(input)
        quota.check("start:$source:${input.provider}:${input.platform}", SOURCE_LIMIT)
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

    fun exchange(
        proof: Proof,
        source: String,
    ): LoginResult {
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
                ).singleOrNull()
        if (attempt == null) {
            quota.check("invalid-attempt:$source", SOURCE_LIMIT)
            invalidProof()
        }
        // 서버가 발급한 시도에만 별도 한도를 두어 임의 ID로 버킷이 늘어나지 않게 한다.
        require(attempt.client.provider != Provider.APPLE || attempt.client.platform == Platform.IOS)
        quota.check("proof:${proof.attemptId}", PROOF_LIMIT)
        val user = proofs.verify(attempt, proof.idToken)
        val claimed =
            db.update("delete from login_attempt where id=? and expires_at>clock_timestamp()", proof.attemptId)
        if (claimed != 1) invalidProof()
        val verified = if (attempt.client.provider == Provider.APPLE) apple.exchange(attempt, proof, user) else user
        return signup.begin(verified)
    }

    private companion object {
        const val SOURCE_LIMIT = 60
        const val PROOF_LIMIT = 10
    }
}
