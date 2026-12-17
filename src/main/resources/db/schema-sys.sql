-- ===========================================================================
-- NoCode Framework - core metadata schema (PostgreSQL 18)
--
-- Executed by SysSchemaInitializer on every startup. Every statement is
-- idempotent, so existing metadata and data are preserved across restarts.
--
-- Tables:
--   _sys_modules             registered modules (a module maps to one physical table)
--   _sys_fields              typed field definitions belonging to a module
--   _sys_relations           relationships between modules and their key fields
--   _sys_workflows           workflow definitions for a module (approval state machine + automation)
--   _sys_audit_logs          immutable append-only trail of record changes and workflow transitions
--   _sys_users               workspace user accounts (BCrypt password hashes)
--   _sys_roles               named roles (role_code)
--   _sys_user_roles          user-to-role assignments
--   _sys_module_permissions  per-role CRUD grants for each module
-- ============================================================================

SET client_min_messages TO warning;

-- ---------------------------------------------------------------------------
-- Shared updated_at trigger
-- ---------------------------------------------------------------------------
-- The body is single-quoted (not dollar-quoted) so Spring's ScriptUtils parser
-- keeps the complete function together as one statement.
CREATE OR REPLACE FUNCTION _sys_set_updated_at()
RETURNS trigger
LANGUAGE plpgsql
AS '
BEGIN
    NEW.updated_at := clock_timestamp();
    RETURN NEW;
END;
';

