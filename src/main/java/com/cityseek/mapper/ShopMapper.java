package com.cityseek.mapper;

import com.cityseek.entity.Shop;
import com.baomidou.mybatisplus.core.mapper.BaseMapper;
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
public interface ShopMapper extends BaseMapper<Shop> {

    // Keep distance in metres, using the same spherical radius as the Redis GEO index.
    @Select("""
            <script>
            SELECT s.*, ST_Distance_Sphere(
                POINT(IF(s.x = -180, 180, s.x), s.y),
                POINT(IF(#{x} = -180, 180, #{x}), #{y}), 6372797.560856) AS distance
            FROM tb_shop s
            WHERE s.type_id = #{typeId} AND s.x BETWEEN -180 AND 180
              AND s.y BETWEEN GREATEST(-85.05112878, #{y} - 0.046) AND LEAST(85.05112878, #{y} + 0.046)
            <choose>
              <when test="candidateIds != null">
                AND s.id IN
                <foreach collection="candidateIds" item="id" open="(" separator="," close=")">#{id}</foreach>
              </when>
              <when test="minLongitude &lt;= -180">
                AND (s.x &gt;= (#{minLongitude} + 360) OR s.x &lt;= #{maxLongitude})
              </when>
              <when test="maxLongitude &gt;= 180">
                AND (s.x &gt;= #{minLongitude} OR s.x &lt;= (#{maxLongitude} - 360))
              </when>
              <otherwise>
                AND s.x BETWEEN #{minLongitude} AND #{maxLongitude}
              </otherwise>
            </choose>
            HAVING distance &lt;= 5000
            ORDER BY CASE WHEN #{sort} = 'score' THEN s.score END DESC,
                     CASE WHEN #{sort} = 'comments' THEN s.comments END DESC,
                     CASE WHEN #{sort} = 'distance' THEN distance END ASC,
                     s.id ASC
            LIMIT #{limit} OFFSET #{offset}
            </script>
            """)
    List<Shop> selectNearbyPage(@Param("typeId") int typeId, @Param("x") double x, @Param("y") double y,
                                @Param("sort") String sort, @Param("limit") int limit, @Param("offset") long offset,
                                @Param("candidateIds") List<Long> candidateIds,
                                @Param("minLongitude") double minLongitude, @Param("maxLongitude") double maxLongitude);
}
