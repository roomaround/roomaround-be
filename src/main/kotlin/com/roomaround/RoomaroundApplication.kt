// 방방곳곳 API 서버를 시작한다.
package com.roomaround

import org.postgresql.ds.PGSimpleDataSource
import org.springframework.boot.autoconfigure.SpringBootApplication
import org.springframework.boot.runApplication

@SpringBootApplication
class RoomaroundApplication

@Suppress("SpreadOperator") // 서버 시작 시 한 번만 실행하며 부트에 모든 인수를 전달한다.
fun main(args: Array<String>) {
    if (args.contentEquals(arrayOf("--check-dev-schema"))) {
        val dataSource =
            PGSimpleDataSource().apply {
                setURL(System.getenv("SPRING_DATASOURCE_URL"))
                user = System.getenv("SPRING_DATASOURCE_USERNAME")
                password = System.getenv("SPRING_DATASOURCE_PASSWORD")
            }
        println("schema=${DevSchema(dataSource).schema}")
        return
    }
    runApplication<RoomaroundApplication>(*args)
}
