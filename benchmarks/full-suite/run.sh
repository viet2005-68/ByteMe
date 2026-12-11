#!/usr/bin/env bash
set -Eeuo pipefail
cd "$(dirname "$0")/../.."
out=${BYTEME_BENCH_OUT:-benchmarks/results/full-suite-local}
vu_scale=${BYTEME_VU_SCALE:-0.2}
time_scale=${BYTEME_TIME_SCALE:-0.2}
reps=${BYTEME_REPS:-3}
k6=${BYTEME_K6:-k6}
jar=${BYTEME_JAR:-target/application.jar}
mysql_name="byteme-bench-mysql-$$"
redis_name="byteme-bench-redis-$$"
tmp=$(mktemp -d /tmp/byteme-suite.XXXXXX)
mkdir -p "$out/raw"
out=$(realpath "$out")
if [[ ${BYTEME_ONLY_READ:-0} != 1 ]] && compgen -G "$out/raw/*.json" >/dev/null; then
  echo "Output directory contains previous results; set BYTEME_BENCH_OUT to a new directory" >&2; exit 1
fi
python3 -c 'import socket; s=socket.socket(); s.setsockopt(socket.SOL_SOCKET, socket.SO_REUSEADDR, 1); s.bind(("127.0.0.1",18080)); s.close()' || { echo "Port 18080 is already in use" >&2; exit 1; }
jar=$(realpath "$jar")
app_pid=
cleanup() {
  if [[ -n "$app_pid" ]]; then kill "$app_pid" 2>/dev/null || true; wait "$app_pid" 2>/dev/null || true; fi
  docker rm -f "$mysql_name" "$redis_name" >/dev/null 2>&1 || true
  rm -rf "$tmp"
}
trap cleanup EXIT
openssl genpkey -algorithm RSA -pkeyopt rsa_keygen_bits:2048 -out "$tmp/private.pem" 2>/dev/null
chmod 600 "$tmp/private.pem"
openssl pkey -in "$tmp/private.pem" -pubout -out "$tmp/public.pem" 2>/dev/null
docker run -d --name "$mysql_name" -e MYSQL_ROOT_PASSWORD=bench-local -e MYSQL_DATABASE=byteme -p 127.0.0.1::3306 mysql:8.4 >/dev/null
docker run -d --name "$redis_name" -p 127.0.0.1::6379 redis:7.4-alpine >/dev/null
mysql_port=$(docker port "$mysql_name" 3306/tcp | awk -F: 'NR==1 {print $NF}')
redis_port=$(docker port "$redis_name" 6379/tcp | awk -F: 'NR==1 {print $NF}')
for i in $(seq 1 90); do
  docker exec "$mysql_name" mysql -uroot -pbench-local -e "SELECT 1" >/dev/null 2>&1 && break
  sleep 2
done
docker exec "$mysql_name" mysql -uroot -pbench-local -e "SELECT 1" >/dev/null 2>&1
mysql() { docker exec -i "$mysql_name" mysql -uroot -pbench-local "$@"; }
seed_base() {
  mysql -e 'DROP DATABASE IF EXISTS byteme; CREATE DATABASE byteme CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci'
  mysql byteme < "${BYTEME_SCHEMA:-src/main/resources/db/schema.sql}"
  mysql byteme < src/main/resources/db/seed.sql
}
start_app() {
 DB_URL="jdbc:mysql://127.0.0.1:${mysql_port}/byteme?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" DB_USERNAME=root DB_PASSWORD=bench-local \
 AUTH_JWT_PRIVATE_KEY_FILE="$tmp/private.pem" AUTH_JWT_PUBLIC_KEY_FILE="$tmp/public.pem" SERVER_PORT=18080 SPRING_DATA_REDIS_PORT="$redis_port" \
 BYTEME_FLASH_SALE_MESSAGING_ENABLED=false BYTEME_NOTIFICATIONS_ENABLED=false BYTEME_SALES_REPORT_ENABLED=false \
 AUTH_LOGIN_EMAIL_LIMIT=1000000 AUTH_LOGIN_IP_LIMIT=1000000 SPRING_THREADS_VIRTUAL_ENABLED="${BYTEME_VIRTUAL_THREADS:-false}" SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE=50 SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE=10 java -Xms512m -Xmx2g -jar "$jar" > "$out/raw/server-$1.log" 2>&1 &
 app_pid=$!
 for i in $(seq 1 90); do
   if curl -fsS http://127.0.0.1:18080/api/foods >/dev/null 2>&1; then return; fi
   kill -0 "$app_pid" 2>/dev/null || { echo "Application failed; see $out/raw/server-$1.log" >&2; exit 1; }
   sleep 1
 done
 echo 'Application startup timed out' >&2; exit 1
}
stop_app() { kill "$app_pid"; wait "$app_pid" || true; app_pid=; }
if [[ ${BYTEME_ONLY_READ:-0} != 1 ]]; then
seed_base
if [[ ${BYTEME_SKIP_BENCH_SEED:-0} != 1 ]]; then mysql byteme < kaggle/bench/bench-seed.sql; fi
start_app k6
for rep in $(seq 1 "$reps"); do
  for scenario in ${BYTEME_SCENARIOS:-browse phase1-mixed mixed-distinct checkout order-lifecycle}; do
    echo "$(date -Iseconds) $scenario repeat $rep"
    set +e
    "$k6" run --quiet --no-color -e BASE_URL=http://127.0.0.1:18080 -e VU_SCALE="$vu_scale" -e TIME_SCALE="$time_scale" --summary-export "$out/raw/$scenario-$rep.json" "kaggle/k6/$scenario.js" > "$out/raw/$scenario-$rep.log" 2>&1
    result=$?
    set -e
    echo "$result" > "$out/raw/$scenario-$rep.exit"
    curl -fsS http://127.0.0.1:18080/actuator/prometheus > "$out/raw/$scenario-$rep.prometheus" || true
    [[ -s "$out/raw/$scenario-$rep.json" ]] || { echo "k6 did not produce results: $scenario-$rep" >&2; exit 1; }
  done
done
stop_app
fi
if [[ ${BYTEME_K6_ONLY:-0} != 1 ]]; then
seed_base
python3 benchmarks/read-perf/seed.py | mysql byteme
start_app read
BYTEME_BASE_URL=http://127.0.0.1:18080 BYTEME_SCENARIOS=browse,employee-queue BYTEME_VUS="${BYTEME_READ_VUS:-50,100}" BYTEME_REPEATS="$reps" BYTEME_WARM_SECONDS="${BYTEME_WARM_SECONDS:-5}" BYTEME_DURATION_SECONDS="${BYTEME_DURATION_SECONDS:-15}" node benchmarks/read-perf/run.mjs > "$out/read-results.jsonl" 2> "$out/raw/read.log"
fi
echo "Results: $out"
