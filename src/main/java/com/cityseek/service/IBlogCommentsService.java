package com.cityseek.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.cityseek.dto.Result;
import com.cityseek.dto.request.BlogCommentCreateRequest;
import com.cityseek.entity.BlogComments;

import java.time.LocalDateTime;

public interface IBlogCommentsService extends IService<BlogComments> {

    Result queryByBlogId(Long blogId, Integer current);

    Result scrollByBlogId(Long blogId, LocalDateTime beforeTime, Long beforeId);

    Result addComment(BlogCommentCreateRequest request);
}
