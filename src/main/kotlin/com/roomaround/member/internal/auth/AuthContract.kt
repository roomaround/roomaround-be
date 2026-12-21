// 인증 요청별 공개 여부와 앱이 처리해야 하는 오류를 실제 OpenAPI 응답에 연결한다.
package com.roomaround.member.internal.auth

import io.swagger.v3.oas.models.headers.Header
import io.swagger.v3.oas.models.media.Content
import io.swagger.v3.oas.models.media.Schema
import io.swagger.v3.oas.models.media.StringSchema
import io.swagger.v3.oas.models.responses.ApiResponse
import org.springdoc.core.customizers.OperationCustomizer
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.http.MediaType

@Configuration(proxyBeanMethods = false)
internal class AuthContract {
    @Bean
    fun authErrors(): OperationCustomizer =
        OperationCustomizer { operation, handler ->
            val profile = handler.beanType == ProfileApi::class.java
            if (profile || handler.beanType == AuthApi::class.java) {
                val name = handler.method.name
                if (operation.security.isNullOrEmpty()) {
                    operation.security = emptyList()
                    val codes = inputs[name].orEmpty()
                    operation.responses["400"] = problem("INVALID_REQUEST" + codes)
                } else {
                    operation.responses["401"] =
                        problem("AUTH_REQUIRED, ACCESS_EXPIRED, INVALID_TOKEN")
                            .addHeaderObject("WWW-Authenticate", Header().schema(StringSchema()))
                }
                if (profile) operation.responses["400"] = problem("INVALID_REQUEST")
                if (name == "publicProfile") operation.responses["404"] = problem("NOT_FOUND")
                if (name == "editMyProfile") operation.responses["409"] = problem("NICKNAME_TAKEN")
                if (name in listOf("start", "exchange", "refresh", "nickname", "checkMyNickname")) {
                    operation.responses["429"] =
                        problem("RATE_LIMITED")
                            .addHeaderObject("Retry-After", Header().schema(StringSchema()).description("초 단위"))
                }
                if (name in listOf("start", "exchange", "complete")) {
                    operation.responses["503"] = problem("PROVIDER_UNAVAILABLE")
                }
                if (name in listOf("exchange", "complete")) operation.responses["403"] = problem("FORBIDDEN")
                if (name == "complete") {
                    operation.responses["409"] = problem("POLICY_CHANGED, NICKNAME_TAKEN, STATE_CONFLICT")
                }
            }
            operation
        }

    private fun problem(description: String): ApiResponse {
        val schema = Schema<Any>().`$ref`("#/components/schemas/ApiProblem")
        val body =
            io.swagger.v3.oas.models.media
                .MediaType()
                .schema(schema)
        val content = Content().addMediaType(MediaType.APPLICATION_PROBLEM_JSON_VALUE, body)
        return ApiResponse().description(description).content(content)
    }

    private companion object {
        val inputs =
            mapOf(
                "nickname" to ", INVALID_SIGNUP",
                "exchange" to ", INVALID_LOGIN_PROOF",
                "complete" to ", INVALID_SIGNUP, CONSENT_REQUIRED, EMAIL_MISMATCH, INVALID_REGION",
                "refresh" to ", INVALID_REFRESH",
            )
    }
}
