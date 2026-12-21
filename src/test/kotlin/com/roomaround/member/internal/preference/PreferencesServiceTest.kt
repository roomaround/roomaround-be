// 격리한 PostgreSQL에서 취향 교체의 원자성과 회원 및 투표 간 경계를 검증한다.
package com.roomaround.member.internal.preference

import com.roomaround.api.ApiFailure
import com.roomaround.catalog.Affinity
import com.roomaround.catalog.Catalog
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeOption
import com.roomaround.catalog.ThemeRanking
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.party.Invitations
import com.roomaround.party.Parties
import com.roomaround.party.PollResult
import com.roomaround.party.Reply
import org.awaitility.Awaitility.await
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.security.oauth2.core.DefaultOAuth2AuthenticatedPrincipal
import org.springframework.transaction.PlatformTransactionManager
import org.springframework.transaction.support.TransactionTemplate
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@SpringBootTest
internal class PreferencesServiceTest {
    @TestConfiguration(proxyBeanMethods = false)
    class Database {
        @Bean
        @ServiceConnection
        fun postgres(): PostgreSQLContainer =
            PostgreSQLContainer("postgres:17-alpine").apply {
                System.getenv("AO_SESSION_ID")?.let { withLabel("ao.session", it) }
            }
    }

    @Autowired private lateinit var service: PreferencesService

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var invitations: Invitations

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var manager: PlatformTransactionManager

    private val venue = Venue(VenueId(UUID.randomUUID()), "지점", "SEOUL-MAPO")
    private val input = PreferenceInput(listOf("추리"), listOf("보통"), "낮음", listOf(venue.region))
    private val any = listOf("상관없음")

    private fun member(): MemberId {
        val id = MemberId(UUID.randomUUID())
        members.register(Identity("test", id.value.toString()), Member(id, "M" + id.value.toString().take(14)))
        db.update(
            "update member_account set auth_status='ACTIVE', email=? where id=?",
            "${id.value}@example.org",
            id.value,
        )
        return id
    }

    private fun MemberId.principal(): DefaultOAuth2AuthenticatedPrincipal {
        val attributes = mapOf("sub" to value.toString())
        return DefaultOAuth2AuthenticatedPrincipal(attributes, emptyList())
    }

    @Test
    fun `건너뛴 취향은 null이고 본인만 전체 교체한다`() {
        val me = member().principal()
        val other = member().principal()
        catalog.register(venue)
        assertNull(service.myPreferences(me))
        val original = Preferences(setOf("추리"), setOf("보통"), "낮음", setOf(venue.region))
        assertEquals(original, service.savePreferences(other, input))
        assertNull(service.myPreferences(me))
        service.savePreferences(me, input)
        val replacement = PreferenceInput(any, emptyList(), "상관없음", any)
        val expected = Preferences(any.toSet(), emptySet(), "상관없음", emptySet())
        assertEquals(expected, service.savePreferences(me, replacement))
        assertEquals(expected, service.myPreferences(me))
        assertEquals(original, service.myPreferences(other))
    }

    @Test
    fun `등록되지 않은 지역이 섞이면 앞서 변경한 분류와 지역도 복원한다`() {
        val me = member().principal()
        catalog.register(venue)
        val before = service.savePreferences(me, input)
        val invalid = input.copy(fear = "높음", regions = listOf(venue.region, "NO-SUCH-REGION"))
        val failure = assertThrows<IllegalArgumentException> { service.savePreferences(me, invalid) }
        assertEquals("INVALID_REGION", failure.message)
        assertEquals(before, service.myPreferences(me))
    }

    @Test
    fun `분류와 지역의 혼합 선택 및 잘못된 값은 저장하지 않는다`() {
        val me = member().principal()
        catalog.register(venue)
        listOf(
            input.copy(genres = any + "추리"),
            input.copy(difficulties = any + "보통"),
            input.copy(regions = any + venue.region),
            input.copy(genres = listOf("추리", "추리")),
            input.copy(genres = listOf("미확인")),
            input.copy(difficulties = listOf("Unknown")),
            input.copy(difficulties = listOf(" ")),
            input.copy(fear = "매우 높음"),
            input.copy(regions = listOf("A".repeat(65))),
            input.copy(genres = List(51) { "장르$it" }),
        ).forEach { invalid ->
            assertThrows<IllegalArgumentException> { service.savePreferences(me, invalid) }
        }
        assertNull(service.myPreferences(me))
    }

