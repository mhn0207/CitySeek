CREATE TABLE tb_seckill_receipt (
    order_id BIGINT NOT NULL PRIMARY KEY,
    user_id BIGINT UNSIGNED NOT NULL,
    voucher_id BIGINT UNSIGNED NOT NULL,
    failure_reason VARCHAR(255) NULL,
    created_at TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    INDEX idx_receipt_owner (user_id, voucher_id, order_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;
