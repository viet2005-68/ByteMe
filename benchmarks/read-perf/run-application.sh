#!/usr/bin/env bash
set -euo pipefail

: "${DB_URL:?Set DB_URL to the benchmark database}"
: "${DB_USERNAME:?Set DB_USERNAME to the benchmark user}"
: "${DB_PASSWORD:?Set DB_PASSWORD}"
: "${AUTH_JWT_PRIVATE_KEY_FILE:?Set AUTH_JWT_PRIVATE_KEY_FILE}"
: "${AUTH_JWT_PUBLIC_KEY_FILE:?Set AUTH_JWT_PUBLIC_KEY_FILE}"

export SERVER_PORT="${SERVER_PORT:-18080}"
export SPRING_THREADS_VIRTUAL_ENABLED="${SPRING_THREADS_VIRTUAL_ENABLED:-false}"
export SPRING_MAIN_KEEP_ALIVE=true
export SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE="${SPRING_DATASOURCE_HIKARI_MAXIMUM_POOL_SIZE:-50}"
export SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE="${SPRING_DATASOURCE_HIKARI_MINIMUM_IDLE:-10}"
export BYTEME_ORDERS_CQRS_ENABLED="${BYTEME_ORDERS_CQRS_ENABLED:-false}"
export BYTEME_FLASH_SALE_MESSAGING_ENABLED="${BYTEME_FLASH_SALE_MESSAGING_ENABLED:-false}"
export BYTEME_NOTIFICATIONS_ENABLED="${BYTEME_NOTIFICATIONS_ENABLED:-false}"
export BYTEME_SALES_REPORT_ENABLED="${BYTEME_SALES_REPORT_ENABLED:-false}"
# Rate limit API (ADR-08) tính theo IP/tài khoản; bộ phát tải dùng một IP nên tắt để giữ workload cũ.
export API_RATE_LIMIT_ENABLED="${API_RATE_LIMIT_ENABLED:-false}"

# Keep heap and bind address identical across runs.
exec java -Xms512m -Xmx2g -jar "${BYTEME_BENCH_JAR:-target/application.jar}" \
    --server.address=127.0.0.1 --debug=false --trace=false
