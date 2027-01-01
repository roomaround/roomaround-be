// 격리된 PostgreSQL에서 파티 조건과 공개 화면의 권한 및 정렬을 검증한다.
package com.roomaround.party

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.community.Community
import com.roomaround.community.PostDraft
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.PublicMemberProfile
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import com.roomaround.play.PlayRecords
import com.roomaround.view.NextAction
import com.roomaround.view.PartyProfiles
import com.roomaround.view.PartyScreens
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.context.annotation.Import
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import java.time.Instant
import java.util.UUID

@Import(TestcontainersConfiguration::class)
@SpringBootTest(properties = ["springdoc.api-docs.enabled=true"])
class PartyScreensTest {
    @Autowired private lateinit var members: Members

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var management: PartyManagement

    @Autowired private lateinit var screens: PartyScreens

    @Autowired private lateinit var manager: PlatformTransactionManager

    @Autowired private lateinit var community: Community

    @Autowired private lateinit var bookings: Bookings

    @Autowired private lateinit var records: PlayRecords

    @Autowired private lateinit var snapshots: PartySnapshots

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
    fun `유효하지 않은 조건은 키를 소비하지 않고 참여자만 파티를 본다`() {
        val key = UUID.randomUUID()
        val invalid =
            listOf(
                input.copy(expectedAt = Instant.EPOCH),
                input.copy(capacity = 5),
                input.copy(capacity = 9),
                input.copy(name = " "),
                input.copy(criteria = input.criteria.copy(regions = listOf("없는지역"))),
            )
        invalid.forEach { request ->
            assertThrows<IllegalArgumentException> { management.create(owner, key, request, filters) }
        }
        val created = management.create(owner, key, input.copy(capacity = 4), filters)
        assertThrows<PartyMissing> { screens.detail(guest, created, profiles) }
        assertThrows<PartyMissing> { management.edit(created, guest, input, filters, null) }
        assertThrows<PartyMissing> { management.edit(PartyId(UUID.randomUUID()), guest, input, filters, null) }
        assertTrue(screens.mine(guest, profiles).items.isEmpty())
    }

    @Test
    fun `방장의 조건 변경은 확인 후 이전 후보 전체를 닫고 투표 중에는 거절한다`() {
        join()
        assertThrows<OwnerRequired> { management.edit(id, guest, input, filters, null) }
        assertThrows<IllegalArgumentException> { management.edit(id, owner, input.copy(capacity = 1), filters, null) }
        management.edit(id, owner, input, filters, null)
        val old = parties.recommend(id, owner, themes)
        val current = parties.recommend(id, owner, themes, old.roundId)
        management.edit(id, owner, input.copy(name = "새 이름"), filters, null)
        val changed = input.copy(criteria = input.criteria.copy(genres = emptyList()))
        assertThrows<CandidateConfirmationRequired> { management.edit(id, owner, changed, filters, null) }
        assertEquals(
            current.roundId,
            screens
                .detail(owner, id, profiles)
                .snapshot.status.recommendation
                ?.roundId,
        )
        assertThrows<CandidateConfirmationRequired> { management.edit(id, owner, changed, filters, old.roundId) }
        management.edit(id, owner, changed, filters, current.roundId)
        assertNull(parties.status(id, owner).recommendation)
        val round = parties.recommend(id, owner, themes)
        parties.startVote(id, owner, round.roundId)
        assertThrows<IllegalStateException> { management.edit(id, owner, input, filters, round.roundId) }
        parties.vote(id, guest, round.roundId, themes.first())
        assertEquals(NextAction.NONE, screens.detail(guest, id, profiles).card.nextAction)
        val card = screens.detail(owner, id, profiles).card
        assertEquals(NextAction.VOTE, card.nextAction)
        assertEquals(VoteProgress(1, 2), card.voteProgress)
    }

