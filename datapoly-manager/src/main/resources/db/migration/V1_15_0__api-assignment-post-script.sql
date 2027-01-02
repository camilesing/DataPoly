-- v1.15.0: the post script of an API (SQL / GraphQL engines): a Groovy body that runs after the engine answered
-- and before the response cache is written, with the engine's result bound as `result`; a non-null answer replaces
-- the result, null keeps it. Ignored by the SCRIPT engine (its script already answers). Nullable; an update
-- replaces the whole row and writes null back. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE `DATAPOLY_API_ASSIGNMENT`
    ADD COLUMN `post_script` text NULL COMMENT '后置脚本(SQL/GRAPHQL引擎;结果变换;SCRIPT引擎忽略)' AFTER `script_timeout_seconds`;