-- ---------------------------------------------------------------------------
-- _sys_modules
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_modules (
    id                  uuid         PRIMARY KEY DEFAULT uuidv7(),
    module_key          varchar(63)  NOT NULL,
    display_name        varchar(160) NOT NULL,
    plural_label        varchar(160),
    description         text,
    icon                varchar(80),
    table_name          varchar(63)  NOT NULL,
    record_label_field  varchar(63),
    is_system           boolean      NOT NULL DEFAULT false,
    is_enabled          boolean      NOT NULL DEFAULT true,
    settings            jsonb        NOT NULL DEFAULT '{}'::jsonb,
    created_at          timestamptz  NOT NULL DEFAULT now(),
    updated_at          timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT uq_sys_modules_module_key UNIQUE (module_key),
    CONSTRAINT uq_sys_modules_table_name UNIQUE (table_name),
    CONSTRAINT ck_sys_modules_module_key CHECK (module_key ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_modules_table_name CHECK (table_name ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_modules_display_name CHECK (btrim(display_name) <> ''),
    CONSTRAINT ck_sys_modules_record_label_field CHECK (
        record_label_field IS NULL OR record_label_field ~ '^[a-z][a-z0-9_]{0,62}$'
    ),
    CONSTRAINT ck_sys_modules_settings_object CHECK (jsonb_typeof(settings) = 'object')
);

COMMENT ON TABLE _sys_modules IS
    'Registered no-code modules. Each module owns one physical table and a set of field definitions.';
COMMENT ON COLUMN _sys_modules.module_key IS
    'Stable machine key used by APIs, workflows and generated UI routes.';
COMMENT ON COLUMN _sys_modules.table_name IS
    'Physical PostgreSQL table that stores records for this module.';
COMMENT ON COLUMN _sys_modules.record_label_field IS
    'Field key used as the human-readable label for a record.';
COMMENT ON COLUMN _sys_modules.settings IS
    'Module-level behavior switches such as soft delete, audit history and UI layout.';

CREATE INDEX IF NOT EXISTS ix_sys_modules_enabled
    ON _sys_modules (is_enabled)
    WHERE is_enabled;

DROP TRIGGER IF EXISTS trg_sys_modules_updated_at ON _sys_modules;
CREATE TRIGGER trg_sys_modules_updated_at
    BEFORE UPDATE ON _sys_modules
    FOR EACH ROW
    EXECUTE FUNCTION _sys_set_updated_at();

-- ---------------------------------------------------------------------------
-- _sys_fields
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_fields (
    id              uuid         PRIMARY KEY DEFAULT uuidv7(),
    module_id       uuid         NOT NULL,
    field_key       varchar(63)  NOT NULL,
    display_name    varchar(160) NOT NULL,
    description     text,
    data_type       varchar(24)  NOT NULL,
    column_name     varchar(63)  NOT NULL,
    is_required     boolean      NOT NULL DEFAULT false,
    is_unique       boolean      NOT NULL DEFAULT false,
    is_read_only    boolean      NOT NULL DEFAULT false,
    is_searchable   boolean      NOT NULL DEFAULT false,
    default_value   jsonb,
    options         jsonb        NOT NULL DEFAULT '[]'::jsonb,
    validation      jsonb        NOT NULL DEFAULT '{}'::jsonb,
    settings        jsonb        NOT NULL DEFAULT '{}'::jsonb,
    sort_order      integer      NOT NULL DEFAULT 0,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    updated_at      timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT fk_sys_fields_module
        FOREIGN KEY (module_id) REFERENCES _sys_modules (id) ON DELETE CASCADE,
    CONSTRAINT uq_sys_fields_module_key UNIQUE (module_id, field_key),
    CONSTRAINT uq_sys_fields_module_column UNIQUE (module_id, column_name),
    CONSTRAINT ck_sys_fields_field_key CHECK (field_key ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_fields_column_name CHECK (column_name ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_fields_display_name CHECK (btrim(display_name) <> ''),
    CONSTRAINT ck_sys_fields_options_array CHECK (jsonb_typeof(options) = 'array'),
    CONSTRAINT ck_sys_fields_validation_object CHECK (jsonb_typeof(validation) = 'object'),
    CONSTRAINT ck_sys_fields_settings_object CHECK (jsonb_typeof(settings) = 'object'),
    CONSTRAINT ck_sys_fields_sort_order CHECK (sort_order >= 0)
);

-- The allowed type list evolves with the dynamic schema engine. Drop and re-add so
-- databases created by an earlier build receive the current list on startup.
ALTER TABLE _sys_fields DROP CONSTRAINT IF EXISTS ck_sys_fields_data_type;
ALTER TABLE _sys_fields ADD CONSTRAINT ck_sys_fields_data_type CHECK (
    data_type IN (
        'string', 'text', 'integer', 'decimal', 'boolean',
        'date', 'datetime', 'jsonb', 'file', 'image', 'relation'
    )
);

COMMENT ON TABLE _sys_fields IS
    'Typed field definitions. Each row maps one logical field to one physical column.';
COMMENT ON COLUMN _sys_fields.data_type IS
    'Logical No-Code data type (text, integer, decimal, reference, enum, json, ...).';
COMMENT ON COLUMN _sys_fields.column_name IS
    'Physical column in the module table referenced by _sys_modules.table_name.';
COMMENT ON COLUMN _sys_fields.options IS
    'JSON array of allowed values for enum fields, e.g. [{"value":"open","label":"Open"}].';
COMMENT ON COLUMN _sys_fields.validation IS
    'JSON validation rules such as min, max, regex, minLength and maxLength.';
COMMENT ON COLUMN _sys_fields.settings IS
    'Field-level presentation/behavior options (widget, placeholder, visibility, ...).';

CREATE INDEX IF NOT EXISTS ix_sys_fields_module_sort
    ON _sys_fields (module_id, sort_order, created_at);

CREATE INDEX IF NOT EXISTS ix_sys_fields_searchable
    ON _sys_fields (module_id)
    WHERE is_searchable;

DROP TRIGGER IF EXISTS trg_sys_fields_updated_at ON _sys_fields;
CREATE TRIGGER trg_sys_fields_updated_at
    BEFORE UPDATE ON _sys_fields
    FOR EACH ROW
    EXECUTE FUNCTION _sys_set_updated_at();

-- ---------------------------------------------------------------------------
-- _sys_relations
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_relations (
    id                  uuid         PRIMARY KEY DEFAULT uuidv7(),
    relation_key        varchar(63)  NOT NULL,
    display_name        varchar(160) NOT NULL,
    source_module_id    uuid         NOT NULL,
    source_field_id     uuid,
    target_module_id    uuid         NOT NULL,
    target_field_id     uuid,
    relation_type       varchar(20)  NOT NULL,
    join_table_name     varchar(63),
    on_delete_action    varchar(12)  NOT NULL DEFAULT 'restrict',
    settings            jsonb        NOT NULL DEFAULT '{}'::jsonb,
    created_at          timestamptz  NOT NULL DEFAULT now(),
    updated_at          timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT fk_sys_relations_source_module
        FOREIGN KEY (source_module_id) REFERENCES _sys_modules (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_relations_source_field
        FOREIGN KEY (source_field_id) REFERENCES _sys_fields (id) ON DELETE SET NULL,
    CONSTRAINT fk_sys_relations_target_module
        FOREIGN KEY (target_module_id) REFERENCES _sys_modules (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_relations_target_field
        FOREIGN KEY (target_field_id) REFERENCES _sys_fields (id) ON DELETE SET NULL,
    CONSTRAINT uq_sys_relations_source_key UNIQUE (source_module_id, relation_key),
    CONSTRAINT ck_sys_relations_relation_key CHECK (relation_key ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_relations_display_name CHECK (btrim(display_name) <> ''),
    CONSTRAINT ck_sys_relations_relation_type CHECK (
        relation_type IN ('one_to_one', 'one_to_many', 'many_to_one', 'many_to_many')
    ),
    CONSTRAINT ck_sys_relations_on_delete CHECK (
        on_delete_action IN ('cascade', 'restrict', 'set_null')
    ),
    CONSTRAINT ck_sys_relations_join_table CHECK (
        join_table_name IS NULL OR join_table_name ~ '^[a-z][a-z0-9_]{0,62}$'
    ),
    CONSTRAINT ck_sys_relations_many_to_many_join CHECK (
        relation_type <> 'many_to_many' OR join_table_name IS NOT NULL
    ),
    CONSTRAINT ck_sys_relations_settings_object CHECK (jsonb_typeof(settings) = 'object')
);

COMMENT ON TABLE _sys_relations IS
    'Relationships between modules. Self-relations are allowed (for example, category parent/child).';
COMMENT ON COLUMN _sys_relations.source_field_id IS
    'Optional field on the source module that holds the relation (usually the foreign key).';
COMMENT ON COLUMN _sys_relations.target_field_id IS
    'Optional field on the target module used to resolve or display the related record.';
COMMENT ON COLUMN _sys_relations.join_table_name IS
    'Physical join table; required for many_to_many relations.';
COMMENT ON COLUMN _sys_relations.on_delete_action IS
    'Referential action the runtime applies when a referenced record is deleted.';

CREATE INDEX IF NOT EXISTS ix_sys_relations_source_module
    ON _sys_relations (source_module_id);

CREATE INDEX IF NOT EXISTS ix_sys_relations_target_module
    ON _sys_relations (target_module_id);

DROP TRIGGER IF EXISTS trg_sys_relations_updated_at ON _sys_relations;
CREATE TRIGGER trg_sys_relations_updated_at
    BEFORE UPDATE ON _sys_relations
    FOR EACH ROW
    EXECUTE FUNCTION _sys_set_updated_at();

-- ---------------------------------------------------------------------------
-- _sys_workflows
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_workflows (
    id              uuid         PRIMARY KEY DEFAULT uuidv7(),
    module_id       uuid         NOT NULL,
    workflow_key    varchar(63)  NOT NULL,
    display_name    varchar(160) NOT NULL,
    description     text,
    trigger_type    varchar(24)  NOT NULL,
    trigger_config  jsonb        NOT NULL DEFAULT '{}'::jsonb,
    conditions      jsonb        NOT NULL DEFAULT '[]'::jsonb,
    actions         jsonb        NOT NULL DEFAULT '[]'::jsonb,
    is_enabled      boolean      NOT NULL DEFAULT true,
    run_order       integer      NOT NULL DEFAULT 100,
    version         integer      NOT NULL DEFAULT 1,
    initial_status  varchar(50),
    transitions     jsonb        NOT NULL DEFAULT '[]'::jsonb,
    created_at      timestamptz  NOT NULL DEFAULT now(),
    updated_at      timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT fk_sys_workflows_module
        FOREIGN KEY (module_id) REFERENCES _sys_modules (id) ON DELETE CASCADE,
    CONSTRAINT uq_sys_workflows_module_key UNIQUE (module_id, workflow_key),
    CONSTRAINT ck_sys_workflows_workflow_key CHECK (workflow_key ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_workflows_display_name CHECK (btrim(display_name) <> ''),
    CONSTRAINT ck_sys_workflows_trigger_type CHECK (
        trigger_type IN (
            'record_created', 'record_updated', 'record_deleted',
            'field_changed', 'scheduled', 'manual', 'webhook'
        )
    ),
    CONSTRAINT ck_sys_workflows_trigger_config_object CHECK (jsonb_typeof(trigger_config) = 'object'),
    CONSTRAINT ck_sys_workflows_conditions_array CHECK (jsonb_typeof(conditions) = 'array'),
    CONSTRAINT ck_sys_workflows_actions_array CHECK (jsonb_typeof(actions) = 'array'),
    CONSTRAINT ck_sys_workflows_run_order CHECK (run_order >= 0),
    CONSTRAINT ck_sys_workflows_version CHECK (version >= 1)
);

COMMENT ON TABLE _sys_workflows IS
    'Event-driven automation definitions. Lower run_order values execute first.';
COMMENT ON COLUMN _sys_workflows.trigger_config IS
    'Trigger-specific settings, e.g. {"field":"status"} or {"cron":"0 0 * * *"}.';
COMMENT ON COLUMN _sys_workflows.conditions IS
    'JSON array of condition groups evaluated before actions run.';
COMMENT ON COLUMN _sys_workflows.actions IS
    'Ordered JSON array of actions such as update_record, send_email or call_webhook.';

-- Additive upgrades for metadata tables created before approval workflows existed.
-- These run before the column comments so existing databases upgrade cleanly.
ALTER TABLE _sys_workflows ADD COLUMN IF NOT EXISTS initial_status varchar(50);
ALTER TABLE _sys_workflows ADD COLUMN IF NOT EXISTS transitions jsonb NOT NULL DEFAULT '[]'::jsonb;

COMMENT ON COLUMN _sys_workflows.initial_status IS
    'Initial workflow_status for new records in the approval workflow (workflow_key = approval).';
COMMENT ON COLUMN _sys_workflows.transitions IS
    'Approval state-machine transitions: JSON array of {action,label,from,to,allowedRoles,requireRemarks,notifications?} where optional notifications is {notifyRoles?,webhookUrl?}.';

CREATE INDEX IF NOT EXISTS ix_sys_workflows_module_enabled
    ON _sys_workflows (module_id, is_enabled, run_order);

DROP TRIGGER IF EXISTS trg_sys_workflows_updated_at ON _sys_workflows;
CREATE TRIGGER trg_sys_workflows_updated_at
    BEFORE UPDATE ON _sys_workflows
    FOR EACH ROW
    EXECUTE FUNCTION _sys_set_updated_at();

-- ---------------------------------------------------------------------------
-- _sys_audit_logs
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_audit_logs (
    id            bigserial    PRIMARY KEY,
    module_name   varchar(63)  NOT NULL,
    record_id     bigint       NOT NULL,
    action        varchar(24)  NOT NULL,
    performed_by  varchar(64)  NOT NULL,
    old_data      jsonb,
    new_data      jsonb,
    ip_address    varchar(64),
    created_at    timestamptz  NOT NULL DEFAULT now(),

    CONSTRAINT ck_sys_audit_logs_module CHECK (module_name ~ '^[a-z][a-z0-9_]{0,62}$'),
    CONSTRAINT ck_sys_audit_logs_record CHECK (record_id > 0),
    CONSTRAINT ck_sys_audit_logs_action CHECK (
        action IN ('CREATE', 'UPDATE', 'DELETE', 'WORKFLOW_TRANSITION', 'NOTIFICATION')
    ),
    CONSTRAINT ck_sys_audit_logs_performed_by CHECK (btrim(performed_by) <> '')
);

-- Additive, idempotent widening for databases created before NOTIFICATION rows existed.
ALTER TABLE _sys_audit_logs DROP CONSTRAINT IF EXISTS ck_sys_audit_logs_action;
ALTER TABLE _sys_audit_logs ADD CONSTRAINT ck_sys_audit_logs_action CHECK (
    action IN ('CREATE', 'UPDATE', 'DELETE', 'WORKFLOW_TRANSITION', 'NOTIFICATION')
);

COMMENT ON TABLE _sys_audit_logs IS
    'Immutable append-only audit trail of record changes, workflow transitions and notification deliveries.';
COMMENT ON COLUMN _sys_audit_logs.module_name IS
    'Logical module key (_sys_modules.module_key).';
COMMENT ON COLUMN _sys_audit_logs.record_id IS
    'Primary key (id) of the affected app_* row.';
COMMENT ON COLUMN _sys_audit_logs.old_data IS
    'Row snapshot before the change; NULL for CREATE.';
COMMENT ON COLUMN _sys_audit_logs.new_data IS
    'Row snapshot after the change; NULL for DELETE.';

CREATE INDEX IF NOT EXISTS ix_sys_audit_logs_record
    ON _sys_audit_logs (module_name, record_id, created_at DESC, id DESC);
CREATE INDEX IF NOT EXISTS ix_sys_audit_logs_created_at
    ON _sys_audit_logs (created_at DESC, id DESC);

-- Single-quoted body keeps Spring ScriptUtils from splitting on inner semicolons.
CREATE OR REPLACE FUNCTION _sys_audit_logs_block_mutation()
RETURNS trigger
LANGUAGE plpgsql
AS '
BEGIN
    RAISE EXCEPTION ''_sys_audit_logs is append-only; % is not allowed'', TG_OP;
END;
';

DROP TRIGGER IF EXISTS trg_sys_audit_logs_append_only ON _sys_audit_logs;
CREATE TRIGGER trg_sys_audit_logs_append_only
    BEFORE UPDATE OR DELETE ON _sys_audit_logs
    FOR EACH ROW
    EXECUTE FUNCTION _sys_audit_logs_block_mutation();

-- ---------------------------------------------------------------------------
-- _sys_users
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_users (
    id              uuid          PRIMARY KEY DEFAULT uuidv7(),
    username        varchar(64)   NOT NULL,
    password_hash   varchar(255)  NOT NULL,
    full_name       varchar(160),
    email           varchar(255),
    active          boolean       NOT NULL DEFAULT true,
    created_at      timestamptz   NOT NULL DEFAULT now(),

    CONSTRAINT uq_sys_users_username UNIQUE (username),
    CONSTRAINT ck_sys_users_username CHECK (btrim(username) <> ''),
    CONSTRAINT ck_sys_users_password_hash CHECK (btrim(password_hash) <> '')
);

COMMENT ON TABLE _sys_users IS
    'Workspace accounts. Passwords are stored only as BCrypt hashes.';
COMMENT ON COLUMN _sys_users.active IS
    'Inactive users cannot log in and existing JWTs are rejected on the next request.';

CREATE INDEX IF NOT EXISTS ix_sys_users_active
    ON _sys_users (active);

-- ---------------------------------------------------------------------------
-- _sys_roles
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_roles (
    id           uuid          PRIMARY KEY DEFAULT uuidv7(),
    role_code    varchar(64)   NOT NULL,
    role_name    varchar(160)  NOT NULL,
    created_at   timestamptz   NOT NULL DEFAULT now(),

    CONSTRAINT uq_sys_roles_role_code UNIQUE (role_code),
    CONSTRAINT ck_sys_roles_role_code CHECK (role_code ~ '^[A-Za-z][A-Za-z0-9_]{0,63}$'),
    CONSTRAINT ck_sys_roles_role_name CHECK (btrim(role_name) <> '')
);

COMMENT ON TABLE _sys_roles IS
    'Named roles. SUPER_ADMIN is the built-in administrator role.';

-- ---------------------------------------------------------------------------
-- _sys_user_roles
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_user_roles (
    user_id      uuid         NOT NULL,
    role_id      uuid         NOT NULL,
    created_at   timestamptz  NOT NULL DEFAULT now(),

    PRIMARY KEY (user_id, role_id),
    CONSTRAINT fk_sys_user_roles_user
        FOREIGN KEY (user_id) REFERENCES _sys_users (id) ON DELETE CASCADE,
    CONSTRAINT fk_sys_user_roles_role
        FOREIGN KEY (role_id) REFERENCES _sys_roles (id) ON DELETE CASCADE
);

COMMENT ON TABLE _sys_user_roles IS
    'Many-to-many assignment of roles to users.';

CREATE INDEX IF NOT EXISTS ix_sys_user_roles_role
    ON _sys_user_roles (role_id);

-- ---------------------------------------------------------------------------
-- _sys_module_permissions
-- ---------------------------------------------------------------------------
CREATE TABLE IF NOT EXISTS _sys_module_permissions (
    role_code    varchar(64)  NOT NULL,
    module_name  varchar(63)  NOT NULL,
    can_create   boolean      NOT NULL DEFAULT false,
    can_read     boolean      NOT NULL DEFAULT false,
    can_update   boolean      NOT NULL DEFAULT false,
    can_delete   boolean      NOT NULL DEFAULT false,
    created_at   timestamptz  NOT NULL DEFAULT now(),
    updated_at   timestamptz  NOT NULL DEFAULT now(),

    PRIMARY KEY (role_code, module_name),
    CONSTRAINT fk_sys_module_permissions_role
        FOREIGN KEY (role_code) REFERENCES _sys_roles (role_code)
        ON UPDATE CASCADE ON DELETE CASCADE,
    CONSTRAINT ck_sys_module_permissions_module CHECK (module_name ~ '^[a-z][a-z0-9_]{0,62}$')
);

COMMENT ON TABLE _sys_module_permissions IS
    'Per-role CRUD grants for a module key. SUPER_ADMIN bypasses these rows.';
COMMENT ON COLUMN _sys_module_permissions.module_name IS
    'Module key (_sys_modules.module_key / /api/data/{moduleName}).';

CREATE INDEX IF NOT EXISTS ix_sys_module_permissions_module
    ON _sys_module_permissions (module_name);

DROP TRIGGER IF EXISTS trg_sys_module_permissions_updated_at ON _sys_module_permissions;
CREATE TRIGGER trg_sys_module_permissions_updated_at
    BEFORE UPDATE ON _sys_module_permissions
    FOR EACH ROW
    EXECUTE FUNCTION _sys_set_updated_at();
