package com.cityseek.integration;

import com.cityseek.dto.request.ShopCreateRequest;
import com.cityseek.dto.request.ShopUpdateRequest;
import com.cityseek.service.IShopService;
import com.cityseek.entity.Shop;
import com.cityseek.shop.ShopGeoReconciliationService;
import com.cityseek.shop.ShopGeoWriteLock;
import com.cityseek.mapper.ShopMapper;
import com.cityseek.utils.CacheClient;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.geo.Point;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.ArrayList;
import java.util.Collections;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

import static com.cityseek.utils.RedisConstants.CACHE_SHOP_KEY;
import static com.cityseek.utils.RedisConstants.SHOP_GEO_KEY;
import static com.cityseek.utils.SystemConstants.DEFAULT_PAGE_SIZE;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class ShopGeoIntegrationTest extends ContainerIntegrationTest {

    @Autowired
    private IShopService shopService;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private ShopGeoReconciliationService reconciliation;
    @Autowired
    private JdbcTemplate jdbc;
    @Autowired
    private CacheClient cache;
    @Autowired
    private ShopGeoWriteLock geoLock;

    @Test
    void initializesSeedDataAndSortsTheWholeRadiusBeforePaging() {
        Shop seed = shopService.getById(1L);
        redisTemplate.delete("shop:geo-ready");
        redisTemplate.delete(SHOP_GEO_KEY + seed.getTypeId());
        shopService.queryShopByType(seed.getTypeId().intValue(), 1, seed.getX(), seed.getY());
        assertNotNull(redisTemplate.opsForGeo().position(SHOP_GEO_KEY + seed.getTypeId(), "1").get(0));

        int type = 9100;
        List<Long> ids = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            ShopCreateRequest create = new ShopCreateRequest();
            create.setName("ranking-" + i);
            create.setTypeId((long) type);
            create.setImages("/shop.jpg");
            create.setAddress("ranking test");
            create.setX(120.00 + i * 0.001);
            create.setY(30.00);
            long id = ((Number) shopService.create(create).getData()).longValue();
            jdbc.update("UPDATE tb_shop SET score = ?, comments = ? WHERE id = ?", 10 + i, 20 - i, id);
            ids.add(id);
        }
        List<Long> reversed = new ArrayList<>(ids);
        Collections.reverse(reversed);
        assertEquals(ids.subList(0, 5), rankedIds(type, 1, ""));
        assertEquals(reversed.subList(0, 5), rankedIds(type, 1, "score"));
        assertEquals(reversed.subList(5, 7), rankedIds(type, 2, "score"));
        assertEquals(ids.subList(0, 5), rankedIds(type, 1, "comments"));
        assertNotNull(((Shop) ((List<?>) shopService.queryShopByType(type, 1, 120.0, 30.0, "score")
                .getData()).get(0)).getDistance());
    }

    @ParameterizedTest
    @ValueSource(ints = {17, 61})
    void distancePagesOrderColocatedShopsByNumericId(int tiedShopCount) {
        int type = 9400 + tiedShopCount;
        // Both fixtures span a decimal boundary so sorting member strings cannot pass.
        long firstTiedId = tiedShopCount == 17 ? 99_995L : 999_995L;
        long nearest = firstTiedId + tiedShopCount;
        long farthest = firstTiedId - 1;
        List<Long> expected = new ArrayList<>();
        List<Object[]> rows = new ArrayList<>();
        expected.add(nearest);
        rows.add(new Object[]{nearest, type, 120.0});
        for (int i = 0; i < tiedShopCount; i++) {
            long id = firstTiedId + i;
            expected.add(id);
            rows.add(new Object[]{id, type, 120.01});
        }
        expected.add(farthest);
        rows.add(new Object[]{farthest, type, 120.02});
        jdbc.batchUpdate("""
                INSERT INTO tb_shop (id, type_id, x, y, name, address, images)
                VALUES (?, ?, ?, 30.0, 'distance test', 'mall', '/shop.jpg')
                """, rows);
        reconciliation.rebuild();

        int page = 1;
        for (int from = 0; from < expected.size(); from += DEFAULT_PAGE_SIZE, page++) {
            int end = Math.min(from + DEFAULT_PAGE_SIZE, expected.size());
            assertEquals(expected.subList(from, end), rankedIds(type, page, "distance"), "page " + page);
        }
        assertEquals(List.of(), rankedIds(type, page, "distance"), "page after last result");
    }

    private List<Long> rankedIds(int type, int page, String sort) {
        return rankedIds(type, page, 120.0, 30.0, sort);
    }

    private List<Long> rankedIds(int type, int page, double x, double y, String sort) {
        List<?> shops = (List<?>) shopService.queryShopByType(type, page, x, y, sort).getData();
        return shops.stream().map(Shop.class::cast).map(Shop::getId).toList();
    }

    @Test
    void keepsShopsInsideTheRadiusAtGeoEncodingBoundaries() {
        // These two points share a Redis GEO cell, on opposite sides of the 5 km cutoff.
        double inside = 20 + Math.toDegrees(4999.94 / 6372797.560856);
        double outside = 20 + Math.toDegrees(5000.06 / 6372797.560856);
        jdbc.batchUpdate("""
                INSERT INTO tb_shop (id, type_id, x, y, name, address, images)
                VALUES (?, 9500, ?, ?, 'boundary test', 'test', '/shop.jpg')
                """, List.of(new Object[]{8200000L, inside, 0.0}, new Object[]{8200001L, outside, 0.0},
                             new Object[]{8200002L, 180.0, 0.0}, new Object[]{8200003L, 0.0, 85.05112878}));
        reconciliation.rebuild();
        assertEquals(List.of(8200000L), rankedIds(9500, 1, 20.0, 0.0, "distance"));
        assertEquals(List.of(8200002L), rankedIds(9500, 1, -179.99, 0.0, "distance"));
        assertEquals(List.of(8200003L), rankedIds(9500, 1, 0.0, 85.04, "distance"));
    }

    @Test
    void interruptedRebuildPreservesLiveGeoKeys() {
        reconciliation.rebuild();
        Shop seed = shopService.getById(1L);
        String key = SHOP_GEO_KEY + seed.getTypeId();
        List<Point> before = redisTemplate.opsForGeo().position(key, "1");
        ShopMapper source = mock(ShopMapper.class);
        when(source.selectList(any())).thenReturn(List.of(seed)).thenThrow(new IllegalStateException("DB unavailable"));
        var interrupted = new ShopGeoReconciliationService(source, redisTemplate, geoLock);
        assertThrows(IllegalStateException.class, interrupted::rebuild);
        assertEquals(before, redisTemplate.opsForGeo().position(key, "1"));
    }

    @Test
    void nextDistanceQueryRepairsACommittedMoveAfterAnInterruptedProjection() {
        ShopCreateRequest create = new ShopCreateRequest();
        create.setName("projection recovery");
        create.setTypeId(9300L);
        create.setImages("/shop.jpg");
        create.setAddress("test");
        create.setX(120.0);
        create.setY(30.0);
        long id = ((Number) shopService.create(create).getData()).longValue();
        reconciliation.initializeIfNeeded();
        assertTrue(reconciliation.beginChange());
        jdbc.update("UPDATE tb_shop SET type_id = 9301 WHERE id = ?", id);
        // Process stops after committing MySQL and before the listener updates Redis.
        assertEquals(List.of(id), rankedIds(9301, 1, "distance"));
        assertNull(redisTemplate.opsForGeo().position(SHOP_GEO_KEY + 9300, Long.toString(id)).get(0));
    }

    @Test
    void concurrentAdminMoveIsAppliedAfterTheNewIndexIsPublished() throws Exception {
        ShopCreateRequest create = new ShopCreateRequest();
        create.setName("concurrent move");
        create.setTypeId(9200L);
        create.setImages("/shop.jpg");
        create.setAddress("test");
        create.setX(120.0);
        create.setY(30.0);
        long id = ((Number) shopService.create(create).getData()).longValue();
        ShopUpdateRequest update = new ShopUpdateRequest();
        update.setId(id);
        update.setTypeId(9201L);
        var pool = Executors.newSingleThreadExecutor();
        CountDownLatch started = new CountDownLatch(1);
        try {
            var moved = geoLock.exclusively(() -> {
                var future = pool.submit(() -> {
                    started.countDown();
                    return shopService.update(update);
                });
                try {
                    assertTrue(started.await(5, TimeUnit.SECONDS));
                    assertThrows(TimeoutException.class, () -> future.get(150, TimeUnit.MILLISECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
                reconciliation.rebuild();
                return future;
            });
            assertTrue(moved.get(10, TimeUnit.SECONDS).getSuccess());
            assertNull(redisTemplate.opsForGeo().position(SHOP_GEO_KEY + 9200, "" + id).get(0));
            assertNotNull(redisTemplate.opsForGeo().position(SHOP_GEO_KEY + 9201, "" + id).get(0));
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void concurrentMissesLoadAHotShopOnce() throws Exception {
        AtomicInteger loads = new AtomicInteger();
        var pool = Executors.newFixedThreadPool(8);
        Callable<Shop> read = () -> cache.queryWithMutex("test:hot-shop:", 990L, Shop.class, id -> {
            loads.incrementAndGet();
            return new Shop().setId(id);
        }, 5L, TimeUnit.MINUTES);
        try {
            for (var result : pool.invokeAll(Collections.nCopies(24, read))) {
                assertEquals(990L, result.get().getId());
            }
            assertEquals(1, loads.get());
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void movesShopToNewGeoTypeAfterDatabaseCommit() {
        ShopCreateRequest create = new ShopCreateRequest();
        create.setName("geo-integration-shop");
        create.setTypeId(1L);
        create.setImages("/shop.jpg");
        create.setAddress("geo address");
        create.setX(-73.9857);
        create.setY(-33.8);
        long shopId = ((Number) shopService.create(create).getData()).longValue();
        redisTemplate.opsForValue().set(CACHE_SHOP_KEY + shopId, "cached");

        ShopUpdateRequest update = new ShopUpdateRequest();
        update.setId(shopId);
        update.setTypeId(2L);
        update.setX(120.12);
        update.setY(30.28);
        shopService.update(update);

        List<Point> oldPosition = redisTemplate.opsForGeo()
                .position(SHOP_GEO_KEY + 1, Long.toString(shopId));
        List<Point> newPosition = redisTemplate.opsForGeo()
                .position(SHOP_GEO_KEY + 2, Long.toString(shopId));
        assertNull(oldPosition.get(0));
        assertEquals(120.12, newPosition.get(0).getX(), 0.0001);
        assertEquals(30.28, newPosition.get(0).getY(), 0.0001);
        assertNull(redisTemplate.opsForValue().get(CACHE_SHOP_KEY + shopId));
    }
}
