package com.cityseek.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.cityseek.dto.Result;
import com.cityseek.entity.Follow;
import com.cityseek.exception.ResourceNotFoundException;
import com.cityseek.mapper.FollowMapper;
import com.cityseek.service.IFollowService;
import com.cityseek.utils.UserHolder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * <p>
 * 服务实现类
 * </p>
 *
 * @since 2021-12-22
 */
@Service
public class FollowServiceImpl extends ServiceImpl<FollowMapper, Follow> implements IFollowService {

    @Override
    @Transactional
    public Result follow(Long followUserId, Boolean isFollow) {
        Long userId = UserHolder.getUser().getId();
        if (followUserId == null || isFollow == null) {
            return Result.fail("请求参数不合法");
        }
        if (userId.equals(followUserId)) {
            return Result.fail("不能关注自己");
        }
        if (isFollow) {
            // A no-op duplicate can also report zero affected rows, depending on the JDBC settings.
            if (baseMapper.ensureFollowing(userId, followUserId) == 0 && !baseMapper.isFollowing(userId, followUserId)) {
                throw new ResourceNotFoundException("用户不存在");
            }
        } else {
            remove(new QueryWrapper<Follow>()
                    .eq("user_id", userId).eq("follow_user_id", followUserId));
        }
        return Result.ok();
    }

    @Override
    public Result isFollow(Long followUserId) {
        Long userId = UserHolder.getUser().getId();
        return Result.ok(baseMapper.isFollowing(userId, followUserId));
    }

    @Override
    public Result followCommons(Long id) {
        Long userId = UserHolder.getUser().getId();
        return Result.ok(baseMapper.findCommonFollows(userId, id));
    }
}
