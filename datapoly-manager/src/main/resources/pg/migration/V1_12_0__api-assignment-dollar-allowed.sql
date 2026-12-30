-- v1.12.0: per-interface ${} literal substitution switch (default off). Existing rows are off: a SQL
-- template containing ${} must opt in explicitly before it can be saved or executed; #{} parameterization
-- keeps working unchanged. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE datapoly_api_assignment ADD COLUMN dollar_allowed boolean NOT NULL DEFAULT FALSE;
COMMENT ON COLUMN datapoly_api_assignment.dollar_allowed IS 'whether ${} literal substitution is allowed (default false)';
