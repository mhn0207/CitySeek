CREATE TABLE tb_shop_cache_invalidation (
    shop_id BIGINT UNSIGNED NOT NULL PRIMARY KEY,
    change_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL
) ENGINE=InnoDB;
