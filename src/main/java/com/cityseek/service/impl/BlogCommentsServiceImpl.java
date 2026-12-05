package com.cityseek.service.impl;

import com.baomidou.mybatisplus.extension.conditions.query.QueryChainWrapper;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.cityseek.dto.Result;
import com.cityseek.dto.UserDTO;
import com.cityseek.dto.request.BlogCommentCreateRequest;
import com.cityseek.entity.BlogComments;
import com.cityseek.entity.User;
import com.cityseek.mapper.BlogCommentsMapper;
import com.cityseek.service.IBlogCommentsService;
import com.cityseek.service.IBlogService;
import com.cityseek.service.IUserService;
import com.cityseek.utils.SystemConstants;
import com.cityseek.utils.UserHolder;
import jakarta.annotation.Resource;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

@Service
public class BlogCommentsServiceImpl extends ServiceImpl<BlogCommentsMapper, BlogComments> implements IBlogCommentsService {

    @Resource
    private IBlogService blogService;

    @Resource
    private IUserService userService;

    @Override
    public Result queryByBlogId(Long blogId, Integer current) {
        if (blogId == null || current == null || current < 1) {
            return Result.fail("请求参数不合法");
        }
        Page<BlogComments> page = commentsForBlog(blogId).page(new Page<>(current, SystemConstants.DEFAULT_PAGE_SIZE));
        enrich(page.getRecords());
        return Result.ok(page.getRecords(), page.getTotal());
    }

    @Override
    public Result scrollByBlogId(Long blogId, LocalDateTime beforeTime, Long beforeId) {
        if (blogId == null || blogId <= 0 || (beforeTime == null) != (beforeId == null)
                || (beforeId != null && beforeId <= 0)) {
            return Result.fail("评论分页参数不合法");
        }
        QueryChainWrapper<BlogComments> query = commentsForBlog(blogId);
        if (beforeId != null) {
            query.and(older -> older.lt("create_time", beforeTime)
                    .or(sameTime -> sameTime.eq("create_time", beforeTime).lt("id", beforeId)));
        }

        int pageSize = SystemConstants.DEFAULT_PAGE_SIZE;
        Page<BlogComments> page = query.page(new Page<>(1, pageSize + 1, beforeId == null));
        List<BlogComments> records = page.getRecords();
        List<BlogComments> comments = records.subList(0, Math.min(records.size(), pageSize));
        CommentCursor next = null;
        if (records.size() > pageSize) {
            BlogComments last = comments.get(pageSize - 1);
            next = new CommentCursor(last.getCreateTime(), last.getId().toString());
        }
        enrich(comments);
        return Result.ok(new CommentPage(comments, next, beforeId == null ? page.getTotal() : null));
    }

    private QueryChainWrapper<BlogComments> commentsForBlog(Long blogId) {
        return query()
                .eq("blog_id", blogId)
                .eq("status", 0)
                .orderByDesc("create_time")
                .orderByDesc("id");
    }

    private void enrich(List<BlogComments> comments) {
        if (comments.isEmpty()) {
            return;
        }
        Map<Long, User> users = userService.listByIds(comments.stream()
                        .map(BlogComments::getUserId)
                        .collect(Collectors.toSet()))
                .stream()
                .collect(Collectors.toMap(User::getId, Function.identity()));
        comments.forEach(comment -> {
            User user = users.get(comment.getUserId());
            if (user != null) {
                comment.setName(user.getNickName());
                comment.setIcon(user.getIcon());
            }
        });
    }

    private record CommentCursor(LocalDateTime beforeTime, String beforeId) {}

    private record CommentPage(List<BlogComments> list, CommentCursor next, Long total) {}

    @Override
    @Transactional
    public Result addComment(BlogCommentCreateRequest request) {
        UserDTO currentUser = UserHolder.getUser();
        if (blogService.getById(request.getBlogId()) == null) {
            return Result.fail("笔记不存在");
        }
        BlogComments comment = new BlogComments()
                .setUserId(currentUser.getId())
                .setBlogId(request.getBlogId())
                .setParentId(request.getParentId() == null ? 0L : request.getParentId())
                .setAnswerId(request.getAnswerId() == null ? 0L : request.getAnswerId())
                .setContent(request.getContent().trim())
                .setLiked(0)
                .setStatus(0);
        if (!save(comment)) {
            throw new IllegalStateException("评论保存失败");
        }
        blogService.update().setSql("comments = COALESCE(comments, 0) + 1")
                .eq("id", comment.getBlogId()).update();
        return Result.ok(comment.getId());
    }
}
