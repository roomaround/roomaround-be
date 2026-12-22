// 검증한 개발 스키마에서 Flyway 이력, 기존 데이터와 계정 권한을 점검한다.
import java.sql.*;
import java.util.*;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationState;

class DevDatabase {
    static final String SCHEMA = "roomaround";
    static final String URL = System.getenv("FLYWAY_URL");
    static final String USER = System.getenv("FLYWAY_USER");
    static final String PASSWORD = System.getenv("FLYWAY_PASSWORD");

    static void require(boolean ok, String reason) {
        if (!ok) throw new IllegalStateException(reason);
    }

    static boolean query(Connection db, String sql) throws SQLException {
        try (var statement = db.createStatement()) {
            statement.setQueryTimeout(15);
            try (var result = statement.executeQuery(sql)) {
                return result.next() && result.getBoolean(1);
            }
        }
    }

    static void checkRole(boolean app) throws SQLException {
        try (var db = DriverManager.getConnection(URL, USER, PASSWORD)) {
            db.setReadOnly(true);
            db.setAutoCommit(false);
            require(query(db, """
                select current_schema() = 'roomaround' and current_schemas(false) = array['roomaround']::name[]

                  and not (select rolsuper or rolcreaterole or rolcreatedb or rolbypassrls
                           from pg_roles where rolname=current_user)
                """), "schema or role");
            if (app) {
                require(query(db, """
                    select not exists(select 1 from pg_auth_members where member=current_user::regrole)
                      and not has_schema_privilege('roomaround','CREATE')
                      and not has_database_privilege(current_database(),'CREATE')
                      and has_table_privilege('flyway_schema_history','SELECT')
                      and not has_table_privilege('flyway_schema_history','INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
                      and not has_any_column_privilege('flyway_schema_history','INSERT,UPDATE,REFERENCES')
                      and not pg_has_role((select relowner from pg_class where oid='flyway_schema_history'::regclass),'MEMBER')
                      and count(*) > 0 and bool_and(
                          has_table_privilege(oid,'SELECT') and has_table_privilege(oid,'INSERT')
                          and has_table_privilege(oid,'UPDATE') and has_table_privilege(oid,'DELETE')
                          and not has_table_privilege(oid,'TRUNCATE,TRIGGER,REFERENCES')
                          and not pg_has_role(relowner,'MEMBER'))
                    from pg_class where relnamespace='roomaround'::regnamespace
                      and relkind='r' and relname <> 'flyway_schema_history'
                    """), "app privileges");
                query(db, "select not exists(select auth_status from member_account where false)");
                query(db, "select not exists(select booking.revision from booking join booking_request using(party_id) where false)");
                query(db, "select not exists(select name from region where false)");
                query(db, "select not exists(select address, source_url from venue where false)");
                query(db, "select not exists(select genres, verified_at from theme where false)");
            } else {
                require(query(db, """
                    select has_schema_privilege('roomaround','CREATE')
                      and (select nspowner=current_user::regrole from pg_namespace where nspname='roomaround')
                      and not exists(select 1 from pg_class where relnamespace='roomaround'::regnamespace
                        and relkind in ('r','p','v','m','S') and relowner<>current_user::regrole)
                    """), "migration role");

            }
            db.rollback();
        }
    }

    static void run(String mode) throws Exception {
        boolean fixture = URL.matches("jdbc:postgresql://127[.]0[.]0[.]1:[0-9]+/fixture[?]currentSchema=roomaround");
        require(fixture || URL.matches("jdbc:postgresql://aws-[0-9]+-ap-northeast-2[.]pooler[.]supabase[.]com:5432/"
            + "postgres[?]sslmode=verify-full&sslrootcert=/opt/roomaround/db-ca[.]crt&currentSchema=roomaround&connectTimeout=10"),
            "target");
        require(!USER.isBlank() && !PASSWORD.isBlank(), "credentials");
        verify(mode, fixture);
    }

