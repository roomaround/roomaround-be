// 탐색 경로에 선택적 인증과 실제 오류 응답을 표시한다.
package com.roomaround.view

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import io.swagger.v3.oas.models.security.SecurityRequirement
import org.springdoc.core.customizers.OpenApiCustomizer
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration

@Configuration(proxyBeanMethods = false)
internal class ThemeDiscoveryContract {
    @Bean
    fun discoveryErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            if (handler.beanType == ThemeDiscoveryApi::class.java) {
                operation.security = listOf(SecurityRequirement(), SecurityRequirement().addList("serviceToken"))
                checkNotNull(operation.responses["200"]).description = "성공"
                operation.responses["401"] =
                    problem("INVALID_TOKEN, ACCESS_EXPIRED")
                        .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                operation.responses["500"] = problem("INTERNAL_ERROR")
                when (handler.method.name) {
                    "themes" -> {
                        operation.responses["400"] = problem("INVALID_REQUEST, INVALID_CURSOR")
                    }

                    "themeDetail" -> {
                        operation.responses["400"] = problem("INVALID_REQUEST")
                        operation.responses["404"] = problem("NOT_FOUND")
                    }
                }
            }
            operation
        }

    @Bean
    fun emptyReviewSchema(): OpenApiCustomizer =
        OpenApiCustomizer { api ->
            api.components.schemas["ReviewPreview"]
                ?.properties
                ?.get("items")
                ?.maxItems = 0
        }

    private fun problem(description: String): ApiResponse =
        ApiResponse()
            .description(description)
            .content(
                Content().addMediaType(
                    "application/problem+json",
                    io.swagger.v3.oas.models.media
                        .MediaType()
                        .schema(Schema<Any>().`$ref`("#/components/schemas/ApiProblem")),
                ),
            )
}
