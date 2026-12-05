package com.cityseek.controller;

import com.cityseek.dto.Result;
import com.cityseek.dto.request.BlogCommentCreateRequest;
import com.cityseek.service.IBlogCommentsService;
import com.cityseek.utils.PublicEndpoint;
import jakarta.validation.Valid;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDateTime;

@RestController
@RequestMapping("/blog-comments")
public class BlogCommentsController {

    private final IBlogCommentsService commentsService;

    public BlogCommentsController(IBlogCommentsService commentsService) {
        this.commentsService = commentsService;
    }

    @GetMapping("/of/blog")
    @PublicEndpoint
    public Result queryByBlogId(
            @RequestParam("blogId") Long blogId,
            @RequestParam(value = "current", defaultValue = "1") Integer current) {
        return commentsService.queryByBlogId(blogId, current);
    }

    @GetMapping("/of/blog/scroll")
    @PublicEndpoint
    public Result scrollByBlogId(
            @RequestParam("blogId") Long blogId,
            @RequestParam(value = "beforeTime", required = false)
            @DateTimeFormat(iso = DateTimeFormat.ISO.DATE_TIME) LocalDateTime beforeTime,
            @RequestParam(value = "beforeId", required = false) Long beforeId) {
        return commentsService.scrollByBlogId(blogId, beforeTime, beforeId);
    }

    @PostMapping
    public Result addComment(@Valid @RequestBody BlogCommentCreateRequest request) {
        return commentsService.addComment(request);
    }
}
