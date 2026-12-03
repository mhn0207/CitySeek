package com.cityseek.shop;

import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.function.Supplier;

/** Administrative shop writes and index publication share one lock. Readers never acquire it. */
@Component
public class ShopGeoWriteLock {
    private final RLock lock;
    private final TransactionTemplate transactions;

    public ShopGeoWriteLock(RedissonClient redisson, TransactionTemplate transactions) {
        this.lock = redisson.getLock("lock:shop:geo-maintenance");
        this.transactions = transactions;
    }

    public <T> T writeShop(Supplier<T> work) {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            // The caller owns the transaction. Keep the lock until its GEO listener has finished.
            lock.lock();
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCompletion(int status) {
                    lock.unlock();
                }
            });
            return transactions.execute(status -> work.get());
        }
        return exclusively(() -> transactions.execute(status -> work.get()));
    }

    public <T> T exclusively(Supplier<T> work) {
        lock.lock();
        try {
            return work.get();
        } finally {
            lock.unlock();
        }
    }
}
