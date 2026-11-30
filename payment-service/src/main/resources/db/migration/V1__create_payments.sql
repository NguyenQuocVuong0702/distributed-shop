CREATE TABLE payment_orders (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payments (
    payment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    reservation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    amount BIGINT NULL,
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    status VARCHAR(10) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    closure_requested BOOLEAN NOT NULL DEFAULT FALSE,
    simulation_scenario VARCHAR(20) NULL,
    correlation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    failure_code VARCHAR(32) NULL,
    created_at DATETIME(3) NOT NULL,
    updated_at DATETIME(3) NOT NULL,
    completed_at DATETIME(3) NULL,
    version BIGINT NOT NULL DEFAULT 1,
    CONSTRAINT fk_payment_order FOREIGN KEY (order_id) REFERENCES payment_orders(order_id),
    CONSTRAINT ck_payment_status CHECK (status IN ('PENDING','UNKNOWN','SUCCEEDED','FAILED','CLOSED','REFUNDED')),
    CONSTRAINT ck_payment_amount CHECK (currency='VND' AND (amount IS NULL OR amount BETWEEN 0 AND 9000000000000)),
    CONSTRAINT ck_payment_snapshot CHECK ((amount IS NOT NULL AND reservation_id IS NOT NULL AND simulation_scenario IS NOT NULL AND simulation_scenario IN ('APPROVE','DECLINE','DELAYED_APPROVE','DELAYED_DECLINE'))
        OR (status='CLOSED' AND closure_requested=TRUE AND amount IS NULL AND reservation_id IS NULL AND simulation_scenario IS NULL)),
    CONSTRAINT ck_payment_failure CHECK ((status='FAILED' AND failure_code='SIMULATED_DECLINE') OR (status<>'FAILED' AND failure_code IS NULL)),
    CONSTRAINT ck_payment_completed CHECK ((status IN ('PENDING','UNKNOWN') AND completed_at IS NULL) OR (status IN ('SUCCEEDED','FAILED','CLOSED','REFUNDED') AND completed_at IS NOT NULL)),
    CONSTRAINT ck_payment_version CHECK (version>=1),
    CONSTRAINT ck_payment_closure CHECK (status NOT IN ('CLOSED','REFUNDED') OR closure_requested=TRUE)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_work (
    payment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    started_at DATETIME(3) NULL,
    resolve_at DATETIME(3) NOT NULL,
    CONSTRAINT fk_work_payment FOREIGN KEY (payment_id) REFERENCES payments(payment_id),
    INDEX ix_simulation_due (resolve_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_ledger (
    payment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    operation VARCHAR(8) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    amount BIGINT NOT NULL,
    occurred_at DATETIME(3) NOT NULL,
    PRIMARY KEY (payment_id,operation),
    CONSTRAINT fk_ledger_payment FOREIGN KEY (payment_id) REFERENCES payments(payment_id),
    CONSTRAINT ck_ledger_operation CHECK (operation IN ('DEBIT','REFUND')),
    CONSTRAINT ck_ledger_money CHECK (amount BETWEEN 0 AND 9000000000000)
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
    PRIMARY KEY (caller_principal,http_method,route,idempotency_key),
    CONSTRAINT ck_response_json CHECK (response_json IS NULL OR JSON_VALID(response_json))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

CREATE TABLE payment_notifications (
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    payment_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type VARCHAR(24) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    correlation_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    payload_json LONGTEXT NOT NULL,
    attempt_count INT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(3) NOT NULL,
    first_unresolved_at DATETIME(3) NOT NULL,
    manual_review_at DATETIME(3) NOT NULL,
    lease_owner CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NULL,
    lease_until DATETIME(3) NULL,
    delivered_at DATETIME(3) NULL,
    review_required BOOLEAN NOT NULL DEFAULT FALSE,
    last_error VARCHAR(64) NULL,
    UNIQUE (payment_id,event_type),
    CONSTRAINT fk_notification_payment FOREIGN KEY (payment_id) REFERENCES payments(payment_id),
    CONSTRAINT ck_notification_json CHECK (JSON_VALID(payload_json)),
    INDEX ix_callback_due (delivered_at,review_required,next_attempt_at,lease_until)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
