// 대표 합성 데이터 환경에서 홈과 테마 탐색 API의 응답 시간(ms), SQL 실행 수, HikariCP 풀 상태를 측정한다.
package com.roomaround.view

import com.roomaround.TestcontainersConfiguration
import com.roomaround.catalog.CatalogBatch
import com.roomaround.catalog.CatalogIngestion
import com.roomaround.catalog.FearLevel
import com.roomaround.catalog.RegionInput
import com.roomaround.catalog.Theme
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.ThemeInput
import com.roomaround.catalog.Venue
import com.roomaround.catalog.VenueId
import com.roomaround.catalog.VenueInput
import com.roomaround.catalog.VerifiedSource
import com.roomaround.community.ManualReviewInput
import com.roomaround.community.PostPublishInput
import com.roomaround.community.Posts
import com.roomaround.community.RecruitmentSpec
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberId
import com.roomaround.member.MemberTestSessions
import com.roomaround.member.Members
import com.roomaround.member.Preferences
import com.roomaround.party.Parties
import com.zaxxer.hikari.HikariDataSource
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.beans.factory.annotation.Autowired
import org.springframework.beans.factory.config.BeanPostProcessor
import org.springframework.boot.test.context.SpringBootTest
import org.springframework.boot.test.context.TestConfiguration
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Import
import org.springframework.jdbc.core.JdbcTemplate
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.transaction.support.TransactionTemplate
import tools.jackson.databind.ObjectMapper
import java.lang.reflect.Proxy
import java.sql.Connection
import java.sql.PreparedStatement
import java.sql.Statement
import java.time.Instant
import java.time.temporal.ChronoUnit
import java.util.Locale
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import javax.sql.DataSource
import kotlin.math.ceil

internal object SqlQueryCounter {
    private val counter = ThreadLocal.withInitial { AtomicInteger(0) }

    fun reset() {
        counter.get().set(0)
    }

    fun increment() {
        counter.get().incrementAndGet()
    }

    fun count(): Int = counter.get().get()
}

@TestConfiguration(proxyBeanMethods = false)
internal class SqlCountingDataSourceConfig {
    @Bean
    fun sqlCountingPostProcessor(): BeanPostProcessor =
        object : BeanPostProcessor {
            override fun postProcessAfterInitialization(
                bean: Any,
                beanName: String,
            ): Any {
                if (bean !is DataSource || beanName != "dataSource") return bean
                return Proxy.newProxyInstance(
                    bean.javaClass.classLoader,
                    arrayOf(DataSource::class.java),
                ) { _, method, args ->
                    val result = if (args == null) method.invoke(bean) else method.invoke(bean, *args)
                    if (method.name == "getConnection" && result is Connection) {
                        wrapConnection(result)
                    } else {
                        result
                    }
                }
            }
        }

    private fun wrapConnection(connection: Connection): Connection =
        Proxy.newProxyInstance(
            connection.javaClass.classLoader,
            arrayOf(Connection::class.java),
        ) { _, method, args ->
            val result = if (args == null) method.invoke(connection) else method.invoke(connection, *args)
            when (result) {
                is PreparedStatement -> wrapStatement(result, PreparedStatement::class.java)
                is Statement -> wrapStatement(result, Statement::class.java)
                else -> result
            }
        } as Connection

    private fun <T : Statement> wrapStatement(
        statement: T,
        iface: Class<T>,
    ): T =
        Proxy.newProxyInstance(
            statement.javaClass.classLoader,
            arrayOf(iface),
        ) { _, method, args ->
            if (method.name == "execute" || method.name == "executeQuery" || method.name == "executeUpdate") {
                SqlQueryCounter.increment()
            }
            if (args == null) method.invoke(statement) else method.invoke(statement, *args)
        } as T
}

@Import(TestcontainersConfiguration::class, MemberTestSessions::class, SqlCountingDataSourceConfig::class)
@SpringBootTest
@AutoConfigureMockMvc
internal class ReleaseFlowPerformanceTest {
    @Autowired private lateinit var mvc: MockMvc

    @Autowired private lateinit var mapper: ObjectMapper

    @Autowired private lateinit var db: JdbcTemplate

    @Autowired private lateinit var tx: TransactionTemplate

    @Autowired private lateinit var sessions: MemberTestSessions

    @Autowired private lateinit var ingestion: CatalogIngestion

