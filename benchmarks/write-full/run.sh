#!/usr/bin/env bash
set -Eeuo pipefail
cd "$(dirname "$0")/../.."
out=${BYTEME_WRITE_OUT:-benchmarks/results/write-full-local}
reps=${BYTEME_REPS:-3}
vu_scale=${BYTEME_VU_SCALE:-0.1}
time_scale=${BYTEME_TIME_SCALE:-0.1}
k6=${BYTEME_K6:-k6}
jar=$(realpath "${BYTEME_JAR:-target/application.jar}")
if [[ -e "$out" ]]; then echo "Output already exists: $out" >&2; exit 1; fi
mkdir -p "$out/raw"
out=$(realpath "$out")
python3 -c 'import socket; s=socket.socket(); s.setsockopt(socket.SOL_SOCKET,socket.SO_REUSEADDR,1); s.bind(("127.0.0.1",18080)); s.close()'
mysql_name="byteme-write-mysql-$$"
redis_name="byteme-write-redis-$$"
tmp=$(mktemp -d /tmp/byteme-write.XXXXXX)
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
for i in $(seq 1 90); do docker exec "$mysql_name" mysql -h127.0.0.1 -uroot -pbench-local -e 'SELECT 1' >/dev/null 2>&1 && break; sleep 2; done
docker exec "$mysql_name" mysql -h127.0.0.1 -uroot -pbench-local -e 'SELECT 1' >/dev/null 2>&1
mysql() { docker exec -i "$mysql_name" mysql -h127.0.0.1 -uroot -pbench-local "$@"; }
mysql byteme < src/main/resources/db/schema.sql
mysql byteme -e "UPDATE performance_schema.setup_instruments SET ENABLED='YES', TIMED='YES' WHERE NAME='transaction'; UPDATE performance_schema.setup_consumers SET ENABLED='YES' WHERE NAME='events_transactions_current'"
reset_data() {
 mysql byteme <<'SQL'
SET FOREIGN_KEY_CHECKS=0;
TRUNCATE order_event_outbox; TRUNCATE customer_notifications; TRUNCATE sales_report_orders; TRUNCATE sales_report_daily;
TRUNCATE flash_sale_outbox; TRUNCATE flash_sale_order_requests; TRUNCATE flash_sales;
TRUNCATE checkout_idempotency; TRUNCATE order_items; TRUNCATE orders; TRUNCATE cart_items; TRUNCATE carts; TRUNCATE foods; TRUNCATE categories; TRUNCATE users;
SET FOREIGN_KEY_CHECKS=1;
SQL
 mysql byteme < src/main/resources/db/seed.sql
 mysql byteme < kaggle/bench/bench-seed.sql
 mysql byteme -e "UPDATE foods SET stock_quantity=1000000 WHERE id IN (1,2,3,4,5,7,8,9)"
 if [[ "$1" == stock || "$1" == storm ]]; then mysql byteme -e "UPDATE foods SET stock_quantity=50 WHERE id=1"; fi
 if [[ "$1" == thousand10 ]]; then
  mysql byteme <<'SQL'
UPDATE foods SET stock_quantity=10000 WHERE status='ACTIVE';
INSERT INTO carts(user_id) SELECT id FROM users WHERE id BETWEEN 1001 AND 2000;
INSERT INTO cart_items(cart_id,food_id,quantity)
SELECT cart_id, food_id, 1 FROM (
  SELECT c.id AS cart_id, f.id AS food_id,
         ROW_NUMBER() OVER (PARTITION BY c.id ORDER BY CRC32(CONCAT(c.user_id, ':', f.id)), f.id) AS rn
  FROM carts c CROSS JOIN foods f WHERE c.user_id BETWEEN 1001 AND 2000 AND f.status='ACTIVE'
) chosen WHERE rn <= 10;
SQL
 fi
 docker exec "$redis_name" redis-cli FLUSHDB >/dev/null
}
DB_URL="jdbc:mysql://127.0.0.1:${mysql_port}/byteme?useSSL=false&allowPublicKeyRetrieval=true&serverTimezone=UTC" DB_USERNAME=root DB_PASSWORD=bench-local \
 AUTH_JWT_PRIVATE_KEY_FILE="$tmp/private.pem" AUTH_JWT_PUBLIC_KEY_FILE="$tmp/public.pem" SERVER_PORT=18080 SPRING_DATA_REDIS_PORT="$redis_port" \
 BYTEME_FLASH_SALE_MESSAGING_ENABLED=false BYTEME_NOTIFICATIONS_ENABLED=false BYTEME_SALES_REPORT_ENABLED=false \
 AUTH_LOGIN_EMAIL_LIMIT=1000000 AUTH_LOGIN_IP_LIMIT=1000000 java -Xms512m -Xmx2g -jar "$jar" > "$out/raw/server.log" 2>&1 &
