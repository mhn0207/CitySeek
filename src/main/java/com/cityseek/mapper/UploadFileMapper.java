package com.cityseek.mapper;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.cityseek.entity.UploadFile;
import org.apache.ibatis.annotations.Select;
import org.apache.ibatis.annotations.Update;

import java.util.List;

public interface UploadFileMapper extends BaseMapper<UploadFile> {
    @Select("SELECT EXISTS (SELECT 1 FROM tb_upload_file WHERE path = #{path} AND status = " + UploadFile.DELETED + ")")
    boolean isDeleted(String path);

    @Select("""
            SELECT id, path FROM tb_upload_file
            WHERE cleanup_after <= CURRENT_TIMESTAMP(3)
            ORDER BY cleanup_after, id LIMIT 100
            """)
    List<UploadFile> findDueDeletions();

    @Update("UPDATE tb_upload_file SET cleanup_after = NULL WHERE id = #{id} AND cleanup_after IS NOT NULL")
    void finishDeletion(long id);

    @Update("""
            UPDATE tb_upload_file SET cleanup_after = CURRENT_TIMESTAMP(3) + INTERVAL 30 SECOND
            WHERE id = #{id} AND cleanup_after IS NOT NULL
            """)
    void postponeDeletion(long id);
}
