package com.cityseek.utils;

import cn.hutool.core.util.StrUtil;
import cn.hutool.json.JSONUtil;
import jakarta.annotation.PreDestroy;
import lombok.extern.slf4j.Slf4j;
import org.redisson.api.RLock;
import org.redisson.api.RedissonClient;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.time.LocalDateTime;
import java.util.Collections;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Function;

import static com.cityseek.utils.RedisConstants.CACHE_NULL_TTL;
import static com.cityseek.utils.RedisConstants.LOCK_SHOP_KEY;

@Slf4j
@Component
public class CacheClient {

    private static final DefaultRedisScript<Long> UNLOCK_SCRIPT;

    static {
        UNLOCK_SCRIPT = new DefaultRedisScript<>();
        UNLOCK_SCRIPT.setLocation(new ClassPathResource("unlock.lua"));
        UNLOCK_SCRIPT.setResultType(Long.class);
    }

    private final StringRedisTemplate stringRedisTemplate;
    private final RedissonClient redisson;
    private final AtomicInteger threadNumber = new AtomicInteger();
    private final ExecutorService cacheRebuildExecutor = Executors.newFixedThreadPool(4, task -> {
        Thread thread = new Thread(task, "cache-rebuild-" + threadNumber.incrementAndGet());
        thread.setDaemon(true);
        return thread;
    });

    public CacheClient(StringRedisTemplate stringRedisTemplate, RedissonClient redisson) {
        this.stringRedisTemplate = stringRedisTemplate;
        this.redisson = redisson;
    }

    @PreDestroy
    void shutdown() {
        cacheRebuildExecutor.shutdownNow();
    }

    public void set(String key, Object value, Long time, TimeUnit unit) {
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(value), time, unit);
    }

    public void setWithLogicalExpire(String key, Object value, Long time, TimeUnit unit) {
        RedisData redisData = new RedisData();
        redisData.setData(value);
        redisData.setExpireTime(LocalDateTime.now().plusSeconds(unit.toSeconds(time)));
        stringRedisTemplate.opsForValue().set(key, JSONUtil.toJsonStr(redisData));
    }

    public <R, ID> R queryWithPassThrough(
            String keyPrefix, ID id, Class<R> type, Function<ID, R> dbFallback,
            Long time, TimeUnit unit) {
        String key = keyPrefix + id;
        String json = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isNotBlank(json)) {
            return JSONUtil.toBean(json, type);
        }
        if (json != null) {
            return null;
        }
        R result = dbFallback.apply(id);
        if (result == null) {
            stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
            return null;
        }
        set(key, result, time, unit);
        return result;
    }

    public <R, ID> R queryWithLogicalExpire(
            String keyPrefix, ID id, Class<R> type, Function<ID, R> dbFallback,
            Long time, TimeUnit unit) {
        String key = keyPrefix + id;
        String json = stringRedisTemplate.opsForValue().get(key);
        if (StrUtil.isBlank(json)) {
            return null;
        }
        RedisData redisData = JSONUtil.toBean(json, RedisData.class);
        R result = JSONUtil.toBean(JSONUtil.toJsonStr(redisData.getData()), type);
        if (redisData.getExpireTime().isAfter(LocalDateTime.now())) {
            return result;
        }

        String lockKey = LOCK_SHOP_KEY + id;
        String lockToken = tryLock(lockKey);
        if (lockToken != null) {
            cacheRebuildExecutor.submit(() -> {
                try {
                    R fresh = dbFallback.apply(id);
                    if (fresh == null) {
                        stringRedisTemplate.opsForValue().set(key, "", CACHE_NULL_TTL, TimeUnit.MINUTES);
                    } else {
                        setWithLogicalExpire(key, fresh, time, unit);
                    }
                } catch (RuntimeException exception) {
                    log.error("Cache rebuild failed for key {}", key, exception);
                } finally {
                    unlock(lockKey, lockToken);
                }
            });
        }
        return result;
    }

    public <R, ID> R queryWithMutex(
            String keyPrefix, ID id, Class<R> type, Function<ID, R> dbFallback,
            Long time, TimeUnit unit) {
        String key = keyPrefix + id;
        String cached = stringRedisTemplate.opsForValue().get(key);
        if (cached != null) {
            return StrUtil.isBlank(cached) ? null : JSONUtil.toBean(cached, type);
        }
        RLock lock = redisson.getLock("lock:fill:" + key);
        lock.lock();
        try {
            return queryWithPassThrough(keyPrefix, id, type, dbFallback, time, unit);
        } finally {
            lock.unlock();
        }
    }

    public void invalidate(String key) {
        // An older database read must finish its cache fill before a committed edit evicts it.
        RLock lock = redisson.getLock("lock:fill:" + key);
        lock.lock();
        try {
            stringRedisTemplate.delete(key);
        } finally {
            lock.unlock();
        }
    }

    private String tryLock(String key) {
        String token = UUID.randomUUID().toString();
        Boolean success = stringRedisTemplate.opsForValue()
                .setIfAbsent(key, token, 10, TimeUnit.SECONDS);
        return Boolean.TRUE.equals(success) ? token : null;
    }

    private void unlock(String key, String token) {
        stringRedisTemplate.execute(UNLOCK_SCRIPT, Collections.singletonList(key), token);
    }

}
