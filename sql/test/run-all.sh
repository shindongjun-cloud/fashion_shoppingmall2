#!/bin/bash
# 빈 DB부터 전체 SQL 실행 → 시험 1~8 (Docker 컨테이너 shop-mysql-test 필요, sql/README.md 참고)
cd "$(dirname "$0")/.."
M="docker exec -i shop-mysql-test mysql -uroot -plocaltest shop"
bash gen/run-mysql.sh 2>&1 | grep -v "^==" | grep -v Warning
for f in test/01_base.sql test/02_product_stock.sql test/03_member_order.sql test/04_payment_paid.sql test/05_ship_deliver.sql test/06_setup_reject.sql; do
  echo "=== $f"; $M < "$f" 2>&1 | grep -v Warning
done
echo "=== 마지막 1개 동시 예약"
( $M < test/concurrency/a.sql 2>&1 | grep -v Warning ) &
sleep 1; $M < test/concurrency/b.sql 2>&1 | grep -v Warning; wait
$M < test/concurrency/check.sql 2>&1 | grep -v Warning
echo "=== 거부 시험"; bash test/07_reject.sh
echo "=== 부분 취소"; $M < test/08_partial_cancel.sql 2>&1 | grep -v Warning
