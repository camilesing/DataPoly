-- v1.11.0: DATAPOLY_MCP_CLIENT.token is a plain index here and a unique index on PostgreSQL; a token identifies
-- its client on every authenticated MCP request, so two clients sharing one is a defect, not a state to keep.
-- The changelog guards this statement with a precondition: a database that already holds duplicate tokens is
-- left untouched (the changeset is marked as ran, with a message to that effect in the log).
ALTER TABLE `DATAPOLY_MCP_CLIENT` DROP INDEX `idx_token`, ADD UNIQUE KEY `idx_token` (`token`) USING BTREE;
