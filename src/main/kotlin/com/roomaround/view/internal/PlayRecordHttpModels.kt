// 비공개 플레이 기록 HTTP API의 요청·응답 모델을 정의한다.
package com.roomaround.view.internal

import com.fasterxml.jackson.annotation.JsonInclude
import com.roomaround.api.CursorPage
import com.roomaround.catalog.ThemeId
import com.roomaround.play.InvalidPerformance
import com.roomaround.play.ManualRecordCommand
import com.roomaround.play.ManualRecordDetails
import com.roomaround.play.Performance
import com.roomaround.play.PlayRecord
import com.roomaround.play.RecordEditCommand
import io.swagger.v3.oas.annotations.media.ArraySchema
import io.swagger.v3.oas.annotations.media.Schema
import tools.jackson.databind.annotation.JsonDeserialize
import java.time.Instant
import java.util.UUID

@Schema(
    name = "Performance",
    oneOf = [SuccessPerformanceResponse::class, FailurePerformanceResponse::class],
)
internal data class PerformanceInput(
    val escaped: Boolean,
    val hints: Int,
    val elapsedSeconds: Int?,
    val remainingSeconds: Int?,
    val hasTimeField: Boolean = elapsedSeconds != null || remainingSeconds != null,
    val hasNullTimeField: Boolean = false,
) {
    fun toPerformance(): Performance {
        if (hasNullTimeField || (!escaped && hasTimeField)) throw InvalidPerformance()
        return Performance(
            elapsedSeconds = elapsedSeconds,
            remainingSeconds = remainingSeconds,
            hints = hints,
            escaped = escaped,
        )
    }
}

@JsonDeserialize(using = RecordInputDeserializer::class)
@Schema(
    name = "RecordInput",
    requiredProperties = ["requestId", "performance"],
)
internal data class RecordInputBody(
    val requestId: UUID,
    val performance: PerformanceInput,
)

@JsonDeserialize(using = ManualRecordInputDeserializer::class)
@Schema(
    name = "ManualRecordInput",
    requiredProperties = [
        "themeId",
        "themeName",
        "venueName",
        "playedAt",
        "headcount",
        "durationSeconds",
        "performance",
        "requestId",
    ],
)
internal data class ManualRecordInputBody(
    @field:Schema(types = ["string", "null"], format = "uuid")
    val themeId: UUID?,
    @field:Schema(minLength = 1, maxLength = 100)
    val themeName: String,
    @field:Schema(minLength = 1, maxLength = 100)
    val venueName: String,
    val playedAt: Instant,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val headcount: Int?,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val durationSeconds: Int?,
    val performance: PerformanceInput,
    val requestId: UUID,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val duplicateConfirmed: Boolean = false,
) {
    fun toCommand(): ManualRecordCommand =
        ManualRecordCommand(
            details =
                ManualRecordDetails(
                    themeId = themeId?.let(::ThemeId),
                    themeName = themeName,
                    venueName = venueName,
                    playedAt = playedAt,
                    headcount = headcount,
                    durationSeconds = durationSeconds,
                ),
            performance = performance.toPerformance(),
            requestId = requestId,
            duplicateConfirmed = duplicateConfirmed,
        )
}

@Schema(
    name = "ManualDetails",
    requiredProperties = ["themeId", "themeName", "venueName", "playedAt", "headcount", "durationSeconds"],
)
internal data class ManualDetailsBody(
    @field:Schema(types = ["string", "null"], format = "uuid")
    val themeId: UUID?,
    @field:Schema(minLength = 1, maxLength = 100)
    val themeName: String,
    @field:Schema(minLength = 1, maxLength = 100)
    val venueName: String,
    val playedAt: Instant,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val headcount: Int?,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val durationSeconds: Int?,
) {
    fun toDetails(): ManualRecordDetails =
        ManualRecordDetails(
            themeId = themeId?.let(::ThemeId),
            themeName = themeName,
            venueName = venueName,
            playedAt = playedAt,
            headcount = headcount,
            durationSeconds = durationSeconds,
        )
}

