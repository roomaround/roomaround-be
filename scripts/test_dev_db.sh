#!/usr/bin/env bash
# 일회용 PostgreSQL에서 실제 이행, 충돌, 권한, 재실행을 확인한다.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$(pg_config --bindir):$PATH"
work=$(mktemp -d /tmp/roomaround-db.XXXXXXXX)
for key in ${!PG@}; do unset "$key"; done
export PGHOST="$work" PGUSER=postgres PGDATABASE=fixture
export PGPORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
cleanup() {
  if [[ -n "${api_pid:-}" ]]; then kill "$api_pid" 2>/dev/null || true; wait "$api_pid" 2>/dev/null || true; fi
  pg_ctl -D "$work/data" -m fast -w stop >/dev/null || return
  rm -rf "$work"
}
initdb -D "$work/data" -U postgres --auth-local=trust --auth-host=scram-sha-256 --no-locale -E UTF8 >/dev/null
pg_ctl -D "$work/data" -o "-k $work -p $PGPORT -h 127.0.0.1" -l "$work/server.log" -w start
trap cleanup EXIT
createdb fixture
sql() { psql -X -qAt -v ON_ERROR_STOP=1 "$@"; }
sql <<'SQL'
create role migrator login password 'fixture';
create role application login password 'fixture';
create schema roomaround authorization postgres;
grant usage,create on schema roomaround to migrator;
grant usage on schema roomaround to application;
alter default privileges for role migrator in schema roomaround grant select,insert,update,delete on tables to application;
alter default privileges for role migrator in schema roomaround grant usage on sequences to application;
SQL
export FLYWAY_URL="jdbc:postgresql://127.0.0.1:$PGPORT/fixture?currentSchema=roomaround"
export FLYWAY_USER=migrator FLYWAY_PASSWORD=fixture
target=$(find src/main/resources/db/migration -name 'V*__*.sql' | wc -l | tr -d ' ')
db() { scripts/dev_db.sh "$1"; }
app_schema() {
  SPRING_DATASOURCE_URL="$FLYWAY_URL" SPRING_DATASOURCE_USERNAME=application SPRING_DATASOURCE_PASSWORD=fixture \
    java -jar build/libs/roomaround.jar --check-dev-schema
}
reject_app_schema() { if app_schema >"$work/app-check.log" 2>&1; then exit 1; fi; }
reject() { if db "$1" 2>/dev/null; then echo "expected failure: $1"; exit 1; fi; }
db seed
sql -c 'revoke all on roomaround.flyway_schema_history from application; grant select on roomaround.flyway_schema_history to application'
db check | grep -x "applied=2 pending=$((target-2))"
reject ready
unset DEV_AUTO_MIGRATE
reject migrate
export DEV_AUTO_MIGRATE=approved
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 2
sql -c "insert into roomaround.member_account(id,nickname) values(gen_random_uuid(),'Same'),(gen_random_uuid(),'same')"
export DEV_AUTO_MIGRATE=approved
reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 2
sql -c "delete from roomaround.member_account where nickname='same'"
# V5 환경에서 기존 행을 만들고 권한과 이력 경계를 실제로 확인한다.
db seed-v5
db check | grep -x "applied=5 pending=$((target-5))"
sql <<'SQL'
insert into roomaround.region(code) values ('fixture-region');
insert into roomaround.venue(id,name,region_code) values ('00000000-0000-4000-8000-000000000001','Fixture venue','fixture-region');
insert into roomaround.theme(id,venue_id,name,duration_seconds) values
 ('00000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','Fixture theme',3600);
SQL
db seed-v6
db check | grep -x "applied=6 pending=$((target-6))"
# 공유 개발 DB처럼 스키마는 관리자가 소유하고 이행 역할은 객체 소유 및 CREATE만 맡는다.
test "$(sql -c "select nspowner='postgres'::regrole from pg_namespace where nspname='roomaround'")" = t
sql -c 'revoke create on schema roomaround from migrator'
reject check
reject migrate
sql -c 'grant create on schema roomaround to migrator'
sql <<'SQL'
insert into roomaround.post(id,author_id,request_id,title,body)
 select '00000000-0000-4000-8000-000000000003',id,gen_random_uuid(),'기존 후기','기존 본문'
 from roomaround.member_account where nickname='Same';
insert into roomaround.review(post_id,author_id,theme_id,half_stars)
 select id,author_id,'00000000-0000-4000-8000-000000000002',8 from roomaround.post
 where id='00000000-0000-4000-8000-000000000003';
