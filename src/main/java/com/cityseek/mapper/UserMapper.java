package com.cityseek.mapper;

import com.cityseek.entity.User;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

/**
 * <p>
 *  Mapper 接口
 * </p>
 *
 * @since 2021-12-22
 */
public interface UserMapper extends BaseMapper<User> {
    @Select("SELECT role FROM tb_user WHERE id = #{id}")
    String findRoleById(@Param("id") long id);
}
