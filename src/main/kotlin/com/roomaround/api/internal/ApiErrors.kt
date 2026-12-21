// 인증 및 업무 컨트롤러의 실패를 공통 오류 응답으로 변환한다.
package com.roomaround.api.internal

import com.roomaround.api.ApiFailure
import com.roomaround.api.ApiProblem
import com.roomaround.api.FieldProblem
import org.springframework.http.HttpStatus
import org.springframework.http.ResponseEntity
import org.springframework.http.converter.HttpMessageNotReadableException
import org.springframework.security.access.AccessDeniedException
import org.springframework.web.bind.MethodArgumentNotValidException
import org.springframework.web.bind.MissingServletRequestParameterException
import org.springframework.web.bind.annotation.ExceptionHandler
import org.springframework.web.bind.annotation.RestController
import org.springframework.web.bind.annotation.RestControllerAdvice
import org.springframework.web.method.annotation.HandlerMethodValidationException
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException

@RestControllerAdvice(annotations = [RestController::class])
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

    @ExceptionHandler(
        HttpMessageNotReadableException::class,
        IllegalArgumentException::class,
        MissingServletRequestParameterException::class,
        MethodArgumentTypeMismatchException::class,
    )
    fun malformed(): ResponseEntity<ApiProblem> = problem(ApiProblem(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST"))

    @ExceptionHandler
    fun methodValidation(failure: HandlerMethodValidationException): ResponseEntity<ApiProblem> =
        if (failure.isForReturnValue) internalError() else malformed()

    @ExceptionHandler
    fun failure(failure: ApiFailure): ResponseEntity<ApiProblem> = problem(ApiProblem(failure.status, failure.code))

    @ExceptionHandler(AccessDeniedException::class)
    fun forbidden(): ResponseEntity<ApiProblem> = problem(ApiProblem(HttpStatus.FORBIDDEN.value(), "FORBIDDEN"))

    @ExceptionHandler(Exception::class)
    fun internalError() = problem(ApiProblem(HttpStatus.INTERNAL_SERVER_ERROR.value(), "INTERNAL_ERROR"))

    private fun problem(body: ApiProblem): ResponseEntity<ApiProblem> =
        ResponseEntity.status(body.status).headers(body.headers()).body(body)
}
