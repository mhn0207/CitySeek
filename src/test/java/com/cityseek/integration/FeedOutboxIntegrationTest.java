package com.cityseek.integration;

import com.cityseek.dto.ScrollResult;
import com.cityseek.dto.UserDTO;
import com.cityseek.dto.request.BlogCreateRequest;
import com.cityseek.entity.OutboxEvent;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.security.UserRole;
import com.cityseek.service.IBlogService;
import com.cityseek.service.IFollowService;
import com.cityseek.utils.UserHolder;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;

import static com.cityseek.utils.RedisConstants.FEED_KEY;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

@SpringBootTest
@Testcontainers(disabledWithoutDocker = true)
class FeedOutboxIntegrationTest extends ContainerIntegrationTest {

    @Autowired
    private IBlogService blogService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private StringRedisTemplate redisTemplate;
    @Autowired
    private IFollowService follows;
    @Autowired
    private TransactionTemplate transactions;

    @Test
    void commonAndIndividualFollowsReadOnlyCommittedRelationsDespiteLegacyRedisData() {
        long viewer = 4, peer = 5, author = 1;
        jdbcTemplate.update("INSERT INTO tb_follow (user_id, follow_user_id) VALUES (?, ?)", peer, author);
        // An upgraded Redis instance may retain a false positive and omit a real follow.
        redisTemplate.opsForSet().add("follows:" + viewer, "2");
        redisTemplate.opsForSet().add("follows:" + peer, "2");
        UserDTO user = new UserDTO();
        user.setId(viewer);
        UserHolder.saveUser(user);
        try {
            transactions.executeWithoutResult(tx -> {
                follows.follow(author, true);
                tx.setRollbackOnly();
            });
            assertEquals(false, follows.isFollow(author).getData());
            assertEquals(List.of(), follows.followCommons(peer).getData());

            assertTrue(follows.follow(author, true).getSuccess());
            assertTrue(follows.follow(author, true).getSuccess());
            transactions.executeWithoutResult(tx -> {
                follows.follow(author, false);
                tx.setRollbackOnly();
            });
            assertEquals(true, follows.isFollow(author).getData());
            List<?> common = (List<?>) follows.followCommons(peer).getData();
            assertEquals(1, common.size());
            UserDTO profile = (UserDTO) common.get(0);
            assertEquals(author, profile.getId());
            assertEquals(UserRole.ADMIN, profile.getRole());
            assertEquals("小鱼同学", profile.getNickName());

            follows.follow(author, false);
            assertEquals(false, follows.isFollow(author).getData());
            assertEquals(List.of(), follows.followCommons(peer).getData());
        } finally {
            UserHolder.removeUser();
        }
    }

