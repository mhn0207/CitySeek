package com.cityseek.service;

import com.cityseek.dto.VoucherOrderStatusDTO;
import com.cityseek.entity.VoucherOrder;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
public class SeckillReceiptStore {
    private final JdbcTemplate jdbc;

    public SeckillReceiptStore(JdbcTemplate jdbc) {
        this.jdbc = jdbc;
    }

    public void record(long orderId, long userId, long voucherId) {
        // Keep a failure decision even if the consumer finished before the HTTP thread.
        // A conflicting identity violates the NOT NULL constraint and aborts the write.
        jdbc.update("""
                INSERT INTO tb_seckill_receipt(order_id, user_id, voucher_id) VALUES (?, ?, ?)
                ON DUPLICATE KEY UPDATE user_id =
                    IF(user_id = ? AND voucher_id = ?, user_id, NULL)
                """, orderId, userId, voucherId, userId, voucherId);
    }

    /** Called in the order transaction. The upsert also locks the row for pre-V9 messages. */
    public String lockAndReadFailure(VoucherOrder order) {
        record(order.getId(), order.getUserId(), order.getVoucherId());
        return jdbc.queryForObject("""
                SELECT failure_reason FROM tb_seckill_receipt WHERE order_id = ? FOR UPDATE
                """, String.class, order.getId());
    }

    public void fail(long orderId, String reason) {
        jdbc.update("UPDATE tb_seckill_receipt SET failure_reason = COALESCE(failure_reason, ?) WHERE order_id = ?",
                reason, orderId);
    }

    public String latest(long userId, long voucherId) {
        List<String> ids = jdbc.queryForList("""
                SELECT order_id FROM tb_seckill_receipt
                WHERE user_id = ? AND voucher_id = ? ORDER BY order_id DESC LIMIT 1
                """, String.class, userId, voucherId);
        return ids.isEmpty() ? null : ids.get(0);
    }

    public VoucherOrderStatusDTO status(long orderId, long userId) {
        var results = jdbc.query("""
                SELECT r.voucher_id, r.failure_reason, o.id FROM tb_seckill_receipt r
                LEFT JOIN tb_voucher_order o ON o.user_id = r.user_id AND o.voucher_id = r.voucher_id
                WHERE r.order_id = ? AND r.user_id = ?
                """, (row, num) -> {
            String error = row.getString("failure_reason");
            Long persisted = row.getObject("id", Long.class);
            String state = error != null ? "FAILED" : persisted == null ? "PENDING" : "SUCCESS";
            return new VoucherOrderStatusDTO(orderId, state, row.getLong("voucher_id"),
                    error == null ? persisted : null, error, null);
        }, orderId, userId);
        return results.isEmpty() ? null : results.get(0);
    }
}
