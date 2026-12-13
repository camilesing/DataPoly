-- v1.11.0: update_time on PostgreSQL. The MySQL schema declares it ON UPDATE CURRENT_TIMESTAMP, the
-- PostgreSQL schema only carried a DEFAULT, and the entities never write the column
-- (updateStrategy = NEVER) — so on PostgreSQL "更新时间" was forever the creation time in every list.
-- One trigger function, attached to every table that has an update path, reproduces the MySQL rules:
--   * the column is refreshed only when the row really changed (some other column differs from its
--     stored value); an UPDATE that writes the same values leaves it alone, like MySQL does;
--   * an UPDATE that assigns update_time itself keeps that value (the only such path is the client
--     token write, AppClientDao#updateTokenByAppKey, whose timestamp the ONLY_ONCE issuance reads).
-- The row is compared as jsonb minus update_time, so it does not need the column list of each table
-- and keeps working when a later migration adds a column.
-- datapoly_data_task_param_enum also has an update_time column but no UPDATE path at all (values are
-- replaced by delete + insert), so it gets no trigger.
CREATE OR REPLACE FUNCTION datapoly_touch_update_time() RETURNS trigger
LANGUAGE plpgsql AS $$
BEGIN
    IF NEW.update_time IS DISTINCT FROM OLD.update_time THEN
        RETURN NEW;
    END IF;
    IF (to_jsonb(NEW) - 'update_time') IS DISTINCT FROM (to_jsonb(OLD) - 'update_time') THEN
        -- clock_timestamp(): the real time of the statement, not the transaction start, so several
        -- updates inside one transaction each carry their own moment; ::timestamp(0) matches the
        -- second precision of the column default
        NEW.update_time := clock_timestamp()::timestamp(0);
    END IF;
    RETURN NEW;
END;
$$;

CREATE TRIGGER datapoly_system_user_touch_update_time_trg
    BEFORE UPDATE ON datapoly_system_user
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_datasource_touch_update_time_trg
    BEFORE UPDATE ON datapoly_datasource
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_api_group_touch_update_time_trg
    BEFORE UPDATE ON datapoly_api_group
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_api_module_touch_update_time_trg
    BEFORE UPDATE ON datapoly_api_module
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_firewall_rules_touch_update_time_trg
    BEFORE UPDATE ON datapoly_firewall_rules
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_unify_alarm_touch_update_time_trg
    BEFORE UPDATE ON datapoly_unify_alarm
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_app_client_touch_update_time_trg
    BEFORE UPDATE ON datapoly_app_client
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_mcp_client_touch_update_time_trg
    BEFORE UPDATE ON datapoly_mcp_client
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_mcp_tool_touch_update_time_trg
    BEFORE UPDATE ON datapoly_mcp_tool
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_api_assignment_touch_update_time_trg
    BEFORE UPDATE ON datapoly_api_assignment
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_api_online_touch_update_time_trg
    BEFORE UPDATE ON datapoly_api_online
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_data_task_def_touch_update_time_trg
    BEFORE UPDATE ON datapoly_data_task_def
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();

CREATE TRIGGER datapoly_data_task_job_touch_update_time_trg
    BEFORE UPDATE ON datapoly_data_task_job
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();