begin;
set local search_path=roomaround;
insert into party(id,owner_id,capacity) select gen_random_uuid(),id,1 from member_account where nickname='Same';
insert into participant(party_id,member_id) select id,owner_id from party;
insert into recommendation(id,party_id) select gen_random_uuid(),id from party;
commit;
SQL
active_rounds() {
  sql -c "select count(*) from roomaround.recommendation r where not coalesce((to_jsonb(r)->>'invalidated')::boolean,false)"
}
test "$(active_rounds)" = 1
unset DEV_AUTO_MIGRATE
reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 6
# #37이 먼저 적용된 V7 상태에서 V8 후속 이행을 검사한다.
db seed-v7
db check | grep -x "applied=7 pending=$((target-7))"
reject_app_schema
reject ready
APPROVED_TARGET=V6 reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 7
test "$(active_rounds)" = 1
test "$(sql -c "select to_regclass('roomaround.party_creation') is null")" = t

test "$(sql -c "select count(*) from roomaround.post where id='00000000-0000-4000-8000-000000000003' and created_at is null")" = 1
test "$(sql -c "select count(*) from roomaround.review where post_id='00000000-0000-4000-8000-000000000003' and half_stars=8")" = 1
sql <<'SQL'
insert into roomaround.post(id,author_id,request_id,title,body)
 select '00000000-0000-4000-8000-000000000004',id,gen_random_uuid(),'새 후기','새 본문'
 from roomaround.member_account where nickname='Same';
SQL
test "$(sql -c "select count(*) from roomaround.post where id='00000000-0000-4000-8000-000000000004' and created_at between clock_timestamp()-interval '1 minute' and clock_timestamp()")" = 1
test "$(sql -c 'select count(*) from roomaround.public_member_profile')" = 0
sql -c "set search_path=roomaround; update roomaround.member_account set auth_status='ACTIVE',email='fixture@example.org' where nickname='Same'"
test "$(sql -c "set role application; select count(*) from roomaround.public_member_profile where nickname='Same'")" = 1
sql -c "set search_path=roomaround; update roomaround.member_account set auth_status='PENDING' where nickname='Same'"
export DEV_AUTO_MIGRATE=approved
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 7
# 별도 SQL 사본의 마지막 이행을 실패시켜 그룹 트랜잭션 롤백을 검사한다.
mkdir -p "$work/source/scripts/db" "$work/source/build/libs" "$work/source/src/main/resources/db"
cp scripts/dev_db.sh "$work/source/scripts/"
cp scripts/db/DevDatabase.java "$work/source/scripts/db/"
cp -R src/main/resources/db/migration "$work/source/src/main/resources/db/"
ln -s "$PWD/build/libs/roomaround.jar" "$work/source/build/libs/roomaround.jar"
next=$((target + 1))
printf 'create table failed_fixture(id int); select 1 / 0;\n' > "$work/source/src/main/resources/db/migration/V${next}__failed_fixture.sql"
if "$work/source/scripts/dev_db.sh" migrate; then exit 1; fi
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 7
test "$(sql -c "select to_regclass('roomaround.party_creation') is null and to_regclass('roomaround.failed_fixture') is null")" = t
db migrate | grep -x "schema=$target"
db ready | grep -x "schema=$target"
db check | grep -x "applied=$target pending=0"
test "$(active_rounds)" = 1
test "$(sql -c "select count(*) from roomaround.party where name='파티' and intro='' and regions='{}' and genres='{}' and difficulties='{}' and expected_at is null and created_at is not null")" = 1
test "$(sql -c "select count(*) from roomaround.participant t join roomaround.party p on p.id=t.party_id and p.owner_id=t.member_id")" = 1
test "$(sql -c "select count(*) from roomaround.recommendation where not invalidated")" = 1
test "$(sql -c "select count(*) from roomaround.party_creation")" = 0
db migrate
test "$(sql -c "select count(*) from roomaround.post where id='00000000-0000-4000-8000-000000000003' and created_at is null")" = 1
test "$(sql -c "select count(*) from roomaround.theme where id='00000000-0000-4000-8000-000000000002' and name='Fixture theme' and duration_seconds=3600 and min_players is null and max_players is null and source_url is null and verified_at is null and genres='{}'")" = 1
test "$(sql -c "select count(*) from roomaround.venue where id='00000000-0000-4000-8000-000000000001' and name='Fixture venue' and address is null and source_url is null")" = 1
test "$(sql -c "select count(*) from roomaround.region where code='fixture-region' and name is null")" = 1
FLYWAY_USER=application db app
app_schema | grep -x "schema=$target"
# 배포용 dev 프로필은 Flyway 없이 시작하고, 실제 HTTP/문서 경로를 제공한다.
SPRING_DATASOURCE_URL="$FLYWAY_URL" SPRING_DATASOURCE_USERNAME=application SPRING_DATASOURCE_PASSWORD=fixture \
  SPRING_PROFILES_ACTIVE=dev SPRING_FLYWAY_ENABLED=false \
  java -jar build/libs/roomaround.jar --server.address=127.0.0.1 --server.port=0 \
    --springdoc.api-docs.enabled=true --roomaround.auth.clients.google-ios=fixture \
    --roomaround.proxy.address=172.28.0.2 >"$work/api.log" 2>&1 &