    @Test
    fun `동시에 제출된 비표준 공포도는 정규 값으로 교체된 뒤 거절된다`() {
        val me = member()
        val principal = me.principal()
        catalog.register(venue)
        val legacy = input.copy(fear = "매우 높음")
        members.setPreferences(me, Preferences(setOf("추리"), setOf("보통"), legacy.fear, setOf(venue.region)))
        Executors.newSingleThreadExecutor().use { pool ->
            val pending =
                TransactionTemplate(manager).execute {
                    service.savePreferences(principal, input)
                    val submission =
                        pool.submit<IllegalArgumentException> {
                            assertThrows<IllegalArgumentException> { service.savePreferences(principal, legacy) }
                        }
                    await().pollInSameThread().atMost(5, TimeUnit.SECONDS).until {
                        db.queryForObject(
                            """select exists(select 1 from pg_locks
                               where not granted and pg_backend_pid()=any(pg_blocking_pids(pid)))""",
                            Boolean::class.java,
                        ) == true
                    }
                    submission
                }
            checkNotNull(pending).get(5, TimeUnit.SECONDS)
        }
        assertEquals(input.fear, service.myPreferences(principal)?.fear)
    }

    @Test
    fun `비활성화된 회원의 진행 중 저장은 거절된다`() {
        val me = member()
        catalog.register(venue)
        val before = service.savePreferences(me.principal(), input)
        db.update("update member_account set auth_status='BLOCKED' where id=?", me.value)
        val failure = assertThrows<ApiFailure> { service.savePreferences(me.principal(), input.copy(fear = "높음")) }
        assertEquals("INVALID_TOKEN", failure.code)
        assertEquals(before, members.preferences(me))
    }

    @Test
    fun `저장된 취향을 새 개인 추천 계산에 사용하면 적합한 후보가 바뀐다`() {
        val me = member().principal()
        catalog.register(venue)
        val mystery =
            ThemeOption(ThemeId(UUID.randomUUID()), venue.region, 2..4, setOf("추리"), "보통", FearLevel.LOW.rank)
        val comedy =
            ThemeOption(ThemeId(UUID.randomUUID()), venue.region, 2..4, setOf("코미디"), "보통", FearLevel.HIGH.rank)
        val options = listOf(mystery, comedy)
        service.savePreferences(me, input)
        assertEquals(listOf(mystery.id), rank(me, options))
        service.savePreferences(me, input.copy(genres = listOf("코미디"), fear = "높음"))
        assertEquals(listOf(comedy.id, mystery.id), rank(me, options))
    }

    private fun rank(
        principal: DefaultOAuth2AuthenticatedPrincipal,
        options: List<ThemeOption>,
    ): List<ThemeId> {
        val taste = checkNotNull(service.myPreferences(principal))
        return ThemeRanking.personal(
            options,
            taste.regions,
            FearLevel.entries.find { it.label == taste.fear }?.rank,
            Affinity(taste.genres, taste.difficulties),
            emptySet(),
        )
    }

    @Test
    fun `열린 추천의 후보와 제출한 표는 취향을 저장해도 유지된다`() {
        val owner = member()
        val guest = member()
        val party = parties.create(owner, 2, Instant.parse("2100-01-01T00:00:00Z"))
        invitations.answer(guest, invitations.invite(party, owner, guest).id, Reply.ACCEPTED)
        catalog.register(venue)
        val themes =
            List(2) {
                val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "테마 $it")
                catalog.register(theme)
                theme.id
            }
        val round = parties.recommend(party, owner, themes).roundId
        parties.startVote(party, owner, round)
        assertEquals(PollResult.Voting, parties.vote(party, owner, round, themes.first()))

        service.savePreferences(owner.principal(), input)

        val current = checkNotNull(parties.status(party, owner).recommendation)
        assertEquals(round, current.roundId)
        assertEquals(themes.toSet(), current.candidates)
        assertTrue(parties.vote(party, guest, round, themes.last()) is PollResult.Tie)
    }
}
