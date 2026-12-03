#!/bin/bash
# 사용: bash sql/gen/show.sh 테이블1 테이블2 ... → 칸(필수 = *)·CHECK(코드 그룹·여부 검사 제외)
IN=$(printf "'%s'," "$@"); IN=${IN%,}
docker exec shop-mysql-test mysql -uroot -plocaltest shop -N -e "
SELECT CONCAT('## ', table_name, ': ', GROUP_CONCAT(CONCAT(column_name, IF(is_nullable='NO' AND column_default IS NULL AND extra NOT LIKE '%auto%' AND extra NOT LIKE '%GENER%','*','')) ORDER BY ordinal_position SEPARATOR ' '))
FROM information_schema.columns WHERE table_schema='shop' AND table_name IN ($IN) AND column_name NOT IN ('created_at','created_by','updated_at','updated_by') GROUP BY table_name;
SELECT CONCAT(tc.table_name,'.',cc.constraint_name,': ', cc.check_clause)
FROM information_schema.check_constraints cc JOIN information_schema.table_constraints tc ON tc.constraint_name=cc.constraint_name AND tc.constraint_schema=cc.constraint_schema
WHERE cc.constraint_schema='shop' AND tc.table_name IN ($IN) AND cc.check_clause NOT LIKE '%is null) or (left(%' AND cc.constraint_name NOT LIKE '%bool';" 2>&1 | grep -v Warning | sed "s/_utf8mb4\\'/'/g; s/\\'/'/g; s/\`//g"