    @Test
    fun `내 할 일을 일정보다 우선하고 미리보기와 상세 인원을 구분한다`() {
        join()
        val later = parties.create(guest, 4, input.expectedAt.plusSeconds(1))
        listOf(owner, member(), member()).forEach {
            invitations.answer(it, invitations.invite(later, guest, it).id, Reply.ACCEPTED)
        }
        val sooner = parties.create(guest, 1, input.expectedAt)
        val page = screens.mine(guest, profiles, 2)
        assertEquals(listOf(sooner, later), page.items.map { it.card.id })
        assertEquals(
            3,
            page.items
                .last()
                .memberPreview.size,
        )
        assertEquals(
            guest.value,
            page.items
                .last()
                .memberPreview
                .first()
                .id,
        )
        assertEquals(4, screens.detail(guest, later, profiles).members.size)
        val last = screens.mine(guest, profiles, 2, page.nextCursor)
        assertEquals(
            id,
            last.items
                .single()
                .card.id,
        )
        assertNull(last.nextCursor)
        val ready = screens.mine(guest, profiles, stage = PartyStage.READY)
        assertEquals(listOf(sooner, later, id), ready.items.map { it.card.id })
        val changed = input.copy(capacity = 4, expectedAt = input.expectedAt.plusSeconds(2))
        management.edit(later, guest, changed, filters, null)
        assertThrows<IllegalArgumentException> { screens.mine(guest, profiles, 2, page.nextCursor) }
        val expandable = parties.create(guest, 1, input.expectedAt.plusSeconds(3))
        val expanded = input.copy(capacity = 4, expectedAt = input.expectedAt.plusSeconds(3))
        management.edit(expandable, guest, expanded, filters, null)
        val recruiting = screens.mine(guest, profiles, 1, stage = PartyStage.RECRUITING)
        assertEquals(
            expandable,
            recruiting.items
                .single()
                .card.id,
        )
    }

    @Test
    fun `상세 조회 중 작성된 후기는 다음 조회에서 보인다`() {
        join()
        val round = parties.recommend(id, owner, themes.take(1)).roundId
        parties.selectOnly(id, owner, round)
        val request = BookingRequest(round, venue.id, Instant.EPOCH, 2, UUID.randomUUID())
        val ref = bookings.confirm(id, owner, request).ref
        bookings.confirmCompletion(ref, owner)
        val draft = PostDraft(UUID.randomUUID(), "제목", "본문", 9)
        val concurrentProfiles =
            PartyProfiles { ids ->
                val writer = TransactionTemplate(manager)
                writer.propagationBehavior = TransactionTemplate.PROPAGATION_REQUIRES_NEW
                writer.execute { community.publish(owner, draft, ref) }
                profiles.find(ids)
            }
        assertTrue(screens.detail(owner, id, concurrentProfiles).needsReview)
        val after = screens.detail(owner, id, profiles)
        assertFalse(after.needsReview)
        assertNull(after.card.voteProgress)
    }

    @Test
    fun `파티 후기 일괄 조회와 기록 존재 확인은 작성자와 파티 범위를 보존한다`() {
        join()
        val solo = parties.create(owner, 1, input.expectedAt.plusSeconds(1))
        val ready = parties.create(owner, 1, input.expectedAt)
        val shared = completeBooking(id, 2)
        val personal = completeBooking(solo, 1)
        bookings.confirmCompletion(shared.ref, guest)
        val performance = Performance(100, 50, 0)
        community.publish(guest, PostDraft(UUID.randomUUID(), "후기", "본문", 9), shared.ref)
        community.publish(owner, PostDraft(UUID.randomUUID(), "후기", "본문", 9), personal.ref)
        community.publish(owner, PostDraft(UUID.randomUUID(), "직접 후기", "본문", 9, themes.first()))
        records.record(guest, shared.ref, performance)
        records.record(owner, personal.ref, performance)
        records.recordManual(owner, shared.details, performance)

        val missing = PartyId(UUID.randomUUID())
        val requested = setOf(id, solo, ready, missing)
        assertEquals(setOf(solo), community.reviewedParties(owner, requested))
        assertEquals(setOf(id), community.reviewedParties(guest, requested))
        assertTrue(community.reviewedParties(owner, emptySet()).isEmpty())
        assertTrue(community.reviewedParties(owner, setOf(id, missing)).isEmpty())
        assertFalse(records.hasPartyRecord(owner, id))
        assertTrue(records.hasPartyRecord(owner, solo))
        assertTrue(records.hasPartyRecord(guest, id))
        assertFalse(records.hasPartyRecord(guest, solo))
        assertFalse(records.hasPartyRecord(owner, missing))
        verifyLookupBoundary(solo, ready)
    }

