ALTER TABLE tb_seckill_voucher
    ADD COLUMN redis_published TINYINT(1) NOT NULL DEFAULT 0,
    ADD INDEX idx_seckill_publication (redis_published, voucher_id);
