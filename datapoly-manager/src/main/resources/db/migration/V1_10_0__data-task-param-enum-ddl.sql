-- export parameter enums (v1.10.0): a definition may mark top-level parameters as enum-typed
-- (the flag lives inside the existing params JSON), carry the refresh configuration, and keep
-- the latest candidate values for the run dialog. Values are replaced as a unit per
-- (def_id, param_name) on every successful refresh, so no unique index is needed.
ALTER TABLE `DATAPOLY_DATA_TASK_DEF`
    ADD COLUMN `enum_config` longtext COMMENT '参数枚举刷新配置JSON（distinct_sql_<参数名> 与 refresh_cron）' AFTER `sink_config`;

CREATE TABLE `DATAPOLY_DATA_TASK_PARAM_ENUM`
(
    `id`          bigint(20) unsigned not null auto_increment comment '主键',
    `def_id`      bigint(20) unsigned not null                comment '导出配置(任务定义)ID',
    `param_name`  varchar(255)        not null                comment '参数名',
    `enum_value`  text                not null                comment '枚举值',
    `update_time` timestamp           not null default current_timestamp comment '最近刷新时间',
    primary key (`id`),
    key `idx_def_param` (`def_id`, `param_name`)
) engine=InnoDB default charset=utf8 comment='导出参数枚举值表';