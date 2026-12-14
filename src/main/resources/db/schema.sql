-- ByteMe: MySQL 8.4. Times are UTC.
-- Initializes missing tables; existing tables are not automatically upgraded.
SET NAMES utf8mb4 COLLATE utf8mb4_0900_as_ci;
SET time_zone = '+00:00';

CREATE TABLE IF NOT EXISTS `users` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `full_name` VARCHAR(150) NOT NULL,
    `email` VARCHAR(254) NOT NULL,
    `phone` VARCHAR(20) NOT NULL,
    `password_hash` VARCHAR(60) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    `role` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT 'CUSTOMER',
    `status` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT 'ACTIVE',
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_users_email` UNIQUE (`email`),
    CONSTRAINT `uq_users_phone` UNIQUE (`phone`),
    CONSTRAINT `ck_users_full_name` CHECK (CHAR_LENGTH(TRIM(`full_name`)) > 0),
    CONSTRAINT `ck_users_email` CHECK (
        CHAR_LENGTH(`email`) > 0 AND CHAR_LENGTH(`email`) = CHAR_LENGTH(TRIM(`email`))
    ),
    CONSTRAINT `ck_users_phone` CHECK (
        CHAR_LENGTH(`phone`) > 0 AND CHAR_LENGTH(`phone`) = CHAR_LENGTH(TRIM(`phone`))
    ),
    CONSTRAINT `ck_users_password_hash` CHECK (
        `password_hash` REGEXP '^[$]2[aby][$][0-9]{2}[$][./A-Za-z0-9]{53}$'
    ),
    CONSTRAINT `ck_users_role` CHECK (`role` IN ('CUSTOMER', 'EMPLOYEE', 'ADMIN')),
    CONSTRAINT `ck_users_status` CHECK (`status` IN ('ACTIVE', 'INACTIVE', 'LOCKED')),
    CONSTRAINT `ck_users_timestamps` CHECK (`updated_at` >= `created_at`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS `categories` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `name` VARCHAR(100) NOT NULL,
    `description` VARCHAR(500) NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_categories_name` UNIQUE (`name`)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS `foods` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `category_id` BIGINT NOT NULL,
    `name` VARCHAR(150) NOT NULL,
    `description` TEXT NULL,
    `price` DECIMAL(15,2) NOT NULL COMMENT 'VND; never use floating-point money',
    `image_url` VARCHAR(2048) NULL,
    `stock_quantity` INT NOT NULL DEFAULT 0 COMMENT 'Available units; service reserves/releases in checkout/cancellation transaction',
    `status` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT 'ACTIVE',
    `version` INT NOT NULL DEFAULT 0 COMMENT 'Optimistic lock version; admin edit concurrent with checkout loses and receives 409',
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_foods_name` UNIQUE (`name`),
    CONSTRAINT `fk_foods_category` FOREIGN KEY (`category_id`) REFERENCES `categories` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS `carts` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_carts_user` UNIQUE (`user_id`),
    CONSTRAINT `fk_carts_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS `cart_items` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `cart_id` BIGINT NOT NULL,
    `food_id` BIGINT NOT NULL,
    `quantity` INT NOT NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_cart_items_cart_food` UNIQUE (`cart_id`, `food_id`),
    CONSTRAINT `fk_cart_items_cart` FOREIGN KEY (`cart_id`) REFERENCES `carts` (`id`) ON DELETE CASCADE ON UPDATE RESTRICT,
    CONSTRAINT `fk_cart_items_food` FOREIGN KEY (`food_id`) REFERENCES `foods` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS `orders` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `user_id` BIGINT NOT NULL,
    `status` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL DEFAULT 'PENDING',
    `order_type` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL,
    `table_number` VARCHAR(20) NULL,
    `recipient_name` VARCHAR(150) NULL,
    `shipping_phone` VARCHAR(20) NULL,
    `shipping_address` VARCHAR(500) NULL,
    `payment_method` VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL COMMENT 'CASH at table, COD on delivery, or BANK_TRANSFER',
    `note` VARCHAR(500) NULL,
    `confirmed_by` BIGINT NULL,
    `confirmed_at` DATETIME(6) NULL,
    `cancelled_at` DATETIME(6) NULL,
    `completed_at` DATETIME(6) NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    `updated_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    KEY `ix_orders_queue_created` (`created_at`, `id`, `status`, `order_type`),
    KEY `ix_orders_status_type` (`status`, `order_type`),
    KEY `ix_orders_status_created_id` (`status`, `created_at`, `id`),
    KEY `ix_orders_user_created` (`user_id`, `created_at`),
    CONSTRAINT `fk_orders_user` FOREIGN KEY (`user_id`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT `fk_orders_confirmed_by` FOREIGN KEY (`confirmed_by`) REFERENCES `users` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

-- The employee read model folds these signed changes without locking counters at checkout.
CREATE TABLE IF NOT EXISTS employee_order_counts (
    status VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL,
    order_type VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL,
    total BIGINT NOT NULL,
    PRIMARY KEY (status, order_type)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS employee_order_count_changes (
    id BIGINT NOT NULL AUTO_INCREMENT,
    status VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL,
    order_type VARCHAR(20) COLLATE utf8mb4_0900_as_cs NOT NULL,
    delta TINYINT NOT NULL,
    PRIMARY KEY (id),
    KEY ix_employee_order_changes_filter (status, order_type, delta)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TRIGGER IF NOT EXISTS employee_order_count_insert AFTER INSERT ON orders FOR EACH ROW
INSERT INTO employee_order_count_changes (status, order_type, delta)
VALUES (NEW.status, NEW.order_type, 1);

CREATE TRIGGER IF NOT EXISTS employee_order_count_update AFTER UPDATE ON orders FOR EACH ROW
INSERT INTO employee_order_count_changes (status, order_type, delta)
SELECT OLD.status, OLD.order_type, -1
WHERE OLD.status <> NEW.status OR OLD.order_type <> NEW.order_type
UNION ALL
SELECT NEW.status, NEW.order_type, 1
WHERE OLD.status <> NEW.status OR OLD.order_type <> NEW.order_type;

CREATE TRIGGER IF NOT EXISTS employee_order_count_delete AFTER DELETE ON orders FOR EACH ROW
INSERT INTO employee_order_count_changes (status, order_type, delta)
VALUES (OLD.status, OLD.order_type, -1);


CREATE TABLE IF NOT EXISTS `order_items` (
    `id` BIGINT NOT NULL AUTO_INCREMENT,
    `order_id` BIGINT NOT NULL,
    `food_id` BIGINT NOT NULL,
    `food_name` VARCHAR(150) NOT NULL COMMENT 'Immutable food name at checkout; independent of later food edits',
    `unit_price` DECIMAL(15,2) NOT NULL COMMENT 'Immutable VND price at checkout',
    `quantity` INT NOT NULL,
    `created_at` DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (`id`),
    CONSTRAINT `uq_order_items_order_food` UNIQUE (`order_id`, `food_id`),
    CONSTRAINT `fk_order_items_order` FOREIGN KEY (`order_id`) REFERENCES `orders` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT,
    CONSTRAINT `fk_order_items_food` FOREIGN KEY (`food_id`) REFERENCES `foods` (`id`) ON DELETE RESTRICT ON UPDATE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS checkout_idempotency (
    user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    request_json JSON NOT NULL,
    order_id BIGINT NULL,
    created_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    PRIMARY KEY (user_id, idempotency_key),
    CONSTRAINT fk_checkout_idempotency_user FOREIGN KEY (user_id) REFERENCES users (id) ON DELETE RESTRICT,
    CONSTRAINT fk_checkout_idempotency_order FOREIGN KEY (order_id) REFERENCES orders (id) ON DELETE RESTRICT
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_ai_ci;

CREATE TABLE IF NOT EXISTS flash_sales (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    food_id BIGINT NOT NULL,
    sale_price DECIMAL(15,2) NOT NULL,
    quota INT NOT NULL,
    remaining INT NOT NULL,
    starts_at DATETIME(6) NOT NULL,
    ends_at DATETIME(6) NOT NULL,
    PRIMARY KEY (id),
    KEY ix_flash_sale_window (ends_at, starts_at),
    CONSTRAINT fk_flash_sale_food FOREIGN KEY (food_id) REFERENCES foods (id),
    CONSTRAINT ck_flash_sale_quota CHECK (quota > 0 AND remaining BETWEEN 0 AND quota),
    CONSTRAINT ck_flash_sale_price CHECK (sale_price > 0),
    CONSTRAINT ck_flash_sale_window CHECK (starts_at < ends_at)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS flash_sale_order_requests (
    id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    sale_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    idempotency_key VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    fulfillment JSON NOT NULL,
    received_at DATETIME(6) NOT NULL,
    status VARCHAR(16) NOT NULL,
    order_id BIGINT NULL,
    rejection_code VARCHAR(32) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uq_flash_sale_request (sale_id, user_id, idempotency_key),
    UNIQUE KEY uq_flash_request_order (order_id),
    CONSTRAINT fk_flash_request_sale FOREIGN KEY (sale_id) REFERENCES flash_sales (id),
    CONSTRAINT fk_flash_request_buyer FOREIGN KEY (user_id) REFERENCES users (id),
    CONSTRAINT fk_flash_request_order FOREIGN KEY (order_id) REFERENCES orders (id),
    CONSTRAINT ck_flash_request_status CHECK (
        (status = 'PENDING' AND order_id IS NULL AND rejection_code IS NULL)
        OR (status = 'SUCCEEDED' AND order_id IS NOT NULL AND rejection_code IS NULL)
        OR (status = 'REJECTED' AND order_id IS NULL AND rejection_code IS NOT NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS flash_sale_outbox (
    sequence_id BIGINT NOT NULL AUTO_INCREMENT,
    request_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (sequence_id),
    UNIQUE KEY uq_flash_outbox_request (request_id),
    CONSTRAINT fk_flash_outbox_request FOREIGN KEY (request_id) REFERENCES flash_sale_order_requests (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS order_event_outbox (
    sequence_id BIGINT NOT NULL AUTO_INCREMENT,
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    routing_key VARCHAR(64) NOT NULL,
    payload JSON NOT NULL,
    PRIMARY KEY (sequence_id),
    UNIQUE KEY uq_order_event_outbox_event (event_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS customer_notifications (
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    user_id BIGINT NOT NULL,
    payload JSON NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    read_at DATETIME(6) NULL,
    PRIMARY KEY (event_id),
    KEY ix_customer_notifications_inbox (user_id, occurred_at DESC, event_id DESC),
    CONSTRAINT fk_customer_notifications_user FOREIGN KEY (user_id) REFERENCES users (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS sales_report_orders (
    order_id BIGINT NOT NULL,
    sale_date DATE NOT NULL,
    units_sold BIGINT NOT NULL,
    completed_order_value DECIMAL(32,2) NOT NULL,
    PRIMARY KEY (order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

CREATE TABLE IF NOT EXISTS sales_report_daily (
    sale_date DATE NOT NULL,
    completed_orders BIGINT NOT NULL,
    units_sold BIGINT NOT NULL,
    completed_order_value DECIMAL(32,2) NOT NULL,
    PRIMARY KEY (sale_date)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_0900_as_ci;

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