    @Autowired private lateinit var members: Members

    @Autowired private lateinit var parties: Parties

    @Autowired private lateinit var posts: Posts

    @Autowired private lateinit var themeReviews: ThemeReviews

    @Autowired private lateinit var dataSource: DataSource

    @Test
    fun `대표 데이터 환경에서 홈과 테마 탐색의 응답 시간, SQL 실행 수, HikariCP 풀 상태를 측정한다`() {
        val viewer = seedRepresentativeDataset()
        val token = sessions.accessToken(viewer.memberId.value)

        val metrics =
            listOf(
                measureHome(token),
                measureThemesAuth(token),
                measureThemesGuest(viewer.region),
            )
        metrics.forEach { m ->
            println(
                "PERF_METRIC label=\"${m.label}\" runs=${m.latenciesMs.size} " +
                    "minMs=${fmt(m.minMs)} p50Ms=${fmt(m.p50Ms)} p95Ms=${fmt(m.p95Ms)} maxMs=${fmt(m.maxMs)} " +
                    "sqlMin=${m.sqlMin} sqlMax=${m.sqlMax} " +
                    "poolActive=${m.poolActive} poolIdle=${m.poolIdle} poolTotal=${m.poolTotal} " +
                    "poolWaiting=${m.poolWaiting}",
            )
            assertTrue(m.poolWaiting == 0, "HikariCP connection wait detected for ${m.label}")
        }
    }

    private fun measureHome(token: String): EndpointMetrics =
        measureEndpoint("GET /api/v1/home (auth)", warmup = 3, iterations = 20) {
            val res =
                mvc
                    .get("/api/v1/home") { header("Authorization", "Bearer $token") }
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response
            val body = mapper.readTree(res.contentAsString)
            assertTrue(body["parties"].values().isNotEmpty())
            assertTrue(body["recruitments"].values().isNotEmpty())
        }

    private fun measureThemesAuth(token: String): EndpointMetrics =
        measureEndpoint("GET /api/v1/themes?limit=20 (auth)", warmup = 3, iterations = 20) {
            val res =
                mvc
                    .get("/api/v1/themes?limit=20") { header("Authorization", "Bearer $token") }
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response
            val body = mapper.readTree(res.contentAsString)
            assertEquals(20, body["items"].values().size)
        }

    private fun measureThemesGuest(region: String): EndpointMetrics =
        measureEndpoint("GET /api/v1/themes?regions=$region&limit=20 (guest)", warmup = 3, iterations = 20) {
            val res =
                mvc
                    .get("/api/v1/themes?regions=$region&limit=20")
                    .andExpect { status { isOk() } }
                    .andReturn()
                    .response
            val body = mapper.readTree(res.contentAsString)
            assertEquals(10, body["items"].values().size)
        }

    private fun seedCatalogThemes(runId: String): Pair<List<String>, List<ThemeInput>> {
        val regions = listOf("PERF-R1-$runId", "PERF-R2-$runId", "PERF-R3-$runId")
        val source = VerifiedSource("https://example.org/perf-source", Instant.parse("2026-01-01T00:00:00Z"))
        val venues =
            regions.flatMapIndexed { rIdx, rCode ->
                (1..2).map { vIdx ->
                    VenueInput(Venue(VenueId(UUID.randomUUID()), "성능매장-$rIdx-$vIdx", rCode), "테스트 주소", source)
                }
            }
        val themes =
            venues.flatMapIndexed { vIdx, venueInput ->
                (1..5).map { tIdx ->
                    ThemeInput(
                        theme = Theme(ThemeId(UUID.randomUUID()), venueInput.venue.id, "성능테마-$vIdx-$tIdx", 3600),
                        players = 2..4,
                        source = source,
                        genres = setOf(if (tIdx % 2 == 0) "추리" else "모험"),
                        difficulty = if (tIdx % 2 == 0) "보통" else "어려움",
                        fear = FearLevel.LOW,
                        description = "대표 성능 측정용 합성 테마",
                        imageUrl = "https://example.org/perf-theme-$vIdx-$tIdx.png",
                    )
                }
            }
        ingestion.upsert(CatalogBatch(regions.map { RegionInput(it, "성능지역-$it") }, venues, themes))
        return regions to themes
    }

