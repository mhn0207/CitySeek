package com.cityseek.shop;

import com.cityseek.entity.Shop;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.annotation.Order;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Objects;

import static com.cityseek.utils.RedisConstants.SHOP_GEO_KEY;

@Slf4j
@Component
public class ShopGeoSynchronizer {

    private final StringRedisTemplate redisTemplate;
    private final ShopGeoReconciliationService reconciliation;

    public ShopGeoSynchronizer(StringRedisTemplate redisTemplate,
                               ShopGeoReconciliationService reconciliation) {
        this.redisTemplate = redisTemplate;
        this.reconciliation = reconciliation;
    }

    @Order(0)
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onShopChanged(ShopChangedEvent event) {
        Shop before = event.before();
        Shop after = event.after();
        try {
            boolean typeChanged = before != null
                    && !Objects.equals(before.getTypeId(), after.getTypeId());
            boolean coordinatesChanged = before == null
                    || !Objects.equals(before.getX(), after.getX())
                    || !Objects.equals(before.getY(), after.getY());
            if (typeChanged) {
                redisTemplate.opsForGeo().remove(
                        SHOP_GEO_KEY + before.getTypeId(), after.getId().toString());
            }
            if ((typeChanged || coordinatesChanged) && !reconciliation.projectCoordinates(after)) {
                return;
            }
            if (event.tracked()) reconciliation.finishChange();
        } catch (RuntimeException exception) {
            log.error("Shop GEO synchronization failed after commit; run reconciliation for shop {}",
                    after.getId(), exception);
        }
    }
}
