// 도메인 간 순환 의존과 다른 모듈의 내부 구현 참조를 검사한다.
package com.roomaround

import org.junit.jupiter.api.Test
import org.springframework.modulith.core.ApplicationModules

class ArchitectureTest {
    @Test
    fun `모듈은 공개된 경계를 통해서만 의존한다`() {
        ApplicationModules.of(RoomaroundApplication::class.java).verify()
    }
}
