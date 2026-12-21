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

    static void checkRole(boolean app, boolean fixture) throws SQLException {
        try (var db = DriverManager.getConnection(URL, USER, PASSWORD)) {
            db.setReadOnly(true);
            db.setAutoCommit(false);
            require(query(db, """
                select current_schema() = 'roomaround' and current_schemas(false) = array['roomaround']::name[]
                  and to_regclass('roomaround.flyway_schema_history') is not null
                  and not (select rolsuper or rolcreaterole or rolcreatedb or rolbypassrls
                           from pg_roles where rolname=current_user)
                """), "schema or role");
            if (app) {
                require(query(db, """
                    select not exists(select 1 from pg_auth_members where member=current_user::regrole)
                      and not has_schema_privilege('roomaround','CREATE')
                      and not has_database_privilege(current_database(),'CREATE')
                      and not has_table_privilege('flyway_schema_history','INSERT,UPDATE,DELETE,TRUNCATE,REFERENCES,TRIGGER')
                      and not has_any_column_privilege('flyway_schema_history','INSERT,UPDATE,REFERENCES')
                      and not pg_has_role((select relowner from pg_class where oid='flyway_schema_history'::regclass),'MEMBER')
                      and count(*) = %d and bool_and(
                          has_table_privilege(oid,'SELECT') and has_table_privilege(oid,'INSERT')
                          and has_table_privilege(oid,'UPDATE') and has_table_privilege(oid,'DELETE')
                          and not has_table_privilege(oid,'TRUNCATE,TRIGGER,REFERENCES')
                          and not pg_has_role(relowner,'MEMBER'))
                    from pg_class where relnamespace='roomaround'::regnamespace
                      and relkind='r' and relname <> 'flyway_schema_history'
                    """.formatted(fixture ? 35 : 34)), "app privileges");
                query(db, "select not exists(select auth_status from member_account where false)");
                query(db, "select not exists(select booking.revision from booking join booking_request using(party_id) where false)");
                query(db, "select not exists(select name from region where false)");
                query(db, "select not exists(select address, source_url from venue where false)");
                query(db, "select not exists(select genres, verified_at from theme where false)");
            } else {
                require(query(db, """
                    select has_schema_privilege('roomaround','CREATE')
                      and pg_has_role((select relowner from pg_class where oid='member_account'::regclass),'USAGE')
                    """), "migration role");
                require(query(db, """
                    select not exists(select 1 from member_account group by lower(nickname collate "C") having count(*)>1)
                      and not exists(select 1 from review where party_id is not null group by author_id,party_id having count(*)>1)
                      and not exists(select 1 from play_record where party_id is not null group by member_id,party_id having count(*)>1)
                    """), "legacy collision");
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
        // 로컬 fixture에서만 공유 대상의 승인·버전 검사 경로를 시험한다.
        if (fixture && mode.equals("shared-policy")) {
            verify("migrate", false);
            return;
        }
        verify(mode, fixture);
    }

    static void verify(String mode, boolean fixture) throws Exception {
        int target = fixture ? 7 : 6;
        var flyway = Flyway.configure().dataSource(URL, USER, PASSWORD)
            .initSql("set lock_timeout='15s'; set statement_timeout='180s'")
            .defaultSchema(SCHEMA).schemas(SCHEMA).createSchemas(false).cleanDisabled(true)
            .validateMigrationNaming(true).locations("filesystem:src/main/resources/db/migration")
            .target(fixture && mode.equals("seed") ? "2" :
                fixture && mode.equals("seed-v5") ? "5" : Integer.toString(target)).group(true).load();
        if (fixture && Set.of("seed", "seed-v5").contains(mode)) {
            flyway.migrate();
            return;
        }
        checkRole(mode.equals("app"), fixture);
        if (mode.equals("app")) return;
        require(Set.of("check", "ready", "migrate").contains(mode), "mode");
        var all = flyway.info().all();
        require(all.length == 7, "unexpected migration count");
        int applied = 0;
        for (int i = 0; i < all.length; i++) {
            var migration = all[i];
            require(migration.getVersion().toString().equals(Integer.toString(i + 1)), "order");
            if (i >= target) {
                require(migration.getState() == MigrationState.ABOVE_TARGET, "above shared target");
                continue;
            }
            if (migration.getState() == MigrationState.SUCCESS && applied == i) applied++;
            else require(migration.getState() == MigrationState.PENDING, "history gap");
        }
        require(applied >= (fixture ? 2 : 5), "baseline");
        require(Flyway.configure().dataSource(URL, USER, PASSWORD).defaultSchema(SCHEMA).schemas(SCHEMA)
            .locations("filesystem:src/main/resources/db/migration").ignoreMigrationPatterns("*:pending")
            .load().validateWithResult().validationSuccessful, "checksum");
        if (mode.equals("check")) {
            System.out.println("applied=" + applied + " pending=" + (target - applied));
            return;
        }
        if (mode.equals("migrate") && applied < target) {
            require((fixture ? "V7" : "V6").equals(System.getenv("APPROVED_TARGET"))
                && "confirmed".equals(System.getenv("RESTORE_POINT"))
                && "stopped".equals(System.getenv("LEGACY_WRITERS")), "approval");
            flyway.migrate();
        }
        require(flyway.validateWithResult().validationSuccessful && flyway.info().pending().length == 0,
            "not ready");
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
