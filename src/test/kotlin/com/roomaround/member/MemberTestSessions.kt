// 다른 모듈의 HTTP 통합 테스트에 회원 세션의 접근 토큰만 제공한다.
package com.roomaround.member

import com.roomaround.member.internal.auth.Sessions
import org.springframework.boot.test.context.TestComponent
import java.util.UUID

@TestComponent
internal class MemberTestSessions(
    private val sessions: Sessions,
) {
    fun accessToken(member: UUID): String = sessions.issue(member).accessToken
}
