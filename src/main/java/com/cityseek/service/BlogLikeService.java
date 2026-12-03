package com.cityseek.service;

import com.cityseek.dto.Result;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static com.cityseek.utils.RedisConstants.BLOG_LIKED_KEY;

@Service
public class BlogLikeService implements ApplicationRunner {
    private static final int IMPORT_BATCH = 500;
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private final StringRedisTemplate redis;
    private final TransactionTemplate transactions;
    private volatile boolean importFinished;

    public BlogLikeService(JdbcTemplate jdbc, StringRedisTemplate redis, TransactionTemplate transactions) {
        this.jdbc = jdbc;
        this.namedJdbc = new NamedParameterJdbcTemplate(jdbc);
        this.redis = redis;
        this.transactions = transactions;
    }

    @Transactional
    public Result change(Long blogId, long userId, Boolean desired) {
        if (blogId == null || !lockAndImport(blogId)) {
            return Result.fail("笔记不存在");
        }
        boolean liked = !jdbc.queryForList(
                "SELECT user_id FROM tb_blog_like WHERE blog_id = ? AND user_id = ? FOR UPDATE",
                Long.class, blogId, userId).isEmpty();
        boolean target = desired == null ? !liked : desired;
        if (target != liked) {
            if (target) {
                jdbc.update("INSERT INTO tb_blog_like (blog_id, user_id, liked_at) VALUES (?, ?, ?)",
                        blogId, userId, System.currentTimeMillis());
                jdbc.update("UPDATE tb_blog SET liked = liked + 1 WHERE id = ?", blogId);
            } else {
                jdbc.update("DELETE FROM tb_blog_like WHERE blog_id = ? AND user_id = ?", blogId, userId);
                jdbc.update("UPDATE tb_blog SET liked = liked - 1 WHERE id = ?", blogId);
            }
        }
        return Result.ok();
    }

    public Set<Long> likedAmong(List<Long> blogIds, long userId) {
        if (blogIds.isEmpty()) {
            return Set.of();
        }
        finishImportForRead(blogIds);
        return Set.copyOf(namedJdbc.queryForList(
                "SELECT blog_id FROM tb_blog_like WHERE blog_id IN (:blogs) AND user_id = :user",
                Map.of("blogs", blogIds, "user", userId), Long.class));
    }

    public List<Long> firstFive(long blogId) {
        finishImportForRead(List.of(blogId));
        return jdbc.queryForList("""
                SELECT user_id FROM tb_blog_like WHERE blog_id = ?
                ORDER BY liked_at, user_id LIMIT 5
                """, Long.class, blogId);
    }

    @Override
    public void run(ApplicationArguments args) {
        long afterId = 0;
        while (true) {
            List<Long> ids = jdbc.queryForList("""
                    SELECT id FROM tb_blog WHERE id > ? AND likes_imported = FALSE ORDER BY id LIMIT ?
                    """, Long.class, afterId, IMPORT_BATCH);
            if (ids.isEmpty()) {
                importFinished = true;
                return;
            }
            for (long id : ids) {
                transactions.executeWithoutResult(tx -> lockAndImport(id));
            }
            afterId = ids.get(ids.size() - 1);
        }
    }

    private void finishImportForRead(List<Long> ids) {
        if (importFinished) {
            return;
        }
        List<Long> pending = namedJdbc.queryForList(
                "SELECT id FROM tb_blog WHERE id IN (:blogs) AND likes_imported = FALSE",
                Map.of("blogs", ids), Long.class);
        for (long id : pending) {
            transactions.executeWithoutResult(tx -> lockAndImport(id));
        }
    }

    private boolean lockAndImport(long blogId) {
        List<Boolean> imported = jdbc.queryForList(
                "SELECT likes_imported FROM tb_blog WHERE id = ? FOR UPDATE", Boolean.class, blogId);
        if (imported.isEmpty()) {
            return false;
        }
        if (imported.get(0)) {
            return true;
        }
        // Old versions kept the identities and timestamps only in Redis.
        long offset = 0;
        while (true) {
            var page = redis.opsForZSet().rangeWithScores(BLOG_LIKED_KEY + blogId, offset, offset + IMPORT_BATCH - 1);
            if (page == null) {
                throw new IllegalStateException("无法读取旧点赞记录");
            }
            if (page.isEmpty()) {
                break;
            }
            jdbc.batchUpdate("INSERT INTO tb_blog_like (blog_id, user_id, liked_at) VALUES (?, ?, ?)",
                    page, IMPORT_BATCH, (statement, member) -> {
                        statement.setLong(1, blogId);
                        statement.setLong(2, Long.parseLong(member.getValue()));
                        statement.setLong(3, member.getScore().longValue());
                    });
            offset += page.size();
        }
        // Preserve historical totals without inventing users for anonymous likes.
        jdbc.update("UPDATE tb_blog SET likes_imported = TRUE, liked = GREATEST(liked, ?) WHERE id = ?",
                offset, blogId);
        return true;
    }
}
