-- export parameter enums (v1.10.0): a definition may mark top-level parameters as enum-typed
-- (the flag lives inside the existing params JSON), carry the refresh configuration, and keep
-- the latest candidate values for the run dialog. Values are replaced as a unit per
-- (def_id, param_name) on every successful refresh, so no unique index is needed.
ALTER TABLE datapoly_data_task_def ADD COLUMN enum_config text;
COMMENT ON COLUMN datapoly_data_task_def.enum_config
    IS 'enum refresh configuration JSON (distinct_sql_<param>, refresh_cron)';

CREATE TABLE datapoly_data_task_param_enum
(
    id          bigserial    not null,
    def_id      bigint       not null,
    param_name  varchar(255) not null,
    enum_value  text         not null,
    update_time timestamp(6) not null default (CURRENT_TIMESTAMP(0))::timestamp(0) without time zone,
    primary key (id)
);
CREATE INDEX datapoly_data_task_param_enum_def_param_idx
    ON datapoly_data_task_param_enum (def_id, param_name);