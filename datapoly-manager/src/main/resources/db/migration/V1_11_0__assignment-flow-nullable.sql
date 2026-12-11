-- v1.11.0: the PostgreSQL side of this version drops NOT NULL from DATAPOLY_API_ASSIGNMENT.flow_grade and
-- flow_count; the MySQL baseline already has both nullable, so there is nothing to do for them here. This
-- changeset aligns another assignment column with the PostgreSQL baseline instead.
-- response_format is tinytext (255 bytes) while PostgreSQL has text: the default eight format entries
-- serialize to about 218 bytes, so a slightly longer custom format failed with
-- "Data too long for column 'response_format'".
ALTER TABLE `DATAPOLY_API_ASSIGNMENT` MODIFY COLUMN `response_format` text COMMENT '响应格式配置';