app_pid=$!
for i in $(seq 1 90); do curl -fsS http://127.0.0.1:18080/api/foods >/dev/null 2>&1 && break; kill -0 "$app_pid" 2>/dev/null || { tail -20 "$out/raw/server.log" >&2; exit 1; }; sleep 1; done
curl -fsS http://127.0.0.1:18080/api/foods >/dev/null || { echo "Application startup timed out" >&2; exit 1; }
for rep in $(seq 1 "$reps"); do
 for mode in ${BYTEME_WRITE_MODES:-cart hot distributed stock lifecycle race admin}; do
  echo "$(date -Iseconds) $mode repeat $rep"
  reset_data "$mode"
  if [[ "$mode" == lifecycle ]]; then script=kaggle/k6/order-lifecycle.js; elif [[ "$mode" == storm ]]; then script=kaggle/k6/checkout-contention-500.js; elif [[ "$mode" == thousand10 ]]; then script=kaggle/k6/checkout-1000-ten-foods.js; else script=kaggle/k6/write-suite.js; fi
  mysql --batch --raw byteme -e "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time')" > "$out/raw/$mode-$rep.locks-before.tsv"
  mysql --batch --raw byteme -e "SELECT EVENT_NAME, COUNT_STAR, SUM_TIMER_WAIT FROM performance_schema.events_transactions_summary_global_by_event_name" > "$out/raw/$mode-$rep.transactions-before.tsv"
  curl -fsS http://127.0.0.1:18080/actuator/prometheus > "$out/raw/$mode-$rep.prometheus-before" || true
  set +e
  "$k6" run --quiet --no-color -e BASE_URL=http://127.0.0.1:18080 -e VU_SCALE="$vu_scale" -e TIME_SCALE="$time_scale" -e WRITE_MODE="$mode" -e CHECKOUT_REQUEST_TIMEOUT="${BYTEME_REQUEST_TIMEOUT:-30s}" --summary-export "$out/raw/$mode-$rep.json" "$script" > "$out/raw/$mode-$rep.log" 2>&1
  code=$?
  set -e
  echo "$code" > "$out/raw/$mode-$rep.exit"
  mysql --batch --raw byteme -e "SHOW GLOBAL STATUS WHERE Variable_name IN ('Innodb_row_lock_waits','Innodb_row_lock_time')" > "$out/raw/$mode-$rep.locks-after.tsv"
  mysql --batch --raw byteme -e "SELECT EVENT_NAME, COUNT_STAR, SUM_TIMER_WAIT FROM performance_schema.events_transactions_summary_global_by_event_name" > "$out/raw/$mode-$rep.transactions-after.tsv"
  curl -fsS http://127.0.0.1:18080/actuator/prometheus > "$out/raw/$mode-$rep.prometheus-after" || true
  [[ -s "$out/raw/$mode-$rep.json" ]] || { echo "Missing result $mode-$rep" >&2; exit 1; }
  initial=1000000; [[ "$mode" == stock || "$mode" == storm ]] && initial=50
  [[ "$mode" == thousand10 ]] && initial=10000
  mysql --batch --raw byteme > "$out/raw/$mode-$rep.stock.tsv" <<SQL
SELECT f.id, f.stock_quantity, COALESCE(SUM(CASE WHEN o.user_id BETWEEN 1001 AND 3000 AND o.status <> 'CANCELLED' THEN i.quantity ELSE 0 END),0) AS active_sold,
CASE WHEN f.id=1 OR '$mode'='thousand10' THEN $initial ELSE 1000000 END AS initial_stock
FROM foods f LEFT JOIN order_items i ON i.food_id=f.id LEFT JOIN orders o ON o.id=i.order_id
WHERE f.id IN (1,2,3,4,5,7,8,9) GROUP BY f.id,f.stock_quantity ORDER BY f.id;
SELECT o.status, COUNT(*) FROM orders o WHERE o.user_id BETWEEN 1001 AND 3000 GROUP BY o.status;
SELECT COUNT(DISTINCT c.user_id) AS customers_with_food_in_cart FROM carts c JOIN cart_items ci ON ci.cart_id=c.id WHERE c.user_id BETWEEN 1001 AND 1500 AND ci.food_id=1;
SELECT COUNT(*) AS customers_with_duplicate_orders FROM (SELECT o.user_id FROM orders o WHERE o.user_id BETWEEN 1001 AND 1500 GROUP BY o.user_id HAVING COUNT(*) > 1) duplicates;
SELECT COUNT(DISTINCT o.user_id) AS customers_with_order_and_cart FROM orders o JOIN carts c ON c.user_id=o.user_id JOIN cart_items ci ON ci.cart_id=c.id WHERE o.user_id BETWEEN 1001 AND 1500 AND ci.food_id=1;
SELECT COUNT(*) AS invalid_admin_prices FROM order_items i JOIN orders o ON o.id=i.order_id WHERE o.user_id BETWEEN 1001 AND 3000 AND i.food_id=1 AND i.unit_price NOT IN (65000,66000);
SQL
  if [[ "$mode" == thousand10 ]]; then
   mysql --batch --raw byteme > "$out/raw/$mode-$rep.verification.tsv" <<'SQL'
