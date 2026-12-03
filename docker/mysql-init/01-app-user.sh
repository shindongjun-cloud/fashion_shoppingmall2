#!/bin/bash
# 앱 계정 shop_app: 데이터 읽기·쓰기만 (테이블·트리거는 못 바꿈)
set -e
mysql -uroot -p"$MYSQL_ROOT_PASSWORD" <<SQL
CREATE USER IF NOT EXISTS 'shop_app'@'%' IDENTIFIED BY '${SHOP_DB_APP_PASSWORD}';
GRANT SELECT, INSERT, UPDATE, DELETE ON shop.* TO 'shop_app'@'%';
FLUSH PRIVILEGES;
SQL
