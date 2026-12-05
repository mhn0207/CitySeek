package com.cityseek.integration;

import com.cityseek.entity.Blog;
import com.cityseek.service.BlogLikeService;
import com.cityseek.service.IBlogService;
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
import java.util.stream.LongStream;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class BlogLikesIntegrationTest extends ContainerIntegrationTest {
    @Autowired BlogLikeService likes;
    @Autowired IBlogService blogs;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired TransactionTemplate transactions;

    @Test
    void hotPagesKeepAStableOrderWhenLikeCountsTie() {
        List<Long> expected = LongStream.iterate(88012L, id -> id - 1).limit(12).boxed().toList();
        try {
            for (long id : expected) {
                jdbc.update("""
                        INSERT INTO tb_blog (id, shop_id, user_id, title, images, content, liked)
                        VALUES (?, 1, 1, 'hot page test', '/shop.jpg', 'test', 99999)
                        """, id);
            }
            assertEquals(expected.subList(0, 10), hotIds(1));
            assertEquals(expected.subList(10, 12), hotIds(2).subList(0, 2));
        } finally {
            jdbc.update("DELETE FROM tb_blog WHERE id BETWEEN 88001 AND 88012");
        }
    }

    private List<Long> hotIds(int page) {
        return ((List<?>) blogs.queryHotBlog(page).getData()).stream()
                .map(Blog.class::cast).map(Blog::getId).toList();
    }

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
