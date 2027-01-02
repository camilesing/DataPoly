-- v1.14.0: the shared script functions (Groovy 第二轮 D1). A function is a named, reusable Groovy body that
-- SCRIPT-engine APIs call as fn.name(args...): the executor's FnVarModule dispatches by name, in the current
-- thread, with the caller's module instances (same transaction and connection context) and its own declared
-- parameters as the binding — never the caller's request parameters or locals.
-- name is unique and [a-z][A-Za-z0-9_]* (<=64): it cannot collide with a module name or a Groovy keyword;
-- the management side enforces both. parameters is a JSON array [{name,type,required,defaultValue,remark}].
-- script is the body, compiled under the sandbox (ScriptCompiler) by both the manager and the executor; a
-- body that does not compile is refused at save and marked broken at load (a call names the function).
-- enabled=0 keeps the row but takes it out of the registry (fn.name then is a missing function).
-- Additive only: a jar from before this table never reads it.
CREATE TABLE `DATAPOLY_SCRIPT_FUNCTION`
(
    `id`          bigint(20) unsigned not null auto_increment comment '主键',
    `name`        varchar(64)         not null comment '函数名,[a-z][A-Za-z0-9_]*,唯一,不与模块名/Groovy关键字同名',
    `description` varchar(255)                 comment '说明',
    `return_type` varchar(64)                 comment '返回类型(文档用字符串)',
    `parameters`  text                not null comment '参数声明JSON:[{name,type,required,defaultValue,remark}]',
    `script`      text                not null comment 'Groovy函数体(沙箱编译)',
    `enabled`     tinyint(1)          not null default 1 comment '是否启用',
    `create_by`   varchar(255)                 comment '创建人',
    `update_by`   varchar(255)                 comment '修改人',
    `create_time` timestamp           not null default current_timestamp comment '创建时间',
    `update_time` timestamp           not null default current_timestamp on update current_timestamp comment '修改时间',
    primary key (`id`),
    unique key `uk_name` (`name`)
) engine=InnoDB default charset=utf8 comment='共享脚本函数表';
