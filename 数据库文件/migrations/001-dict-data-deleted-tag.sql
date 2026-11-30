-- =============================================================================
-- xinkuangjia migration 001: system_dict_data.deleted_tag + uk_dict_type_value
-- Target: MySQL 8.0 (8.0.13 or later; uses information_schema.STATISTICS
--         EXPRESSION / IS_VISIBLE).
--
-- PREREQUISITES (operator MUST ensure before running):
--   * ALL WRITERS TO `system_dict_data` ARE PAUSED (application instances,
--     admin UI, jobs, ad-hoc sessions) for the whole run. The preflight checks
--     and the DDL are not race-safe against concurrent writes.
--   * A verified backup of `system_dict_data` exists.
--   * The target schema is the session default database.
--
-- HOW TO RUN (client MUST stop at the first error):
--   mysql --default-character-set=utf8mb4 --database=<schema> < 001-dict-data-deleted-tag.sql
--   Batch mode via stdin aborts on the first error by default. Do NOT pass
--   --force, and do not use any tool configured to "continue on error".
--
-- WHAT IT DOES:
--   1. Preflight (no mutation): verifies table / column / index shape, rejects
--      unexpected deleted_tag values, and reports duplicate ACTIVE
--      (dict_type, value) pairs compared with the existing column collation.
--      Any finding => result set printed for operator review + SIGNAL error.
--      Conflicting rows are never modified or removed by this script.
--   2. Adds `deleted_tag` BIGINT NOT NULL DEFAULT 0 if missing.
--   3. Backfills existing tombstones (deleted = 1, deleted_tag = 0) with their
--      own id, explicitly preserving `update_time`.
--   4. Adds UNIQUE INDEX `uk_dict_type_value` (dict_type, value, deleted_tag)
--      if absent, then verifies the final column and index shape.
--
-- RE-RUN / PARTIAL FAILURE:
--   Every step is idempotent and each DDL statement is atomic in MySQL 8.0.
--   Re-running after a stopped run (including one that left the helper
--   procedure behind) is safe. A schema already in the final shape (e.g. a
--   fresh install from basic_framework.sql) passes all checks and is left
--   structurally unchanged.
-- =============================================================================

SET NAMES utf8mb4;
SET SESSION autocommit = 1;
SET SESSION sql_safe_updates = 0;

DROP PROCEDURE IF EXISTS `xkj_mig001_dict_data_deleted_tag`;

DELIMITER $$

CREATE PROCEDURE `xkj_mig001_dict_data_deleted_tag`()
    MODIFIES SQL DATA
    SQL SECURITY INVOKER
