-- v1.14.0: the shared script functions (Groovy second round, D1). A function is a named, reusable Groovy body
-- that SCRIPT-engine APIs call as fn.name(args...): the executor's FnVarModule dispatches by name, in the
-- current thread, with the caller's module instances (same transaction and connection context) and its own
-- declared parameters as the binding — never the caller's request parameters or locals.
-- name is unique and [a-z][A-Za-z0-9_]* (<=64): it cannot collide with a module name or a Groovy keyword; the
-- management side enforces both. parameters is a JSON array [{name,type,required,defaultValue,remark}]. script
-- is the body, compiled under the sandbox (ScriptCompiler) by both the manager and the executor; a body that
-- does not compile is refused at save and marked broken at load (a call names the function). enabled=false
-- keeps the row but takes it out of the registry. Additive only: a jar from before this table never reads it.
CREATE TABLE datapoly_script_function
(
    id          bigserial      not null,
    name        varchar(64)    not null,
    description varchar(255),
    return_type varchar(64),
    parameters  text           not null,
    script      text           not null,
    enabled     boolean        not null default true,
    create_by   varchar(255),
    update_by   varchar(255),
    create_time timestamp(6)   not null default (CURRENT_TIMESTAMP(0))::timestamp(0) without time zone,
    update_time timestamp(6)   not null default (CURRENT_TIMESTAMP(0))::timestamp(0) without time zone,
    primary key (id)
);
CREATE UNIQUE INDEX datapoly_script_function_name_idx ON datapoly_script_function (name);
COMMENT ON TABLE datapoly_script_function IS 'shared script functions, called from scripts as fn.name(args)';
COMMENT ON COLUMN datapoly_script_function.name IS '[a-z][A-Za-z0-9_]*, unique, neither a module name nor a Groovy keyword';
COMMENT ON COLUMN datapoly_script_function.parameters IS 'JSON array [{name,type,required,defaultValue,remark}]';
COMMENT ON COLUMN datapoly_script_function.script IS 'the Groovy body, compiled under the sandbox';
COMMENT ON COLUMN datapoly_script_function.enabled IS 'false keeps the row but takes it out of the registry';

-- the row's update_time follows every update, like every table that carries one
CREATE TRIGGER datapoly_script_function_touch_update_time_trg
    BEFORE UPDATE ON datapoly_script_function
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();
