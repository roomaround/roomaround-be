// 공개 테마 후기 HTTP 계층의 게스트 허용, 인증, 파티 ID 마스킹, 검증과 멱등성 규칙을 단위 검증한다.
package com.roomaround.community.internal

import com.roomaround.api.CursorPage
import com.roomaround.api.CursorPages
import com.roomaround.api.CursorPosition
import com.roomaround.api.CursorRequest
import com.roomaround.api.internal.ApiErrors
import com.roomaround.catalog.PublicReview
import com.roomaround.catalog.PublicThemeReviews
import com.roomaround.catalog.ReviewStats
import com.roomaround.catalog.ThemeId
import com.roomaround.catalog.reviewScope
import com.roomaround.community.InvalidPostRequest
import com.roomaround.community.ManualReviewInput
import com.roomaround.community.PostAuthorRequired
import com.roomaround.community.PostMissing
import com.roomaround.community.PostStateConflict
import com.roomaround.community.ReviewEditInput
import com.roomaround.community.ReviewEntry
import com.roomaround.community.ReviewFrame
import com.roomaround.community.ThemeReviews
import com.roomaround.member.MemberId
import com.roomaround.member.PublicMemberProfile
import com.roomaround.member.PublicMemberProfiles
import com.roomaround.party.BookingRef
import com.roomaround.party.PartyId
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.springframework.core.MethodParameter
import org.springframework.http.MediaType
import org.springframework.security.core.GrantedAuthority
import org.springframework.security.oauth2.core.OAuth2AuthenticatedPrincipal
import org.springframework.test.web.servlet.MockMvc
import org.springframework.test.web.servlet.get
import org.springframework.test.web.servlet.post
import org.springframework.test.web.servlet.put
import org.springframework.test.web.servlet.setup.MockMvcBuilders
import org.springframework.web.bind.support.WebDataBinderFactory
import org.springframework.web.context.request.NativeWebRequest
import org.springframework.web.method.support.HandlerMethodArgumentResolver
import org.springframework.web.method.support.ModelAndViewContainer
import tools.jackson.databind.ObjectMapper
import java.time.Instant
import java.util.Base64
import java.util.UUID

internal class ThemeReviewHttpUnitTest {
    private val mapper = ObjectMapper()
    private val signingKey = Base64.getEncoder().encodeToString(ByteArray(32) { (it + 3).toByte() })
    private val pages = CursorPages(mapper, signingKey)

    private val author = MemberId(UUID.fromString("00000000-0000-4000-8000-000000000001"))
    private val participant = MemberId(UUID.fromString("00000000-0000-4000-8000-000000000002"))
    private val outsider = MemberId(UUID.fromString("00000000-0000-4000-8000-000000000003"))
    private val themeId = ThemeId(UUID.fromString("00000000-0000-4000-8000-000000000010"))
    private val otherThemeId = ThemeId(UUID.fromString("00000000-0000-4000-8000-000000000011"))
    private val partyId = PartyId(UUID.fromString("00000000-0000-4000-8000-000000000020"))

    private val profiles =
        FakeProfiles(
            mapOf(
                author to PublicMemberProfile(author.value, "방탈첫날", "https://example.org/a.png"),
                participant to PublicMemberProfile(participant.value, "함께탈출", null),
                outsider to PublicMemberProfile(outsider.value, "외부탐험", null),
            ),
        )
    private val store = FakeReviewStore(pages, profiles, setOf(themeId, otherThemeId), setOf(author, participant))
    private val mvc: MockMvc =
        MockMvcBuilders
            .standaloneSetup(ReviewHttpApi(store, store, profiles))
            .setControllerAdvice(ApiErrors())
            .setCustomArgumentResolvers(TestPrincipalResolver())
            .build()

