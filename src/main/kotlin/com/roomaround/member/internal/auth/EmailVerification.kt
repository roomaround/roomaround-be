// 이메일 확인 코드를 가입 토큰과 주소에 묶고 실패 횟수와 유효 시간을 제한한다.
package com.roomaround.member.internal.auth

import org.springframework.beans.factory.ObjectProvider
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.mail.MailException
import org.springframework.mail.SimpleMailMessage
import org.springframework.mail.javamail.JavaMailSender
import org.springframework.stereotype.Service

internal fun interface VerificationMail {
    fun send(
        email: String,
        code: String,
    )
}

@Service
internal class SmtpMail(
    private val sender: ObjectProvider<JavaMailSender>,
    private val settings: AuthSettings,
) : VerificationMail {
    override fun send(
        email: String,
        code: String,
    ) {
        val message =
            SimpleMailMessage().apply {
                from = settings.sender.takeIf { it.isNotBlank() } ?: unavailable()
                setTo(email)
                subject = "방방곳곳 이메일 인증"
                text = "인증 코드는 $code 입니다. 5분 안에 입력해 주세요."
            }
        try {
            sender.ifAvailable?.send(message) ?: unavailable()
        } catch (_: MailException) {
            unavailable()
        }
    }
}

@Service
internal class EmailVerification(
    private val db: JdbcTemplate,
    private val mail: VerificationMail,
    private val quota: AuthQuota,
) {
    fun send(request: SendEmail) {
        val token = request.signupToken
        val hash = Secrets.hash(token)
        if (db.queryForObject(VALID, Boolean::class.java, hash) != true) {
            throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_SIGNUP")
        }
        quota.check("mail:" + request.email.lowercase(), MAX_SENDS)
        val code = Secrets.code()
        val digest = Secrets.hash("$token:$code")
        val updated =
            db.update(
                """update signup set pending_email=?,code_hash=?,code_expires_at=clock_timestamp()+interval '5 minutes',
                   failures=0 where token_hash=? and expires_at>clock_timestamp()
                   and (code_expires_at is null or code_expires_at<=clock_timestamp()+interval '4 minutes')""",
                request.email,
                digest,
                hash,
            )
        if (updated != 1) throw AuthFailure(HttpStatus.TOO_MANY_REQUESTS.value(), "RATE_LIMITED")
        deliver(request.email, code, hash, digest)
    }

    private fun deliver(
        email: String,
        code: String,
        hash: String,
        digest: String,
    ) {
        try {
            mail.send(email, code)
        } catch (e: AuthFailure) {
            db.update(
                "update signup set code_hash=null,pending_email=null where token_hash=? and code_hash=?",
                hash,
                digest,
            )
            throw e
        }
    }

    fun verify(request: VerifyEmail) {
        val digest = Secrets.hash(request.signupToken + ":" + request.code)
        val valid =
            db
                .queryForList(
                    """update signup set failures=failures+1,
                       verified_email=case when code_hash=? then pending_email else verified_email end,
                       code_hash=case when code_hash=? then null else code_hash end
                       where token_hash=? and expires_at>clock_timestamp() and code_expires_at>clock_timestamp()
                       and code_hash is not null and failures<5 returning code_hash is null""",
                    Boolean::class.java,
                    digest,
                    digest,
                    Secrets.hash(request.signupToken),
                ).singleOrNull()
        if (valid != true) throw AuthFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_EMAIL_CODE")
    }

    private companion object {
        const val MAX_SENDS = 3
        const val VALID = "select exists(select 1 from signup where token_hash=? and expires_at>clock_timestamp())"
    }
}
