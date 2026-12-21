// 독립 트랜잭션에서 PostgreSQL 제약, 동시 쓰기와 사용자별 조회 결과를 확인한다.
package com.roomaround.party

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.community.Community
import com.roomaround.community.PostDraft
import com.roomaround.community.ReportTarget
import com.roomaround.member.Consent
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.member.PublicMemberProfile
import com.roomaround.notification.Inbox
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecords
import com.roomaround.view.NextAction
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import com.roomaround.view.PartyViews
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.dao.DataIntegrityViolationException
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID
import java.util.concurrent.CyclicBarrier
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
class DomainPersistenceTest {
    @Autowired private lateinit var members: Members

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var inbox: Inbox

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var records: PlayRecords

    @Autowired private lateinit var views: PartyViews

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var manager: PlatformTransactionManager

    @Autowired private lateinit var management: PartyManagement

    @Autowired private lateinit var screens: PartyScreens

    private val profiles = PartyProfiles { ids -> ids.associateWith { PublicMemberProfile(it.value, "참여자", null) } }
    private val filters = PartyFilters(8, setOf("SEOUL-MAPO"))
    private val input =
        PartyConditions(
            "모임",
            "소개",
            2,
            Instant.parse("2100-01-01T00:00:00Z"),
            PartyCriteria(listOf("SEOUL-MAPO"), listOf("추리"), emptyList()),
        )

    private val owner by lazy { member() }
    private val guest by lazy { member() }
    private val id by lazy { parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z")) }
    private val venue = Venue(VenueId(UUID.randomUUID()), "지점", "서울")
    private val themes by lazy {
        catalog.register(venue)
        List(3) {
            val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "테마 $it")
            catalog.register(theme)
            assertEquals(theme, catalog.theme(theme.id))
            theme.id
        }
    }

