// 서명된 커서가 조회 조건과 마지막 고유 키에 연결되는지 검증한다.
package com.roomaround.api

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tools.jackson.databind.json.JsonMapper
import tools.jackson.module.kotlin.KotlinModule
import java.util.UUID

class CursorPagesTest {
    private val mapper = JsonMapper.builder().addModule(KotlinModule.Builder().build()).build()
    private val pages = CursorPages(mapper, KEY)
    private val scope =
        CursorScope("records/one", UUID.randomUUID(), mapOf("a" to listOf("1"), "b" to listOf("2")), "id:desc")
    private val rows = (100 downTo 1).toList()

    @Test
    fun `기본 최대 마지막과 빈 페이지는 반환한 마지막 키를 기준으로 이어진다`() {
        val first = page(CursorRequest(scope))
        assertEquals((100 downTo 81).toList(), first.items)
        assertNotNull(first.nextCursor)
        val second = page(CursorRequest(scope, first.nextCursor, 50))
        assertEquals((80 downTo 31).toList(), second.items)
        val last = page(CursorRequest(scope, second.nextCursor, 50))
        assertEquals((30 downTo 1).toList(), last.items)
        assertNull(last.nextCursor)
        assertNull(page(CursorRequest(scope), emptyList()).nextCursor)
        assertNull(page(CursorRequest(scope, limit = 20), (20 downTo 1).toList()).nextCursor)
        listOf(0, -1, 51, Int.MAX_VALUE).forEach { limit ->
            val failure = assertThrows<ApiFailure> { page(CursorRequest(scope, limit = limit)) }
            assertEquals(400, failure.status)
            assertEquals("INVALID_REQUEST", failure.code)
        }
    }

    @Test
    fun `대상 조회 회원 필터 및 정렬이 달라지면 커서를 거절한다`() {
        val cursor = checkNotNull(page(CursorRequest(scope)).nextCursor)
        val changed =
            listOf(
                scope.copy(target = "records/two"),
                scope.copy(target = "comments/one"),
                scope.copy(viewer = UUID.randomUUID()),
                scope.copy(viewer = null),
                scope.copy(filters = mapOf("a" to listOf("different"), "b" to listOf("2"))),
                scope.copy(filters = mapOf("a" to listOf("1"))),
                scope.copy(sort = "id:asc"),
            )
        changed.forEach { assertInvalid(CursorRequest(it, cursor)) }
        val reordered = scope.copy(filters = linkedMapOf("b" to listOf("2"), "a" to listOf("1")))
        assertEquals(80, page(CursorRequest(reordered, cursor)).items.first())
    }

    @Test
    fun `잘못된 형식과 서명 및 다른 키의 커서를 거절한다`() {
        val cursor = checkNotNull(page(CursorRequest(scope)).nextCursor)
        val (body, signature) = cursor.split('.')
        val changedBody = (if (body.first() == 'A') 'B' else 'A') + body.drop(1)
        val changedSignature = (if (signature.first() == 'A') 'B' else 'A') + signature.drop(1)
        val invalid =
            listOf(
                "",
                " ",
                "abc",
                ".",
                "$body.$changedSignature",
                "$changedBody.$signature",
                "$cursor=",
                "x".repeat(8193),
            )
        invalid.forEach { assertInvalid(CursorRequest(scope, it)) }
        val other = CursorPages(mapper, "")
        val failure =
            assertThrows<ApiFailure> {
                other.page(
                    CursorRequest(scope, cursor),
                    {},
                    { _, _ -> error("query") },
                    { _: Int -> error("position") },
                )
            }
        assertEquals("INVALID_CURSOR", failure.code)
        val restarted = CursorPages(mapper, KEY)
        assertEquals(80, page(CursorRequest(scope, cursor), pager = restarted).items.first())
    }

    @Test
    fun `유효한 커서도 매번 접근 권한을 확인하며 권한 실패 시 조회하지 않는다`() {
        val cursor = checkNotNull(page(CursorRequest(scope)).nextCursor)
        var checked = false
        val failure =
            assertThrows<ApiFailure> {
                pages.page(
                    CursorRequest(scope, cursor),
                    authorize = {
                        checked = true
                        throw ApiFailure(404, "NOT_FOUND")
                    },
                    fetch = { _, _ -> error("query") },
                    position = { _: Int -> error("position") },
                )
            }
        assertTrue(checked)
        assertEquals(404, failure.status)
    }

    @Test
    fun `로그인 전 발급한 커서는 로그인 후에는 사용할 수 없다`() {
        val guest = scope.copy(viewer = null)
        val cursor = checkNotNull(page(CursorRequest(guest)).nextCursor)
        assertInvalid(CursorRequest(scope, cursor))
    }

    private fun assertInvalid(request: CursorRequest) {
        val error = assertThrows<ApiFailure> { page(request) }
        assertEquals(400, error.status)
        assertEquals("INVALID_CURSOR", error.code)
    }

    private fun page(
        request: CursorRequest,
        data: List<Int> = rows,
        pager: CursorPages = pages,
    ): CursorPage<Int> =
        pager.page(
            request,
            authorize = {},
            fetch = { after, size -> data.filter { after == null || it < after.id.toInt() }.take(size) },
            position = { CursorPosition(emptyList(), it.toString()) },
        )

    private companion object {
        const val KEY = "AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA="
    }
}
