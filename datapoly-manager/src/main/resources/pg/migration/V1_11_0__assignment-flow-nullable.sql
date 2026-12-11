-- v1.11.0: DATAPOLY_API_ASSIGNMENT.flow_grade and flow_count were created NOT NULL without a default, while
-- the MySQL baseline has both nullable. The entity carries them as nullable Integers and MyBatis-Plus leaves
-- null columns out of the INSERT, so creating an interface without flow-control thresholds failed on PostgreSQL
-- with a NOT NULL violation (a 500 from the page, /create, the import and the MCP admin tools alike).
-- Align both columns with MySQL.
ALTER TABLE datapoly_api_assignment ALTER COLUMN flow_grade DROP NOT NULL;
ALTER TABLE datapoly_api_assignment ALTER COLUMN flow_count DROP NOT NULL;
