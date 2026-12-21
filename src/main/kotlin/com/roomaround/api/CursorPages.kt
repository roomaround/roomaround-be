// 목록 조건을 서명된 배타적 조회 키와 연결하고 다음 페이지를 구성한다.
package com.roomaround.api

import org.springframework.beans.factory.annotation.Value
import org.springframework.http.HttpStatus
import org.springframework.stereotype.Component
import tools.jackson.core.JacksonException
import tools.jackson.databind.ObjectMapper
import java.security.MessageDigest
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

data class CursorScope(
    val target: String,
    val viewer: UUID?,
    val filters: Map<String, List<String>>,
    val sort: String,
)

// 정렬 값은 DB에서 읽은 값을 손실 없이 표현하고 id는 마지막 고유 정렬 키로 사용한다.
data class CursorPosition(
    val values: List<String?>,
    val id: String,
) {
    init {
        require(id.isNotBlank())
    }
}

data class CursorRequest(
    val scope: CursorScope,
    val cursor: String? = null,
    val limit: Int? = null,
)

data class CursorPage<T>(
    val items: List<T>,
    val nextCursor: String?,
)

@Component
class CursorPages(
    private val mapper: ObjectMapper,
    @Value("\${roomaround.cursor.signing-key:}") signingKey: String,
) {
    private val encoder = Base64.getUrlEncoder().withoutPadding()
    private val decoder = Base64.getUrlDecoder()
    private val key =
        SecretKeySpec(
            if (signingKey.isEmpty()) {
                ByteArray(KEY_BYTES).also(SecureRandom()::nextBytes)
            } else {
                Base64.getDecoder().decode(signingKey).also { require(it.size >= KEY_BYTES) }
            },
            "HmacSHA256",
        )

    // fetch는 조건과 정렬을 적용하고 position보다 뒤의 항목을 요청한 개수까지만 조회한다.
    fun <T> page(
        request: CursorRequest,
        authorize: () -> Unit,
        fetch: (CursorPosition?, Int) -> List<T>,
        position: (T) -> CursorPosition,
    ): CursorPage<T> {
        authorize()
        val size = request.limit ?: DEFAULT_LIMIT
        if (size !in 1..MAX_LIMIT) throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_REQUEST")
        val scopeHash = scopeHash(request.scope)
        val after = request.cursor?.let { decode(it, scopeHash) }
        val rows = fetch(after, size + 1)
        check(rows.size <= size + 1)
        val items = rows.take(size)
        val next = if (rows.size > size) encode(scopeHash, position(items.last())) else null
        return CursorPage(items, next)
    }

    private fun scopeHash(scope: CursorScope): String {
        val normalized = scope.copy(filters = scope.filters.toSortedMap())
        val digest = MessageDigest.getInstance("SHA-256").digest(mapper.writeValueAsBytes(normalized))
        return encoder.encodeToString(digest)
    }

    private fun encode(
        scopeHash: String,
        position: CursorPosition,
    ): String {
        val body = encoder.encodeToString(mapper.writeValueAsBytes(Payload(VERSION, scopeHash, position)))
        val token = body + "." + encoder.encodeToString(sign(body))
        check(token.length <= MAX_TOKEN_LENGTH)
        return token
    }

    private fun decode(
        cursor: String,
        scopeHash: String,
    ): CursorPosition {
        if (cursor.length !in 1..MAX_TOKEN_LENGTH) invalidCursor()
        val parts = cursor.split('.', limit = 3)
        if (parts.size != 2) invalidCursor()
        val payload =
            try {
                val signature = decodePart(parts[1])
                if (!MessageDigest.isEqual(signature, sign(parts[0]))) invalidCursor()
                mapper.readValue(decodePart(parts[0]), Payload::class.java)
            } catch (_: IllegalArgumentException) {
                invalidCursor()
            } catch (_: JacksonException) {
                invalidCursor()
            }
        if (payload.version != VERSION || payload.scopeHash != scopeHash) invalidCursor()
        return payload.position
    }

    private fun decodePart(encoded: String): ByteArray =
        decoder.decode(encoded).also { if (encoder.encodeToString(it) != encoded) invalidCursor() }

    private fun sign(body: String): ByteArray =
        Mac.getInstance("HmacSHA256").apply { init(key) }.doFinal(body.toByteArray(Charsets.US_ASCII))

    private fun invalidCursor(): Nothing = throw ApiFailure(HttpStatus.BAD_REQUEST.value(), "INVALID_CURSOR")

    private data class Payload(
        val version: Int,
        val scopeHash: String,
        val position: CursorPosition,
    )

    private companion object {
        const val VERSION = 1
        const val KEY_BYTES = 32
        const val DEFAULT_LIMIT = 20
        const val MAX_LIMIT = 50
        const val MAX_TOKEN_LENGTH = 8192
    }
}
