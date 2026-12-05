package com.cityseek.service.impl;

import cn.hutool.core.bean.BeanUtil;
import cn.hutool.core.util.StrUtil;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.cityseek.dto.Result;
import com.cityseek.dto.ScrollResult;
import com.cityseek.dto.UserDTO;
import com.cityseek.dto.request.BlogCreateRequest;
import com.cityseek.entity.Blog;
import com.cityseek.entity.User;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.mapper.BlogMapper;
import com.cityseek.service.BlogLikeService;
import com.cityseek.service.IBlogService;
import com.cityseek.service.IShopService;
import com.cityseek.service.IUserService;
import com.cityseek.service.OutboxEventService;
import com.cityseek.service.UploadFileService;
import com.cityseek.utils.SystemConstants;
import com.cityseek.utils.UserHolder;
import jakarta.annotation.Resource;
import lombok.extern.slf4j.Slf4j;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.Function;
import java.util.stream.Collectors;

import static com.cityseek.utils.RedisConstants.FEED_KEY;

@Slf4j
@Service
public class BlogServiceImpl extends ServiceImpl<BlogMapper, Blog> implements IBlogService {

    private static final int FEED_PAGE_SIZE = 2;
    private static final int FEED_SCAN_SIZE = 32;
    private static final int MAX_FEED_OFFSET = 10_000;

    @Resource
    private IUserService userService;
    @Resource
    private IShopService shopService;
    @Resource
    private StringRedisTemplate stringRedisTemplate;
    @Resource
    private UploadFileService uploadFileService;
    @Resource
    private OutboxEventService outboxEventService;
    @Resource
    private BlogLikeService blogLikes;

    @Override
    public Result queryHotBlog(Integer current) {
        int pageNumber = current == null || current < 1 ? 1 : current;
        Page<Blog> page = query().orderByDesc("liked", "id")
                .page(new Page<>(pageNumber, SystemConstants.MAX_PAGE_SIZE));
        enrichBlogs(page.getRecords());
        return Result.ok(page.getRecords());
    }

    @Override
    public Result queryBlogById(Long id) {
        if (id == null) {
            return Result.fail("笔记编号不能为空");
        }
        Blog blog = getById(id);
        if (blog == null) {
            return Result.fail("笔记不存在");
        }
        enrichBlogs(List.of(blog));
        return Result.ok(blog);
    }

    @Override
    public Result likeBlog(Long id, Boolean liked) {
        return blogLikes.change(id, UserHolder.getUser().getId(), liked);
    }

    @Override
    public Result queryBlogLikes(Long id) {
        if (id == null) {
            return Result.fail("笔记编号不能为空");
        }
        List<Long> ids = blogLikes.firstFive(id);
        if (ids.isEmpty()) {
            return Result.ok(Collections.emptyList());
        }
        String idList = StrUtil.join(",", ids);
        List<UserDTO> users = userService.query().in("id", ids)
                .last("ORDER BY FIELD(id," + idList + ")").list().stream()
                .map(user -> BeanUtil.copyProperties(user, UserDTO.class)).toList();
        return Result.ok(users);
    }

    @Override
    @Transactional
    public Result saveBlog(BlogCreateRequest request) {
        UserDTO user = UserHolder.getUser();
        if (shopService.getById(request.getShopId()) == null) {
            throw new ResourceNotFoundException("商铺不存在");
        }
        uploadFileService.bindBlogImages(request.getImages(), user.getId());
        LocalDateTime now = LocalDateTime.now();
        Blog blog = new Blog()
                .setShopId(request.getShopId())
                .setUserId(user.getId())
                .setTitle(request.getTitle().trim())
                .setImages(request.getImages().trim())
                .setContent(request.getContent().trim())
                .setLiked(0)
                .setComments(0)
                .setCreateTime(now)
                .setUpdateTime(now);
        if (!save(blog)) {
            throw new IllegalStateException("新增笔记失败");
        }
        outboxEventService.createBlogPublishedEvent(blog, System.currentTimeMillis());
        return Result.ok(blog.getId());
    }

    @Override
    public Result queryBlogOfFollow(Long max, Integer offset) {
        if (max == null || max <= 0 || offset == null || offset < 0 || offset > MAX_FEED_OFFSET) {
            return Result.fail("滚动分页参数错误");
        }
        Long userId = UserHolder.getUser().getId();
        Set<ZSetOperations.TypedTuple<String>> tuples = stringRedisTemplate.opsForZSet()
                .reverseRangeByScoreWithScores(FEED_KEY + userId, 0, max, offset, FEED_SCAN_SIZE + 1);
        List<FeedEntry> candidates = tuples == null ? List.of() : tuples.stream()
                .limit(FEED_SCAN_SIZE).map(this::readFeedEntry).toList();
        List<Long> ids = candidates.stream().map(FeedEntry::blogId).filter(Objects::nonNull).toList();
        Map<Long, Blog> visible = ids.isEmpty() ? Map.of() : query().in("id", ids)
                .apply("""
                        EXISTS (SELECT 1 FROM tb_follow f
                                WHERE f.user_id = {0} AND f.follow_user_id = tb_blog.user_id)
                        """, userId)
                .list().stream().collect(Collectors.toMap(Blog::getId, Function.identity()));

        List<Blog> blogs = new ArrayList<>(FEED_PAGE_SIZE);
        long minTime = max;
        int nextOffset = offset;
        int consumed = 0;
        // Skipped entries still advance the Redis cursor. Stop before consuming another visible page.
        for (FeedEntry candidate : candidates) {
            consumed++;
            if (candidate.time() == null) continue;
            if (candidate.time() != minTime) {
                minTime = candidate.time();
                nextOffset = 0;
            }
            nextOffset++;
            Blog blog = candidate.blogId() == null ? null : visible.get(candidate.blogId());
            if (blog != null) {
                blogs.add(blog);
                if (blogs.size() == FEED_PAGE_SIZE) break;
            }
        }
        enrichBlogs(blogs);
        ScrollResult result = new ScrollResult();
        result.setList(blogs);
        result.setMinTime(minTime);
        result.setOffset(nextOffset);
        result.setHasMore(tuples != null && consumed < tuples.size());
        return Result.ok(result);
    }

    private FeedEntry readFeedEntry(ZSetOperations.TypedTuple<String> tuple) {
        Double score = tuple.getScore();
        if (score == null || !Double.isFinite(score) || score < 0) return new FeedEntry(null, null);
        Long blogId = null;
        try {
            blogId = Long.valueOf(tuple.getValue());
        } catch (NumberFormatException exception) {
            log.warn("Ignoring invalid blog id in feed: {}", tuple.getValue());
        }
        return new FeedEntry(blogId, score.longValue());
    }

    private record FeedEntry(Long blogId, Long time) {}

    private void enrichBlogs(List<Blog> blogs) {
        if (blogs.isEmpty()) {
            return;
        }
        List<Long> authorIds = blogs.stream().map(Blog::getUserId).distinct().toList();
        Map<Long, User> authors = userService.listByIds(authorIds).stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        UserDTO currentUser = UserHolder.getUser();
        Set<Long> liked = currentUser == null ? Set.of()
                : blogLikes.likedAmong(blogs.stream().map(Blog::getId).toList(), currentUser.getId());
        for (Blog blog : blogs) {
            User author = authors.get(blog.getUserId());
            if (author != null) {
                blog.setName(author.getNickName());
                blog.setIcon(author.getIcon());
            }
            blog.setIsLike(liked.contains(blog.getId()));
        }
    }
}
