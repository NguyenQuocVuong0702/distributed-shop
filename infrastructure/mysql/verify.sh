#!/usr/bin/env bash
# Smoke test hạ tầng, không tạo bảng nghiệp vụ hoặc nạp seed sản phẩm.
set -Eeuo pipefail
mode=${1:?Expected pre, post or cleanup}
probe=${2:?Expected unique probe table name}
[[ $probe =~ ^__infra_probe_[a-f0-9]{32}$ ]] || { echo 'Invalid probe identifier.' >&2; exit 1; }

databases=(order_db product_db inventory_db payment_db)
accounts=(order_user product_user inventory_user payment_user)
password_variables=(ORDER_DB_PASSWORD PRODUCT_DB_PASSWORD INVENTORY_DB_PASSWORD PAYMENT_DB_PASSWORD)

root_sql() {
    MYSQL_PWD="$MYSQL_ROOT_PASSWORD" mysql --protocol=socket --user=root --batch --skip-column-names --execute="$1"
}

app_sql() {
    local index=$1 database=$2 statement=$3 variable
    variable=${password_variables[$index]}
    MYSQL_PWD="${!variable}" mysql --protocol=TCP --host=127.0.0.1 --user="${accounts[$index]}" \
        --database="$database" --connect-timeout=3 --batch --skip-column-names --execute="$statement"
}

case "$mode" in
    pre)
        [[ $(root_sql "SELECT COUNT(*) FROM information_schema.SCHEMATA WHERE SCHEMA_NAME IN ('order_db','product_db','inventory_db','payment_db') AND DEFAULT_CHARACTER_SET_NAME='utf8mb4' AND DEFAULT_COLLATION_NAME='utf8mb4_0900_ai_ci';") == 4 ]]
        [[ $(root_sql 'SELECT @@global.time_zone;') == '+00:00' ]]
        [[ $(root_sql 'SELECT @@character_set_server;') == utf8mb4 ]]
        [[ $(root_sql "SELECT COUNT(*) FROM mysql.user WHERE User='root' AND Host <> 'localhost';") == 0 ]]
        [[ $(root_sql "SELECT COUNT(*) FROM mysql.user WHERE User IN ('order_user','product_user','inventory_user','payment_user') AND (Super_priv='Y' OR Grant_priv='Y' OR File_priv='Y' OR Create_user_priv='Y' OR Create_priv='Y');") == 0 ]]
        printf 'PASS: 4 databases, utf8mb4, UTC, local-only root and no global application privileges.\n'
        for index in "${!databases[@]}"; do
            database=${databases[$index]}
            [[ $(app_sql "$index" "$database" 'SELECT DATABASE();') == "$database" ]]
            for other in "${databases[@]}"; do
                [[ $other == "$database" ]] && continue
                if denial=$(app_sql "$index" "$other" 'SELECT 1;' 2>&1); then
                    printf 'FAIL: %s unexpectedly accessed %s.\n' "${accounts[$index]}" "$other" >&2
                    exit 1
                fi
                [[ $denial == *'ERROR 1044'* ]] || { echo 'Expected access denied, received a different failure.' >&2; exit 1; }
            done
            app_sql "$index" "$database" "CREATE TABLE \`$probe\` (id TINYINT PRIMARY KEY, payload VARCHAR(32) NOT NULL) ENGINE=InnoDB; INSERT INTO \`$probe\` VALUES (1, CONVERT(0xF09F9880 USING utf8mb4));"
            [[ $(app_sql "$index" "$database" "SELECT HEX(payload) FROM \`$probe\` WHERE id=1;") == F09F9880 ]]
            printf 'PASS: %s login, 3 cross-database denials and utf8mb4 probe write.\n' "${accounts[$index]}"
        done
        root_sql 'SELECT VERSION();'
        ;;
    post)
        for index in "${!databases[@]}"; do
            [[ $(app_sql "$index" "${databases[$index]}" "SELECT HEX(payload) FROM \`$probe\` WHERE id=1;") == F09F9880 ]]
        done
        printf 'PASS: all 4 committed probes survived container restart.\n'
        ;;
    cleanup)
        for database in "${databases[@]}"; do
            root_sql "DROP TABLE IF EXISTS \`$database\`.\`$probe\`;"
        done
        [[ $(root_sql "SELECT COUNT(*) FROM information_schema.TABLES WHERE TABLE_SCHEMA IN ('order_db','product_db','inventory_db','payment_db') AND TABLE_NAME='$probe';") == 0 ]]
        printf 'PASS: removed only the 4 temporary probe tables.\n'
        ;;
    *) echo 'Unknown verification mode.' >&2; exit 1 ;;
esac
