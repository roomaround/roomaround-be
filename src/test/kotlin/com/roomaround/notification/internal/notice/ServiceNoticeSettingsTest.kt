// 서비스 공지 설정의 중복·빈 값 검증, 공개 필터링, 최신순 정렬과 커서 경계를 검증한다.
package com.roomaround.notification.internal.notice

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.time.Instant
import java.util.UUID

internal class ServiceNoticeSettingsTest {
    private val olderTime = Instant.parse("2026-12-20T09:00:00Z")
    private val newerTime = Instant.parse("2026-12-21T09:00:00Z")

    private fun notice(
        id: Long,
        publishedAt: Instant = newerTime,
        published: Boolean = true,
        title: String = "공지 $id",
        body: String = "본문 $id",
    ) = ServiceNoticePublication(
        id = UUID(0, id),
        title = title,
        body = body,
        publishedAt = publishedAt,
        published = published,
    )

    @Test
    fun `설정이 비어 있으면 공개 목록은 비고 상세 조회는 null이다`() {
        val settings = ServiceNoticeSettings()
        assertTrue(settings.publishedAfter(null, 20).isEmpty())
        assertNull(settings.findPublished(UUID(0, 1)))
    }

    @Test
    fun `중복 ID와 빈 제목·본문은 거부한다`() {
        assertThrows(IllegalArgumentException::class.java) {
            ServiceNoticeSettings(listOf(notice(1), notice(1)))
        }
        assertThrows(IllegalArgumentException::class.java) {
            notice(1, title = "   ")
        }
        assertThrows(IllegalArgumentException::class.java) {
            notice(1, body = "")
        }
    }

    @Test
    fun `미공개 공지를 제외하고 publishedAt 내림차순과 id 내림차순으로 정렬한다`() {
        val settings =
            ServiceNoticeSettings(
                listOf(
                    notice(1, olderTime, published = true),
                    notice(2, newerTime, published = false),
                    notice(3, newerTime, published = true),
                    notice(4, newerTime, published = true),
                ),
            )
        val first = settings.publishedAfter(null, 2)
        assertEquals(listOf(UUID(0, 4), UUID(0, 3)), first.map { it.id })
        val afterFirst = NoticeSortKey(first.last().publishedAt, first.last().id)
        val second = settings.publishedAfter(afterFirst, 2)
        assertEquals(listOf(UUID(0, 1)), second.map { it.id })
        assertNull(settings.findPublished(UUID(0, 2)))
        assertEquals("공지 3", settings.findPublished(UUID(0, 3))?.title)
    }
}
