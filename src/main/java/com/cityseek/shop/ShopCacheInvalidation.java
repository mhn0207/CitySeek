package com.cityseek.shop;

import com.cityseek.utils.CacheClient;
import lombok.extern.slf4j.Slf4j;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import static com.cityseek.utils.RedisConstants.CACHE_SHOP_KEY;

@Slf4j
@Component
public class ShopCacheInvalidation {
    private final JdbcTemplate jdbc;
    private final CacheClient cache;

    public ShopCacheInvalidation(JdbcTemplate jdbc, CacheClient cache) {
        this.jdbc = jdbc;
        this.cache = cache;
    }

    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void record(ShopChangedEvent event) {
        jdbc.update("""
                INSERT INTO tb_shop_cache_invalidation (shop_id, change_id) VALUES (?, ?)
                ON DUPLICATE KEY UPDATE change_id = ?
                """, event.after().getId(), event.changeId(), event.changeId());
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    @Transactional(propagation = Propagation.NOT_SUPPORTED)
    public void afterCommit(ShopChangedEvent event) {
        // Acknowledge in autocommit mode outside the already-completed shop write.
        invalidate(event.after().getId(), event.changeId());
    }

    @Scheduled(fixedDelayString = "${app.shop.cache-invalidation-interval:5s}")
    public void retryPending() {
        var pending = jdbc.query("""
                SELECT shop_id, change_id FROM tb_shop_cache_invalidation ORDER BY shop_id LIMIT 100
                """, (row, index) -> new Pending(row.getLong(1), row.getString(2)));
        for (Pending entry : pending) {
            invalidate(entry.shopId(), entry.changeId());
        }
    }

    private void invalidate(long shopId, String changeId) {
        try {
            cache.invalidate(CACHE_SHOP_KEY + shopId);
            // An older retry may finish after a newer edit has installed its marker.
            jdbc.update("DELETE FROM tb_shop_cache_invalidation WHERE shop_id = ? AND change_id = ?",
                    shopId, changeId);
        } catch (RuntimeException failure) {
            log.warn("Cache invalidation for shop {} will be retried", shopId, failure);
        }
    }

    private record Pending(long shopId, String changeId) {}
}
