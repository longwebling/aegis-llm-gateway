-- MySQL 8.0+。升级已有实例时，先选中网关所在的数据库，再执行本脚本。
-- 例如 mysql -u ... -p aegis_gateway < deploy/sql/upgrade-call-log.sql
-- 可以重复执行。历史日志保留 NULL，由回放服务兼容旧数据。
SELECT CONCAT_WS(', ',
    IF(COUNT(IF(column_name = 'actual_channel_name', 1, NULL)) = 0,
       'ADD COLUMN actual_channel_name VARCHAR(255) NULL COMMENT ''调用时的通道名，含仅在 YAML 中定义的通道''', NULL),
    IF(COUNT(IF(column_name = 'event_stage', 1, NULL)) = 0,
       'ADD COLUMN event_stage VARCHAR(32) NULL COMMENT ''调用结束时的网关阶段''', NULL),
    IF(COUNT(IF(column_name = 'error_code', 1, NULL)) = 0,
       'ADD COLUMN error_code VARCHAR(128) NULL COMMENT ''原始网关错误码''', NULL)
) INTO @new_columns
FROM information_schema.columns
WHERE table_schema = DATABASE() AND table_name = 'llm_call_log';

SET @ddl = IF(@new_columns = '', 'SELECT 1', CONCAT('ALTER TABLE llm_call_log ', @new_columns));
PREPARE upgrade_call_log FROM @ddl;
EXECUTE upgrade_call_log;
DEALLOCATE PREPARE upgrade_call_log;
