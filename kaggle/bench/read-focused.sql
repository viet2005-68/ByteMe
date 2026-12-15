-- For a disposable benchmark database only. Run once after seed.sql and bench-seed.sql.
INSERT INTO carts(user_id) SELECT id FROM users WHERE id BETWEEN 1001 AND 1500;
INSERT INTO cart_items(cart_id, food_id, quantity)
SELECT c.id, f.id, 1 FROM carts c
CROSS JOIN (SELECT id FROM foods WHERE status='ACTIVE' ORDER BY id LIMIT 10) f
WHERE c.user_id BETWEEN 1001 AND 1500;

-- 10,000 additional dishes. Each search term occurs as a whole word in 100 of them.
INSERT INTO foods(category_id, name, description, price, stock_quantity)
WITH RECURSIVE digits(n) AS (SELECT 0 UNION ALL SELECT n+1 FROM digits WHERE n < 99)
SELECT 1, CONCAT('Món thử ', a.n*100+b.n, ' ',
    IF(b.n < 10, ELT(b.n+1,'phở','bánh','chay','trứng','nướng','cuốn','sườn','chả','khoai','chiên'), 'đặc biệt')),
    'Món thử nghiệm của nhà hàng', 30000, 500
FROM digits a CROSS JOIN digits b ORDER BY a.n, b.n;
