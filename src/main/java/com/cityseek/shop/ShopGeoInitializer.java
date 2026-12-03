package com.cityseek.shop;

import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;

@Component
@ConditionalOnProperty(prefix = "app.redis", name = "initialize-cache", havingValue = "true", matchIfMissing = true)
public class ShopGeoInitializer implements ApplicationRunner {
    private final ShopGeoReconciliationService reconciliation;

    public ShopGeoInitializer(ShopGeoReconciliationService reconciliation) {
        this.reconciliation = reconciliation;
    }

    @Override
    public void run(ApplicationArguments args) {
        reconciliation.initializeIfNeeded();
    }
}
