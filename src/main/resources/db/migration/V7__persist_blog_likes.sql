CREATE TABLE tb_blog_like (
    blog_id BIGINT UNSIGNED NOT NULL,
    user_id BIGINT UNSIGNED NOT NULL,
    liked_at BIGINT NOT NULL,
    PRIMARY KEY (blog_id, user_id),
    KEY idx_blog_like_time (blog_id, liked_at, user_id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4;

-- Import the existing rows from Redis before readiness. New blogs start in MySQL.
ALTER TABLE tb_blog ADD COLUMN likes_imported BOOLEAN NOT NULL DEFAULT FALSE;
ALTER TABLE tb_blog ALTER COLUMN likes_imported SET DEFAULT TRUE;
