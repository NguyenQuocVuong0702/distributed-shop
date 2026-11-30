CREATE TABLE inventory_stock (
    product_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    on_hand_quantity INT NOT NULL,
    reserved_quantity INT NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT ck_stock_quantities CHECK (on_hand_quantity >= 0 AND reserved_quantity >= 0 AND reserved_quantity <= on_hand_quantity),
    CONSTRAINT ck_stock_version CHECK (version >= 1),
    CONSTRAINT ck_stock_uuid CHECK (REGEXP_LIKE(product_id, '^[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12}$', 'c'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- A durable per-order fence also serializes release-before-reserve on an absent reservation.
CREATE TABLE inventory_orders (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservations (
    reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL PRIMARY KEY,
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    status VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_fingerprint CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NULL,
    expires_at DATETIME(3) NULL,
    failure_code VARCHAR(32) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT fk_reservation_order FOREIGN KEY (order_id) REFERENCES inventory_orders(order_id),
    CONSTRAINT ck_reservation_status CHECK (status IN ('ACTIVE','CONFIRMED','RELEASED','EXPIRED','RETURNED','REJECTED')),
    CONSTRAINT ck_reservation_version CHECK (version >= 1),
    CONSTRAINT ck_reservation_failure CHECK ((status = 'REJECTED' AND failure_code = 'INSUFFICIENT_STOCK') OR (status <> 'REJECTED' AND failure_code IS NULL)),
    CONSTRAINT ck_reservation_deadline CHECK (status NOT IN ('ACTIVE','CONFIRMED','EXPIRED','RETURNED') OR expires_at IS NOT NULL),
    INDEX ix_reservation_expiry (status, expires_at, order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE reservation_items (
    reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL,
    PRIMARY KEY (reservation_id, product_id),
    CONSTRAINT fk_item_reservation FOREIGN KEY (reservation_id) REFERENCES reservations(reservation_id),
    CONSTRAINT fk_item_stock FOREIGN KEY (product_id) REFERENCES inventory_stock(product_id),
    CONSTRAINT ck_item_quantity CHECK (quantity BETWEEN 1 AND 999)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE idempotency_records (
    caller_principal VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    http_method VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    route VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status_code SMALLINT NULL,
    response_json LONGTEXT NULL,
    location VARCHAR(200) NULL,
    created_at DATETIME(3) NOT NULL,
    PRIMARY KEY (caller_principal, http_method, route, idempotency_key),
    CONSTRAINT ck_idempotency_json CHECK (response_json IS NULL OR JSON_VALID(response_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
