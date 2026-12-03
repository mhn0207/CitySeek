ALTER TABLE tb_follow ADD INDEX idx_follow_author_id (follow_user_id, id) USING BTREE;
