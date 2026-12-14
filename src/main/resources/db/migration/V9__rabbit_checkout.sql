CREATE TABLE IF NOT EXISTS checkout_requests (
    customer_id BIGINT NOT NULL,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    command_json JSON NOT NULL,
    cart_json JSON NOT NULL,
    published BOOLEAN NOT NULL DEFAULT FALSE,
    status VARCHAR(16) NOT NULL DEFAULT 'QUEUED',
    order_id BIGINT NULL,
    error_code VARCHAR(64) NULL,
    created_at TIMESTAMP(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (customer_id, request_id),
    KEY idx_checkout_dispatch (published, status, created_at)
) ENGINE=InnoDB;
