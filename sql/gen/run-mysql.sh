#!/usr/bin/env bash
# 로컬 시험용 MySQL 8.4 컨테이너(shop-mysql-test)에 SQL을 처음부터 다시 실행합니다.
# 사용: bash sql/gen/run-mysql.sh [파일...]   (파일을 안 주면 전체 순서대로)
set -e
cd "$(dirname "$0")/.."
C=shop-mysql-test
M="docker exec -i $C mysql -uroot -plocaltest --default-character-set=utf8mb4"
$M -e "DROP DATABASE IF EXISTS shop; CREATE DATABASE shop CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;" 2>&1 | grep -v Warning || true
FILES=("$@")
if [ ${#FILES[@]} -eq 0 ]; then
  FILES=(ddl/00_common_code.sql ddl/0[1-9]_*.sql ddl/1[0-1]_*.sql ddl/90_foreign_keys.sql ddl/91_triggers.sql data/01_common_code.sql)
fi
for f in "${FILES[@]}"; do
  [ -f "$f" ] || continue
  echo "== $f"
  $M shop < "$f" 2>&1 | grep -v "Using a password" || true
done
