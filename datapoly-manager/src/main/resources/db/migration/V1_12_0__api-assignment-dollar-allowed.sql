-- v1.12.0: per-interface ${} literal substitution switch (default off). Existing rows are off: a SQL
-- template containing ${} must opt in explicitly before it can be saved or executed; #{} parameterization
-- keeps working unchanged. Additive only — a jar from before this column still inserts and updates.
ALTER TABLE `DATAPOLY_API_ASSIGNMENT`
    ADD COLUMN `dollar_allowed` tinyint(1) NOT NULL DEFAULT 0 COMMENT '是否允许${}替换(默认禁止)' AFTER `alarm`;
