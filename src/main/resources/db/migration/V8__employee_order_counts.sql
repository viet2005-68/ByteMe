-- Apply with order writers and the count worker stopped. Run as a MySQL administrator.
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

-- Rebuild both tables together so repeating this migration does not double count.
START TRANSACTION;
DELETE FROM employee_order_count_changes;
DELETE FROM employee_order_counts;
INSERT INTO employee_order_counts (status, order_type, total)
SELECT status, order_type, COUNT(*) FROM orders GROUP BY status, order_type;
COMMIT;
