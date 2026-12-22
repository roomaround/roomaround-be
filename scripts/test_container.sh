#!/usr/bin/env bash
# 일회용 PostgreSQL과 API에서 기동, 종료 신호와 재시작을 검증한다.
set -euo pipefail
cd "$(dirname "$0")/.."

project="roomaround-test-$(date +%s)-$$"
export ROOMAROUND_IMAGE="roomaround-api:$project"
export ROOMAROUND_ENV_FILE="$PWD/scripts/container.env.example"
compose=(docker compose --env-file /dev/null -p "$project" -f compose.yaml -f compose.api.yaml -f compose.local.yaml)

python3 - <<'PY'
import zipfile
with zipfile.ZipFile("build/libs/roomaround.jar") as jar:
    entries = [name.removeprefix("BOOT-INF/classes/") for name in jar.namelist()
               if name.startswith("BOOT-INF/classes/") and not name.endswith("/")]
    profiles = {"application.properties", "application-dev.properties"}
    if not profiles.issubset(entries) or not any(name.startswith("db/migration/") for name in entries):
        raise SystemExit("기본·개발 설정 또는 DB 이행 파일이 없습니다.")
    for name in entries:
        if name in profiles or name.endswith((".class", ".kotlin_module")):
            continue
        if name.startswith("db/migration/V") and name.endswith(".sql"):
            continue
        raise SystemExit("실행 JAR에 허용되지 않은 리소스가 있습니다.")
PY
docker compose --env-file /dev/null -f compose.api.yaml config --quiet
"${compose[@]}" config --quiet
revision=0123456789abcdef0123456789abcdef01234567
schema=$(find src/main/resources/db/migration -name 'V*__*.sql' | wc -l | tr -d ' ')
docker build --build-arg "REVISION=$revision" --build-arg "SCHEMA=$schema" -t "$ROOMAROUND_IMAGE" .
cleanup() {
    "${compose[@]}" down -v
    docker image rm "$ROOMAROUND_IMAGE"
}
trap cleanup EXIT
test "$(docker image inspect --format '{{ index .Config.Labels "org.roomaround.schema" }}' "$ROOMAROUND_IMAGE")" = "$schema"

start_api() {
    "${compose[@]}" up -d --wait --wait-timeout 180
    id=$("${compose[@]}" ps -q api)
    test "$(docker exec "$id" id -u)" = 10001
    test "$(docker inspect -f '{{.HostConfig.Memory}}' "$id")" = 536870912
    test -z "$(docker port "$id")"
    docker exec "$id" wget -qO- http://127.0.0.1:8080/actuator/health | grep -q '"status":"UP"'
    docker exec "$id" wget -SO /dev/null http://127.0.0.1:8080/actuator/health 2>&1 |
        grep -i "X-Roomaround-Revision: $revision"
    docker exec "$id" uname -m
    docker stats --no-stream --format '{{.MemUsage}}' "$id"
}
start_api
"${compose[@]}" stop api
case "$(docker inspect -f '{{.State.OOMKilled}}:{{.State.ExitCode}}' "$id")" in
    false:143|false:0) ;;
    *) echo "정상 종료 실패" >&2; exit 1 ;;
esac
docker logs "$id" 2>&1 | grep -F 'Graceful shutdown complete'
start_api
