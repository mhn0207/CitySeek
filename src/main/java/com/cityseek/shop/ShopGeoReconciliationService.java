package com.cityseek.shop;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.cityseek.entity.Shop;
import com.cityseek.mapper.ShopMapper;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.data.redis.serializer.StringRedisSerializer;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static com.cityseek.utils.RedisConstants.SHOP_GEO_KEY;

@Slf4j
@Service
public class ShopGeoReconciliationService {
    private static final int PAGE_SIZE = 500;
    // Force a rebuild of indexes that may have been partially recreated by older versions.
    private static final String READY = "shop:geo-ready:v2";
    private static final StringRedisSerializer SERIALIZER = StringRedisSerializer.UTF_8;
    private static final DefaultRedisScript<Long> BEGIN_CHANGE = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            redis.call('INCR', KEYS[1])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> ADD_TO_EXISTING = new DefaultRedisScript<>("""
            if redis.call('EXISTS', KEYS[1]) == 0 then return 0 end
            redis.call('GEOADD', KEYS[1], ARGV[1], ARGV[2], ARGV[3])
            return 1
            """, Long.class);
    private static final DefaultRedisScript<Long> PUBLISH = new DefaultRedisScript<>("""
            local pairs = tonumber(ARGV[1])
            for i = 1, pairs do
                if redis.call('EXISTS', KEYS[i * 2]) == 0 then
                    return redis.error_reply('Incomplete staged shop GEO index')
                end
            end
            for i = 1, pairs do
                redis.call('RENAME', KEYS[i * 2], KEYS[i * 2 + 1])
                redis.call('PERSIST', KEYS[i * 2 + 1])
            end
            for i = 2 + pairs * 2, #KEYS do redis.call('UNLINK', KEYS[i]) end
            redis.call('SET', KEYS[1], '0')
            return 1
            """, Long.class);

    private final ShopMapper shopMapper;
    private final StringRedisTemplate redis;
    private final ShopGeoWriteLock writeLock;

    public ShopGeoReconciliationService(ShopMapper shopMapper, StringRedisTemplate redis, ShopGeoWriteLock writeLock) {
        this.shopMapper = shopMapper;
        this.redis = redis;
        this.writeLock = writeLock;
    }

    public void initializeIfNeeded() {
        if ("0".equals(redis.opsForValue().get(READY))) return;
        writeLock.exclusively(() -> "0".equals(redis.opsForValue().get(READY)) ? null : rebuildLocked());
    }

    // Register the change before DB commit. If the process dies before projecting it, the next
    // nearby read waits for the writer and repairs the index from committed rows.
    public boolean beginChange() {
        return Long.valueOf(1).equals(redis.execute(BEGIN_CHANGE, List.of(READY)));
    }

    // Called under the shop-write lock. A missing category may be new or may have lost its index.
    boolean projectCoordinates(Shop shop) {
        String key = SHOP_GEO_KEY + shop.getTypeId();
        String id = shop.getId().toString();
        Long projected = redis.execute(ADD_TO_EXISTING, List.of(key),
                shop.getX().toString(), shop.getY().toString(), id);
        if (Long.valueOf(1).equals(projected)) {
            return true;
        }

        boolean hasOtherShops = !shopMapper.selectObjs(new QueryWrapper<Shop>()
                .select("id").eq("type_id", shop.getTypeId()).ne("id", shop.getId())
                .last("LIMIT 1")).isEmpty();
        if (hasOtherShops) {
            // Keep the pending change so the next nearby read rebuilds from committed rows.
            return false;
        }
        redis.opsForGeo().add(key, new Point(shop.getX(), shop.getY()), id);
        return true;
    }

    public void finishChange() {
        redis.opsForValue().decrement(READY);
    }

    public ReconciliationReport rebuild() {
        return writeLock.exclusively(this::rebuildLocked);
    }

    private ReconciliationReport rebuildLocked() {
        String stagingPrefix = "staging:shop:geo:" + UUID.randomUUID() + ":";
        Set<Long> types = new LinkedHashSet<>();
        long rebuilt = 0;
        long lastId = 0;
        while (true) {
            List<Shop> shops = shopMapper.selectList(new QueryWrapper<Shop>()
                    .select("id", "type_id", "x", "y").gt("id", lastId)
                    .orderByAsc("id").last("LIMIT " + PAGE_SIZE));
            if (shops.isEmpty()) {
                break;
            }
            List<Shop> indexable = shops.stream().filter(shop -> {
                boolean valid = shop.getX() != null && Math.abs(shop.getX()) <= 180
                        && shop.getY() != null && Math.abs(shop.getY()) <= 85.05112878
                        && shop.getTypeId() != null;
                if (!valid) log.warn("Shop {} has coordinates or type outside the GEO index", shop.getId());
                return valid;
            }).toList();
            writeBatch(stagingPrefix, indexable);
            indexable.forEach(shop -> types.add(shop.getTypeId()));
            rebuilt += indexable.size();
            lastId = shops.get(shops.size() - 1).getId();
        }

        Set<String> stale = new HashSet<>();
        try (Cursor<String> cursor = redis.scan(ScanOptions.scanOptions()
                .match(SHOP_GEO_KEY + "*").count(100).build())) {
            cursor.forEachRemaining(stale::add);
        }
        List<String> keys = new ArrayList<>();
        keys.add(READY);
        for (Long type : types) {
            String live = SHOP_GEO_KEY + type;
            keys.add(stagingPrefix + type);
            keys.add(live);
            stale.remove(live);
        }
        keys.addAll(stale);
        redis.execute(PUBLISH, keys, Integer.toString(types.size()));
        return new ReconciliationReport(rebuilt, stale.size());
    }

    private void writeBatch(String stagingPrefix, List<Shop> shops) {
        redis.executePipelined((RedisCallback<Object>) connection -> {
            Set<Long> batchTypes = new HashSet<>();
            for (Shop shop : shops) {
                byte[] key = SERIALIZER.serialize(stagingPrefix + shop.getTypeId());
                connection.geoCommands().geoAdd(key, new Point(shop.getX(), shop.getY()),
                        SERIALIZER.serialize(shop.getId().toString()));
                if (batchTypes.add(shop.getTypeId())) {
                    // A failed or interrupted build never leaves permanent staging keys.
                    connection.keyCommands().expire(key, 86400L);
                }
            }
            return null;
        });
    }

    public record ReconciliationReport(long rebuiltShops, long removedGeoKeys) {}
}