    private fun completeBooking(
        party: PartyId,
        count: Int,
    ): Booking {
        val round = parties.recommend(party, owner, themes.take(1)).roundId
        parties.selectOnly(party, owner, round)
        val request = BookingRequest(round, venue.id, Instant.EPOCH, count, UUID.randomUUID())
        val booking = bookings.confirm(party, owner, request)
        bookings.confirmCompletion(booking.ref, owner)
        return booking
    }

    private fun verifyLookupBoundary(
        solo: PartyId,
        ready: PartyId,
    ) {
        val batches = mutableListOf<Set<PartyId>>()
        val recordLookups = mutableListOf<Pair<MemberId, PartyId>>()
        val countedCommunity =
            object : Community by community {
                override fun reviewedParties(
                    actor: MemberId,
                    parties: Set<PartyId>,
                ): Set<PartyId> {
                    batches.add(parties)
                    return community.reviewedParties(actor, parties)
                }

                override fun reviewed(
                    actor: MemberId,
                    party: PartyId,
                ): Boolean = error("목록에서는 단건 후기 조회를 사용하지 않는다")
            }
        val countedRecords =
            object : PlayRecords by records {
                override fun hasPartyRecord(
                    actor: MemberId,
                    party: PartyId,
                ): Boolean {
                    recordLookups.add(actor to party)
                    return records.hasPartyRecord(actor, party)
                }

                override fun list(actor: MemberId): List<PlayRecord> = error("상세에서는 전체 기록을 읽지 않는다")
            }
        val listView = PartyScreens(snapshots, countedCommunity, countedRecords)
        val detailView = PartyScreens(snapshots, community, countedRecords)
        val read =
            TransactionTemplate(manager).apply {
                isolationLevel = TransactionTemplate.ISOLATION_REPEATABLE_READ
                isReadOnly = true
            }
        read.execute {
            val first = listView.mine(owner, profiles, 1, stage = PartyStage.BOOKED)
            val firstCard = first.items.single().card
            assertEquals(id, firstCard.id)
            assertEquals(NextAction.REVIEW, firstCard.nextAction)
            assertEquals(listOf(setOf(id, solo)), batches)
            val second = listView.mine(owner, profiles, 1, first.nextCursor, PartyStage.BOOKED)
            val secondCard = second.items.single().card
            assertEquals(solo, secondCard.id)
            assertEquals(NextAction.NONE, secondCard.nextAction)
            assertNull(second.nextCursor)
            assertEquals(listOf(setOf(id, solo), setOf(id, solo)), batches)

            assertEquals(
                ready,
                listView
                    .mine(owner, profiles, stage = PartyStage.READY)
                    .items
                    .single()
                    .card.id,
            )
            assertEquals(2, batches.size)
            assertFalse(detailView.detail(owner, id, profiles).hasRecord)
            assertTrue(detailView.detail(owner, solo, profiles).hasRecord)
            assertFalse(detailView.detail(owner, ready, profiles).hasRecord)
            assertEquals(listOf(owner to id, owner to solo), recordLookups)
        }
    }

    private fun join() {
        invitations.answer(guest, invitations.invite(id, owner, guest).id, Reply.ACCEPTED)
    }
}
