// 카탈로그와 회원의 재사용 가능한 공개 조회를 격리 PostgreSQL에서 검증한다.
package com.roomaround.catalog

import com.roomaround.member.Identity
import com.roomaround.member.Member
import com.roomaround.member.MemberId
import com.roomaround.member.Members
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.testcontainers.service.connection.ServiceConnection
import org.springframework.context.annotation.Bean
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.transaction.annotation.Transactional
import org.testcontainers.postgresql.PostgreSQLContainer
import java.time.Instant
import java.util.UUID

@SpringBootTest
@Transactional
class SharedPublicReadsTest {
    @TestConfiguration(proxyBeanMethods = false)
    class Database {
        @Bean
        @ServiceConnection
        fun postgres() =
            PostgreSQLContainer("postgres:17-alpine").apply {
                System.getenv("AO_SESSION_ID")?.let { withLabel("ao.session", it) }
            }
    }

    @Autowired private lateinit var catalog: Catalog

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var filters: CatalogFilterProvider

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var profiles: PublicMemberProfiles

    @Autowired private lateinit var db: JdbcTemplate

    @Test
    fun `없는 회원과 비활성 회원을 제외하고 활성 공개 필드만 반환한다`() {
        val profilesByState =
            listOf("ACTIVE", "PENDING", "BLOCKED", "WITHDRAWN").associateWith { state ->
                val id = MemberId(UUID.randomUUID())
                Member(id, state, if (state == "ACTIVE") "https://example.org/avatar" else null).also { profile ->
                    members.register(Identity("test", id.value.toString()), profile)
                    db.update(
                        "update member_account set auth_status=?,email=? where id=?",
                        state,
                        "${id.value}@example.org",
                        id.value,
                    )
                }
            }
        val active = profilesByState.getValue("ACTIVE")
        val missing = MemberId(UUID.randomUUID())
        assertEquals(emptyMap<MemberId, PublicMemberProfile>(), profiles.findAll(emptySet()))
        assertEquals(
            mapOf(active.id to PublicMemberProfile(active.id.value, active.nickname, active.avatar)),
            profiles.findAll(profilesByState.values.map { it.id }.toSet() + missing),
        )
        db.update("update member_account set avatar=null,nickname=? where id=?", " 기존 이름 ", active.id.value)
        assertEquals(
            PublicMemberProfile(active.id.value, " 기존 이름 ", null),
            profiles.findAll(setOf(active.id))[active.id],
        )
    }

    @Test
    fun `미확인 테마를 인원과 분류에 넣지 않고 확인된 값만 반환한다`() {
        assertNull(filters.filters().maxCapacity)
        val venue = Venue(VenueId(UUID.randomUUID()), "지점", "MAPO")
        catalog.register(venue)
        catalog.register(Theme(ThemeId(UUID.randomUUID()), venue.id, "기존 테마"))
        assertEquals(emptyList<RegionInput>(), filters.filters().regions)
        assertNull(filters.filters().maxCapacity)

        val source = VerifiedSource("https://example.org/source", Instant.EPOCH)
        val theme = Theme(ThemeId(UUID.randomUUID()), venue.id, "검증 테마")
        val regions = listOf(RegionInput("SEOUL", "서울"), RegionInput("MAPO", "마포", "SEOUL"))
        ingestion.upsert(
            CatalogBatch(
                regions,
                listOf(VenueInput(venue, "서울 마포구", source)),
                listOf(ThemeInput(theme, 2..5, source, setOf("추리", "모험"), "보통")),
            ),
        )
        val options = filters.filters()
        assertEquals(regions.associateBy { it.code }, options.regions.associateBy { it.code })
        assertEquals(setOf("추리", "모험"), options.genres.toSet())
        assertEquals(listOf("보통"), options.difficulties)
        assertEquals(5, options.maxCapacity)
        assertEquals(FearLevel.entries.map { it.label }, options.fearLevels)
    }
}
