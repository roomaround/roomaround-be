#!/usr/bin/env bash
# 일회용 PostgreSQL에서 V8까지의 데이터 이행, 충돌, 권한, 재실행을 확인한다.
set -euo pipefail
cd "$(dirname "$0")/.."
export PATH="$(pg_config --bindir):$PATH"
work=$(mktemp -d /tmp/roomaround-db.XXXXXXXX)
for key in ${!PG@}; do unset "$key"; done
export PGHOST="$work" PGUSER=postgres PGDATABASE=fixture
export PGPORT=$(python3 -c 'import socket; s=socket.socket(); s.bind(("127.0.0.1",0)); print(s.getsockname()[1])')
cleanup() {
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
create schema roomaround authorization migrator;
grant usage on schema roomaround to application;
alter default privileges for role migrator in schema roomaround grant select,insert,update,delete on tables to application;
alter default privileges for role migrator in schema roomaround grant usage on sequences to application;
SQL
export FLYWAY_URL="jdbc:postgresql://127.0.0.1:$PGPORT/fixture?currentSchema=roomaround"
export FLYWAY_USER=migrator FLYWAY_PASSWORD=fixture
db() { scripts/dev_db.sh "$1"; }
reject() { if db "$1" 2>/dev/null; then echo "expected failure: $1"; exit 1; fi; }
db seed
sql -c 'revoke all on roomaround.flyway_schema_history from application'
db check | grep -x 'applied=2 pending=6'
reject ready
unset APPROVED_TARGET RESTORE_POINT LEGACY_WRITERS
reject migrate
export APPROVED_TARGET=V8 RESTORE_POINT=confirmed LEGACY_WRITERS=stopped
reject shared-policy
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 2
sql -c "insert into roomaround.member_account(id,nickname) values(gen_random_uuid(),'Same'),(gen_random_uuid(),'same')"
export APPROVED_TARGET=V8 RESTORE_POINT=confirmed LEGACY_WRITERS=stopped
reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 2
sql -c "delete from roomaround.member_account where nickname='same'"
# V5 환경에서 기존 행을 만들고 권한과 이력 경계를 실제로 확인한다.
db seed-v5
db check | grep -x 'applied=5 pending=3'
sql <<'SQL'
insert into roomaround.region(code) values ('fixture-region');
insert into roomaround.venue(id,name,region_code) values ('00000000-0000-4000-8000-000000000001','Fixture venue','fixture-region');
insert into roomaround.theme(id,venue_id,name,duration_seconds) values
 ('00000000-0000-4000-8000-000000000002','00000000-0000-4000-8000-000000000001','Fixture theme',3600);
SQL
# V7/V8이 있는 소스로 공유 V6 승인 경로를 진행할 수 없다.
export APPROVED_TARGET=V6
reject shared-policy
reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 5
db seed-v6
db check | grep -x 'applied=6 pending=2'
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
export APPROVED_TARGET=V8
unset RESTORE_POINT
reject shared-policy
reject migrate
export RESTORE_POINT=confirmed
unset LEGACY_WRITERS
reject shared-policy
reject migrate
export LEGACY_WRITERS=stopped
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 6
reject shared-policy
# #37이 먼저 적용된 V7 상태에서 V8 후속 이행을 검사한다.
db seed-v7
db check | grep -x 'applied=7 pending=1'
reject ready
APPROVED_TARGET=V6 reject shared-policy
APPROVED_TARGET=V7 reject migrate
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
# 실제 승인값은 V8이어야 하고 복구 시점 및 기존 쓰기 중단 조건도 유지한다.
unset RESTORE_POINT
reject migrate
export RESTORE_POINT=confirmed
unset LEGACY_WRITERS
reject migrate
export LEGACY_WRITERS=stopped
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 7
db migrate
db ready
db check | grep -x 'applied=8 pending=0'
reject shared-policy
APPROVED_TARGET=V6 reject shared-policy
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
FLYWAY_USER=application reject migrate
reject app
test "$(sql -c "select count(*) from roomaround.member_account where auth_status='PENDING'")" = 1
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history where success')" = 8
sql -c 'grant update(checksum) on roomaround.flyway_schema_history to application'
FLYWAY_USER=application reject app
sql -c 'revoke update(checksum) on roomaround.flyway_schema_history from application'
sql -c 'alter role application noinherit; grant migrator to application'
FLYWAY_USER=application reject app
sql -c 'revoke migrator from application; alter role application inherit'
sql -c 'create role indirect; grant update(checksum) on roomaround.flyway_schema_history to indirect; grant indirect to application'
FLYWAY_USER=application reject app
sql -c 'revoke indirect from application'
sql -c 'grant create on schema roomaround to application'
FLYWAY_USER=application reject app
sql -c "update roomaround.flyway_schema_history set checksum=0 where version='2'"
reject check
echo 'migration fixture passed'
