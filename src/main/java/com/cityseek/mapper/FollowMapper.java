package com.cityseek.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityseek.dto.UserDTO;
import com.cityseek.entity.Follow;
import org.apache.ibatis.annotations.Insert;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.List;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @since 2021-12-22
 */
public interface FollowMapper extends BaseMapper<Follow> {

    @Insert("""
            INSERT INTO tb_follow (user_id, follow_user_id) VALUES (#{userId}, #{authorId})
            ON DUPLICATE KEY UPDATE id = id
            """)
    void ensureFollowing(@Param("userId") long userId, @Param("authorId") long authorId);

    @Select("""
            SELECT u.id, u.nick_name AS nickName, u.icon, u.role
            FROM tb_follow mine
            JOIN tb_follow theirs ON theirs.follow_user_id = mine.follow_user_id
            JOIN tb_user u ON u.id = mine.follow_user_id
            WHERE mine.user_id = #{userId} AND theirs.user_id = #{otherId}
            ORDER BY u.id
            """)
    List<UserDTO> findCommonFollows(@Param("userId") long userId, @Param("otherId") long otherId);
}
