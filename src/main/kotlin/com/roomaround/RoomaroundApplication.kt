// 방방곳곳 API 서버를 시작한다.
package com.roomaround

import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class RoomaroundApplication

@Suppress("SpreadOperator") // 서버 시작 시 한 번만 실행하며 부트에 모든 인수를 전달한다.
fun main(args: Array<String>) {
    runApplication<RoomaroundApplication>(*args)
}
