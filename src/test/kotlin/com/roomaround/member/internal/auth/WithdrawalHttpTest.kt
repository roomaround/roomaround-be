// 탈퇴 사전 확인, 방장 거절, 계정·데이터 정리, 애플 해제 실패 격리·재시도와 재가입을 통합 검증한다.
package com.roomaround.member.internal.auth

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.community.PostComments
import com.roomaround.community.Posts
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberBlocks
import com.roomaround.member.MemberId
import com.roomaround.member.MemberWithdrawal
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.member.WithdrawalStateConflict
import com.roomaround.party.Invitations
import com.roomaround.party.PartyId
import com.roomaround.party.PartyMembership
import com.roomaround.party.Reply
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.context.annotation.Primary
import org.springframework.http.HttpMethod
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.JsonNode
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

internal class RecordingAppleRevoker : AppleRevoker {
    val calls = CopyOnWriteArrayList<Pair<String, String>>()
    val failNext = AtomicBoolean(false)

    override fun revoke(
        clientId: String,
        refreshToken: String,
    ) {
        if (failNext.get()) {
            unavailable()
        }
        calls.add(clientId to refreshToken)
    }

    fun reset() {
        calls.clear()
        failNext.set(false)
    }
}

@TestConfiguration(proxyBeanMethods = false)
internal class WithdrawalTestConfig {
    @Bean
    @Primary
    fun recordingAppleRevoker(): RecordingAppleRevoker = RecordingAppleRevoker()
}

