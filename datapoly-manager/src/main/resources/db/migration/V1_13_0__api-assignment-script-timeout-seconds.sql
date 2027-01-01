-- v1.13.0: per-API script timeout in seconds, NULL meaning the global datapoly.executor.script.timeout-seconds.
-- SCRIPT engine only; the other engines ignore it. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE `DATAPOLY_API_ASSIGNMENT`
    ADD COLUMN `script_timeout_seconds` int NULL COMMENT '脚本超时秒数(NULL=全局配置)' AFTER `dollar_allowed`;
