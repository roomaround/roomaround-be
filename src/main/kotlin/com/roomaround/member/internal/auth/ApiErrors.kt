// 인증 입력값이나 내부 예외를 노출하지 않는 공통 오류 응답을 만든다.
package com.roomaround.member.internal.auth

import org.springframework.http.HttpStatus
import org.springframework.http.MediaType
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestControllerAdvice
import java.util.UUID

internal class FieldProblem(
    val field: String,
    val code: String,
)

internal class ApiProblem(
    val status: Int,
    val code: String,
    val errors: List<FieldProblem> = emptyList(),
) {
    val title: String = HttpStatus.valueOf(status).reasonPhrase
    val requestId: UUID = UUID.randomUUID()
}

@RestControllerAdvice(assignableTypes = [AuthApi::class])
internal class ApiErrors {
    @ExceptionHandler
    fun invalid(failure: MethodArgumentNotValidException): ResponseEntity<ApiProblem> =
        problem(
            ApiProblem(
                HttpStatus.BAD_REQUEST.value(),
                "INVALID_REQUEST",
                failure.fieldErrors.map { FieldProblem(it.field, "INVALID_VALUE") },
            ),
        )

    @ExceptionHandler(HttpMessageNotReadableException::class, IllegalArgumentException::class)
    fun malformed(): ResponseEntity<ApiProblem> = problem(ApiProblem(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST"))

    @ExceptionHandler
    fun auth(failure: AuthFailure): ResponseEntity<ApiProblem> = problem(ApiProblem(failure.status, failure.code))

    @ExceptionHandler(Exception::class)
    fun internalError() = problem(ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR.value(), "INTERNAL_ERROR"))

    private fun problem(body: ApiProblem): ResponseEntity<ApiProblem> {
        val builder = ResponseEntity.status(body.status).contentType(MediaType.APPLICATION_PROBLEM_JSON)
        if (body.status == HttpStatus.UNAUTHORIZED.value()) {
            builder.header("WWW-Authenticate", "Bearer error=\"invalid_token\"")
        }
        if (body.status == HttpStatus.TOO_MANY_REQUESTS.value()) builder.header("Retry-After", "60")
        return builder.body(body)
    }
}
