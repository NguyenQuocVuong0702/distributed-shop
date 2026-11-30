CREATE TABLE orders (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    customer_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(20) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    simulation_scenario VARCHAR(20) NOT NULL,
    currency CHAR(3) NOT NULL,
    total_amount BIGINT NOT NULL,
    priced_at DATETIME(3) NOT NULL,
    reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    payment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    cancellation_requested BOOLEAN NOT NULL DEFAULT FALSE,
    failure_code VARCHAR(40) NULL,
    correlation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT ck_order_status CHECK (status IN ('PENDING','RESERVING','PAYMENT_PENDING','PAYMENT_UNKNOWN','CONFIRMING','COMPENSATING','MANUAL_REVIEW','CONFIRMED','REJECTED','CANCELLED')),
    CONSTRAINT ck_order_money CHECK (currency='VND' AND total_amount BETWEEN 0 AND 9000000000000),
    CONSTRAINT ck_order_scenario CHECK (simulation_scenario IN ('APPROVE','DECLINE','DELAYED_APPROVE','DELAYED_DECLINE')),
    CONSTRAINT ck_order_version CHECK (version >= 1),
    INDEX ix_customer_orders (customer_id, created_at DESC, order_id DESC),
    INDEX ix_customer_status (customer_id, status, created_at DESC, order_id DESC)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_items (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    product_name VARCHAR(200) NOT NULL,
    quantity INT NOT NULL,
    unit_price BIGINT NOT NULL,
    line_amount BIGINT NOT NULL,
    price_version BIGINT NOT NULL,
    PRIMARY KEY (order_id, product_id),
    CONSTRAINT fk_item_order FOREIGN KEY (order_id) REFERENCES orders(order_id),
    CONSTRAINT ck_order_item CHECK (quantity BETWEEN 1 AND 999 AND price_version>=1 AND unit_price BETWEEN 0 AND 9000000000000
        AND line_amount BETWEEN 0 AND 9000000000000 AND line_amount=unit_price*quantity)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_progress (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    next_action VARCHAR(20) NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NOT NULL,
    unresolved_since DATETIME(3) NULL,
    manual_review_at DATETIME(3) NULL,
    resume_state VARCHAR(20) NULL,
    last_error VARCHAR(80) NULL,
    lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(3) NULL,
    CONSTRAINT fk_progress_order FOREIGN KEY (order_id) REFERENCES orders(order_id),
    INDEX ix_work_due (next_attempt_at, lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE order_actions (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action VARCHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    action_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    route VARCHAR(200) NOT NULL,
    request_json LONGTEXT NOT NULL,
    response_status SMALLINT NULL,
    response_json LONGTEXT NULL,
    prepared_at DATETIME(3) NOT NULL,
    last_sent_at DATETIME(3) NULL,
    PRIMARY KEY (order_id, action),
    CONSTRAINT fk_action_order FOREIGN KEY (order_id) REFERENCES orders(order_id),
    CONSTRAINT ck_action_json CHECK (JSON_VALID(request_json) AND (response_json IS NULL OR JSON_VALID(response_json)))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE api_idempotency (
    caller_principal VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    route VARCHAR(200) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    http_method VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL DEFAULT 'POST',
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    claim_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    claim_until DATETIME(3) NULL,
    status_code SMALLINT NULL,
    response_json LONGTEXT NULL,
    location VARCHAR(200) NULL,
    PRIMARY KEY (caller_principal, http_method, route, idempotency_key),
    CONSTRAINT ck_api_response CHECK (response_json IS NULL OR JSON_VALID(response_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_inbox (
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(24) NOT NULL,
    payload_hash CHAR(64) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_json LONGTEXT NOT NULL,
    received_at DATETIME(3) NOT NULL,
    CONSTRAINT fk_inbox_order FOREIGN KEY (order_id) REFERENCES orders(order_id),
    CONSTRAINT ck_inbox_json CHECK (JSON_VALID(payload_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