    static Flyway configured(String target) {
        var config = Flyway.configure().dataSource(URL, USER, PASSWORD)
            .initSql("set lock_timeout='15s'; set statement_timeout='180s'")
            .defaultSchema(SCHEMA).schemas(SCHEMA).createSchemas(false).cleanDisabled(true)
            .validateMigrationNaming(true).locations("filesystem:src/main/resources/db/migration")
            .outOfOrder(false).group(true).ignoreMigrationPatterns("*:pending");
        if (target != null) config.target(target);
        return config.load();
    }

    static void verify(String mode, boolean fixture) throws Exception {
        if (fixture && Set.of("seed", "seed-v5", "seed-v6", "seed-v7").contains(mode)) {
            configured(switch (mode) {
                case "seed" -> "2";
                case "seed-v5" -> "5";
                case "seed-v6" -> "6";
                default -> "7";
            }).migrate();
            return;
        }
        if (mode.equals("app")) {
            checkRole(true);
            return;
        }
        require(Set.of("check", "ready", "migrate").contains(mode), "mode");
        // Flyway 자체 잠금에 더해 사전 검사와 이행, 사후 검사를 한 세션으로 직렬화한다.
        try (var lock = DriverManager.getConnection(URL, USER, PASSWORD)) {
            require(query(lock, "select pg_try_advisory_lock(100, 20261222)"), "another migration");
            boolean hasHistory = query(lock, "select to_regclass('roomaround.flyway_schema_history') is not null");
            checkRole(false);
            if (!hasHistory) {
                require(fixture, "shared database must be provisioned");
                require(query(lock, "select not exists(select 1 from pg_class where relnamespace='roomaround'::regnamespace)"),
                    "nonempty schema without history");
            }
            var flyway = configured(null);
            var all = flyway.info().all();
            require(all.length > 0, "empty migration source");
            int applied = 0;
            for (int i = 0; i < all.length; i++) {
                var migration = all[i];
                require(migration.getVersion() != null && migration.getVersion().toString().equals(Integer.toString(i + 1)), "order");
                if (migration.getState() == MigrationState.SUCCESS && applied == i) applied++;
                else require(migration.getState() == MigrationState.PENDING, "history gap");
            }
            // V1~V5 include incompatible legacy changes that require a separate stopped-writer upgrade.
            require(fixture || applied >= 6, "shared baseline predates online migration");
            if (hasHistory) {
                require(query(lock, """
                    select not exists(
                        select 1 from pg_class c cross join lateral aclexplode(c.relacl) a
                        where c.oid='flyway_schema_history'::regclass and a.grantee<>c.relowner
                          and a.privilege_type <> 'SELECT'
                    ) and not exists(
                        select 1 from pg_attribute c cross join lateral aclexplode(c.attacl) a
                        where c.attrelid='flyway_schema_history'::regclass and a.grantee<>current_user::regrole
                          and a.privilege_type <> 'SELECT'
                    )
                    """), "history ACL");
                require(query(lock, """
                    select count(*) = %d and coalesce(bool_and(success and version = rank::text), true)
                    from (select *, row_number() over(order by installed_rank) as rank from flyway_schema_history) h
                    """.formatted(applied)), "installed order");
            }
            require(flyway.validateWithResult().validationSuccessful, "checksum");
            if (mode.equals("check")) {
                System.out.println("applied=" + applied + " pending=" + (all.length - applied));
                return;
            }
            if (mode.equals("migrate") && applied < all.length) {
                require("approved".equals(System.getenv("DEV_AUTO_MIGRATE")), "approval");
                flyway.migrate();
            }
            require(flyway.validateWithResult().validationSuccessful && flyway.info().pending().length == 0,
                "not ready");
            require(query(lock, """
                select count(*) = %d and coalesce(bool_and(success and version = rank::text), false)
                from (select *, row_number() over(order by installed_rank) as rank from flyway_schema_history) h
                """.formatted(all.length)), "installed order");
            System.out.println("schema=" + all.length);
        }
    }

    public static void main(String[] args) {
        try {
            run(args[0]);
        } catch (Throwable failure) {
            System.err.println("DB check failed: " + failure.getClass().getSimpleName());
            System.exit(1);
        }
    }
}
