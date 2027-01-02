-- v1.15.0: the post script of an API (SQL / GraphQL engines): a Groovy body that runs after the engine answered
-- and before the response cache is written, with the engine's result bound as result; a non-null answer replaces
-- the result, null keeps it. Ignored by the SCRIPT engine (its script already answers). Nullable; an update
-- replaces the whole row and writes null back. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE datapoly_api_assignment ADD COLUMN post_script text NULL;
COMMENT ON COLUMN datapoly_api_assignment.post_script IS 'post script (SQL/GRAPHQL engines): transforms the result; SCRIPT ignores it';
