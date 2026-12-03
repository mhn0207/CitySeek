-- Maintenance only: stop all CitySeek writers and consumers. Run in mysql batch mode without --force.
-- The client must abort on any SQL error; connection close rolls back the whole transaction.
CREATE TEMPORARY TABLE recover_receipt (
    order_id BIGINT PRIMARY KEY,
    user_id BIGINT UNSIGNED NOT NULL,
    voucher_id BIGINT UNSIGNED NOT NULL,
    UNIQUE KEY (user_id, voucher_id)
) ENGINE=InnoDB;
CREATE TEMPORARY TABLE recover_stock (
    voucher_id BIGINT UNSIGNED PRIMARY KEY,
    demand BIGINT NOT NULL,
    available BIGINT NOT NULL,
    CHECK (available >= demand)
) ENGINE=InnoDB;
START TRANSACTION;
INSERT INTO recover_receipt
SELECT r.order_id, r.user_id, r.voucher_id FROM tb_seckill_receipt r
LEFT JOIN tb_voucher_order o ON o.user_id = r.user_id AND o.voucher_id = r.voucher_id
WHERE r.failure_reason IS NULL AND o.id IS NULL;
INSERT INTO recover_stock
SELECT r.voucher_id, COUNT(*), COALESCE(MAX(v.stock), -1) FROM recover_receipt r
LEFT JOIN tb_seckill_voucher v ON v.voucher_id = r.voucher_id GROUP BY r.voucher_id;
UPDATE tb_seckill_voucher v JOIN recover_stock s ON s.voucher_id = v.voucher_id
SET v.stock = v.stock - s.demand;
INSERT INTO tb_voucher_order(id, user_id, voucher_id, create_time)
SELECT c.order_id, c.user_id, c.voucher_id, r.created_at
FROM recover_receipt c JOIN tb_seckill_receipt r ON r.order_id = c.order_id;
COMMIT;
SELECT COUNT(*) AS recovered_orders FROM recover_receipt;
DROP TEMPORARY TABLE recover_stock;
DROP TEMPORARY TABLE recover_receipt;
