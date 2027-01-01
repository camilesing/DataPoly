-- v1.13.0: per-API script timeout in seconds, NULL meaning the global datapoly.executor.script.timeout-seconds.
-- SCRIPT engine only; the other engines ignore it. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE datapoly_api_assignment ADD COLUMN script_timeout_seconds integer NULL;
COMMENT ON COLUMN datapoly_api_assignment.script_timeout_seconds IS 'script timeout in seconds, NULL = the global setting';