    private fun member(): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "M" + id.value.toString().take(14)))
        return id
    }

    @Test
    fun `이전 버전에서 혼합 저장한 취향은 구체 항목을 복원하고 새 혼합 입력은 거절한다`() {
        val mixed = setOf("상관없음", "추리")
        assertThrows<IllegalArgumentException> { Preferences(mixed, emptySet(), "낮음", emptySet()) }
        val expected = Preferences(setOf("추리"), setOf("보통"), "낮음", emptySet())
        members.setPreferences(owner, expected)
        db.update(
            """update preference set genres=array['상관없음','추리'], difficulties=array['보통','상관없음']
               where member_id=?""",
            owner.value,
        )
        assertEquals(expected, members.preferences(owner))
    }

    @Test
    fun `동시 생성과 수정 후 재전송은 원본에만 같은 파티를 반환한다`() {
        val key = UUID.randomUUID()
        val solo = input.copy(capacity = 1)
        val creator = owner
        val results = concurrently(listOf(key, key)) { management.create(creator, it, solo, filters) }
        val created = results.map { it.getOrThrow() }.distinct().single()
        val detail = screens.detail(owner, created, profiles)
        assertEquals(PartyStage.READY, detail.card.stage)
        assertEquals(NextAction.RECOMMEND, detail.card.nextAction)
        assertNull(detail.snapshot.status.booking)
        assertEquals(solo.criteria, detail.snapshot.criteria)
        management.edit(created, owner, input, filters, null)
        assertEquals(created, management.create(owner, key, solo, filters))
        assertThrows<IllegalStateException> { management.create(owner, key, input, filters) }
        assertEquals(
            NextAction.INVITE,
            screens
                .mine(owner, profiles)
                .items
                .single()
                .card.nextAction,
        )
    }

    private fun join() {
        invitations.answer(guest, invitations.invite(id, owner, guest).id, Reply.ACCEPTED)
    }

    private fun start(): UUID {
        join()
        val round = parties.recommend(id, owner, themes)
        parties.startVote(id, owner, round.roundId)
        return round.roundId
    }

    @Test
    fun `같은 소셜 식별자를 두 번 등록하면 뒤의 회원 생성도 취소한다`() {
        val identity = Identity("test", owner.value.toString())
        val duplicate = Member(MemberId(UUID.randomUUID()), "A" + UUID.randomUUID().toString().take(14))
        assertThrows<DataIntegrityViolationException> { members.register(identity, duplicate) }
        assertEquals(owner, members.find(identity)?.id)
        members.register(Identity("other", identity.subject), duplicate)
        members.recordConsent(owner, Consent("terms", "v1", true))
        members.bookmark(owner, themes.first(), true)
        members.bookmark(owner, themes.first(), true)
        assertEquals(setOf(themes.first()), members.bookmarks(owner))
        val genres = mutableSetOf("추리")
        val difficulties = mutableSetOf("보통")
        val regions = mutableSetOf(venue.region)
        val preference = Preferences(genres, difficulties, "낮음", regions)
        genres.add("")
        difficulties.clear()
        regions.clear()
        assertEquals(Preferences(setOf("추리"), setOf("보통"), "낮음", setOf(venue.region)), preference)
        members.setPreferences(owner, preference)
        assertEquals(preference, members.preferences(owner))
        assertThrows<DataIntegrityViolationException> {
            val missingRegion = UUID.randomUUID().toString()
            members.setPreferences(owner, Preferences(emptySet(), emptySet(), "높음", setOf(missingRegion)))
        }
        assertEquals(preference, members.preferences(owner))
        members.bookmark(owner, themes.first(), false)
        assertTrue(members.bookmarks(owner).isEmpty())
    }

    @Test
    fun `읽음 거절과 수락은 별개이며 초대받지 않은 회원은 응답할 수 없다`() {
        val invite = invitations.invite(id, owner, guest)
        val other = member()
        inbox.read(other, invite.id)
        assertNull(inbox.list(guest).single().readAt)
        inbox.read(guest, invite.id)
        assertNotNull(inbox.list(guest).single().readAt)
        assertThrows<IllegalArgumentException> { invitations.answer(other, invite.id, Reply.ACCEPTED) }
        invitations.answer(guest, invite.id, Reply.DECLINED)
        assertEquals(
            Reply.DECLINED,
            inbox
                .list(guest)
                .single()
                .invitation
                ?.reply,
        )
        assertTrue(invitations.findForMember(other, setOf(invite.id)).isEmpty())
        assertThrows<IllegalStateException> { invitations.answer(guest, invite.id, Reply.ACCEPTED) }
        assertEquals(PartyStage.RECRUITING, parties.status(id, owner).stage)
        assertEquals(1, parties.status(id, owner).memberCount)
        join()
    }

    @Test
    fun `마지막 자리 수락이 경합하면 한 명만 추가되고 재시도해도 알림은 한 건이다`() {
        val invites = listOf(guest, member()).map { invitations.invite(id, owner, it) }
        val results = concurrently(invites) { invitations.answer(it.recipient, it.id, Reply.ACCEPTED) }
        val success = results.single { it.isSuccess }.getOrThrow()
        assertTrue(results.single { it.isFailure }.exceptionOrNull() is IllegalStateException)
        assertEquals(success, invitations.answer(success.recipient, success.id, Reply.ACCEPTED))
        assertEquals(2, parties.status(id, owner).memberCount)
        assertEquals("ACCEPTED", inbox.list(owner).single().kind)
    }

    @Test
    fun `오래된 추천 응답과 유효하지 않은 후보는 현재 회차를 바꾸지 못한다`() {
        join()
        val first = parties.recommend(id, owner, themes)
        val next = parties.recommend(id, owner, themes, first.roundId)
        assertThrows<IllegalStateException> { parties.recommend(id, owner, themes, first.roundId) }
        assertThrows<IllegalStateException> { parties.startVote(id, owner, first.roundId) }
        assertThrows<DataIntegrityViolationException> {
            parties.recommend(id, owner, themes.drop(1) + ThemeId(UUID.randomUUID()), next.roundId)
        }
        parties.startVote(id, owner, next.roundId)
        assertThrows<IllegalStateException> { parties.recommend(id, owner, themes, next.roundId) }
        assertThrows<IllegalArgumentException> { parties.vote(id, owner, first.roundId, themes.first()) }
        assertThrows<DataIntegrityViolationException> {
            db.update(
                "insert into ballot(round_id,member_id,theme_id) values (?,?,?)",
                next.roundId,
                owner.value,
                UUID.randomUUID(),
            )
        }
        assertEquals(next.roundId, parties.status(id, owner).recommendation?.roundId)
    }

    @Test
    fun `개인별 투표 여부를 분리하고 동률이면 파티장이 한 번만 확정한다`() {
        val round = start()
        assertEquals(PollResult.Voting, parties.vote(id, owner, round, themes.first()))
        assertEquals(PartyStage.VOTING, views.forMember(id, owner).status.stage)
        assertFalse(views.forMember(id, owner).status.needsVote)
        assertTrue(views.forMember(id, guest).status.needsVote)
        assertThrows<IllegalStateException> { parties.vote(id, owner, round, themes.last()) }
        assertTrue(parties.vote(id, guest, round, themes.last()) is PollResult.Tie)
        assertThrows<IllegalArgumentException> { parties.breakTie(id, guest, round, themes.first()) }
        assertThrows<IllegalArgumentException> { parties.breakTie(id, owner, round, themes[1]) }
        assertThrows<IllegalStateException> { parties.breakTie(id, owner, UUID.randomUUID(), themes.last()) }
        parties.breakTie(id, owner, round, themes.last())
        assertThrows<IllegalStateException> { parties.breakTie(id, owner, round, themes.first()) }
        assertEquals(PollResult.Selected(themes.last()), parties.status(id, guest).result)
    }

    @Test
    fun `마감 이후 제출은 거절하고 동시 집계 시 기존 표로 한 번만 선정한다`() {
        val round = start()
        parties.vote(id, owner, round, themes.first())
        db.update("update poll set started_at=clock_timestamp()-interval '5 days' where round_id=?", round)
        assertThrows<IllegalStateException> { parties.vote(id, guest, round, themes.last()) }
        val results = concurrently(listOf(owner, guest)) { checkNotNull(parties.status(id, it).result) }
        results.forEach { assertEquals(PollResult.Selected(themes.first()), it.getOrThrow()) }
        assertEquals(1, db.queryForObject("select count(*) from selection where party_id=?", Int::class.java, id.value))
    }

    @Test
    fun `마감 전에 제출해도 파티 잠금을 얻을 때 마감됐다면 표를 추가하지 않는다`() {
        val round = start()
        parties.vote(id, owner, round, themes.first())
        Executors.newSingleThreadExecutor().use { pool ->
            val pending =
                TransactionTemplate(manager).execute {
                    db.queryForObject("select id from party where id=? for update", UUID::class.java, id.value)
                    val submission =
                        pool.submit<IllegalStateException> {
                            assertThrows<IllegalStateException> { parties.vote(id, guest, round, themes.last()) }
                        }
                    await().pollInSameThread().atMost(TIMEOUT_SECONDS, TimeUnit.SECONDS).until {
                        db.queryForObject(
                            """select exists(select 1 from pg_locks
                               where not granted and pg_backend_pid()=any(pg_blocking_pids(pid)))""",
                            Boolean::class.java,
                        ) == true
                    }
                    // 대기 중인 제출이 잠금을 얻기 직전으로 마감 시각을 옮긴다.
                    db.update(
                        "update poll set started_at=clock_timestamp()-interval '120 hours' where round_id=?",
                        round,
                    )
                    submission
                }
            checkNotNull(pending).get(TIMEOUT_SECONDS, TimeUnit.SECONDS)
        }
        assertEquals(1, db.queryForObject("select count(*) from ballot where round_id=?", Int::class.java, round))
        assertEquals(PollResult.Selected(themes.first()), parties.status(id, guest).result)
    }

    @Test
    fun `예약을 확정하지 않았거나 일정이 미래라면 후기 등록을 거절한다`() {
        val round = start()
        parties.vote(id, owner, round, themes.first())
        parties.vote(id, guest, round, themes.first())
        val draft = PostDraft(UUID.randomUUID(), "제목", "본문", 9)
        assertThrows<IllegalStateException> { community.publish(owner, draft, BookingRef(id, UUID.randomUUID())) }
        val future = BookingRequest(round, venue.id, Instant.parse("2100-01-01T00:00:00Z"), 2, UUID.randomUUID())
        assertThrows<IllegalArgumentException> { bookings.confirm(id, guest, future) }
        val other = venue.copy(id = VenueId(UUID.randomUUID()))
        catalog.register(other)
        assertThrows<IllegalArgumentException> { bookings.confirm(id, owner, future.copy(venueId = other.id)) }
        assertNull(parties.status(id, owner).booking)
        assertEquals(venue.name, bookings.confirm(id, owner, future).details.venueName)
        assertThrows<IllegalStateException> { community.publish(owner, draft, BookingRef(id, future.requestId)) }
        assertTrue(community.reviews(themes.first()).isEmpty())
    }

    @Test
    fun `후기 중복 요청은 같은 게시글로 연결하고 플레이 기록은 작성자만 본다`() {
        val round = start()
        parties.vote(id, guest, round, themes.first())
        parties.vote(id, owner, round, themes.first())
        val details = BookingDetails(venue.name, Instant.EPOCH, 2)
        val request = BookingRequest(round, venue.id, details.scheduledAt, 2, UUID.randomUUID())
        val ref = bookings.confirm(id, owner, request).ref
        val before = screens.detail(owner, id, profiles)
        assertEquals(
            ref,
            before.snapshot.status.booking
                ?.ref,
        )
        assertEquals(VoteProgress(2, 2), before.card.voteProgress)
        assertEquals(NextAction.CONFIRM_COMPLETION, before.card.nextAction)
        bookings.confirmCompletion(ref, owner)
        bookings.confirmCompletion(ref, guest)
        val draft = PostDraft(UUID.randomUUID(), "제목", "본문", 9)
        val stranger = member()
        assertThrows<IllegalArgumentException> { community.publish(stranger, draft, ref) }
        val posts = concurrently(listOf(draft, draft)) { community.publish(owner, it, ref) }
        val post = posts.map { it.getOrThrow() }.distinct().single()
        assertEquals(post, community.find(post.id))
        assertEquals(post, community.reviews(themes.first()).single())
        assertThrows<IllegalArgumentException> { community.publish(owner, draft.copy(title = "변경"), ref) }
        assertTrue(views.forMember(id, guest).needsReview)
        assertFalse(views.forMember(id, owner).needsReview)
        assertTrue(records.list(owner).isEmpty())
        val performance = Performance(100, 50, 1)
        records.record(owner, ref, performance)
        assertTrue(records.list(guest).isEmpty())
        assertEquals(details, records.list(owner).single().details)
        val mine = screens.detail(owner, id, profiles)
        assertTrue(mine.hasRecord)
        assertFalse(mine.needsReview)
        val other = screens.detail(guest, id, profiles)
        assertFalse(other.hasRecord)
        assertTrue(other.needsReview)
        assertEquals(NextAction.REVIEW, other.card.nextAction)
        records.recordManual(guest, details, performance)
        assertNull(records.list(guest).single().party)
        community.comment(guest, post.id, "댓글")
        community.report(guest, ReportTarget.Article(post.id), "신고 사유")
        assertEquals(1, community.reviews(themes.first()).size)
    }

    @Test
    fun `무투표로 종료되면 예약을 만들 수 없고 빈 표로 당선자를 만들지 않는다`() {
        val round = start()
        db.update("update poll set started_at=clock_timestamp()-interval '6 days' where round_id=?", round)
        assertEquals(PartyStage.INVALID, parties.status(id, owner).stage)
        assertThrows<IllegalStateException> {
            bookings.confirm(id, owner, BookingRequest(round, venue.id, Instant.EPOCH, 2, UUID.randomUUID()))
        }
        assertEquals(PartyStage.INVALID, parties.status(id, guest).stage)
    }

    @Test
    fun `마지막 제출과 집계가 경합해도 동일한 테마를 확정한다`() {
        val round = start()
        parties.vote(id, owner, round, themes.first())
        val outcomes =
            concurrently(listOf(owner, guest)) {
                if (it == guest) {
                    parties.vote(id, it, round, themes.first())
                } else {
                    checkNotNull(parties.status(id, it).result)
                }
            }
        val selected = PollResult.Selected(themes.first())
        assertTrue(outcomes.first().getOrThrow() in setOf(PollResult.Voting, selected))
        assertEquals(selected, outcomes.last().getOrThrow())
        assertEquals(selected, parties.status(id, guest).result)
    }

    @Test
    fun `단독 후보는 방장만 바로 확정하고 재추천 시 과거 선택을 보존한다`() {
        join()
        assertThrows<IllegalArgumentException> { parties.recommend(id, owner, emptyList()) }
        assertNull(parties.status(id, owner).recommendation)
        val round = parties.recommend(id, owner, themes.take(1)).roundId
        assertThrows<IllegalStateException> { parties.startVote(id, owner, round) }
        assertThrows<IllegalArgumentException> { parties.selectOnly(id, guest, round) }
        parties.selectOnly(id, owner, round)
        assertEquals(PollResult.Selected(themes.first()), parties.status(id, guest).result)
        assertFalse(inbox.list(guest).any { it.roundId == round })
        val next = parties.recommend(id, owner, themes.drop(1), round)
        val current = parties.status(id, guest).recommendation
        assertEquals(themes.drop(1), current?.candidates?.toList())
        val sql = "select selected_theme_id from poll where round_id=?"
        assertEquals(themes.first().value, db.queryForObject(sql, UUID::class.java, round))
        assertThrows<IllegalStateException> { parties.selectOnly(id, owner, next.roundId) }
        parties.startVote(id, owner, next.roundId)
        assertThrows<IllegalStateException> { parties.startVote(id, owner, next.roundId) }
        listOf(owner, guest).forEach { actor ->
            val vote = inbox.list(actor).single { it.kind == "VOTE_STARTED" }
            assertEquals(next.roundId, vote.roundId)
            assertEquals(id, vote.party)
            assertNull(vote.invitation)
            assertNull(vote.readAt)
        }
        inbox.readAll(owner)
        assertTrue(inbox.list(owner).all { it.readAt != null })
        assertTrue(inbox.list(guest).all { it.readAt == null })
        inbox.read(guest, next.roundId)
        assertEquals(next.roundId, inbox.list(guest).single { it.readAt != null }.roundId)
    }

    @Test
    fun `개시 전에 시간이 지나면 방장만 최신 후보를 유지한 채 일정을 복구한다`() {
        join()
        val later = Instant.now().plusSeconds(86400)
        db.update("update party set expected_at=clock_timestamp() where id=?", id.value)
        assertTrue(views.forMember(id, owner).status.canReschedule)
        parties.reschedule(id, owner, null, later)
        val round = parties.recommend(id, owner, themes).roundId
        assertThrows<IllegalStateException> { parties.reschedule(id, owner, round, later) }
        db.update("update party set expected_at=clock_timestamp() where id=?", id.value)
        assertThrows<IllegalStateException> { parties.startVote(id, owner, round) }
        assertThrows<IllegalArgumentException> { parties.reschedule(id, guest, round, later) }
        assertThrows<IllegalStateException> { parties.reschedule(id, owner, null, later) }
        assertThrows<IllegalStateException> { parties.reschedule(id, owner, UUID.randomUUID(), later) }
        assertThrows<IllegalArgumentException> { parties.reschedule(id, owner, round, Instant.EPOCH) }
        assertFalse(parties.status(id, guest).canReschedule)
        assertTrue(parties.status(id, owner).canReschedule)
        parties.reschedule(id, owner, round, later)
        val restored = parties.status(id, owner).recommendation
        assertEquals(themes, restored?.candidates?.toList())
        parties.startVote(id, owner, round)
        assertFalse(parties.status(id, owner).canReschedule)
        assertThrows<IllegalStateException> { parties.reschedule(id, owner, round, later) }
        assertEquals(PartyStage.VOTING, parties.status(id, guest).stage)
    }

    @Test
    fun `교체 전 예약의 후기와 기록은 새 예약이 끝났어도 저장하지 않는다`() {
        join()
        val theme = themes.first()
        db.update("update theme set duration_seconds=3600 where id=?", theme.value)
        val round = parties.recommend(id, owner, listOf(theme)).roundId
        parties.selectOnly(id, owner, round)
        val request = BookingRequest(round, venue.id, Instant.now().plusSeconds(3600), 2, UUID.randomUUID())
        val old = bookings.confirm(id, owner, request)
        val update = request.copy(scheduledAt = Instant.EPOCH, requestId = UUID.randomUUID())
        val current = bookings.revise(id, owner, old.revision, update)
        val draft = PostDraft(UUID.randomUUID(), "후기", "본문", 9)
        val performance = Performance(100, null, 0)
        assertThrows<IllegalStateException> { community.publish(guest, draft, old.ref) }
        assertThrows<IllegalStateException> { records.record(guest, old.ref, performance) }
        assertTrue(community.reviews(theme).isEmpty())
        assertTrue(records.list(guest).isEmpty())
        community.publish(guest, draft, current.ref)
        records.record(guest, current.ref, performance)
        assertEquals(1, community.reviews(theme).size)
        assertEquals(current.details, records.list(guest).single().details)
    }

    @Test
    fun `예정 시각에 마감하고 무효 회차는 새 일정에서 다시 투표한다`() {
        assertThrows<IllegalArgumentException> { parties.create(owner, 1, Instant.EPOCH) }
        val round = start()
        db.update("update party set expected_at=clock_timestamp() where id=?", id.value)
        assertThrows<IllegalStateException> { parties.vote(id, owner, round, themes.first()) }
        assertEquals(PartyStage.INVALID, parties.status(id, guest).stage)
        assertThrows<IllegalStateException> { parties.recommend(id, owner, themes, round) }
        val later = Instant.now().plusSeconds(86400)
        assertThrows<IllegalArgumentException> { parties.reschedule(id, guest, round, later) }
        parties.reschedule(id, owner, round, later)
        val next = parties.recommend(id, owner, themes, round)
        parties.startVote(id, owner, next.roundId)
        val status = parties.status(id, guest)
        assertEquals(status.expectedAt, status.votingDeadline)
        assertEquals(2, inbox.list(guest).count { it.kind == "VOTE_STARTED" })
    }

    @Test
    fun `예약 인원 차이를 재확인하고 취소하면 예약 대기로 돌아간다`() {
        join()
        val round = parties.recommend(id, owner, themes.take(1)).roundId
        parties.selectOnly(id, owner, round)
        val request = BookingRequest(round, venue.id, Instant.parse("2100-01-01T00:00:00Z"), 3, UUID.randomUUID())
        assertThrows<IllegalArgumentException> { bookings.confirm(id, owner, request) }
        val accepted = request.copy(mismatchConfirmed = true)
        assertThrows<IllegalStateException> { bookings.confirm(id, owner, accepted.copy(roundId = UUID.randomUUID())) }
        val booking = bookings.confirm(id, owner, accepted)
        assertEquals(booking, bookings.confirm(id, owner, accepted))
        assertThrows<IllegalStateException> { bookings.confirmCompletion(booking.ref, guest) }
        assertThrows<IllegalStateException> { parties.recommend(id, owner, themes, round) }
        assertThrows<IllegalArgumentException> { bookings.cancelBooking(id, guest, booking.revision) }
        assertThrows<IllegalArgumentException> { bookings.revise(id, owner, booking.revision, request) }
        assertEquals(booking, parties.status(id, guest).booking)
        val update = request.copy(headcount = 2, requestId = UUID.randomUUID())
        val revised = bookings.revise(id, owner, booking.revision, update)
        assertThrows<IllegalStateException> { bookings.cancelBooking(id, owner, booking.revision) }
        bookings.cancelBooking(id, owner, revised.revision)
        assertEquals(PartyStage.SELECTED, parties.status(id, guest).stage)
        assertThrows<IllegalStateException> { bookings.reviewBooking(revised.ref, guest) }
        val current = update.copy(scheduledAt = Instant.EPOCH, requestId = UUID.randomUUID())
        val ref = bookings.confirm(id, owner, current).ref
        assertThrows<IllegalStateException> { bookings.confirmCompletion(revised.ref, guest) }
        assertFalse(parties.status(id, guest).canReview)
        bookings.confirmCompletion(ref, guest)
        assertTrue(parties.status(id, guest).canReview)
        assertFalse(parties.status(id, owner).canReview)
        assertEquals(parties.status(id, owner).stage, parties.status(id, guest).stage)
    }

    @Test
    fun `같은 조건으로 다시 예약해도 예전 취소와 수정 요청은 거절한다`() {
        join()
        val round = parties.recommend(id, owner, themes.take(1)).roundId
        parties.selectOnly(id, owner, round)
        val request = BookingRequest(round, venue.id, Instant.parse("2100-01-01T00:00:00Z"), 2, UUID.randomUUID())
        val old = bookings.confirm(id, owner, request)
        bookings.cancelBooking(id, owner, old.revision)
        assertThrows<IllegalStateException> { bookings.confirm(id, owner, request) }
        assertNull(parties.status(id, owner).booking)
        val current = bookings.confirm(id, owner, request.copy(requestId = UUID.randomUUID()))
        assertEquals(old.details, current.details)
        assertThrows<IllegalStateException> { bookings.cancelBooking(id, owner, old.revision) }
        assertThrows<IllegalStateException> { bookings.revise(id, owner, old.revision, request) }
        assertEquals(current, parties.status(id, guest).booking)
        bookings.cancelBooking(id, owner, current.revision)
        val next = parties.recommend(id, owner, themes.takeLast(1), round).roundId
        parties.selectOnly(id, owner, next)
        val nextRequest = request.copy(roundId = next, requestId = UUID.randomUUID())
        val replacement = bookings.confirm(id, owner, nextRequest)
        assertThrows<IllegalStateException> { bookings.cancelBooking(id, owner, current.revision) }
        assertEquals(replacement, parties.status(id, owner).booking)
    }

    @Test
    fun `테마 소요 시간이 끝나야 후기와 개인 기록을 한 번씩 쓸 수 있다`() {
        join()
        val theme = themes.first()
        db.update("update theme set duration_seconds=3600 where id=?", theme.value)
        val round = parties.recommend(id, owner, listOf(theme)).roundId
        parties.selectOnly(id, owner, round)
        val request = BookingRequest(round, venue.id, Instant.now().minusSeconds(60), 2, UUID.randomUUID())
        val ref = bookings.confirm(id, owner, request).ref
        db.update("update theme set duration_seconds=1 where id=?", theme.value)
        val draft = PostDraft(UUID.randomUUID(), "후기", "본문", 8)
        assertThrows<IllegalStateException> { community.publish(owner, draft, ref) }
        assertThrows<IllegalStateException> { bookings.confirmCompletion(ref, owner) }
        db.update("update booking set scheduled_at=clock_timestamp()-interval '1 hour' where party_id=?", id.value)
        assertEquals(PartyStage.PLAYED, parties.status(id, owner).stage)
        assertNull(community.averageStars(theme))
        community.publish(owner, draft, ref)
        assertThrows<DataIntegrityViolationException> {
            community.publish(owner, draft.copy(requestId = UUID.randomUUID()), ref)
        }
        val manual = draft.copy(requestId = UUID.randomUUID(), manualTheme = theme, halfStars = 9)
        community.publish(guest, manual)
        assertEquals(4.5, community.averageStars(theme))
        assertThrows<IllegalArgumentException> { community.publish(guest, manual.copy(halfStars = 6)) }
        assertThrows<IllegalArgumentException> { community.publish(guest, manual.copy(halfStars = null)) }
        assertThrows<IllegalArgumentException> { draft.copy(halfStars = 11) }
        assertThrows<IllegalArgumentException> { draft.copy(body = "a".repeat(3001)) }
        assertThrows<IllegalArgumentException> { records.record(owner, ref, Performance(10, 20, 0)) }
        records.record(owner, ref, Performance(null, 30, 1))
        val success = records.list(owner).single()
        assertEquals(3570, success.performance.elapsedSeconds)
        assertThrows<DataIntegrityViolationException> { records.record(owner, ref, Performance(10, null, 1)) }
        records.record(guest, ref, Performance(null, null, 2, escaped = false))
        val failure = records.list(guest).single()
        assertNull(failure.performance.elapsedSeconds)
        assertThrows<IllegalArgumentException> { Performance(10, null, 2, escaped = false) }
    }

    private fun <T, R : Any> concurrently(
        inputs: List<T>,
        action: (T) -> R,
    ): List<Result<R>> {
        val barrier = CyclicBarrier(inputs.size)
        val pool = Executors.newFixedThreadPool(inputs.size)
        try {
            val tasks =
                inputs.map { input ->
                    pool.submit<Result<R>> {
                        runCatching {
                            checkNotNull(
                                TransactionTemplate(manager).execute {
                                    db.queryForObject("select pg_backend_pid()", Int::class.java)
                                    barrier.await(TIMEOUT_SECONDS, TimeUnit.SECONDS)
                                    action(input)
                                },
                            )
                        }
                    }
                }
            return tasks.map { it.get(TIMEOUT_SECONDS, TimeUnit.SECONDS) }
        } finally {
            pool.shutdownNow()
        }
    }

    private companion object {
        const val TIMEOUT_SECONDS = 10L
    }
}
