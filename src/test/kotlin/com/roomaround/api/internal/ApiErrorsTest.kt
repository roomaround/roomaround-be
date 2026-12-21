// 공통 오류 처리기가 인증 및 요청 제한 복구 헤더를 반환하는지 확인한다.
package com.roomaround.api.internal

import com.roomaround.api.ApiFailure
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test
import org.springframework.http.HttpStatus

internal class ApiErrorsTest {
    @Test
    fun `컨트롤러에서도 인증 실패와 요청 제한의 복구 헤더를 제공한다`() {
        val handler = ApiErrors()
        val denied = handler.failure(ApiFailure(HttpStatus.UNAUTHORIZED.value(), "INVALID_TOKEN"))
        assertEquals("Bearer error=\"invalid_token\"", denied.headers.getFirst("WWW-Authenticate"))
        val limited = handler.failure(ApiFailure(HttpStatus.TOO_MANY_REQUESTS.value(), "RATE_LIMITED"))
        assertEquals("60", limited.headers.getFirst("Retry-After"))
    }
}