@JsonDeserialize(using = RecordEditDeserializer::class)
@Schema(
    name = "RecordEdit",
    requiredProperties = ["performance"],
)
internal data class RecordEditBody(
    val performance: PerformanceInput,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val manualDetails: ManualDetailsBody? = null,
    @field:Schema(requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val duplicateConfirmed: Boolean = false,
) {
    fun toCommand(): RecordEditCommand =
        RecordEditCommand(
            performance = performance.toPerformance(),
            manualDetails = manualDetails?.toDetails(),
            duplicateConfirmed = duplicateConfirmed,
        )
}

@Schema(
    oneOf = [
        SuccessPerformanceResponse::class,
        FailurePerformanceResponse::class,
        LegacyPerformanceResponse::class,
    ],
)
internal sealed interface PerformanceResponse

@Schema(name = "Success", requiredProperties = ["escaped", "hints"])
internal data class SuccessPerformanceResponse(
    val escaped: Boolean = true,
    @field:Schema(minimum = "0")
    val hints: Int,
    @field:Schema(minimum = "0", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val elapsedSeconds: Int,
    @field:Schema(minimum = "0", requiredMode = Schema.RequiredMode.NOT_REQUIRED)
    val remainingSeconds: Int,
) : PerformanceResponse

@Schema(name = "Failure", requiredProperties = ["escaped", "hints"])
internal data class FailurePerformanceResponse(
    val escaped: Boolean = false,
    @field:Schema(minimum = "0")
    val hints: Int,
) : PerformanceResponse

@Schema(
    name = "LegacyPerformance",
    requiredProperties = ["escaped", "hints", "elapsedSeconds", "remainingSeconds"],
)
internal data class LegacyPerformanceResponse(
    @field:JsonInclude(JsonInclude.Include.ALWAYS)
    @field:Schema(types = ["null"])
    val escaped: Boolean? = null,
    @field:Schema(minimum = "0")
    val hints: Int,
    @field:Schema(minimum = "0")
    val elapsedSeconds: Int,
    @field:Schema(minimum = "0")
    val remainingSeconds: Int,
) : PerformanceResponse

@Schema(
    name = "PlayRecord",
    requiredProperties = [
        "themeId",
        "themeName",
        "venueName",
        "playedAt",
        "headcount",
        "durationSeconds",
        "performance",
        "id",
        "partyId",
    ],
)
internal data class PlayRecordResponse(
    @field:Schema(types = ["string", "null"], format = "uuid")
    val themeId: UUID?,
    @field:Schema(minLength = 1, maxLength = 100)
    val themeName: String,
    @field:Schema(minLength = 1, maxLength = 100)
    val venueName: String,
    val playedAt: Instant,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val headcount: Int?,
    @field:Schema(types = ["integer", "null"], minimum = "1")
    val durationSeconds: Int?,
    val performance: PerformanceResponse,
    val id: UUID,
    @field:Schema(types = ["string", "null"], format = "uuid")
    val partyId: UUID?,
)

@Schema(name = "PlayRecordPage", requiredProperties = ["items", "nextCursor"])
internal data class PlayRecordPageResponse(
    @field:ArraySchema(maxItems = 50)
    val items: List<PlayRecordResponse>,
    @field:Schema(types = ["string", "null"])
    val nextCursor: String?,
)

internal fun PlayRecord.toResponse(): PlayRecordResponse {
    val perf =
        when (performance.escaped) {
            true -> {
                SuccessPerformanceResponse(
                    escaped = true,
                    hints = performance.hints,
                    elapsedSeconds = checkNotNull(performance.elapsedSeconds),
                    remainingSeconds = checkNotNull(performance.remainingSeconds),
                )
            }

            false -> {
                FailurePerformanceResponse(
                    escaped = false,
                    hints = performance.hints,
                )
            }

            null -> {
                LegacyPerformanceResponse(
                    escaped = null,
                    hints = performance.hints,
                    elapsedSeconds = checkNotNull(performance.elapsedSeconds),
                    remainingSeconds = checkNotNull(performance.remainingSeconds),
                )
            }
        }
    return PlayRecordResponse(
        themeId = themeId?.value,
        themeName = themeName,
        venueName = details.venueName,
        playedAt = details.scheduledAt,
        headcount = details.headcount,
        durationSeconds = details.durationSeconds,
        performance = perf,
        id = id,
        partyId = party?.value,
    )
}

internal fun CursorPage<PlayRecord>.toPlayRecordPage(): PlayRecordPageResponse =
    PlayRecordPageResponse(
        items = items.map { it.toResponse() },
        nextCursor = nextCursor,
    )
