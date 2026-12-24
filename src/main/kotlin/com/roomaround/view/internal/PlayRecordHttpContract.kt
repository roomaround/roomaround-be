// 비공개 플레이 기록 HTTP 경로의 오류 코드와 성과 스키마 계약을 OpenAPI에 명시한다.
package com.roomaround.view.internal

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType

@Configuration(proxyBeanMethods = false)
internal class PlayRecordHttpContract {
    @Bean
    fun playRecordErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == PlayRecordHttpApi::class.java) {
                val responses = operation.responses
                responses["401"] =
                    problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                responses["403"] = problem("FORBIDDEN")
                responses["500"] = problem("INTERNAL_ERROR")
                when (operation.operationId) {
                    "writePartyRecord" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_PERFORMANCE")
                        responses["404"] = problem("NOT_FOUND")
                        responses["409"] = problem("RECORD_EXISTS, NOT_FINISHED, STATE_CONFLICT, STALE_BOOKING")
                    }

                    "recordManual" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_PERFORMANCE, FUTURE_PLAY")
                        responses["409"] = problem("POSSIBLE_DUPLICATE, STATE_CONFLICT")
                    }

                    "myRecords" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                    }

                    "getRecord", "deleteRecord" -> {
                        responses["400"] = problem("INVALID_REQUEST")
                        responses["404"] = problem("NOT_FOUND")
                    }

                    "editRecord" -> {
                        responses["400"] = problem("INVALID_REQUEST, INVALID_PERFORMANCE, FUTURE_PLAY")
                        responses["404"] = problem("NOT_FOUND")
                        responses["409"] = problem("STATE_CONFLICT, POSSIBLE_DUPLICATE")
                    }
                }
            }
            operation
        }

    @Bean
    fun playRecordSchemas(): OpenApiCustomizer =
        OpenApiCustomizer { openApi ->
            val schemas = openApi.components?.schemas ?: return@OpenApiCustomizer
            schemas["Performance"] =
                Schema<Any>().oneOf(
                    listOf(
                        Schema<Any>().`$ref`("#/components/schemas/Success"),
                        Schema<Any>().`$ref`("#/components/schemas/Failure"),
                    ),
                )
            schemas["Success"]?.let { success ->
                success.additionalProperties = false
                success.properties?.get("escaped")?.setConst(true)
            }
            schemas["Failure"]?.let { failure ->
                failure.additionalProperties = false
                failure.properties?.get("escaped")?.setConst(false)
            }
            schemas["PlayRecord"]?.properties?.set(
                "performance",
                Schema<Any>().oneOf(
                    listOf(
                        Schema<Any>().`$ref`("#/components/schemas/Success"),
                        Schema<Any>().`$ref`("#/components/schemas/Failure"),
                        Schema<Any>().`$ref`("#/components/schemas/LegacyPerformance"),
                    ),
                ),
            )
            schemas.remove("PerformanceResponse")
        }

    private fun problem(description: String): ApiResponse =
        ApiResponse()
            .description(description)
            .content(
                Content().addMediaType(
                    MediaType.APPLICATION_PROBLEM_JSON_VALUE,
                    io.swagger.v3.oas.models.media
                        .MediaType()
                        .schema(Schema<Any>().`$ref`("#/components/schemas/ApiProblem")),
                ),
            )
}
