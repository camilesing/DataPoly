-- v1.16.0: script templates (Groovy third round, D1). A template is a whole API recipe — the engine, the SQL /
-- SDL / Groovy body, the declared parameters and (SQL / GraphQL) the post script — that the interface page starts
-- an API from, or the script editor fills in. builtin rows come from the manager's script-templates.json and are
-- refreshed at every start (not editable, not deletable: copy one to make it yours); user rows are the matrix's
-- (SCRIPT_FUNCTION R/C/U/D). Additive only: a jar from before this table never reads it.
CREATE TABLE datapoly_script_template
(
    id          bigserial      not null,
    name        varchar(64)    not null,
    description varchar(512),
    engine      varchar(16)    not null,
    script      text           not null,
    params      text,
    post_script text,
    builtin     boolean        not null default false,
    enabled     boolean        not null default true,
    create_by   varchar(255),
    update_by   varchar(255),
    create_time timestamp(6)   not null default (CURRENT_TIMESTAMP(0))::timestamp(0) without time zone,
    update_time timestamp(6)   not null default (CURRENT_TIMESTAMP(0))::timestamp(0) without time zone,
    primary key (id)
);
CREATE UNIQUE INDEX datapoly_script_template_name_idx ON datapoly_script_template (name);
COMMENT ON TABLE datapoly_script_template IS 'script templates: whole API recipes the interface page starts from';
COMMENT ON COLUMN datapoly_script_template.builtin IS 'true: from script-templates.json, refreshed at start, not editable or deletable';
COMMENT ON COLUMN datapoly_script_template.params IS 'JSON array of ItemParam: [{name,type,location,isArray,required,defaultValue,remark,validationRegex,validationExpr}]';

-- the row's update_time follows every update, like every table that carries one
CREATE TRIGGER datapoly_script_template_touch_update_time_trg
    BEFORE UPDATE ON datapoly_script_template
    FOR EACH ROW EXECUTE PROCEDURE datapoly_touch_update_time();
