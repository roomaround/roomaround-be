// 설정에 등록된 서비스 공지 게시본의 검증과 공개 목록 필터링을 제공한다.
package com.roomaround.notification.internal.notice

import org.springframework.boot.context.properties.ConfigurationProperties
import org.springframework.boot.context.properties.EnableConfigurationProperties
import org.springframework.context.annotation.Configuration
import java.time.Instant
import java.util.UUID

@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(ServiceNoticeSettings::class)
internal class ServiceNoticeConfiguration

@ConfigurationProperties("roomaround.notices")
internal class ServiceNoticeSettings(
    val items: List<ServiceNoticePublication> = emptyList(),
) {
    private val sortedPublished: List<ServiceNoticePublication>
    private val publishedById: Map<UUID, ServiceNoticePublication>

    init {
        val uniqueIds = HashSet<UUID>(items.size)
        items.forEach { item ->
            require(uniqueIds.add(item.id)) { "중복 서비스 공지 ID를 확인하세요." }
        }
        sortedPublished =
            items
                .filter { it.published }
                .sortedWith(NOTICE_ORDER)
        publishedById = sortedPublished.associateBy { it.id }
    }

    fun publishedAfter(
        after: NoticeSortKey?,
        limit: Int,
    ): List<ServiceNoticePublication> {
        if (limit <= 0) return emptyList()
        return sortedPublished
            .asSequence()
            .filter { after == null || it.isAfter(after) }
            .take(limit)
            .toList()
    }

    fun findPublished(id: UUID): ServiceNoticePublication? = publishedById[id]

    internal companion object {
        val NOTICE_ORDER: Comparator<ServiceNoticePublication> =
            compareByDescending<ServiceNoticePublication> { it.publishedAt }
                .thenByDescending { it.id }

        private fun ServiceNoticePublication.isAfter(cursor: NoticeSortKey): Boolean =
            publishedAt < cursor.publishedAt ||
                (publishedAt == cursor.publishedAt && id < cursor.id)
    }
}

internal class ServiceNoticePublication(
    val id: UUID,
    val title: String,
    val body: String,
    val publishedAt: Instant,
    val published: Boolean = false,
) {
    init {
        require(title.isNotBlank()) { "서비스 공지 제목은 비어 있을 수 없습니다." }
        require(body.isNotBlank()) { "서비스 공지 본문은 비어 있을 수 없습니다." }
    }
}

internal data class NoticeSortKey(
    val publishedAt: Instant,
    val id: UUID,
)
