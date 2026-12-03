package com.cityseek.integration;

import com.cityseek.entity.OutboxEvent;
import com.cityseek.feed.FeedEventDispatcher;
import com.cityseek.feed.FeedOutboxWorker;
import com.cityseek.service.OutboxEventService;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.util.ReflectionTestUtils;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.mock;

@SpringBootTest(properties = "app.feed.outbox.enabled=false")
@Testcontainers(disabledWithoutDocker = true)
class OutboxLeaseIntegrationTest extends ContainerIntegrationTest {

    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private OutboxEventService outboxEventService;

    @Autowired
    private ObjectMapper objectMapper;
    @Autowired
    private FeedEventDispatcher dispatcher;

    @Test
    void secondWorkerCanDispatchWhileFirstIsStillDelivering() throws Exception {
        long firstId = 8_800_000_011L;
        long secondId = 8_800_000_012L;
        for (long id : List.of(firstId, secondId)) {
            jdbcTemplate.update("""
                    INSERT INTO tb_outbox_event
                        (id, aggregate_type, aggregate_id, event_type, payload, status, retry_count)
                    VALUES (?, 'BLOG', ?, 'BLOG_PUBLISHED', JSON_OBJECT('blogId', ?, 'authorId', 1, 'publishedAt', 1),
                            'PENDING', 0)
                    """, id, id, id);
        }
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var slowDispatcher = mock(FeedEventDispatcher.class);
        doAnswer(call -> {
            started.countDown();
            if (!release.await(15, TimeUnit.SECONDS)) throw new IllegalStateException("test dispatcher timed out");
            return null;
        }).when(slowDispatcher).dispatch(any(), anyInt(), any());
        var first = worker(slowDispatcher);
        var second = worker(dispatcher);
        var thread = Executors.newSingleThreadExecutor();
        try {
            var polling = thread.submit(first::poll);
            assertTrue(started.await(10, TimeUnit.SECONDS));
            second.poll();
            assertEquals(1, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM tb_outbox_event WHERE id IN (?, ?) AND status='SUCCESS' AND retry_count=0
                    """, Integer.class, firstId, secondId));
            release.countDown();
            polling.get(10, TimeUnit.SECONDS);
            assertEquals(2, jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM tb_outbox_event WHERE id IN (?, ?) AND status='SUCCESS' AND retry_count=0
                    """, Integer.class, firstId, secondId));
        } finally {
            release.countDown();
            thread.shutdownNow();
        }
    }

    private FeedOutboxWorker worker(FeedEventDispatcher target) {
        var worker = new FeedOutboxWorker(outboxEventService, target, objectMapper);
        ReflectionTestUtils.setField(worker, "batchSize", 10);
        ReflectionTestUtils.setField(worker, "followerBatchSize", 200);
        ReflectionTestUtils.setField(worker, "leaseDuration", Duration.ofSeconds(30));
        ReflectionTestUtils.setField(worker, "maxRetries", 5);
        return worker;
    }

    @Test
    void expiredLeaseIsReclaimedAndOldTokenCannotCompleteEvent() {
        long eventId = 8_800_000_001L;
        jdbcTemplate.update("DELETE FROM tb_outbox_event WHERE id = ?", eventId);
        jdbcTemplate.update("""
                INSERT INTO tb_outbox_event
                    (id, aggregate_type, aggregate_id, event_type, payload, status,
                     retry_count, claimed_by, claim_token, processing_deadline)
                VALUES (?, 'BLOG', 1, 'BLOG_PUBLISHED', '{}', 'PROCESSING',
                        0, 'dead-worker', 'dead-token', DATE_SUB(NOW(), INTERVAL 1 SECOND))
                """, eventId);

        List<OutboxEvent> firstClaim = outboxEventService.claimBatch(
                1, 5, Duration.ofSeconds(30), "worker-one");
        assertEquals(1, firstClaim.size());
        assertEquals(1, firstClaim.get(0).getRetryCount());
        String firstToken = firstClaim.get(0).getClaimToken();

        jdbcTemplate.update("""
                UPDATE tb_outbox_event SET processing_deadline = DATE_SUB(NOW(), INTERVAL 1 SECOND)
                WHERE id = ?
                """, eventId);
        List<OutboxEvent> secondClaim = outboxEventService.claimBatch(
                1, 5, Duration.ofSeconds(30), "worker-two");
        assertEquals(1, secondClaim.size());
        String secondToken = secondClaim.get(0).getClaimToken();
        assertNotEquals(firstToken, secondToken);

        assertFalse(outboxEventService.markSuccess(eventId, firstToken));
        assertTrue(outboxEventService.markSuccess(eventId, secondToken));
    }
}
