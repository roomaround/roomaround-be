// 알림 목록, 페이지 및 미확인 개수 HTTP 응답 모델을 정의한다.
package com.roomaround.notification.internal

import com.roomaround.notification.NotificationEntry
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import java.time.Instant
import java.util.UUID

@Schema(
    name = "Notification",
    requiredProperties = ["id", "kind", "partyId", "invitationId", "roundId", "createdAt", "readAt"],
)
internal data class NotificationResponse(
    val id: UUID,
    @field:Schema(allowableValues = ["INVITED", "ACCEPTED", "DECLINED", "VOTE_STARTED"])
    val kind: String,
    val partyId: UUID,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val invitationId: UUID?,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val roundId: UUID?,
    val createdAt: Instant,
    @field:Schema(types = ["string", "null"], format = "date-time")
    val readAt: Instant?,
)

@Schema(name = "NotificationPage", requiredProperties = ["items", "nextCursor"])
internal data class NotificationPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<NotificationResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

@Schema(name = "UnreadCount", requiredProperties = ["count"])
internal data class UnreadCountResponse(
    @field:Schema(minimum = "0")
    val count: Long,
)

internal fun NotificationEntry.toResponse() =
    NotificationResponse(
        id = id,
        kind = kind,
        partyId = partyId,
        invitationId = invitationId,
        roundId = roundId,
        createdAt = createdAt,
        readAt = readAt,
    )
