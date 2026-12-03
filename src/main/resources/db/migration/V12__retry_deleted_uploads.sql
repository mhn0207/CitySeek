ALTER TABLE tb_upload_file
    ADD COLUMN cleanup_after timestamp(3) NULL DEFAULT NULL AFTER status,
    ADD INDEX idx_upload_cleanup (cleanup_after, id);

-- Older releases marked files deleted before removing them from disk.
-- Rechecking an already absent file completes the same way as a successful delete.
UPDATE tb_upload_file SET cleanup_after = CURRENT_TIMESTAMP(3) WHERE status = 2;