@Import(TestcontainersConfiguration::class, TestProviders::class, WithdrawalTestConfig::class)
@SpringBootTest(
    properties = [
        "springdoc.api-docs.enabled=true",
        "springdoc.swagger-ui.enabled=true",
        "roomaround.auth.clients.google-android=test-client",
        "roomaround.auth.clients.kakao-android=test-client",
        "roomaround.auth.clients.apple-ios=test-client",
        "roomaround.auth.apple.key=AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA=",
        "roomaround.auth.terms-version=v1",
        "roomaround.auth.privacy-version=v2",
        "roomaround.auth.policy-publications[0].policy=TERMS",
        "roomaround.auth.policy-publications[0].version=v1",
        "roomaround.auth.policy-publications[0].effective-at=2026-12-01T00:00:00Z",
        "roomaround.auth.policy-publications[0].url=https://example.org/terms/v1",
        "roomaround.auth.policy-publications[1].policy=PRIVACY",
        "roomaround.auth.policy-publications[1].version=v2",
        "roomaround.auth.policy-publications[1].effective-at=2026-12-02T00:00:00Z",
        "roomaround.auth.policy-publications[1].url=https://example.org/privacy/v2",
    ],
)
@AutoConfigureMockMvc
internal class WithdrawalHttpTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var transactions: TransactionTemplate

    @Autowired private lateinit var sessions: Sessions

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var memberBlocks: MemberBlocks

    @Autowired private lateinit var publicProfiles: PublicMemberProfiles

    @Autowired private lateinit var memberWithdrawal: MemberWithdrawal

    @Autowired private lateinit var partyMembership: PartyMembership

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var playRecords: PlayRecords

    @Autowired private lateinit var catalogIngestion: CatalogIngestion

    @Autowired private lateinit var posts: Posts

    @Autowired private lateinit var postComments: PostComments

    @Autowired private lateinit var themeReviews: ThemeReviews

    @Autowired private lateinit var publicThemeReviews: PublicThemeReviews

    @Autowired private lateinit var revoker: RecordingAppleRevoker

    private val venueId = VenueId(UUID.nameUUIDFromBytes("withdrawal-test-venue".toByteArray()))
    private val themeId = ThemeId(UUID.nameUUIDFromBytes("withdrawal-test-theme".toByteArray()))
    private val consents =
        mapOf("termsVersion" to "v1", "privacyVersion" to "v2", "acceptTerms" to true, "acceptPrivacy" to true)

    @BeforeEach
    fun setUp() {
        revoker.reset()
        val source = VerifiedSource("https://example.org/verified", Instant.EPOCH)
        val venue = Venue(venueId, "탈퇴 검증 지점", "SEOUL-MAPO")
        val theme = Theme(themeId, venueId, "탈퇴 검증 테마")
        catalogIngestion.upsert(
            CatalogBatch(
                listOf(RegionInput("SEOUL-MAPO", "마포")),
                listOf(VenueInput(venue, "마포", source)),
                listOf(ThemeInput(theme, 1..8, source, setOf("추리"), "보통")),
            ),
        )
    }

    @Test
    fun `탈퇴 사전 확인은 활성 방장 파티만 반환하고 방장 파티가 있으면 탈퇴를 409로 거절한다`() {
        val owner = signUpGoogle("owner-${UUID.randomUUID().toString().take(8)}", uniqueNickname("ow"))
        val activePartyId = createParty(owner.memberId, "활성 방장 파티")
        val disbandedPartyId = createParty(owner.memberId, "해산된 방장 파티")
        partyMembership.disband(disbandedPartyId, owner.memberId)

        // 비인증 요청은 401
        val unauth = call(HttpMethod.GET, "/api/v1/members/me/withdrawal", null, 401)
        assertEquals("AUTH_REQUIRED", unauth["code"].asString())

        // 사전 확인: 활성 방장 파티 1건만 포함, 해산 파티 제외
        val plan = call(HttpMethod.GET, "/api/v1/members/me/withdrawal", owner.accessToken, 200)
        assertTrue(plan["requiresAction"].asBoolean())
        val ownedParties = plan["ownedParties"].values().toList()
        assertEquals(1, ownedParties.size)
        assertEquals(activePartyId.value.toString(), ownedParties.single()["id"].asString())
        assertEquals("활성 방장 파티", ownedParties.single()["name"].asString())
        assertEquals("RECRUITING", ownedParties.single()["stage"].asString())

        // 잘못된 요청 본문 검증 (confirmed=false, 누락 필드)
        val badConfirmed =
            call(
                HttpMethod.POST,
                "/api/v1/members/me/withdrawal",
                owner.accessToken,
                400,
                mapOf("requestId" to UUID.randomUUID(), "confirmed" to false),
            )
        assertEquals("INVALID_REQUEST", badConfirmed["code"].asString())

        // 활성 방장 파티가 있으면 409 OWNER_ACTION_REQUIRED 거절, 상태 불변
        val conflict =
            call(
                HttpMethod.POST,
                "/api/v1/members/me/withdrawal",
                owner.accessToken,
                409,
                mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
            )
        assertEquals("OWNER_ACTION_REQUIRED", conflict["code"].asString())
        assertEquals("ACTIVE", authStatus(owner.memberId))

        // 활성 방장 파티를 해산하면 requiresAction=false
        partyMembership.disband(activePartyId, owner.memberId)
        val readyPlan = call(HttpMethod.GET, "/api/v1/members/me/withdrawal", owner.accessToken, 200)
        assertFalse(readyPlan["requiresAction"].asBoolean())
        assertTrue(readyPlan["ownedParties"].values().toList().isEmpty())
    }

    @Test
    fun `탈퇴 시 개인정보·비공개기록·세션·파티참여를 정리하고 공개콘텐츠·동의·신고·외부예약은 보존하며 즉시 재가입을 허용한다`() {
        val uniqueSub = "google-sub-${UUID.randomUUID()}"
        val originalNickname = uniqueNickname("wd")
        val target = signUpGoogle(uniqueSub, originalNickname)
        val other = signUpGoogle("other-${UUID.randomUUID()}", uniqueNickname("ot"))
        val secondDevice = sessions.issue(target.memberId.value)

        val seededPublic = seedPublicContent(target.memberId, other.memberId)
        seedPersonalData(target.memberId, other.memberId)

        val hostPartyId = createParty(other.memberId, "참여 파티", capacity = 3)
        val acceptedInvite = invitations.invite(hostPartyId, other.memberId, target.memberId)
        invitations.answer(target.memberId, acceptedInvite.id, Reply.ACCEPTED)
        val bookingRevision = createBooking(hostPartyId, other.memberId, Instant.now().plusSeconds(7200))

        val pendingPartyId = createParty(other.memberId, "초대 대기 파티", capacity = 3)
        val pendingInvite = invitations.invite(pendingPartyId, other.memberId, target.memberId)

        seedPrivatePlayData(target.memberId, hostPartyId)

        val requestId = UUID.randomUUID()
        call(
            HttpMethod.POST,
            "/api/v1/members/me/withdrawal",
            target.accessToken,
            204,
            mapOf("requestId" to requestId, "confirmed" to true),
        )

        assertAccountAndSessionsRevoked(target, secondDevice)
        assertPersonalAndPrivateDataCleaned(target.memberId)
        assertPublicContentAndPartyEffects(
            target.memberId,
            other.memberId,
            hostPartyId,
            bookingRevision,
            pendingInvite.id,
            seededPublic,
        )

        val replay = memberWithdrawal.withdrawAccount(target.memberId, requestId) {}
        assertTrue(replay.alreadyCompleted)
        assertThrows(WithdrawalStateConflict::class.java) {
            memberWithdrawal.withdrawAccount(target.memberId, UUID.randomUUID()) {}
        }

        val rejoined = signUpGoogle(uniqueSub, originalNickname)
        assertNotEquals(target.memberId, rejoined.memberId)
        assertEquals("ACTIVE", authStatus(rejoined.memberId))
        assertTrue(members.bookmarks(rejoined.memberId).isEmpty())
        assertTrue(playRecords.list(rejoined.memberId).isEmpty())
    }

    private data class SeededPublicContent(
        val ownPostId: UUID,
        val otherPostId: UUID,
        val commentId: Long,
        val beforeReviewCount: Long,
    )

    private fun seedPersonalData(
        targetId: MemberId,
        otherId: MemberId,
    ) {
        db.update(
            "update member_account set avatar=? where id=?",
            "https://example.org/avatar.png",
            targetId.value,
        )
        members.setPreferences(
            targetId,
            Preferences(setOf("추리"), setOf("보통"), "낮음", setOf("SEOUL-MAPO")),
        )
        members.bookmark(targetId, themeId, true)
        memberBlocks.block(targetId, otherId)
        db.update(
            "insert into report(reporter_id, member_id, reason) values (?,?,?)",
            targetId.value,
            otherId.value,
            "스팸",
        )
    }

    private fun seedPrivatePlayData(
        targetId: MemberId,
        hostPartyId: PartyId,
    ) {
        playRecords.recordManual(
            targetId,
            com.roomaround.party.BookingDetails("탈퇴 검증 지점", Instant.now().minusSeconds(3600), 2, 3600),
            Performance(1800, 1800, 1, escaped = true),
        )
        db.update(
            "insert into play_completion(party_id, member_id) values (?,?)",
            hostPartyId.value,
            targetId.value,
        )
    }

    private fun seedPublicContent(
        targetId: MemberId,
        otherId: MemberId,
    ): SeededPublicContent {
        val ownPost =
            posts.publish(
                targetId,
                com.roomaround.community.PostPublishInput(UUID.randomUUID(), "탈퇴자 글", "본문"),
            )
        val otherPost =
            posts.publish(
                otherId,
                com.roomaround.community.PostPublishInput(UUID.randomUUID(), "타인 글", "본문"),
            )
        val comment = postComments.write(targetId, otherPost.summary.id, "탈퇴 예정 댓글")
        themeReviews.writeManual(
            targetId,
            themeId,
            com.roomaround.community.ManualReviewInput(UUID.randomUUID(), "탈퇴자 후기", "좋음", 10),
        )
        themeReviews.writeManual(
            otherId,
            themeId,
            com.roomaround.community.ManualReviewInput(UUID.randomUUID(), "타인 후기", "보통", 6),
        )
        val beforeStats = checkNotNull(publicThemeReviews.stats(setOf(themeId))[themeId])
        return SeededPublicContent(ownPost.summary.id, otherPost.summary.id, comment.id, beforeStats.reviewCount)
    }

    private fun assertAccountAndSessionsRevoked(
        target: SignedUpMember,
        secondDevice: Tokens,
    ) {
        assertEquals("WITHDRAWN", authStatus(target.memberId))
        val accountRow =
            db.queryForMap(
                "select email, avatar, nickname from member_account where id=?",
                target.memberId.value,
            )
        assertNull(accountRow["email"])
        assertNull(accountRow["avatar"])
        assertEquals("withdrawn:${target.memberId.value}", accountRow["nickname"])
        assertTrue(publicProfiles.findAll(setOf(target.memberId)).isEmpty())

        assertEquals(
            0,
            count("select count(*) from login_session where member_id=? and not revoked", target.memberId.value),
        )
        assertEquals(
            0,
            count(
                "select count(*) from refresh_token " +
                    "where session_id in (select id from login_session where member_id=?)",
                target.memberId.value,
            ),
        )
        call(HttpMethod.GET, "/api/v1/members/me", target.accessToken, 401)
        call(HttpMethod.GET, "/api/v1/members/me", secondDevice.accessToken, 401)
        val refreshFail =
            call(
                HttpMethod.POST,
                "/api/v1/auth/refresh",
                null,
                400,
                mapOf("refreshToken" to secondDevice.refreshToken),
            )
        assertEquals("INVALID_REFRESH", refreshFail["code"].asString())
    }

    private fun assertPersonalAndPrivateDataCleaned(targetId: MemberId) {
        assertEquals(0, count("select count(*) from preference where member_id=?", targetId.value))
        assertEquals(0, count("select count(*) from preferred_region where member_id=?", targetId.value))
        assertEquals(0, count("select count(*) from bookmark where member_id=?", targetId.value))
        assertEquals(0, count("select count(*) from notification where recipient_id=?", targetId.value))
        assertEquals(
            0,
            count(
                "select count(*) from member_block where blocker_id=? or blocked_id=?",
                targetId.value,
                targetId.value,
            ),
        )
        assertEquals(0, count("select count(*) from social_identity where member_id=?", targetId.value))
        assertEquals(0, count("select count(*) from play_record where member_id=?", targetId.value))
        assertEquals(0, count("select count(*) from play_completion where member_id=?", targetId.value))
        assertTrue(count("select count(*) from consent where member_id=?", targetId.value) >= 2)
        assertEquals(1, count("select count(*) from report where reporter_id=?", targetId.value))
    }

    @Suppress("LongParameterList")
    private fun assertPublicContentAndPartyEffects(
        targetId: MemberId,
        otherId: MemberId,
        hostPartyId: PartyId,
        bookingRevision: UUID,
        pendingInviteId: UUID,
        seeded: SeededPublicContent,
    ) {
        assertEquals(1, count("select count(*) from post where id=?", seeded.ownPostId))
        assertEquals(1, count("select count(*) from post_comment where id=?", seeded.commentId))
        val commentsAfter = postComments.list(otherId, seeded.otherPostId, null, 20)
        assertEquals(1, commentsAfter.items.size)
        assertTrue(commentsAfter.items.single().deleted)
        assertNull(commentsAfter.items.single().author)
        val afterStats = checkNotNull(publicThemeReviews.stats(setOf(themeId))[themeId])
        assertEquals(seeded.beforeReviewCount - 1, afterStats.reviewCount)

        assertNotNull(
            db.queryForObject(
                "select left_at from participant where party_id=? and member_id=?",
                Any::class.java,
                hostPartyId.value,
                targetId.value,
            ),
        )
        assertEquals(
            1,
            count(
                "select count(*) from booking where party_id=? and revision=?",
                hostPartyId.value,
                bookingRevision,
            ),
        )
        assertNotNull(
            db.queryForObject(
                "select expired_at from invitation where id=?",
                Any::class.java,
                pendingInviteId,
            ),
        )
    }

    @Test
    fun `애플 탈퇴는 트랜잭션 커밋 후 복호화 토큰으로 revoke를 호출하고 중복 호출을 방지한다`() {
        val subject = "apple-ok-${UUID.randomUUID()}"
        val appleUser = signUpApple(subject, uniqueNickname("ap"))

        call(
            HttpMethod.POST,
            "/api/v1/members/me/withdrawal",
            appleUser.accessToken,
            204,
            mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
        )

        assertEquals(1, revoker.calls.size)
        assertEquals("test-client" to "synthetic-refresh", revoker.calls.single())
        assertEquals(0, count("select count(*) from apple_grant where subject=?", subject))

        val revocationRow =
            db.queryForMap(
                "select status, attempts, encrypted_token, revoked_at from apple_revocation where member_id=?",
                appleUser.memberId.value,
            )
        assertEquals("REVOKED", revocationRow["status"])
        assertEquals(1, revocationRow["attempts"])
        assertNull(revocationRow["encrypted_token"])
        assertNotNull(revocationRow["revoked_at"])

        // 중복 호출 방지
        memberWithdrawal.dispatchAppleRevocation(appleUser.memberId)
        assertEquals(0, memberWithdrawal.retryPendingAppleRevocations())
        assertEquals(1, revoker.calls.size)
    }

    @Test
    fun `애플 revoke가 실패해도 탈퇴는 커밋되고 FAILED로 격리되어 재가입과 이후 재시도가 모두 성공한다`() {
        val subject = "apple-fail-${UUID.randomUUID()}"
        val nickname = uniqueNickname("af")
        val appleUser = signUpApple(subject, nickname)
        revoker.failNext.set(true)

        // 외부 해제 실패에도 탈퇴는 204로 완료
        call(
            HttpMethod.POST,
            "/api/v1/members/me/withdrawal",
            appleUser.accessToken,
            204,
            mapOf("requestId" to UUID.randomUUID(), "confirmed" to true),
        )

        assertEquals("WITHDRAWN", authStatus(appleUser.memberId))
        assertEquals(0, count("select count(*) from apple_grant where subject=?", subject))
        val failedRow =
            db.queryForMap(
                """select status, attempts, last_error_code, encrypted_token, revoked_at
                   from apple_revocation where member_id=?""",
                appleUser.memberId.value,
            )
        assertEquals("FAILED", failedRow["status"])
        assertEquals(1, failedRow["attempts"])
        assertEquals("PROVIDER_UNAVAILABLE", failedRow["last_error_code"])
        assertNotNull(failedRow["encrypted_token"])
        assertNull(failedRow["revoked_at"])

        // 실패 격리 상태에서도 동일 Apple 계정 즉시 재가입 가능
        val rejoined = signUpApple(subject, nickname)
        assertNotEquals(appleUser.memberId, rejoined.memberId)
        assertEquals(1, count("select count(*) from apple_grant where subject=?", subject))

        // 외부 장애 복구 후 재시도 성공, 신규 계정의 apple_grant는 보존
        revoker.failNext.set(false)
        val retried = memberWithdrawal.retryPendingAppleRevocations()
        assertEquals(1, retried)
        assertEquals(1, revoker.calls.size)
        val recoveredRow =
            db.queryForMap(
                "select status, attempts, encrypted_token, revoked_at from apple_revocation where member_id=?",
                appleUser.memberId.value,
            )
        assertEquals("REVOKED", recoveredRow["status"])
        assertEquals(2, recoveredRow["attempts"])
        assertNull(recoveredRow["encrypted_token"])
        assertNotNull(recoveredRow["revoked_at"])
        assertEquals(1, count("select count(*) from apple_grant where subject=?", subject))
    }

    @Test
    fun `OpenAPI 문서에 탈퇴 사전 확인과 탈퇴 실행 경로 및 오류 응답이 포함된다`() {
        val docs = call(HttpMethod.GET, "/v3/api-docs", null, 200)
        val path = docs["paths"]["/api/v1/members/me/withdrawal"]
        assertEquals("withdrawalPlan", path["get"]["operationId"].asString())
        assertEquals("withdraw", path["post"]["operationId"].asString())
        assertTrue(path["get"]["responses"].has("200"))
        assertTrue(path["get"]["responses"].has("401"))
        assertTrue(path["post"]["responses"].has("204"))
        assertTrue(path["post"]["responses"].has("400"))
        assertTrue(path["post"]["responses"].has("409"))
        val confirmed = docs["components"]["schemas"]["WithdrawalRequest"]["properties"]["confirmed"]
        assertEquals("boolean", confirmed["type"].asString())
        val enumValues = confirmed["enum"].values().toList()
        assertEquals(1, enumValues.size)
        assertTrue(enumValues.single().isBoolean)
        assertTrue(enumValues.single().asBoolean())
    }

    private data class SignedUpMember(
        val memberId: MemberId,
        val accessToken: String,
        val refreshToken: String,
    )

    private fun signUpGoogle(
        subject: String,
        nickname: String,
    ): SignedUpMember {
        val attempt =
            call(
                HttpMethod.POST,
                "/api/v1/auth/attempts",
                null,
                200,
                mapOf("provider" to "GOOGLE", "platform" to "ANDROID"),
            )
        val email = "$subject@example.org"
        val idToken = TestIssuer.sign(attempt["nonce"].asString(), subject, email = email)
        val login =
            call(
                HttpMethod.POST,
                "/api/v1/auth/login",
                null,
                200,
                mapOf("attemptId" to attempt["attemptId"].asString(), "idToken" to idToken),
            )
        assertEquals("COMPLETE_SIGNUP", login["nextStep"].asString())
        val signup =
            call(
                HttpMethod.POST,
                "/api/v1/auth/signup",
                null,
                200,
                mapOf(
                    "signupToken" to login["signup"]["signupToken"].asString(),
                    "nickname" to nickname,
                    "email" to email,
                    "consents" to consents,
                ),
            )
        val accessToken = signup["accessToken"].asString()
        val me = call(HttpMethod.GET, "/api/v1/members/me", accessToken, 200)
        return SignedUpMember(
            MemberId(UUID.fromString(me["id"].asString())),
            accessToken,
            signup["refreshToken"].asString(),
        )
    }

    private fun signUpApple(
        subject: String,
        nickname: String,
    ): SignedUpMember {
        val attempt =
            call(
                HttpMethod.POST,
                "/api/v1/auth/attempts",
                null,
                200,
                mapOf("provider" to "APPLE", "platform" to "IOS"),
            )
        val email = "$subject@example.org"
        val idToken =
            TestIssuer.sign(
                attempt["nonce"].asString(),
                subject,
                issuer = "https://appleid.apple.com",
                email = email,
            )
        val login =
            call(
                HttpMethod.POST,
                "/api/v1/auth/login",
                null,
                200,
                mapOf(
                    "attemptId" to attempt["attemptId"].asString(),
                    "idToken" to idToken,
                    "authorizationCode" to idToken,
                ),
            )
        assertEquals("COMPLETE_SIGNUP", login["nextStep"].asString())
        val signup =
            call(
                HttpMethod.POST,
                "/api/v1/auth/signup",
                null,
                200,
                mapOf(
                    "signupToken" to login["signup"]["signupToken"].asString(),
                    "nickname" to nickname,
                    "email" to email,
                    "consents" to consents,
                ),
            )
        val accessToken = signup["accessToken"].asString()
        val me = call(HttpMethod.GET, "/api/v1/members/me", accessToken, 200)
        return SignedUpMember(
            MemberId(UUID.fromString(me["id"].asString())),
            accessToken,
            signup["refreshToken"].asString(),
        )
    }

    private fun createParty(
        owner: MemberId,
        name: String,
        capacity: Int = 2,
    ): PartyId {
        val token = sessions.accessToken(owner.value)
        val created =
            call(
                HttpMethod.POST,
                "/api/v1/parties",
                token,
                201,
                mapOf(
                    "name" to name,
                    "intro" to "소개",
                    "capacity" to capacity,
                    "expectedAt" to "2100-01-01T00:00:00Z",
                    "criteria" to
                        mapOf(
                            "regions" to listOf("SEOUL-MAPO"),
                            "genres" to listOf("추리"),
                            "difficulties" to emptyList<String>(),
                        ),
                    "requestId" to UUID.randomUUID(),
                ),
            )
        return PartyId(UUID.fromString(created["party"]["id"].asString()))
    }

    private fun createBooking(
        partyId: PartyId,
        owner: MemberId,
        scheduledAt: Instant,
    ): UUID {
        val revision = UUID.randomUUID()
        transactions.executeWithoutResult {
            val roundId = UUID.randomUUID()
            db.update("insert into recommendation(id, party_id) values (?,?)", roundId, partyId.value)
            db.update("insert into candidate(round_id, theme_id, position) values (?,?,1)", roundId, themeId.value)
            db.update(
                """insert into poll(round_id, party_id, started_at, status, selected_theme_id)
                   values (?,?,now(),'SELECTED',?)""",
                roundId,
                partyId.value,
                themeId.value,
            )
            db.update(
                "insert into selection(party_id, round_id, theme_id) values (?,?,?)",
                partyId.value,
                roundId,
                themeId.value,
            )
            db.update("insert into booking_request(party_id, revision) values (?,?)", partyId.value, revision)
            db.update(
                """insert into booking(party_id, confirmed_by, venue_name, scheduled_at, headcount, duration_seconds, revision)
                   values (?,?,?,?,?,?,?)""",
                partyId.value,
                owner.value,
                "탈퇴 검증 지점",
                java.sql.Timestamp.from(scheduledAt),
                2,
                3600,
                revision,
            )
        }
        return revision
    }

    private fun Sessions.accessToken(memberId: UUID): String = issue(memberId).accessToken

    private fun uniqueNickname(prefix: String): String {
        val raw = UUID.randomUUID().toString()
        val suffix = raw.replace("-", "").take(10)
        return prefix + suffix
    }

    private fun authStatus(memberId: MemberId): String =
        checkNotNull(
            db.queryForObject("select auth_status from member_account where id=?", String::class.java, memberId.value),
        )

    private fun count(
        sql: String,
        vararg args: Any,
    ): Int = checkNotNull(db.queryForObject(sql, Int::class.java, *args))

    private fun call(
        method: HttpMethod,
        path: String,
        token: String?,
        status: Int,
        body: Any? = null,
    ): JsonNode {
        val req = request(method, path)
        token?.let { req.header("Authorization", "Bearer $it") }
        body?.let { req.contentType("application/json").content(mapper.writeValueAsBytes(it)) }
        val response = mvc.perform(req).andReturn().response
        assertEquals(status, response.status, response.contentAsString)
        if (status == 204) {
            assertEquals("", response.contentAsString)
            return mapper.nullNode()
        }
        if (status >= 400) {
            assertTrue(response.contentType.orEmpty().startsWith("application/problem+json"))
        }
        return mapper.readTree(response.contentAsString)
    }
}
