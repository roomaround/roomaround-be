// 인증된 회원의 동의 이력을 최신순으로 조회하고 채널별 마케팅 동의 변경을 원자적으로 기록한다.
package com.roomaround.member.internal.consent

import com.roomaround.api.ApiFailure
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.CursorScope
import com.roomaround.member.MemberId
import com.roomaround.member.internal.auth.AuthSettings
import org.springframework.http.HttpStatus
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.stereotype.Service
import org.springframework.transaction.annotation.Transactional
import java.sql.ResultSet
import java.time.Instant
import java.time.OffsetDateTime
import java.time.ZoneOffset
import java.util.UUID

@Service
internal class ConsentService(
    private val db: JdbcTemplate,
    private val cursors: CursorPages,
    private val settings: AuthSettings,
) {
    fun listConsents(
        principal: OAuth2AuthenticatedPrincipal,
        cursor: String?,
        limit: Int?,
    ): ConsentPageView {
        val member = principal.memberId()
        val scope =
            CursorScope(
                target = "member-consents",
                viewer = member.value,
                filters = emptyMap(),
                sort = "recorded_at:desc,id:desc",
            )
        val page =
            cursors.page(
                request = CursorRequest(scope, cursor, limit),
                authorize = { requireActiveMember(member) },
                fetch = { after, size -> fetchConsents(member, after, size) },
                position = { row -> CursorPosition(listOf(row.view.recordedAt.toString()), row.id.toString()) },
            )
        return ConsentPageView(page.items.map { it.view }, page.nextCursor)
    }

    @Transactional
    fun updateMarketing(
        principal: OAuth2AuthenticatedPrincipal,
        channel: MarketingChannel,
        version: String,
        granted: Boolean,
    ): ConsentView {
        val member = principal.memberId()
        lockActiveMember(member)
        val current = settings.currentMarketingPolicy()
        if (version != current.version) {
            throw ApiFailure(HttpStatus.CONFLICT.value(), "POLICY_CHANGED")
        }
        val latest = latestMarketingConsent(member, channel)
        if (latest != null && latest.version == current.version && latest.granted == granted) {
            return latest
        }
        return insertMarketingConsent(member, current.version, channel, granted)
    }

    private fun fetchConsents(
        member: MemberId,
        after: CursorPosition?,
        size: Int,
    ): List<ConsentRow> {
        if (after == null) {
            return db.query(
                """select id, policy, version, channel, granted, recorded_at
                   from consent
                   where member_id = ?
                   order by recorded_at desc, id desc
                   limit ?""",
                { row, _ -> row.toConsentRow() },
                member.value,
                size,
            )
        }
        val afterTime =
            after.values
                .singleOrNull()
                ?.let { parseCursorInstant(it) }
                ?: throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
        val afterId = after.id.toLongOrNull() ?: throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
        return db.query(
            """select id, policy, version, channel, granted, recorded_at
               from consent
               where member_id = ? and (recorded_at, id) < (?, ?)
               order by recorded_at desc, id desc
               limit ?""",
            { row, _ -> row.toConsentRow() },
            member.value,
            OffsetDateTime.ofInstant(afterTime, ZoneOffset.UTC),
            afterId,
            size,
        )
    }

    private fun latestMarketingConsent(
        member: MemberId,
        channel: MarketingChannel,
    ): ConsentView? =
        db
            .query(
                """select id, policy, version, channel, granted, recorded_at
                   from consent
                   where member_id = ? and upper(policy) = 'MARKETING' and upper(channel) = ?
                   order by recorded_at desc, id desc
                   limit 1""",
                { row, _ -> row.toConsentRow().view },
                member.value,
                channel.name,
            ).firstOrNull()

    private fun insertMarketingConsent(
        member: MemberId,
        version: String,
        channel: MarketingChannel,
        granted: Boolean,
    ): ConsentView {
        val inserted =
            db.queryForObject(
                """insert into consent(member_id, policy, version, channel, granted)
                   values (?, 'marketing', ?, ?, ?)
                   returning id, policy, version, channel, granted, recorded_at""",
                { row, _ -> row.toConsentRow().view },
                member.value,
                version,
                channel.name,
                granted,
            )
        return checkNotNull(inserted)
    }

    private fun requireActiveMember(member: MemberId) {
        val active =
            db
                .query(
                    "select id from member_account where id=? and auth_status='ACTIVE'",
                    { row, _ -> row.getObject("id", UUID::class.java) },
                    member.value,
                ).singleOrNull()
        if (active == null) throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
    }

    private fun lockActiveMember(member: MemberId) {
        // 같은 회원의 동시 마케팅 동의 변경을 직렬화해 중복 기록을 막는다.
        val active =
            db
                .query(
                    "select id from member_account where id=? and auth_status='ACTIVE' for update",
                    { row, _ -> row.getObject("id", UUID::class.java) },
                    member.value,
                ).singleOrNull()
        if (active == null) throw ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN")
    }
}

private data class ConsentRow(
    val id: Long,
    val view: ConsentView,
)

private fun ResultSet.toConsentRow(): ConsentRow {
    val id = getLong("id")
    val policy = parsePolicy(getString("policy"))
    val rawChannel = getString("channel")
    val channel = if (policy == ConsentPolicy.MARKETING) parseChannel(rawChannel) else null
    val recordedAt = getObject("recorded_at", OffsetDateTime::class.java).toInstant()
    return ConsentRow(id, ConsentView(policy, getString("version"), channel, getBoolean("granted"), recordedAt))
}

private fun parsePolicy(raw: String): ConsentPolicy =
    when (raw.uppercase()) {
        "TERMS" -> ConsentPolicy.TERMS
        "PRIVACY" -> ConsentPolicy.PRIVACY
        "MARKETING" -> ConsentPolicy.MARKETING
        else -> error("알 수 없는 동의 정책: $raw")
    }

private fun parseChannel(raw: String?): MarketingChannel? =
    when (raw?.uppercase()) {
        null -> null
        "EMAIL" -> MarketingChannel.EMAIL
        "PUSH" -> MarketingChannel.PUSH
        else -> error("알 수 없는 마케팅 채널: $raw")
    }

private fun parseCursorInstant(raw: String): Instant =
    try {
        Instant.parse(raw)
    } catch (_: RuntimeException) {
        throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")
    }

private fun OAuth2AuthenticatedPrincipal.memberId(): MemberId {
    val subject = requireNotNull(getAttribute<String>("sub"))
    return MemberId(UUID.fromString(subject))
}