    private fun seedRepresentativeDataset(): PerfFixture {
        val runId = UUID.randomUUID().toString().take(6)
        val (regions, themes) = seedCatalogThemes(runId)

        val viewer = activeMember("성능주인공$runId")
        val authors = (1..4).map { activeMember("성능작성${it}$runId") }
        members.setPreferences(
            viewer,
            Preferences(
                regions = setOf(regions.first()),
                genres = setOf("추리"),
                difficulties = setOf("보통"),
                fear = "낮음",
            ),
        )
        themes.take(5).forEach { members.bookmark(viewer, it.theme.id, saved = true) }

        val future = Instant.now().plus(5, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS)
        repeat(8) { idx ->
            tx.execute { parties.create(viewer, capacity = 4, expectedAt = future.plusSeconds(idx * 3600L)) }
        }
        repeat(15) { idx ->
            val author = authors[idx % authors.size]
            val theme = themes[idx % themes.size].theme.id
            posts.publish(
                author,
                PostPublishInput(
                    requestId = UUID.randomUUID(),
                    title = "성능 모집글 $idx",
                    body = "대표 성능 측정용 모집 본문 $idx",
                    recruitment = RecruitmentSpec(theme, future.plusSeconds(idx * 1800L), additionalPlayers = 2),
                ),
            )
        }
        repeat(24) { idx ->
            val author = authors[idx % authors.size]
            val theme = themes[idx % themes.size].theme.id
            themeReviews.writeManual(
                author,
                theme,
                ManualReviewInput(UUID.randomUUID(), "성능 후기 $idx", "후기 본문 $idx", halfStars = 7 + (idx % 4)),
            )
        }
        return PerfFixture(viewer, regions.first())
    }

    private fun activeMember(nickname: String): MemberId {
        val id = UUID.randomUUID()
        db.update(
            "insert into member_account(id, nickname, avatar, email, auth_status) values (?, ?, ?, ?, 'ACTIVE')",
            id,
            nickname.take(16),
            "https://example.org/avatar/$id.png",
            "$id@example.org",
        )
        return MemberId(id)
    }

    private fun measureEndpoint(
        label: String,
        warmup: Int,
        iterations: Int,
        block: () -> Unit,
    ): EndpointMetrics {
        repeat(warmup) { block() }
        val latencies = mutableListOf<Double>()
        val sqlCounts = mutableListOf<Int>()
        repeat(iterations) {
            SqlQueryCounter.reset()
            val start = System.nanoTime()
            block()
            val elapsedMs = (System.nanoTime() - start) / 1_000_000.0
            latencies.add(elapsedMs)
            sqlCounts.add(SqlQueryCounter.count())
        }
        val sorted = latencies.sorted()
        val pool = findHikariPool()
        return EndpointMetrics(
            label = label,
            latenciesMs = sorted,
            minMs = sorted.first(),
            p50Ms = sorted[sorted.size / 2],
            p95Ms = sorted[(ceil(sorted.size * 0.95).toInt() - 1).coerceIn(0, sorted.lastIndex)],
            maxMs = sorted.last(),
            sqlMin = sqlCounts.min(),
            sqlMax = sqlCounts.max(),
            poolActive = pool?.activeConnections ?: -1,
            poolIdle = pool?.idleConnections ?: -1,
            poolTotal = pool?.totalConnections ?: -1,
            poolWaiting = pool?.threadsAwaitingConnection ?: -1,
        )
    }

    private fun findHikariPool() =
        (dataSource as? HikariDataSource)?.hikariPoolMXBean
            ?: run {
                val target =
                    if (Proxy.isProxyClass(dataSource.javaClass)) {
                        try {
                            dataSource.unwrap(HikariDataSource::class.java)
                        } catch (_: Exception) {
                            null
                        }
                    } else {
                        null
                    }
                target?.hikariPoolMXBean
            }

    private fun fmt(value: Double): String = String.format(Locale.ROOT, "%.2f", value)

    private data class PerfFixture(
        val memberId: MemberId,
        val region: String,
    )

    private data class EndpointMetrics(
        val label: String,
        val latenciesMs: List<Double>,
        val minMs: Double,
        val p50Ms: Double,
        val p95Ms: Double,
        val maxMs: Double,
        val sqlMin: Int,
        val sqlMax: Int,
        val poolActive: Int,
        val poolIdle: Int,
        val poolTotal: Int,
        val poolWaiting: Int,
    )
}
