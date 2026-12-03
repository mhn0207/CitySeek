package com.cityseek.integration;

import com.cityseek.dto.Result;
import com.cityseek.dto.UserDTO;
import com.cityseek.dto.VoucherOrderStatusDTO;
import com.cityseek.service.IVoucherOrderService;
import com.cityseek.service.SeckillVoucherPublisher;
import com.cityseek.service.IVoucherService;
import com.cityseek.dto.request.SeckillVoucherCreateRequest;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.config.RedisDataInitializer;
import org.springframework.beans.factory.config.AutowireCapableBeanFactory;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.jdbc.core.ConnectionCallback;
import org.springframework.jdbc.datasource.init.ScriptUtils;
import org.springframework.test.util.ReflectionTestUtils;
import com.cityseek.utils.RedisStreamPendingClaimer;
import com.cityseek.utils.UserHolder;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestMethodOrder;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Timestamp;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.cityseek.utils.RedisConstants.SECKILL_BEGIN_KEY;
import static com.cityseek.utils.RedisConstants.SECKILL_END_KEY;
import static com.cityseek.utils.RedisConstants.SECKILL_ORDER_KEY;
import static com.cityseek.utils.RedisConstants.seckillOrderIdKey;
import static com.cityseek.utils.RedisConstants.seckillOrderLockKey;
import static com.cityseek.utils.RedisConstants.SECKILL_ORDER_STATUS_KEY;
import static com.cityseek.utils.RedisConstants.SECKILL_ORDER_STATUS_TTL;
import static com.cityseek.utils.RedisConstants.SECKILL_STOCK_KEY;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

@SpringBootTest(properties = "app.redis.seckill-publication-interval=1h")
@Testcontainers(disabledWithoutDocker = true)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
class VoucherOrderReliabilityIntegrationTest extends ContainerIntegrationTest {

    private static final String ORDER_STREAM = "stream.orders";

    @Autowired
    private RedisStreamPendingClaimer pendingClaimer;

    @Autowired
    private IVoucherOrderService voucherOrderService;

    @Autowired
    private SeckillVoucherPublisher publisher;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private RedissonClient redisson;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Test
    @Order(1)
    void autoClaimsMessageFromDeadConsumer() throws Exception {
        String stream = "test.auto-claim";
        String group = "test-group";
        redisTemplate.delete(stream);
        redisTemplate.opsForStream().add(stream, Map.of("id", "1", "value", "pending"));
        redisTemplate.opsForStream().createGroup(stream, ReadOffset.from("0"), group);

        List<MapRecord<String, Object, Object>> delivered = redisTemplate.opsForStream().read(
                Consumer.from(group, "dead-consumer"),
                StreamReadOptions.empty().count(1),
                StreamOffset.create(stream, ReadOffset.lastConsumed())
        );
        assertNotNull(delivered);
        assertEquals(1, delivered.size());

        TimeUnit.MILLISECONDS.sleep(150L);
        RedisStreamPendingClaimer.ClaimBatch claimed = pendingClaimer.autoClaim(
                stream, group, "rescuer", Duration.ofMillis(100), "0-0", 10);

        assertEquals(1, claimed.records().size());
        assertEquals(delivered.get(0).getId(), claimed.records().get(0).getId());
        redisTemplate.opsForStream().acknowledge(stream, group, claimed.records().get(0).getId());
        redisTemplate.delete(stream);
    }