api_pid=$!
for attempt in {1..60}; do
  if ! kill -0 "$api_pid" 2>/dev/null; then tail -60 "$work/api.log" >&2; exit 1; fi
  api_port=$(sed -nE 's/.*Tomcat started on port ([0-9]+).*/\1/p' "$work/api.log" | tail -1)
  if [[ -n "$api_port" ]] && curl -fsS "http://127.0.0.1:$api_port/actuator/health" | grep -q '"status":"UP"'; then break; fi
  sleep 1
done
curl -sS -D "$work/api.headers" -o /dev/null "http://127.0.0.1:$api_port/api/v1/members/me"
grep -Ei '^HTTP/[^ ]+ 401' "$work/api.headers"
grep -Ei "^X-Roomaround-Schema: $target" "$work/api.headers"
curl -fsS "http://127.0.0.1:$api_port/v3/api-docs" | python3 -c 'import json,sys; assert "/api/v1/parties" in json.load(sys.stdin)["paths"]'
kill "$api_pid"
wait "$api_pid" || true
unset api_pid
sql -c 'revoke insert on roomaround.party_creation from application'
reject_app_schema
sql -c 'grant insert on roomaround.party_creation to application'
sql -c 'revoke select on roomaround.public_member_profile from application'
reject_app_schema
sql -c 'grant select on roomaround.public_member_profile to application'
sql -c 'grant truncate on roomaround.party_creation to application'
reject_app_schema
sql -c 'revoke truncate on roomaround.party_creation from application'
FLYWAY_USER=application reject migrate
reject app
test "$(sql -c "select count(*) from roomaround.member_account where auth_status='PENDING'")" = 1
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history where success')" = "$target"
sql -c 'grant update(checksum) on roomaround.flyway_schema_history to application'
FLYWAY_USER=application reject app
reject migrate
reject_app_schema
sql -c 'revoke update(checksum) on roomaround.flyway_schema_history from application'
sql -c 'alter role application noinherit; grant migrator to application'
FLYWAY_USER=application reject app
sql -c 'revoke migrator from application; alter role application inherit'
sql -c 'create role indirect; grant update(checksum) on roomaround.flyway_schema_history to indirect; grant indirect to application'
FLYWAY_USER=application reject app
sql -c 'revoke indirect from application'
sql -c 'grant create on schema roomaround to application'
FLYWAY_USER=application reject app
sql -c 'revoke create on schema roomaround from application'
# 실제 잠금과 역순/체크섬 손상은 재이행 없이 거절한다.
sql -c 'select pg_advisory_lock(100,20261222); select pg_sleep(5)' >/dev/null &
locker=$!
sleep 1
reject migrate
wait "$locker"
sql -c "update roomaround.flyway_schema_history set installed_rank=100 where version='2'"
reject ready
sql -c "update roomaround.flyway_schema_history set installed_rank=2 where version='2'"
sql -c "update roomaround.flyway_schema_history set checksum=0 where version='2'"
reject check
# V6에서 V7 이후를 한 번에 적용하고 새 DB도 같은 경로로 초기화한다.
sql -c 'drop schema roomaround cascade; create schema roomaround authorization postgres; grant usage,create on schema roomaround to migrator'
db seed-v6
db migrate | grep -x "schema=$target"
db ready | grep -x "schema=$target"
# 새 DB는 이행 계정으로 초기화하고 앱 권한은 별도 프로비저닝한다.
sql -c 'drop schema roomaround cascade; create schema roomaround authorization postgres; grant usage,create on schema roomaround to migrator'
sql -c 'alter default privileges for role migrator in schema roomaround revoke select,insert,update,delete on tables from application'
db migrate | grep -x "schema=$target"
db ready | grep -x "schema=$target"
db migrate | grep -x "schema=$target"
echo 'migration fixture passed'
