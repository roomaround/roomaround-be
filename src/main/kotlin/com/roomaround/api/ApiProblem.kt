// HTTP 오류의 공통 본문, 복구 헤더 및 명시적인 업무 실패를 정의한다.
package com.roomaround.api

import org.springframework.http.HttpHeaders
import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import java.util.UUID

class FieldProblem(
    val field: String,
    val code: String,
)

class ApiProblem(
    val status: Int,
    val code: String,
    val errors: List<FieldProblem> = emptyList(),
) {
    val title: String = HttpStatus.valueOf(status).reasonPhrase
    val requestId: UUID = UUID.randomUUID()

    fun headers(): HttpHeaders =
        HttpHeaders().apply {
            contentType = MediaType.APPLICATION_PROBLEM_JSON
            if (status == HttpStatus.UNAUTHORIZED.value()) {
                val challenge = if (code == "AUTH_REQUIRED") "Bearer" else "Bearer error=\"invalid_token\""
                set(HttpHeaders.WWW_AUTHENTICATE, challenge)
            }
            if (status == HttpStatus.TOO_MANY_REQUESTS.value()) set(HttpHeaders.RETRY_AFTER, "60")
        }
}

class ApiFailure(
    val status: Int,
    val code: String,
) : RuntimeException(code)
