package com.cityseek.service.impl;

import com.cityseek.dto.Result;
import com.cityseek.dto.ScrollResult;
import com.cityseek.dto.UserDTO;
import com.cityseek.mapper.BlogMapper;
import com.cityseek.utils.UserHolder;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.data.redis.core.DefaultTypedTuple;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.test.util.ReflectionTestUtils;

import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyDouble;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@SuppressWarnings({"unchecked", "rawtypes"})
class BlogServiceImplTest {

    private BlogServiceImpl service;
    private ZSetOperations<String, String> zSetOperations;

    @BeforeEach
    @SuppressWarnings("unchecked")
    void setUp() {
        service = new BlogServiceImpl();
        StringRedisTemplate redisTemplate = mock(StringRedisTemplate.class);
        zSetOperations = mock(ZSetOperations.class);
        BlogMapper blogMapper = mock(BlogMapper.class);

        when(redisTemplate.opsForZSet()).thenReturn(zSetOperations);
        when(blogMapper.selectList(any())).thenReturn(Collections.emptyList());
        ReflectionTestUtils.setField(service, "stringRedisTemplate", redisTemplate);
        ReflectionTestUtils.setField(service, "baseMapper", blogMapper);

        UserDTO user = new UserDTO();
        user.setId(10L);
        UserHolder.saveUser(user);
    }

    @AfterEach
    void tearDown() {
        UserHolder.removeUser();
    }

    @Test
    void accumulatesOffsetAcrossPagesWithTheSameTimestamp() {
        when(zSetOperations.reverseRangeByScoreWithScores("feed:10", 0, 200, 0, 33))
                .thenReturn(sameTimeEntries(1));
        when(zSetOperations.reverseRangeByScoreWithScores("feed:10", 0, 100, 32, 33))
                .thenReturn(sameTimeEntries(33));
        when(zSetOperations.reverseRangeByScoreWithScores("feed:10", 0, 100, 64, 33))
                .thenReturn(tuples(tuple("65", 100)));
        when(zSetOperations.reverseRangeByScoreWithScores("feed:10", 0, 100, 65, 33))
                .thenReturn(Collections.emptySet());

        ScrollResult first = scroll(service.queryBlogOfFollow(200L, 0));
        assertEquals(100L, first.getMinTime());
        assertEquals(32, first.getOffset());
        assertTrue(first.getList().isEmpty()); // Missing MySQL rows still consume their Redis positions.
        assertTrue(first.isHasMore());

        ScrollResult second = scroll(service.queryBlogOfFollow(first.getMinTime(), first.getOffset()));
        assertEquals(100L, second.getMinTime());
        assertEquals(64, second.getOffset());
        assertTrue(second.isHasMore());

        ScrollResult third = scroll(service.queryBlogOfFollow(second.getMinTime(), second.getOffset()));
        assertEquals(100L, third.getMinTime());
        assertEquals(65, third.getOffset());
        assertFalse(third.isHasMore());

        // Older clients can keep requesting after the end. They must receive the same empty page.
        for (int attempt = 0; attempt < 2; attempt++) {
            ScrollResult end = scroll(service.queryBlogOfFollow(100L, 65));
            assertEquals(100L, end.getMinTime());
            assertEquals(65, end.getOffset());
            assertTrue(end.getList().isEmpty());
            assertFalse(end.isHasMore());
        }
    }

    @Test
    void resetsOffsetWhenTheMinimumTimestampChanges() {
        when(zSetOperations.reverseRangeByScoreWithScores(
                anyString(), anyDouble(), anyDouble(), anyLong(), anyLong()))
                .thenReturn(tuples(tuple("1", 100), tuple("2", 99)));

        ScrollResult result = scroll(service.queryBlogOfFollow(100L, 4));

        assertEquals(99L, result.getMinTime());
        assertEquals(1, result.getOffset());
        assertFalse(result.isHasMore());
    }

    @Test
    void rejectsInvalidFeedCursors() {
        assertFalse(service.queryBlogOfFollow(0L, 0).getSuccess());
        assertFalse(service.queryBlogOfFollow(100L, -1).getSuccess());
        assertFalse(service.queryBlogOfFollow(100L, 10_001).getSuccess());
    }

    private ScrollResult scroll(Result result) {
        return (ScrollResult) result.getData();
    }

    private Set<ZSetOperations.TypedTuple<String>> sameTimeEntries(int firstId) {
        Set<ZSetOperations.TypedTuple<String>> entries = new LinkedHashSet<>();
        IntStream.range(firstId, firstId + 33).forEach(id -> entries.add(tuple(Integer.toString(id), 100)));
        return entries;
    }

    @SafeVarargs
    private final Set<ZSetOperations.TypedTuple<String>> tuples(ZSetOperations.TypedTuple<String>... values) {
        Set<ZSetOperations.TypedTuple<String>> tuples = new LinkedHashSet<>();
        Collections.addAll(tuples, values);
        return tuples;
    }

    private ZSetOperations.TypedTuple<String> tuple(String value, double score) {
        return new DefaultTypedTuple<>(value, score);
    }
}
