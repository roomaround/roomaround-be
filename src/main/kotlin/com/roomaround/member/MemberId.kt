// 회원 간 참조에 소셜 계정이나 닉네임 대신 서비스 내부 식별자를 사용한다.
package com.roomaround.member

import java.util.UUID

@JvmInline
value class MemberId(
    val value: UUID,
)
