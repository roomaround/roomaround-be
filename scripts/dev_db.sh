#!/usr/bin/env bash
# 서버 실행 JAR에 포함된 JDBC와 Flyway 버전으로 별도 프로세스를 실행한다.
set -euo pipefail
cd "$(dirname "$0")/.."
umask 077
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
unzip -q build/libs/roomaround.jar 'BOOT-INF/lib/*' -d "$work"
timeout -k 10 510 java -cp "$work/BOOT-INF/lib/*" scripts/db/DevDatabase.java "$1" >"$work/output" 2>&1 || {
  echo 'DB 검사 또는 이행 실패. 대상, 권한, 이력, 기존 데이터와 승인 조건을 확인하세요.' >&2
  exit 1
}
if [[ "$1" == check ]]; then
  grep -E '^applied=[0-9]+ pending=[0-9]+$' "$work/output"
elif [[ "$1" == ready || "$1" == migrate ]]; then
  grep -E '^schema=[1-9][0-9]*$' "$work/output"
else
  echo 'DB 검사 완료'
fi
