#!/usr/bin/env bash
# Chỉ chạy khi official entrypoint khởi tạo một data directory mới.
(
    set -Eeuo pipefail

    password_variables=(MYSQL_ROOT_PASSWORD ORDER_DB_PASSWORD PRODUCT_DB_PASSWORD INVENTORY_DB_PASSWORD PAYMENT_DB_PASSWORD)
    for variable in "${password_variables[@]}"; do
        if [[ ! ${!variable:-} =~ ^[A-Za-z0-9_-]{32,128}$ ]]; then
            printf 'Invalid or missing credential in %s; values are never logged.\n' "$variable" >&2
            exit 1
        fi
    done

    export MYSQL_PWD="$MYSQL_ROOT_PASSWORD"
    databases=(order_db product_db inventory_db payment_db)
    accounts=(order_user product_user inventory_user payment_user)
    password_variables=(ORDER_DB_PASSWORD PRODUCT_DB_PASSWORD INVENTORY_DB_PASSWORD PAYMENT_DB_PASSWORD)

    for index in "${!databases[@]}"; do
        database=${databases[$index]}
        account=${accounts[$index]}
        variable=${password_variables[$index]}
        password=${!variable}
        # GRANT database-level hiểu _ là wildcard: escape để chỉ khớp database chính xác.
        grant_database=${database//_/\\_}
        mysql --protocol=socket --user=root --batch <<SQL
CREATE DATABASE \`${database}\` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci;
CREATE USER '${account}'@'%' IDENTIFIED BY '${password}';
GRANT ALL PRIVILEGES ON \`${grant_database}\`.* TO '${account}'@'%';
SQL
        printf 'Initialized %s with isolated account %s.\n' "$database" "$account"
    done
    unset MYSQL_PWD password
)
