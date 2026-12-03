-- Run with the mysql client in a disposable, empty MySQL 8 database.
-- This probe creates its own table and procedure and never reads application data.
CREATE TABLE follower_page_probe (
    id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY,
    user_id BIGINT UNSIGNED NOT NULL,
    follow_user_id BIGINT UNSIGNED NOT NULL,
    create_time TIMESTAMP NOT NULL DEFAULT CURRENT_TIMESTAMP,
    UNIQUE KEY uk_follow_user (user_id, follow_user_id)
) ENGINE=InnoDB ROW_FORMAT=COMPACT;

INSERT INTO follower_page_probe (id, user_id, follow_user_id)
WITH digits(d) AS (
    SELECT 0 UNION ALL SELECT 1 UNION ALL SELECT 2 UNION ALL SELECT 3 UNION ALL SELECT 4
    UNION ALL SELECT 5 UNION ALL SELECT 6 UNION ALL SELECT 7 UNION ALL SELECT 8 UNION ALL SELECT 9
), sequence_numbers AS (
    SELECT 1 + a.d + 10*b.d + 100*c.d + 1000*d.d + 10000*e.d + 100000*f.d AS n
    FROM digits a CROSS JOIN digits b CROSS JOIN digits c
    CROSS JOIN digits d CROSS JOIN digits e CROSS JOIN digits f WHERE f.d < 2
)
SELECT n, 1000000 + FLOOR((n-1)/4),
       CASE WHEN MOD(n, 5) = 0 THEN 1
            WHEN MOD(n, 9973) = 0 THEN 9001
            ELSE 2 + MOD(n, 499) END
FROM sequence_numbers ORDER BY n;

SELECT VERSION() AS mysql_version, COUNT(*) AS relationships, COUNT(DISTINCT user_id) AS followers,
       COUNT(DISTINCT follow_user_id) AS authors FROM follower_page_probe;
SELECT follow_user_id, COUNT(*) AS followers FROM follower_page_probe
WHERE follow_user_id IN (1, 2, 9001) GROUP BY follow_user_id;
SET @second_cursor = (SELECT id FROM follower_page_probe WHERE follow_user_id = 2 ORDER BY id LIMIT 199, 1);
SET @rare_cursor = (SELECT MAX(id) FROM follower_page_probe WHERE follow_user_id = 9001);

DELIMITER //
CREATE PROCEDURE inspect_follower_page(IN author_id BIGINT UNSIGNED, IN cursor_id BIGINT)
BEGIN
    SELECT author_id AS author, cursor_id AS cursor_after;
    EXPLAIN ANALYZE SELECT id, user_id, follow_user_id, create_time FROM follower_page_probe
    WHERE follow_user_id = author_id AND id > cursor_id ORDER BY id LIMIT 200;
END //
DELIMITER ;

ANALYZE TABLE follower_page_probe;
SELECT 'original' AS schema_variant;
CALL inspect_follower_page(1, 0);
CALL inspect_follower_page(1, 1000);
CALL inspect_follower_page(2, 0);
CALL inspect_follower_page(2, @second_cursor);
CALL inspect_follower_page(9001, 0);
CALL inspect_follower_page(9001, @rare_cursor);

ALTER TABLE follower_page_probe ADD INDEX idx_follow_author_id (follow_user_id, id);
ANALYZE TABLE follower_page_probe;
SELECT 'candidate' AS schema_variant;
CALL inspect_follower_page(1, 0);
CALL inspect_follower_page(1, 1000);
CALL inspect_follower_page(2, 0);
CALL inspect_follower_page(2, @second_cursor);
CALL inspect_follower_page(9001, 0);
CALL inspect_follower_page(9001, @rare_cursor);
