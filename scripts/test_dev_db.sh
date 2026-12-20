#!/usr/bin/env bash
# 일회용 PostgreSQL에서 V2 데이터 이행, 충돌, 권한, 재실행을 확인한다.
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
db check | grep -x 'applied=2 pending=3'
reject ready
unset APPROVED_TARGET RESTORE_POINT LEGACY_WRITERS
reject migrate
sql -c "insert into roomaround.member_account(id,nickname) values(gen_random_uuid(),'Same'),(gen_random_uuid(),'same')"
export APPROVED_TARGET=V5 RESTORE_POINT=confirmed LEGACY_WRITERS=stopped
reject migrate
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history')" = 2
sql -c "delete from roomaround.member_account where nickname='same'"
db migrate
db migrate
db ready
FLYWAY_USER=application db app
FLYWAY_USER=application reject migrate
reject app
test "$(sql -c "select count(*) from roomaround.member_account where auth_status='PENDING'")" = 1
test "$(sql -c 'select count(*) from roomaround.flyway_schema_history where success')" = 5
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