    @Test
    fun `인증 없이 쓰기 수정 내 후기는 401이고 조회는 게스트 허용된다`() {
        val samplePostId = UUID.randomUUID()
        mvc.get("/api/v1/themes/${themeId.value}/reviews").andExpect {
            status { isOk() }
            jsonPath("$.items.length()") { value(0) }
            jsonPath("$.nextCursor") { value(null) }
        }
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                contentType = MediaType.APPLICATION_JSON
                content = reviewInputJson("제목", "본문", 9, UUID.randomUUID())
            }.andExpect {
                status { isUnauthorized() }
                header { string("WWW-Authenticate", "Bearer") }
                jsonPath("$.code") { value("AUTH_REQUIRED") }
            }
        mvc
            .put("/api/v1/reviews/$samplePostId") {
                contentType = MediaType.APPLICATION_JSON
                content = reviewTextJson("수정 제목", "수정 본문", 7)
            }.andExpect {
                status { isUnauthorized() }
                jsonPath("$.code") { value("AUTH_REQUIRED") }
            }
        mvc.get("/api/v1/members/me/reviews").andExpect {
            status { isUnauthorized() }
            jsonPath("$.code") { value("AUTH_REQUIRED") }
        }
    }

    @Test
    fun `직접 후기 작성은 201과 Location을 반환하고 멱등성 및 충돌을 처리한다`() {
        val requestId = UUID.randomUUID()
        val first =
            mvc
                .post("/api/v1/themes/${themeId.value}/reviews") {
                    header(MEMBER_HEADER, author.value.toString())
                    contentType = MediaType.APPLICATION_JSON
                    content = reviewInputJson("  사라진 열쇠  ", "  재밌었어요  ", 9, requestId)
                }.andExpect {
                    status { isCreated() }
                    header { exists("Location") }
                    jsonPath("$.review.themeId") { value(themeId.value.toString()) }
                    jsonPath("$.review.title") { value("사라진 열쇠") }
                    jsonPath("$.review.halfStars") { value(9) }
                    jsonPath("$.review.partyLinked") { value(false) }
                    jsonPath("$.body") { value("재밌었어요") }
                    jsonPath("$.mine") { value(true) }
                    jsonPath("$.partyId") { value(null) }
                }.andReturn()
                .response

        val createdId = mapper.readTree(first.contentAsByteArray)["review"]["postId"].asString()
        assertEquals("/api/v1/reviews/$createdId", first.getHeader("Location"))

        // 동일 요청 재전송은 같은 ID로 201 멱등 응답한다.
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewInputJson("사라진 열쇠", "재밌었어요", 9, requestId)
            }.andExpect {
                status { isCreated() }
                jsonPath("$.review.postId") { value(createdId) }
            }

        // 같은 requestId로 내용이 다르면 409 STATE_CONFLICT다.
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewInputJson("다른 제목", "재밌었어요", 9, requestId)
            }.andExpect {
                status { isConflict() }
                jsonPath("$.code") { value("STATE_CONFLICT") }
            }

        // 미등록 테마는 404 NOT_FOUND다.
        mvc
            .post("/api/v1/themes/${UUID.randomUUID()}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewInputJson("제목", "본문", 8, UUID.randomUUID())
            }.andExpect {
                status { isNotFound() }
                jsonPath("$.code") { value("NOT_FOUND") }
            }
    }

    @Test
    fun `후기 상세는 비참여자와 게스트에게 partyId를 숨기고 목록에는 본문과 partyId가 없다`() {
        val postId =
            store.seedPartyReview(
                author = author,
                themeId = themeId,
                partyId = partyId,
                title = "파티 후기",
                halfStars = 8,
            )

        // 목록 응답에는 body와 partyId 필드가 없다.
        val listJson =
            mvc
                .get("/api/v1/themes/${themeId.value}/reviews")
                .andExpect {
                    status { isOk() }
                    jsonPath("$.items.length()") { value(1) }
                    jsonPath("$.items[0].partyLinked") { value(true) }
                }.andReturn()
                .response
        val itemNode = mapper.readTree(listJson.contentAsByteArray)["items"][0]
        assertNull(itemNode.get("body"))
        assertNull(itemNode.get("partyId"))

        // 게스트: partyLinked=true, partyId=null, mine=false
        mvc.get("/api/v1/reviews/$postId").andExpect {
            status { isOk() }
            jsonPath("$.review.partyLinked") { value(true) }
            jsonPath("$.body") { value("상세에서만 보이는 본문") }
            jsonPath("$.mine") { value(false) }
            jsonPath("$.partyId") { value(null) }
        }

        // 비참여자: partyLinked=true, partyId=null, mine=false
        mvc
            .get("/api/v1/reviews/$postId") {
                header(MEMBER_HEADER, outsider.value.toString())
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.partyLinked") { value(true) }
                jsonPath("$.mine") { value(false) }
                jsonPath("$.partyId") { value(null) }
            }

        // 참여자: partyId 노출, mine=false
        mvc
            .get("/api/v1/reviews/$postId") {
                header(MEMBER_HEADER, participant.value.toString())
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.partyLinked") { value(true) }
                jsonPath("$.mine") { value(false) }
                jsonPath("$.partyId") { value(partyId.value.toString()) }
            }

        // 작성자: partyId 노출, mine=true
        mvc
            .get("/api/v1/reviews/$postId") {
                header(MEMBER_HEADER, author.value.toString())
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.partyLinked") { value(true) }
                jsonPath("$.mine") { value(true) }
                jsonPath("$.partyId") { value(partyId.value.toString()) }
            }
    }

    @Test
    fun `후기 수정은 작성자만 가능하고 테마와 파티 연결을 유지한다`() {
        val postId =
            store.seedPartyReview(
                author = author,
                themeId = themeId,
                partyId = partyId,
                title = "원본",
                halfStars = 6,
            )

        mvc
            .put("/api/v1/reviews/$postId") {
                header(MEMBER_HEADER, outsider.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewTextJson("남의 수정", "본문", 1)
            }.andExpect {
                status { isForbidden() }
                jsonPath("$.code") { value("FORBIDDEN") }
            }

        mvc
            .put("/api/v1/reviews/$postId") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewTextJson("수정 제목", "수정 본문", 10)
            }.andExpect {
                status { isOk() }
                jsonPath("$.review.title") { value("수정 제목") }
                jsonPath("$.body") { value("수정 본문") }
                jsonPath("$.review.halfStars") { value(10) }
                jsonPath("$.review.themeId") { value(themeId.value.toString()) }
                jsonPath("$.review.partyLinked") { value(true) }
                jsonPath("$.partyId") { value(partyId.value.toString()) }
            }
    }

    @Test
    fun `잘못된 별점, 제목, 본문, UUID와 변조 커서는 400을 반환한다`() {
        val requestId = UUID.randomUUID()
        listOf(0, 11, -1).forEach { stars ->
            mvc
                .post("/api/v1/themes/${themeId.value}/reviews") {
                    header(MEMBER_HEADER, author.value.toString())
                    contentType = MediaType.APPLICATION_JSON
                    content = reviewInputJson("제목", "본문", stars, requestId)
                }.andExpect {
                    status { isBadRequest() }
                    jsonPath("$.code") { value("INVALID_REQUEST") }
                }
        }
        // 문자열·소수 별점은 엄격 역직렬화에서 400으로 거부한다.
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = """{"title":"제목","body":"본문","halfStars":4.5,"requestId":"$requestId"}"""
            }.andExpect { status { isBadRequest() } }
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = """{"title":"제목","body":"본문","halfStars":"9","requestId":"$requestId"}"""
            }.andExpect { status { isBadRequest() } }
        mvc
            .post("/api/v1/themes/${themeId.value}/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                contentType = MediaType.APPLICATION_JSON
                content = reviewInputJson("   ", "본문", 9, requestId)
            }.andExpect { status { isBadRequest() } }
        mvc
            .get("/api/v1/themes/not-a-uuid/reviews")
            .andExpect { status { isBadRequest() } }
        mvc
            .get("/api/v1/themes/${themeId.value}/reviews") {
                param("cursor", "invalid-cursor")
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
        mvc
            .get("/api/v1/members/me/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                param("limit", "51")
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_REQUEST") }
            }
    }

    @Test
    fun `내 후기 목록은 직접 작성과 파티 후기를 최신순으로 반환하고 커서 범위를 검증한다`() {
        val partyPostId =
            store.seedPartyReview(
                author = author,
                themeId = themeId,
                partyId = partyId,
                title = "파티 후기",
                halfStars = 9,
            )
        val manualPostId =
            store
                .writeManual(
                    author,
                    otherThemeId,
                    ManualReviewInput(UUID.randomUUID(), "직접 후기", "본문", 7),
                ).postId

        val firstRes =
            mvc
                .get("/api/v1/members/me/reviews") {
                    header(MEMBER_HEADER, author.value.toString())
                    param("limit", "1")
                }.andExpect {
                    status { isOk() }
                    jsonPath("$.items.length()") { value(1) }
                    jsonPath("$.items[0].postId") { value(manualPostId.toString()) }
                    jsonPath("$.items[0].partyLinked") { value(false) }
                    jsonPath("$.nextCursor") { isString() }
                }.andReturn()
                .response
        val cursor = mapper.readTree(firstRes.contentAsByteArray)["nextCursor"].asString()
        assertFalse(cursor.isBlank())

        mvc
            .get("/api/v1/members/me/reviews") {
                header(MEMBER_HEADER, author.value.toString())
                param("cursor", cursor)
                param("limit", "1")
            }.andExpect {
                status { isOk() }
                jsonPath("$.items.length()") { value(1) }
                jsonPath("$.items[0].postId") { value(partyPostId.toString()) }
                jsonPath("$.items[0].partyLinked") { value(true) }
                jsonPath("$.nextCursor") { value(null) }
            }

        // 다른 회원의 커서를 사용하면 400 INVALID_CURSOR다.
        mvc
            .get("/api/v1/members/me/reviews") {
                header(MEMBER_HEADER, outsider.value.toString())
                param("cursor", cursor)
            }.andExpect {
                status { isBadRequest() }
                jsonPath("$.code") { value("INVALID_CURSOR") }
            }
        assertTrue(firstRes.contentAsString.contains("partyLinked"))
    }

    private fun reviewInputJson(
        title: String,
        body: String,
        halfStars: Int,
        requestId: UUID,
    ): String =
        mapper.writeValueAsString(
            mapOf("title" to title, "body" to body, "halfStars" to halfStars, "requestId" to requestId.toString()),
        )

    private fun reviewTextJson(
        title: String,
        body: String,
        halfStars: Int,
    ): String = mapper.writeValueAsString(mapOf("title" to title, "body" to body, "halfStars" to halfStars))

    private class FakeProfiles(
        private val data: Map<MemberId, PublicMemberProfile>,
    ) : PublicMemberProfiles {
        override fun findAll(ids: Set<MemberId>): Map<MemberId, PublicMemberProfile> =
            ids.mapNotNull { id -> data[id]?.let { id to it } }.toMap()
    }

    private class FakeReviewStore(
        private val pages: CursorPages,
        private val profiles: FakeProfiles,
        private val themes: Set<ThemeId>,
        private val partyMembers: Set<MemberId>,
    ) : PublicThemeReviews,
        ThemeReviews {
        private val rows = mutableListOf<ReviewEntry>()
        private val requestKeys = mutableMapOf<Pair<MemberId, UUID>, ReviewEntry>()
        private var clock = Instant.parse("2027-01-21T00:00:00Z")

        fun seedPartyReview(
            author: MemberId,
            themeId: ThemeId,
            partyId: PartyId,
            title: String,
            halfStars: Int?,
        ): UUID {
            val id = UUID.randomUUID()
            val body = "상세에서만 보이는 본문"
            val createdAt = Instant.parse("2027-01-20T10:10:00Z")
            rows += ReviewEntry(id, author, themeId, title, body, halfStars, createdAt, partyLinked = true, partyId)
            return id
        }

        override fun stats(ids: Set<ThemeId>): Map<ThemeId, ReviewStats> = emptyMap()

        override fun page(
            id: ThemeId,
            viewer: UUID?,
            cursor: String?,
            limit: Int?,
        ): CursorPage<PublicReview> =
            pages
                .page(
                    CursorRequest(reviewScope(id, viewer), cursor, limit),
                    authorize = { if (id !in themes) throw PostMissing() },
                    fetch = { after, size ->
                        ordered(rows.filter { it.themeId == id }, after).take(size)
                    },
                    position = { CursorPosition(listOf(it.createdAt.toString()), it.postId.toString()) },
                ).let { p -> CursorPage(p.items.map { it.toPublicReview() }, p.nextCursor) }

        override fun writeManual(
            actor: MemberId,
            themeId: ThemeId,
            input: ManualReviewInput,
        ): ReviewEntry {
            val title = input.title.trim()
            val body = input.body.trim()
            if (title.isEmpty() || title.codePointCount(0, title.length) > 80) throw InvalidPostRequest()
            if (body.isEmpty() || body.codePointCount(0, body.length) > 3000) throw InvalidPostRequest()
            if (input.halfStars !in 1..10) throw InvalidPostRequest()
            if (themeId !in themes) throw PostMissing()

            val existing = requestKeys[actor to input.requestId]
            if (existing != null) {
                val matches =
                    !existing.partyLinked &&
                        existing.themeId == themeId &&
                        existing.title == title &&
                        existing.body == body &&
                        existing.halfStars == input.halfStars
                if (!matches) throw PostStateConflict()
                return existing
            }
            clock = clock.plusSeconds(10)
            val entry =
                ReviewEntry(
                    postId = UUID.randomUUID(),
                    author = actor,
                    themeId = themeId,
                    title = title,
                    body = body,
                    halfStars = input.halfStars,
                    createdAt = clock,
                    partyLinked = false,
                    partyId = null,
                )
            rows += entry
            requestKeys[actor to input.requestId] = entry
            return entry
        }

        override fun writeParty(
            actor: MemberId,
            ref: BookingRef,
            input: ManualReviewInput,
        ): ReviewEntry = throw UnsupportedOperationException("covered by PartyReviewHttpTest")

        override fun frame(
            actor: MemberId,
            postId: UUID,
        ): ReviewFrame = throw UnsupportedOperationException("covered by PartyReviewHttpTest")

        override fun myReviewCount(actor: MemberId): Long = rows.count { it.author == actor }.toLong()

        override fun get(
            viewer: MemberId?,
            postId: UUID,
        ): ReviewEntry {
            val entry = rows.singleOrNull { it.postId == postId } ?: throw PostMissing()
            val visibleParty =
                entry.partyId?.takeIf {
                    viewer != null && (viewer == entry.author || viewer in partyMembers)
                }
            return entry.copy(partyId = visibleParty)
        }

        override fun edit(
            actor: MemberId,
            postId: UUID,
            input: ReviewEditInput,
        ): ReviewEntry {
            val title = input.title.trim()
            val body = input.body.trim()
            if (title.isEmpty() || body.isEmpty() || input.halfStars !in 1..10) throw InvalidPostRequest()
            val idx = rows.indexOfFirst { it.postId == postId }
            if (idx < 0) throw PostMissing()
            val current = rows[idx]
            if (current.author != actor) throw PostAuthorRequired()
            val updated = current.copy(title = title, body = body, halfStars = input.halfStars)
            rows[idx] = updated
            return updated
        }

        override fun myReviews(
            actor: MemberId,
            cursor: String?,
            limit: Int?,
        ): CursorPage<PublicReview> {
            val scope =
                com.roomaround.api.CursorScope(
                    "myReviews",
                    actor.value,
                    emptyMap(),
                    "createdAt desc,postId desc",
                )
            return pages
                .page(
                    CursorRequest(scope, cursor, limit),
                    authorize = {},
                    fetch = { after, size -> ordered(rows.filter { it.author == actor }, after).take(size) },
                    position = { CursorPosition(listOf(it.createdAt.toString()), it.postId.toString()) },
                ).let { p -> CursorPage(p.items.map { it.toPublicReview() }, p.nextCursor) }
        }

        private fun ordered(
            source: List<ReviewEntry>,
            after: CursorPosition?,
        ): List<ReviewEntry> {
            val sorted =
                source.sortedWith(
                    compareByDescending<ReviewEntry> { it.createdAt }.thenByDescending { it.postId.toString() },
                )
            if (after == null) return sorted
            val cursorTime = Instant.parse(after.values.single())
            val cursorId = after.id
            return sorted.filter {
                it.createdAt < cursorTime || (it.createdAt == cursorTime && it.postId.toString() < cursorId)
            }
        }

        private fun ReviewEntry.toPublicReview(): PublicReview {
            val p = checkNotNull(profiles.findAll(setOf(author))[author])
            return PublicReview(
                postId,
                p.id,
                p.nickname,
                p.avatarUrl,
                themeId,
                title,
                halfStars,
                createdAt,
                partyLinked,
            )
        }
    }

    private class TestPrincipalResolver : HandlerMethodArgumentResolver {
        override fun supportsParameter(parameter: MethodParameter): Boolean =
            parameter.parameterType == OAuth2AuthenticatedPrincipal::class.java

        override fun resolveArgument(
            parameter: MethodParameter,
            mavContainer: ModelAndViewContainer?,
            webRequest: NativeWebRequest,
            binderFactory: WebDataBinderFactory?,
        ): Any? {
            val id = webRequest.getHeader(MEMBER_HEADER) ?: return null
            return object : OAuth2AuthenticatedPrincipal {
                override fun getName(): String = id

                override fun getAttributes(): MutableMap<String, Any> = mutableMapOf()

                override fun getAuthorities(): MutableCollection<out GrantedAuthority> = mutableListOf()
            }
        }
    }

    private companion object {
        const val MEMBER_HEADER = "X-Test-Member"
    }
}
