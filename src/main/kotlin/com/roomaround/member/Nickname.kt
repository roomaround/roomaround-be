// 신규 닉네임의 사용 문자와 한글 가중 길이를 공통 검증한다.
package com.roomaround.member

internal object Nickname {
    private val allowed = Regex("[가-힣a-zA-Z0-9_-]+")
    private const val MIN_WEIGHT = 4
    private const val MAX_WEIGHT = 16

    fun validate(value: String) {
        require(value.length <= MAX_WEIGHT && allowed.matches(value) && value.any(Char::isLetter))
        val weight = value.length + value.count { it in '가'..'힣' }
        require(weight in MIN_WEIGHT..MAX_WEIGHT)
    }
}
