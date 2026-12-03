package com.cityseek.integration;

import com.cityseek.service.BlogLikeService;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class BlogLikesIntegrationTest extends ContainerIntegrationTest {
    @Autowired BlogLikeService likes;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired TransactionTemplate transactions;

    @Test
    void duplicateRequestsChangeMembershipAndCountOnceAndRollbackTogether() throws Exception {
        long blogId = 4;
        long userId = 2;
        int original = count(blogId);
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(2);
        Callable<Boolean> request = () -> {
            start.await(10, TimeUnit.SECONDS);
            return likes.change(blogId, userId, true).getSuccess();
        };
        try {
            var first = pool.submit(request);
            var second = pool.submit(request);
            start.countDown();
            assertTrue(first.get(10, TimeUnit.SECONDS));
            assertTrue(second.get(10, TimeUnit.SECONDS));
        } finally {
            pool.shutdownNow();
        }
        assertEquals(original + 1, count(blogId));
        assertEquals(List.of(userId), likes.firstFive(blogId));
        transactions.executeWithoutResult(status -> {
            likes.change(blogId, userId, false);
            status.setRollbackOnly();
        });
        assertTrue(likes.likedAmong(List.of(blogId), userId).contains(blogId));
        assertEquals(original + 1, count(blogId));
        likes.change(blogId, userId, false);
        likes.change(blogId, userId, false);
        assertTrue(likes.likedAmong(List.of(blogId), userId).isEmpty());
        assertEquals(original, count(blogId));
    }

    @Test
    void importsExistingIdentitiesInOrderOnceAndRetainsHistoricalCounts() {
        long blogId = 5;
        jdbc.update("UPDATE tb_blog SET likes_imported = FALSE, liked = 12 WHERE id = ?", blogId);
        redis.opsForZSet().add("blog:liked:" + blogId, "2", 100);
        redis.opsForZSet().add("blog:liked:" + blogId, "1", 200);
        var startingInstance = new BlogLikeService(jdbc, redis, transactions);
        assertEquals(List.of(2L, 1L), startingInstance.firstFive(blogId));
        likes.run(null);
        assertEquals(List.of(2L, 1L), likes.firstFive(blogId));
        assertEquals(12, count(blogId));
        likes.change(blogId, 2L, null);
        likes.run(null);
        assertEquals(List.of(1L), likes.firstFive(blogId));
        assertEquals(11, count(blogId));
    }

    private int count(long blogId) {
        return jdbc.queryForObject("SELECT liked FROM tb_blog WHERE id = ?", Integer.class, blogId);
    }
}
