// 개발 API의 시작 전에 별도 실행한 Flyway 이력과 앱 계정의 읽기 권한을 검증한다.
package com.roomaround

import jakarta.servlet.FilterChain
import jakarta.servlet.http.HttpServletRequest
import jakarta.servlet.http.HttpServletResponse
import org.flywaydb.core.Flyway
import org.flywaydb.core.api.MigrationState
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty
import org.springframework.context.annotation.Profile
import org.springframework.core.Ordered
import org.springframework.core.annotation.Order
import org.springframework.stereotype.Component
import org.springframework.web.filter.OncePerRequestFilter
import javax.sql.DataSource

@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
@Profile("dev")
@ConditionalOnProperty(name = ["spring.flyway.enabled"], havingValue = "false")
class DevSchema(
    dataSource: DataSource,
) : OncePerRequestFilter() {
    final val schema: Int

    init {
        val flyway =
            Flyway
                .configure()
                .dataSource(dataSource)
                .defaultSchema("roomaround")
                .schemas("roomaround")
                .createSchemas(false)
                .cleanDisabled(true)
                .validateMigrationNaming(true)
                .load()
        val migrations = flyway.info().all()
        check(migrations.isNotEmpty())
        check(
            migrations.withIndex().all { (index, migration) ->
                migration.version?.toString() == (index + 1).toString() && migration.state == MigrationState.SUCCESS
            },
        )
        check(flyway.validateWithResult().validationSuccessful)
        schema = migrations.size
        dataSource.connection.use { connection ->
            connection.createStatement().use { statement ->
                statement
                    .executeQuery(
                        """
                        select count(*) = $schema and bool_and(success and version = rank::text)
                            and current_schema() = 'roomaround'
                            and not (select rolsuper or rolcreaterole or rolcreatedb or rolbypassrls
                                     from pg_roles where rolname=current_user)
                            and not exists(select 1 from pg_auth_members where member=current_user::regrole)
                            and not has_database_privilege(current_database(),'CREATE')
                            and not has_schema_privilege('roomaround','CREATE')
                            and not has_table_privilege('roomaround.flyway_schema_history',
                                'INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
                            and not has_any_column_privilege('roomaround.flyway_schema_history','INSERT,UPDATE,REFERENCES')
                            and not exists(
                                select 1 from pg_class where relnamespace='roomaround'::regnamespace
                                and relkind in ('r','p','v','m','S') and relname <> 'flyway_schema_history'
                                and (
                                    pg_has_role(relowner,'MEMBER')
                                    or (relkind in ('r','p') and (
                                        not has_table_privilege(oid,'SELECT')
                                        or not has_table_privilege(oid,'INSERT')
                                        or not has_table_privilege(oid,'UPDATE')
                                        or not has_table_privilege(oid,'DELETE')
                                        or has_table_privilege(oid,'TRUNCATE,TRIGGER,REFERENCES')
                                    ))
                                    or (relkind in ('v','m') and not has_table_privilege(oid,'SELECT'))
                                    or (relkind='S' and not has_sequence_privilege(oid,'USAGE'))
                                )
                            )
                            and not pg_has_role((select relowner from pg_class where oid='roomaround.flyway_schema_history'::regclass),'MEMBER')
                        from (select *, row_number() over(order by installed_rank) rank from roomaround.flyway_schema_history) h
                        """.trimIndent(),
                    ).use { result ->
                        check(result.next() && result.getBoolean(1))
                    }
            }
        }
    }

    override fun doFilterInternal(
        request: HttpServletRequest,
        response: HttpServletResponse,
        filterChain: FilterChain,
    ) {
        response.setHeader("X-Roomaround-Schema", schema.toString())
        filterChain.doFilter(request, response)
    }
}
