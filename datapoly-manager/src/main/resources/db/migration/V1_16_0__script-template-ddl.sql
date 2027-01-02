-- v1.16.0: script templates (Groovy third round, D1). A template is a whole API recipe — the engine, the SQL /
-- SDL / Groovy body, the declared parameters and (SQL / GraphQL) the post script — that the interface page starts
-- an API from, or the script editor fills in. builtin=1 rows come from the manager's script-templates.json and are
-- refreshed at every start (not editable, not deletable: copy one to make it yours); user rows are the matrix's
-- (SCRIPT_FUNCTION R/C/U/D). Additive only: a jar from before this table never reads it.
CREATE TABLE `DATAPOLY_SCRIPT_TEMPLATE`
(
    `id`          bigint(20) unsigned not null auto_increment comment '主键',
    `name`        varchar(64)         not null comment '模板名,唯一',
    `description` varchar(512)                 comment '说明',
    `engine`      varchar(16)         not null comment '引擎: SQL, SCRIPT, GRAPHQL',
    `script`      text                not null comment '主体: SQL / SDL / Groovy 体',
    `params`      text                          comment '入参声明 JSON:[{name,type,location,isArray,required,defaultValue,remark,validationRegex,validationExpr}]',
    `post_script` text                          comment '后置脚本(SQL / GRAPHQL)',
    `builtin`     tinyint(1)          not null default 0 comment '内置(来自 script-templates.json,不可改不可删)',
    `enabled`     tinyint(1)          not null default 1 comment '是否启用(启用的才进「从模板开始」)',
    `create_by`   varchar(255)                 comment '创建人',
    `update_by`   varchar(255)                 comment '修改人',
    `create_time` timestamp           not null default current_timestamp comment '创建时间',
    `update_time` timestamp           not null default current_timestamp on update current_timestamp comment '修改时间',
    primary key (`id`),
    unique key `uk_name` (`name`)
) engine=InnoDB default charset=utf8 comment='脚本模板表';