SELECT COUNT(*) AS orders, COALESCE(SUM(items),0) AS total_items, COALESCE(SUM(items <> 10 OR quantity <> 10),0) AS invalid_orders FROM (
 SELECT o.id, COUNT(i.id) AS items, COALESCE(SUM(i.quantity),0) AS quantity
 FROM orders o LEFT JOIN order_items i ON i.order_id=o.id WHERE o.user_id BETWEEN 1001 AND 2000 GROUP BY o.id
) t;
SELECT COUNT(*) AS remaining_carts, COALESCE(SUM(items),0) AS remaining_items, COALESCE(SUM(items <> 10 OR quantity <> 10),0) AS invalid_carts FROM (
 SELECT c.id, COUNT(ci.id) AS items, COALESCE(SUM(ci.quantity),0) AS quantity FROM carts c JOIN cart_items ci ON ci.cart_id=c.id
 WHERE c.user_id BETWEEN 1001 AND 2000 GROUP BY c.id
) t;
SELECT COUNT(*) AS duplicate_customers FROM (SELECT user_id FROM orders WHERE user_id BETWEEN 1001 AND 2000 GROUP BY user_id HAVING COUNT(*) > 1) t;
SELECT COUNT(DISTINCT o.user_id) AS order_and_cart_customers FROM orders o JOIN carts c ON c.user_id=o.user_id JOIN cart_items ci ON ci.cart_id=c.id WHERE o.user_id BETWEEN 1001 AND 2000;
SELECT COUNT(*) AS inventory_mismatches FROM (
 SELECT f.id, f.stock_quantity, COALESCE(SUM(CASE WHEN o.user_id BETWEEN 1001 AND 2000 AND o.status <> 'CANCELLED' THEN i.quantity ELSE 0 END),0) AS sold
 FROM foods f LEFT JOIN order_items i ON i.food_id=f.id LEFT JOIN orders o ON o.id=i.order_id
 WHERE f.status='ACTIVE' GROUP BY f.id,f.stock_quantity
 HAVING f.stock_quantity < 0 OR f.stock_quantity + sold <> 10000
) t;
SQL
  fi
  python3 - "$out/raw/$mode-$rep.stock.tsv" "$out/raw/$mode-$rep.invariant.json" "$mode" <<'PY'
import json,sys
lines=open(sys.argv[1]).read().splitlines(); rows=[x.split('\t') for x in lines[1:9]]
errors=[r for r in rows if len(r)!=4 or int(r[1])<0 or int(r[1])+int(r[2])!=int(r[3])]
prices=int(lines[-1]); result={'stock_ok':not errors,'invalid_stock_rows':errors,'invalid_admin_prices':prices if sys.argv[3]=='admin' else None}
if sys.argv[3]=='thousand10':
 from pathlib import Path
 base=Path(sys.argv[2]); raw=base.with_name(base.name.replace('.invariant.json','.verification.tsv')).read_text().splitlines()
 orders,order_items,bad_orders=map(int,raw[1].split('\t'))
 carts,cart_items,bad_carts=map(int,raw[3].split('\t'))
 duplicates,overlap,mismatches=map(lambda i:int(raw[i]),(5,7,9))
 summary=json.loads(base.with_name(base.name.replace('.invariant.json','.json')).read_text())
 created=summary['metrics']['checkout_created']['count']
 result['all_1000_users_ok']=(orders==created and orders+carts==1000 and order_items==10*orders and cart_items==10*carts and bad_orders==bad_carts==duplicates==overlap==mismatches==0)
 result.update(orders=orders,remaining_carts=carts,inventory_mismatches=mismatches)
 result['stock_ok']=result['stock_ok'] and result['all_1000_users_ok']
open(sys.argv[2],'w').write(json.dumps(result,ensure_ascii=False)+'\n')
PY
 done
done
python3 benchmarks/write-full/summarize.py "$out" > "$out/summary.txt"
echo "Results: $out"