BEGIN
    DECLARE v_n       BIGINT DEFAULT 0;
    DECLARE v_has_col BIGINT DEFAULT 0;
    DECLARE v_has_idx BIGINT DEFAULT 0;

    -- -------------------------------------------------------------------------
    -- 0. Context
    -- -------------------------------------------------------------------------
    IF DATABASE() IS NULL THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: no default database selected';
    END IF;

    SELECT COUNT(*) INTO v_n
      FROM information_schema.TABLES
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND TABLE_TYPE   = 'BASE TABLE'
       AND ENGINE       = 'InnoDB';
    IF v_n <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: InnoDB base table system_dict_data not found';
    END IF;

    -- -------------------------------------------------------------------------
    -- 1. Base column shape (pre-existing columns this migration relies on)
    -- -------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_n
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND (
             (COLUMN_NAME = 'id'
              AND COLUMN_TYPE IN ('bigint', 'bigint(20)')
              AND IS_NULLABLE = 'NO' AND COLUMN_KEY = 'PRI')
          OR (COLUMN_NAME IN ('dict_type', 'value')
              AND DATA_TYPE = 'varchar' AND CHARACTER_MAXIMUM_LENGTH = 100
              AND CHARACTER_SET_NAME = 'utf8mb4' AND IS_NULLABLE = 'NO')
          OR (COLUMN_NAME = 'deleted'
              AND COLUMN_TYPE = 'bit(1)' AND IS_NULLABLE = 'NO')
          OR (COLUMN_NAME = 'update_time'
              AND DATA_TYPE = 'datetime' AND IS_NULLABLE = 'NO')
           );
    IF v_n <> 5 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: unexpected shape of id/dict_type/value/deleted/update_time';
    END IF;

    -- -------------------------------------------------------------------------
    -- 2. deleted_tag column: absent, or present with the exact expected shape
    -- -------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_has_col
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND COLUMN_NAME  = 'deleted_tag';

    IF v_has_col > 0 THEN
        SELECT COUNT(*) INTO v_n
          FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME   = 'system_dict_data'
           AND COLUMN_NAME  = 'deleted_tag'
           AND COLUMN_TYPE IN ('bigint', 'bigint(20)')
           AND IS_NULLABLE  = 'NO'
           AND COLUMN_DEFAULT = '0'
           AND EXTRA = ''
           AND GENERATION_EXPRESSION = '';
        IF v_n <> 1 THEN
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'mig001: existing deleted_tag column has unexpected shape';
        END IF;
    END IF;

    -- -------------------------------------------------------------------------
    -- 3. uk_dict_type_value: absent, or present with the exact expected shape
    -- -------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_has_idx
      FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND INDEX_NAME   = 'uk_dict_type_value';

    IF v_has_idx > 0 THEN
        IF v_has_col = 0 THEN
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'mig001: uk_dict_type_value exists without deleted_tag column';
        END IF;
        SELECT COUNT(*) INTO v_n
          FROM information_schema.STATISTICS
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME   = 'system_dict_data'
           AND INDEX_NAME   = 'uk_dict_type_value'
           AND NON_UNIQUE   = 0
           AND INDEX_TYPE   = 'BTREE'
           AND SUB_PART IS NULL
           AND EXPRESSION IS NULL
           AND IS_VISIBLE   = 'YES'
           AND COLLATION    = 'A'
           AND (SEQ_IN_INDEX, COLUMN_NAME) IN ((1, 'dict_type'), (2, 'value'), (3, 'deleted_tag'));
        IF v_has_idx <> 3 OR v_n <> 3 THEN
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'mig001: existing uk_dict_type_value has unexpected shape';
        END IF;
    END IF;

    -- -------------------------------------------------------------------------
    -- 4. Row-state preflight (read-only)
    -- -------------------------------------------------------------------------
    -- 4a. Tombstones must have a positive id (deleted_tag = id must be non-zero).
    SELECT COUNT(*) INTO v_n
      FROM `system_dict_data`
     WHERE `deleted` = b'1' AND `id` <= 0;
    IF v_n > 0 THEN
        SELECT 'mig001: tombstone with non-positive id (operator review)' AS `finding`,
               `id`, `dict_type`, `value`, `deleted` + 0 AS `deleted`
          FROM `system_dict_data`
         WHERE `deleted` = b'1' AND `id` <= 0
         ORDER BY `id`;
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: tombstone rows with id <= 0 found; see result set';
    END IF;

    -- 4b. If deleted_tag already exists: active rows must be 0, tombstones 0 or id.
    IF v_has_col > 0 THEN
        SELECT COUNT(*) INTO v_n
          FROM `system_dict_data`
         WHERE NOT (   (`deleted` = b'0' AND `deleted_tag` = 0)
                    OR (`deleted` = b'1' AND `deleted_tag` IN (0, `id`)));
        IF v_n > 0 THEN
            SELECT 'mig001: unexpected deleted_tag (operator review)' AS `finding`,
                   `id`, `dict_type`, `value`, `deleted` + 0 AS `deleted`, `deleted_tag`
              FROM `system_dict_data`
             WHERE NOT (   (`deleted` = b'0' AND `deleted_tag` = 0)
                        OR (`deleted` = b'1' AND `deleted_tag` IN (0, `id`)))
             ORDER BY `id`;
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'mig001: unexpected deleted_tag values found; see result set';
        END IF;
    END IF;

    -- 4c. Duplicate ACTIVE (dict_type, value). Plain column-to-column equality,
    --     no COLLATE clause, so the existing column collation (the same one the
    --     unique index will enforce, incl. PAD SPACE / case rules) decides.
    SELECT COUNT(*) INTO v_n
      FROM `system_dict_data` a
     WHERE a.`deleted` = b'0'
       AND EXISTS (SELECT 1
                     FROM `system_dict_data` b
                    WHERE b.`deleted`   = b'0'
                      AND b.`id`       <> a.`id`
                      AND b.`dict_type` = a.`dict_type`
                      AND b.`value`     = a.`value`);
    IF v_n > 0 THEN
        SELECT 'mig001: duplicate active dict_type/value (operator review)' AS `finding`,
               a.`id`, a.`dict_type`, a.`value`, a.`label`, a.`status`,
               a.`create_time`, a.`update_time`
          FROM `system_dict_data` a
         WHERE a.`deleted` = b'0'
           AND EXISTS (SELECT 1
                         FROM `system_dict_data` b
                        WHERE b.`deleted`   = b'0'
                          AND b.`id`       <> a.`id`
                          AND b.`dict_type` = a.`dict_type`
                          AND b.`value`     = a.`value`)
         ORDER BY a.`dict_type`, a.`value`, a.`id`;
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: duplicate active dict_type/value rows; no changes made';
    END IF;

    -- -------------------------------------------------------------------------
    -- 5. Add column if missing (first mutation; all preflight checks passed)
    -- -------------------------------------------------------------------------
    IF v_has_col = 0 THEN
        ALTER TABLE `system_dict_data`
            ADD COLUMN `deleted_tag` BIGINT NOT NULL DEFAULT 0
                COMMENT '逻辑删除唯一性标识' AFTER `deleted`;

        SELECT COUNT(*) INTO v_n
          FROM information_schema.COLUMNS
         WHERE TABLE_SCHEMA = DATABASE()
           AND TABLE_NAME   = 'system_dict_data'
           AND COLUMN_NAME  = 'deleted_tag'
           AND COLUMN_TYPE IN ('bigint', 'bigint(20)')
           AND IS_NULLABLE  = 'NO'
           AND COLUMN_DEFAULT = '0'
           AND EXTRA = ''
           AND GENERATION_EXPRESSION = '';
        IF v_n <> 1 THEN
            SIGNAL SQLSTATE '45000'
                SET MESSAGE_TEXT = 'mig001: deleted_tag column shape wrong after ADD COLUMN';
        END IF;
    END IF;

    -- -------------------------------------------------------------------------
    -- 6. Backfill tombstones with their own id; update_time explicitly kept
    --    (assigning the column to itself suppresses ON UPDATE CURRENT_TIMESTAMP).
    -- -------------------------------------------------------------------------
    UPDATE `system_dict_data`
       SET `deleted_tag` = `id`,
           `update_time` = `update_time`
     WHERE `deleted` = b'1'
       AND `deleted_tag` = 0
       AND `id` > 0;
    COMMIT;

    SELECT COUNT(*) INTO v_n
      FROM `system_dict_data`
     WHERE NOT (   (`deleted` = b'0' AND `deleted_tag` = 0)
                OR (`deleted` = b'1' AND `deleted_tag` = `id` AND `id` > 0));
    IF v_n > 0 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: deleted_tag state invalid after backfill';
    END IF;

    -- -------------------------------------------------------------------------
    -- 7. Add unique index if absent
    -- -------------------------------------------------------------------------
    IF v_has_idx = 0 THEN
        ALTER TABLE `system_dict_data`
            ADD UNIQUE INDEX `uk_dict_type_value` (`dict_type`, `value`, `deleted_tag`) USING BTREE;
    END IF;

    -- -------------------------------------------------------------------------
    -- 8. Final shape verification
    -- -------------------------------------------------------------------------
    SELECT COUNT(*) INTO v_n
      FROM information_schema.COLUMNS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND COLUMN_NAME  = 'deleted_tag'
       AND COLUMN_TYPE IN ('bigint', 'bigint(20)')
       AND IS_NULLABLE  = 'NO'
       AND COLUMN_DEFAULT = '0'
       AND EXTRA = ''
       AND GENERATION_EXPRESSION = '';
    IF v_n <> 1 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: final check failed: deleted_tag column shape';
    END IF;

    SELECT COUNT(*) INTO v_has_idx
      FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND INDEX_NAME   = 'uk_dict_type_value';
    SELECT COUNT(*) INTO v_n
      FROM information_schema.STATISTICS
     WHERE TABLE_SCHEMA = DATABASE()
       AND TABLE_NAME   = 'system_dict_data'
       AND INDEX_NAME   = 'uk_dict_type_value'
       AND NON_UNIQUE   = 0
       AND INDEX_TYPE   = 'BTREE'
       AND SUB_PART IS NULL
       AND EXPRESSION IS NULL
       AND IS_VISIBLE   = 'YES'
       AND COLLATION    = 'A'
       AND (SEQ_IN_INDEX, COLUMN_NAME) IN ((1, 'dict_type'), (2, 'value'), (3, 'deleted_tag'));
    IF v_has_idx <> 3 OR v_n <> 3 THEN
        SIGNAL SQLSTATE '45000'
            SET MESSAGE_TEXT = 'mig001: final check failed: uk_dict_type_value shape';
    END IF;

    SELECT 'mig001: system_dict_data deleted_tag migration OK' AS `result`;
END$$

DELIMITER ;

CALL `xkj_mig001_dict_data_deleted_tag`();

DROP PROCEDURE IF EXISTS `xkj_mig001_dict_data_deleted_tag`;