    @Test
    @Order(2)
    void concurrentSeckillNeverOversellsAndPersistsAcceptedOrders() throws Exception {
        long voucherId = 9001L;
        int stock = 20;
        int requestCount = 40;
        seedVoucher(voucherId, stock);

        ExecutorService executor = Executors.newFixedThreadPool(20);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<OrderAttempt>> futures = new ArrayList<>();
        try {
            for (int index = 0; index < requestCount; index++) {
                long userId = 10_000L + index;
                futures.add(executor.submit(() -> {
                    start.await();
                    return new OrderAttempt(userId, placeOrder(voucherId, userId));
                }));
            }
            start.countDown();

            List<OrderAttempt> attempts = new ArrayList<>();
            for (Future<OrderAttempt> future : futures) {
                attempts.add(future.get(10, TimeUnit.SECONDS));
            }
            List<OrderAttempt> accepted = attempts.stream()
                    .filter(attempt -> Boolean.TRUE.equals(attempt.result().getSuccess()))
                    .toList();
            assertEquals(stock, accepted.size());

            awaitCondition(Duration.ofSeconds(20), () -> orderCount(voucherId) == stock);
            awaitCondition(Duration.ofSeconds(10), () -> accepted.stream().allMatch(attempt -> {
                long orderId = ((Number) attempt.result().getData()).longValue();
                return "SUCCESS".equals(redisTemplate.opsForHash()
                        .get(SECKILL_ORDER_STATUS_KEY + orderId, "status"));
            }));

            assertEquals(stock, orderCount(voucherId));
            assertEquals(0, databaseStock(voucherId));
            assertEquals("0", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
            assertEquals(stock, redisTemplate.opsForSet().size(SECKILL_ORDER_KEY + voucherId));

            OrderAttempt firstAccepted = accepted.get(0);
            long acceptedOrderId = ((Number) firstAccepted.result().getData()).longValue();
            UserDTO owner = new UserDTO();
            owner.setId(firstAccepted.userId());
            UserHolder.saveUser(owner);
            try {
                Result statusResult = voucherOrderService.queryOrderStatus(acceptedOrderId);
                assertTrue(Boolean.TRUE.equals(statusResult.getSuccess()));
                assertTrue(statusResult.getData() instanceof VoucherOrderStatusDTO);
                VoucherOrderStatusDTO status = (VoucherOrderStatusDTO) statusResult.getData();
                assertEquals("SUCCESS", status.getStatus());
                assertEquals(acceptedOrderId, status.getOrderId());
                assertEquals(voucherId, status.getVoucherId());
                assertEquals(Long.toString(acceptedOrderId),
                        voucherOrderService.findMyOrderForVoucher(voucherId).getData());
                String lookupKey = seckillOrderIdKey(voucherId, firstAccepted.userId());
                assertTerminalTtl(lookupKey);
                assertTerminalTtl(SECKILL_ORDER_STATUS_KEY + acceptedOrderId);
                // Historical orders and expired lookup keys resolve through the database.
                redisTemplate.delete(lookupKey);
                assertEquals(Long.toString(acceptedOrderId),
                        voucherOrderService.findMyOrderForVoucher(voucherId).getData());
            } finally {
                UserHolder.removeUser();
            }

            UserDTO stranger = new UserDTO();
            stranger.setId(99_999L);
            UserHolder.saveUser(stranger);
            try {
                Result statusResult = voucherOrderService.queryOrderStatus(acceptedOrderId);
                assertFalse(Boolean.TRUE.equals(statusResult.getSuccess()));
                assertNull(voucherOrderService.findMyOrderForVoucher(voucherId).getData());
            } finally {
                UserHolder.removeUser();
            }
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @Order(3)
    void failedOrderIsCompensatedOnceEvenWhenItsMessageIsReplayed() {
        long voucherId = 9902L;
        long userId = 19_902L;
        // Admission can reserve in Redis, but persistence will find no stock in MySQL.
        seedVoucher(voucherId, 0);
        redisTemplate.opsForValue().set(SECKILL_STOCK_KEY + voucherId, "5");
        Result accepted = placeOrder(voucherId, userId);
        assertTrue(accepted.getSuccess());
        long orderId = ((Number) accepted.getData()).longValue();
        String statusKey = SECKILL_ORDER_STATUS_KEY + orderId;
        String lookupKey = seckillOrderIdKey(voucherId, userId);

        awaitCondition(Duration.ofSeconds(15), () -> "FAILED".equals(
                redisTemplate.opsForHash().get(statusKey, "status")));
        assertEquals("1", redisTemplate.opsForHash().get(statusKey, "compensated"));
        assertEquals("5", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
        replayOrderAndAwaitAck(voucherId, userId, orderId);
        assertEquals("FAILED", redisTemplate.opsForHash().get(statusKey, "status"));
        assertEquals("5", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
        assertFalse(Boolean.TRUE.equals(redisTemplate.opsForSet()
                .isMember(SECKILL_ORDER_KEY + voucherId, Long.toString(userId))));
        assertEquals(0, orderCount(voucherId));
        assertEquals(0, databaseStock(voucherId));
        assertEquals(Long.toString(orderId), redisTemplate.opsForValue().get(lookupKey));
        assertTerminalTtl(lookupKey);
        assertTerminalTtl(statusKey);
        var deadLetters = redisTemplate.opsForStream().range("stream.orders.dlq", Range.unbounded());
        assertNotNull(deadLetters);
        assertEquals(1L, deadLetters.stream()
                .filter(record -> Long.toString(orderId).equals(record.getValue().get("orderId"))).count());
    }

    @Test
    @Order(4)
    void incompletePublicationRejectsRequestsAndRetryPreservesReservations() {
        long voucherId = 9903L;
        seedVoucher(voucherId, 10);
        redisTemplate.opsForValue().set(SECKILL_STOCK_KEY + voucherId, "7");
        redisTemplate.delete(SECKILL_END_KEY + voucherId);
        UserDTO owner = new UserDTO();
        owner.setId(19_903L);
        UserHolder.saveUser(owner);
        try {
            assertEquals("活动信息尚未就绪", voucherOrderService.seckillVoucher(voucherId).getErrorMsg());
            assertNull(voucherOrderService.findMyOrderForVoucher(voucherId).getData());
            publisher.retryPending();
            assertEquals("7", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
            assertNotNull(redisTemplate.opsForValue().get(SECKILL_END_KEY + voucherId));
            assertEquals(1, jdbcTemplate.queryForObject(
                    "SELECT redis_published FROM tb_seckill_voucher WHERE voucher_id = ?", Integer.class, voucherId));
            long otherVoucherId = 9904L;
            seedVoucher(otherVoucherId, 2);
            var consumerLock = redisson.getLock(seckillOrderLockKey(voucherId, owner.getId()));
            consumerLock.lock();
            try {
                Result accepted = voucherOrderService.seckillVoucher(voucherId);
                assertTrue(Boolean.TRUE.equals(accepted.getSuccess()));
                Result other = voucherOrderService.seckillVoucher(otherVoucherId);
                assertTrue(other.getSuccess());
                awaitCondition(Duration.ofSeconds(15), () -> "SUCCESS".equals(
                        redisTemplate.opsForHash().get(SECKILL_ORDER_STATUS_KEY + other.getData(), "status")));
                assertEquals(1, orderCount(otherVoucherId));
                assertEquals(1, databaseStock(otherVoucherId));
                assertEquals("PENDING", redisTemplate.opsForHash().get(
                        SECKILL_ORDER_STATUS_KEY + accepted.getData(), "status"));
                assertEquals(0, orderCount(voucherId));
                assertEquals(-1L, redisTemplate.getExpire(SECKILL_ORDER_STATUS_KEY + accepted.getData()));
                assertEquals(-1L, redisTemplate.getExpire(seckillOrderIdKey(voucherId, owner.getId())));
                assertEquals(accepted.getData().toString(), voucherOrderService.findMyOrderForVoucher(voucherId).getData());
            } finally {
                consumerLock.unlock();
            }
            awaitCondition(Duration.ofSeconds(15), () -> orderCount(voucherId) == 1);
            assertEquals("6", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
        } finally {
            UserHolder.removeUser();
        }
    }

    @Test
    @Order(5)
    void compensationForAnOlderAttemptPreservesTheNewPendingReservation() {
        long voucherId = 9905L;
        long userId = 19_905L;
        String oldOrder = "9905001";
        String newOrder = "9905002";
        String lookupKey = seckillOrderIdKey(voucherId, userId);
        String member = Long.toString(userId);
        redisTemplate.opsForValue().set(SECKILL_STOCK_KEY + voucherId, "4");
        redisTemplate.opsForSet().add(SECKILL_ORDER_KEY + voucherId, member);
        redisTemplate.opsForValue().set(lookupKey, newOrder);
        redisTemplate.opsForStream().add(ORDER_STREAM, Map.of(
                "id", oldOrder, "userId", member, "voucherId", Long.toString(voucherId)));
        awaitCondition(Duration.ofSeconds(15), () -> "FAILED".equals(
                redisTemplate.opsForHash().get(SECKILL_ORDER_STATUS_KEY + oldOrder, "status")));
        assertEquals("4", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
        assertTrue(redisTemplate.opsForSet().isMember(SECKILL_ORDER_KEY + voucherId, member));
        assertEquals(newOrder, redisTemplate.opsForValue().get(lookupKey));
        assertEquals(-1L, redisTemplate.getExpire(lookupKey));
    }

    @Autowired
    private IVoucherService vouchers;
    @Autowired
    private AutowireCapableBeanFactory beanFactory;

    @Test
    @Order(6)
    void missingShopCannotReceiveEitherKindOfVoucher() {
        var request = new SeckillVoucherCreateRequest();
        request.setShopId(999999L);
        int before = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tb_seckill_voucher", Integer.class);
        assertThrows(ResourceNotFoundException.class, () -> vouchers.createVoucher(request));
        assertThrows(ResourceNotFoundException.class, () -> vouchers.createSeckillVoucher(request));
        assertEquals(0, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tb_voucher WHERE shop_id=999999", Integer.class));
        assertEquals(before, jdbcTemplate.queryForObject("SELECT COUNT(*) FROM tb_seckill_voucher", Integer.class));
    }

    @Test
    @Order(7)
    void retentionDiscardsOldAcknowledgedEntriesAndKeepsPendingAndUnreadEntries() {
        String key = "test.retention";
        var streams = redisTemplate.opsForStream();
        for (int i = 0; i < 450; i++) streams.add(key, Map.of("i", Integer.toString(i)));
        streams.createGroup(key, ReadOffset.from("0"), "g1");
        var records = streams.read(Consumer.from("g1", "worker"), StreamReadOptions.empty().count(350),
                StreamOffset.create(key, ReadOffset.lastConsumed()));
        assertNotNull(records);
        streams.acknowledge(key, "g1", records.subList(0, 300).stream().map(MapRecord::getId)
                .toArray(org.springframework.data.redis.connection.stream.RecordId[]::new));
        var trim = new DefaultRedisScript<Long>();
        trim.setLocation(new ClassPathResource("seckill-trim.lua"));
        trim.setResultType(Long.class);
        assertTrue(redisTemplate.execute(trim, List.of(key), "g1") > 0);
        assertEquals(50L, streams.pending(key, "g1").getTotalPendingMessages());
        var remaining = streams.range(key, org.springframework.data.domain.Range.unbounded());
        assertNotNull(remaining);
        assertTrue(remaining.stream().anyMatch(r -> r.getId().equals(records.get(300).getId())));
        assertEquals(100, streams.read(Consumer.from("g1", "worker"), StreamReadOptions.empty().count(200),
                StreamOffset.create(key, ReadOffset.lastConsumed())).size());
    }

    @Test
    @Order(8)
    void concurrentRequestsAndReplayedMessageForOneUserAndVoucherDebitStockOnce() throws Exception {
        long voucherId = 9908L;
        long userId = 19_908L;
        int requests = 8;
        seedVoucher(voucherId, 3);
        var executor = Executors.newFixedThreadPool(requests);
        var ready = new CountDownLatch(requests);
        var start = new CountDownLatch(1);
        List<Future<Result>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < requests; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    start.await();
                    return placeOrder(voucherId, userId);
                }));
            }
            assertTrue(ready.await(10, TimeUnit.SECONDS));
            start.countDown();
            List<Long> accepted = new ArrayList<>();
            for (var future : futures) {
                Result result = future.get(10, TimeUnit.SECONDS);
                if (result.getSuccess()) {
                    accepted.add(((Number) result.getData()).longValue());
                } else {
                    assertEquals("不能重复下单", result.getErrorMsg());
                }
            }
            assertEquals(1, accepted.size());
            long orderId = accepted.get(0);
            String statusKey = SECKILL_ORDER_STATUS_KEY + orderId;
            awaitCondition(Duration.ofSeconds(15), () -> "SUCCESS".equals(
                    redisTemplate.opsForHash().get(statusKey, "status")));
            awaitCondition(Duration.ofSeconds(15), () -> redisTemplate.opsForStream().pending(
                    ORDER_STREAM, "g1").getTotalPendingMessages() == 0);
            // Recreate the window after MySQL committed and before Redis recorded SUCCESS.
            redisTemplate.opsForHash().put(statusKey, "status", "PENDING");
            replayOrderAndAwaitAck(voucherId, userId, orderId);
            assertEquals("SUCCESS", redisTemplate.opsForHash().get(statusKey, "status"));
            assertEquals(Long.toString(orderId), redisTemplate.opsForHash().get(statusKey, "persistedOrderId"));
            assertEquals(orderId, jdbcTemplate.queryForObject(
                    "SELECT id FROM tb_voucher_order WHERE voucher_id = ? AND user_id = ?", Long.class, voucherId, userId));
            assertEquals(1, orderCount(voucherId));
            assertEquals(2, databaseStock(voucherId));
            assertEquals("2", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
        } finally {
            executor.shutdownNow();
        }
    }

    @Test
    @Order(9)
    void rebuildsAcceptedOrdersStockAndOwnerLookupsAfterLosingRedis() {
        // This final case models maintenance with all order workers and admission traffic stopped.
        ReflectionTestUtils.invokeMethod(voucherOrderService, "shutdown");
        long voucherId = 9910L;
        long userId = 19910L;
        seedVoucher(voucherId, 3);
        long priorFailed = 991001L;
        jdbcTemplate.update("INSERT INTO tb_seckill_receipt(order_id,user_id,voucher_id,failure_reason) VALUES(?,?,?,?)",
                priorFailed, userId, voucherId, "already compensated");
        var user = new UserDTO();
        user.setId(userId);
        UserHolder.saveUser(user);
        try {
            var accepted = voucherOrderService.seckillVoucher(voucherId);
            assertTrue(accepted.getSuccess());
            long id = ((Number) accepted.getData()).longValue();
            assertEquals(0, orderCount(voucherId));
            redisTemplate.execute((RedisCallback<Void>) connection -> {
                connection.serverCommands().flushDb();
                return null;
            });
            assertEquals("PENDING", ((VoucherOrderStatusDTO) voucherOrderService.queryOrderStatus(id).getData()).getStatus());
            assertEquals(Long.toString(id), voucherOrderService.findMyOrderForVoucher(voucherId).getData());
            recoverOffline();
            recoverOffline();
            beanFactory.createBean(RedisDataInitializer.class).run(null);
            assertEquals(1, orderCount(voucherId));
            assertEquals(2, databaseStock(voucherId));
            assertEquals("2", redisTemplate.opsForValue().get(SECKILL_STOCK_KEY + voucherId));
            assertTrue(redisTemplate.opsForSet().isMember(SECKILL_ORDER_KEY + voucherId, Long.toString(userId)));
            assertEquals("SUCCESS", ((VoucherOrderStatusDTO) voucherOrderService.queryOrderStatus(id).getData()).getStatus());
            assertEquals("FAILED", ((VoucherOrderStatusDTO) voucherOrderService.queryOrderStatus(priorFailed).getData()).getStatus());
            assertFalse(voucherOrderService.seckillVoucher(voucherId).getSuccess());
        } finally {
            UserHolder.removeUser();
        }
    }

    private Result placeOrder(long voucherId, long userId) {
        var user = new UserDTO();
        user.setId(userId);
        UserHolder.saveUser(user);
        try {
            return voucherOrderService.seckillVoucher(voucherId);
        } finally {
            UserHolder.removeUser();
        }
    }

    private void replayOrderAndAwaitAck(long voucherId, long userId, long orderId) {
        var replayId = redisTemplate.opsForStream().add(ORDER_STREAM, Map.of(
                "id", Long.toString(orderId), "userId", Long.toString(userId), "voucherId", Long.toString(voucherId)));
        assertNotNull(replayId);
        // One group snapshot proves that this exact entry reached a consumer and all deliveries were ACKed.
        awaitCondition(Duration.ofSeconds(15), () -> redisTemplate.opsForStream().groups(ORDER_STREAM).stream()
                .anyMatch(group -> "g1".equals(group.groupName()) && replayId.getValue().equals(group.lastDeliveredId())
                        && group.pendingCount() == 0));
    }

    private void recoverOffline() {
        jdbcTemplate.execute((ConnectionCallback<Void>) connection -> {
            ScriptUtils.executeSqlScript(connection, new ClassPathResource("db/recovery/recover_seckill_receipts.sql"));
            return null;
        });
    }

    private void assertTerminalTtl(String key) {
        Long seconds = redisTemplate.getExpire(key);
        assertNotNull(seconds);
        assertTrue(seconds > 0 && seconds <= TimeUnit.DAYS.toSeconds(SECKILL_ORDER_STATUS_TTL));
    }

    private void seedVoucher(long voucherId, int stock) {
        jdbcTemplate.update("DELETE FROM tb_voucher_order WHERE voucher_id = ?", voucherId);
        jdbcTemplate.update("DELETE FROM tb_seckill_voucher WHERE voucher_id = ?", voucherId);
        jdbcTemplate.update("DELETE FROM tb_voucher WHERE id = ?", voucherId);
        jdbcTemplate.update(
                "INSERT INTO tb_voucher "
                        + "(id, shop_id, title, pay_value, actual_value, type, status) "
                        + "VALUES (?, 1, ?, 100, 200, 1, 1)",
                voucherId, "integration-voucher-" + voucherId
        );
        LocalDateTime now = LocalDateTime.now();
        jdbcTemplate.update(
                "INSERT INTO tb_seckill_voucher (voucher_id, stock, begin_time, end_time) "
                        + "VALUES (?, ?, ?, ?)",
                voucherId,
                stock,
                Timestamp.valueOf(now.minusMinutes(1)),
                Timestamp.valueOf(now.plusMinutes(10))
        );
        redisTemplate.opsForValue().set(SECKILL_STOCK_KEY + voucherId, Integer.toString(stock));
        redisTemplate.opsForValue().set(
                SECKILL_BEGIN_KEY + voucherId,
                Long.toString(System.currentTimeMillis() - 60_000L));
        redisTemplate.opsForValue().set(
                SECKILL_END_KEY + voucherId,
                Long.toString(System.currentTimeMillis() + 600_000L));
        redisTemplate.delete(SECKILL_ORDER_KEY + voucherId);
    }

    private int orderCount(long voucherId) {
        Integer count = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM tb_voucher_order WHERE voucher_id = ?",
                Integer.class,
                voucherId
        );
        return count == null ? 0 : count;
    }

    private int databaseStock(long voucherId) {
        Integer stock = jdbcTemplate.queryForObject(
                "SELECT stock FROM tb_seckill_voucher WHERE voucher_id = ?",
                Integer.class,
                voucherId
        );
        return stock == null ? -1 : stock;
    }

    private void awaitCondition(Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException("Interrupted while awaiting integration condition", exception);
            }
        }
        assertTrue(condition.getAsBoolean(), "Condition was not met within " + timeout);
    }

    private record OrderAttempt(long userId, Result result) {
    }
}