    @Test
    void rejectsMissingAuthorsAndAllowsRemovingLegacyOrphanFollows() {
        long viewer = 4, peer = 5, missing = 999999;
        UserDTO user = new UserDTO();
        user.setId(viewer);
        UserHolder.saveUser(user);
        try {
            assertThrows(ResourceNotFoundException.class, () -> follows.follow(missing, true));
            assertEquals(0, jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM tb_follow WHERE follow_user_id = ?", Integer.class, missing));

            jdbcTemplate.update("INSERT INTO tb_follow (user_id, follow_user_id) VALUES (?, ?), (?, ?)",
                    viewer, missing, peer, missing);
            assertEquals(false, follows.isFollow(missing).getData());
            assertTrue(((List<?>) follows.followCommons(peer).getData()).stream()
                    .noneMatch(profile -> ((UserDTO) profile).getId() == missing));
            assertThrows(ResourceNotFoundException.class, () -> follows.follow(missing, true));
            assertTrue(follows.follow(missing, false).getSuccess());
            assertTrue(follows.follow(missing, false).getSuccess());
            assertEquals(List.of(peer), jdbcTemplate.queryForList(
                    "SELECT user_id FROM tb_follow WHERE follow_user_id = ?", Long.class, missing));
        } finally {
            UserHolder.removeUser();
            jdbcTemplate.update("DELETE FROM tb_follow WHERE follow_user_id = ?", missing);
        }
    }

    @Test
    void pagingPastTheLastFeedEntryKeepsTheCursorAtTheEnd() {
        UserDTO viewer = new UserDTO();
        viewer.setId(7L);
        String inbox = FEED_KEY + viewer.getId();
        UserHolder.saveUser(viewer);
        try {
            jdbcTemplate.update("""
                    INSERT INTO tb_follow (user_id, follow_user_id)
                    SELECT DISTINCT ?, user_id FROM tb_blog WHERE id IN (4, 5, 6)
                    """, viewer.getId());
            for (String blogId : List.of("4", "5", "6")) {
                redisTemplate.opsForZSet().add(inbox, blogId, 100);
            }
            ScrollResult first = (ScrollResult) blogService.queryBlogOfFollow(101L, 0).getData();
            assertThat(first.getList()).extracting("id").containsExactly(6L, 5L);
            assertTrue(first.isHasMore());
            ScrollResult last = (ScrollResult) blogService.queryBlogOfFollow(first.getMinTime(), first.getOffset()).getData();
            assertThat(last.getList()).extracting("id").containsExactly(4L);
            assertFalse(last.isHasMore());

            ScrollResult empty = (ScrollResult) blogService.queryBlogOfFollow(last.getMinTime(), last.getOffset()).getData();
            assertThat(empty.getList()).isEmpty();
            assertFalse(empty.isHasMore());
            assertEquals(last.getMinTime(), empty.getMinTime());
            assertEquals(last.getOffset(), empty.getOffset());
        } finally {
            UserHolder.removeUser();
            redisTemplate.delete(inbox);
            jdbcTemplate.update("DELETE FROM tb_follow WHERE user_id = ?", viewer.getId());
        }
    }

    @Test
    void unfollowHidesDeliveredNotesAndFilteredPagesKeepTheirCursor() {
        long viewerId = 8;
        String inbox = FEED_KEY + viewerId;
        UserDTO viewer = new UserDTO();
        viewer.setId(viewerId);
        UserHolder.saveUser(viewer);
        try {
            assertTrue(follows.follow(1L, true).getSuccess());
            assertTrue(follows.follow(2L, true).getSuccess());
            for (long id = 99001; id <= 99033; id++) {
                seedFeedNote(inbox, id, 1, 101);
            }
            seedFeedNote(inbox, 99034, 2, 100);
            seedFeedNote(inbox, 99035, 2, 100);
            ScrollResult before = (ScrollResult) blogService.queryBlogOfFollow(102L, 0).getData();
            assertThat(before.getList()).extracting("id").containsExactly(99033L, 99032L);

            assertTrue(follows.follow(1L, false).getSuccess());
            assertEquals(35L, redisTemplate.opsForZSet().size(inbox));
            ScrollResult filtered = (ScrollResult) blogService.queryBlogOfFollow(102L, 0).getData();
            assertThat(filtered.getList()).isEmpty();
            assertEquals(101L, filtered.getMinTime());
            assertEquals(32, filtered.getOffset());
            assertTrue(filtered.isHasMore());

            ScrollResult remaining = (ScrollResult) blogService.queryBlogOfFollow(
                    filtered.getMinTime(), filtered.getOffset()).getData();
            assertThat(remaining.getList()).extracting("id").containsExactly(99035L, 99034L);
            assertFalse(remaining.isHasMore());
        } finally {
            UserHolder.removeUser();
            redisTemplate.delete(inbox);
            jdbcTemplate.update("DELETE FROM tb_follow WHERE user_id = ? AND follow_user_id IN (1, 2)", viewerId);
            jdbcTemplate.update("DELETE FROM tb_blog WHERE id BETWEEN 99001 AND 99035");
        }
    }

    private void seedFeedNote(String inbox, long blogId, long authorId, long score) {
        jdbcTemplate.update("""
                INSERT INTO tb_blog (id, shop_id, user_id, title, images, content)
                VALUES (?, 1, ?, 'feed filtering', '/shop.jpg', 'feed filtering')
                """, blogId, authorId);
        redisTemplate.opsForZSet().add(inbox, Long.toString(blogId), score);
    }

    @Test
    void publishesFeedThroughRecoverableIdempotentOutbox() {
        long authorId = 1L;
        long followerId = 2L;
        String image = "/blogs/outbox-integration.jpg";
        jdbcTemplate.update("DELETE FROM tb_follow WHERE user_id = ? AND follow_user_id = ?", followerId, authorId);
        jdbcTemplate.update("INSERT INTO tb_follow (user_id, follow_user_id) VALUES (?, ?)", followerId, authorId);
        jdbcTemplate.update("DELETE FROM tb_upload_file WHERE path = ?", image);
        jdbcTemplate.update("""
                INSERT INTO tb_upload_file (path, uploader_id, business_type, status)
                VALUES (?, ?, 'BLOG', 0)
                """, image, authorId);

        UserDTO author = new UserDTO();
        author.setId(authorId);
        UserHolder.saveUser(author);
        long blogId;
        try {
            BlogCreateRequest request = new BlogCreateRequest();
            request.setShopId(1L);
            request.setTitle("outbox integration");
            request.setImages(image);
            request.setContent("outbox integration content");
            blogId = ((Number) blogService.saveBlog(request).getData()).longValue();
        } finally {
            UserHolder.removeUser();
        }

        await(Duration.ofSeconds(15), () -> OutboxEvent.SUCCESS.equals(outboxStatus(blogId)));
        assertEquals(1L, redisTemplate.opsForZSet().size(FEED_KEY + followerId));
        assertTrue(redisTemplate.opsForZSet().score(
                FEED_KEY + followerId, Long.toString(blogId)) != null);

        jdbcTemplate.update("""
                UPDATE tb_outbox_event
                SET status = 'PENDING', next_retry_time = NOW(), retry_count = 0
                WHERE aggregate_id = ? AND event_type = 'BLOG_PUBLISHED'
                """, blogId);
        await(Duration.ofSeconds(15), () -> OutboxEvent.SUCCESS.equals(outboxStatus(blogId)));
        assertEquals(1L, redisTemplate.opsForZSet().size(FEED_KEY + followerId));
    }

    private String outboxStatus(long blogId) {
        return jdbcTemplate.queryForObject("""
                SELECT status FROM tb_outbox_event
                WHERE aggregate_id = ? AND event_type = 'BLOG_PUBLISHED'
                """, String.class, blogId);
    }

    private void await(Duration timeout, BooleanSupplier condition) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            try {
                TimeUnit.MILLISECONDS.sleep(50L);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(exception);
            }
        }
        assertTrue(condition.getAsBoolean(), "Condition not met within " + timeout);
    }
}
