-- ============================================================================
-- V1.0.0__init_schema.sql
-- 可视化网关（gateway4j）精简版初始数据库脚本
-- PostgreSQL 16+
-- ============================================================================

CREATE OR REPLACE FUNCTION set_updated_at()
RETURNS TRIGGER AS $$
BEGIN
    NEW.updated_at = CURRENT_TIMESTAMP;
    RETURN NEW;
END;
$$ LANGUAGE plpgsql;

-- ============================================================================
-- 1. gw_route - 路由配置
-- ============================================================================

CREATE TABLE gw_route (
    id              BIGINT       NOT NULL,
    route_name      VARCHAR(255) NOT NULL,
    route_type      VARCHAR(20)  NOT NULL,
    host            VARCHAR(255) DEFAULT NULL,
    path            VARCHAR(500) DEFAULT NULL,
    upstream_url    VARCHAR(500) DEFAULT NULL,
    status          VARCHAR(20)  NOT NULL DEFAULT 'DRAFT',
    parent_route_id BIGINT       DEFAULT NULL,
    sort_order      INT          NOT NULL DEFAULT 0,
    remark          VARCHAR(200) DEFAULT NULL,
    tags            VARCHAR(200) NOT NULL DEFAULT '',
    metadata        JSONB        NOT NULL DEFAULT '{}'::jsonb,
    environment     VARCHAR(20)  NOT NULL DEFAULT 'default',
    config_version  BIGINT       NOT NULL DEFAULT 0,
    created_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at      TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted      SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_route_environment_name ON gw_route (environment, route_name) WHERE is_deleted = 0;
CREATE INDEX idx_route_type ON gw_route (route_type);
CREATE INDEX idx_route_status ON gw_route (status);
CREATE INDEX idx_parent_route ON gw_route (parent_route_id);

CREATE TRIGGER trg_gw_route_updated_at
    BEFORE UPDATE ON gw_route
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route IS '路由配置';

-- ============================================================================
-- 2. gw_route_condition - 分发条件
-- ============================================================================

CREATE TABLE gw_route_condition (
    id               BIGSERIAL,
    route_id         BIGINT       NOT NULL,
    target_route_id  BIGINT       NOT NULL,
    condition_type   VARCHAR(20)  NOT NULL,
    operator         VARCHAR(20)  NOT NULL,
    condition_key    VARCHAR(200) DEFAULT NULL,
    condition_value  VARCHAR(500) DEFAULT NULL,
    priority         INT          NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id)
);

CREATE INDEX idx_condition_route ON gw_route_condition (route_id);
CREATE INDEX idx_condition_target ON gw_route_condition (target_route_id);
CREATE INDEX idx_condition_route_priority ON gw_route_condition (route_id, priority);

COMMENT ON TABLE gw_route_condition IS '分发条件';

-- ============================================================================
-- 3. gw_route_predicate - 路由级 SCG 原生谓词
-- ============================================================================

CREATE TABLE gw_route_predicate (
    id         BIGSERIAL    PRIMARY KEY,
    route_id   BIGINT       NOT NULL,
    definition VARCHAR(500) NOT NULL,
    sort_order INT          NOT NULL DEFAULT 0,
    is_deleted SMALLINT     NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_route_predicate_route ON gw_route_predicate (route_id);

CREATE TRIGGER trg_gw_route_predicate_updated_at
    BEFORE UPDATE ON gw_route_predicate
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_predicate IS '路由级 SCG 原生谓词';

-- ============================================================================
-- 4. gw_route_filter - 路由级 SCG 原生过滤器
-- ============================================================================

CREATE TABLE gw_route_filter (
    id         BIGSERIAL    PRIMARY KEY,
    route_id   BIGINT       NOT NULL,
    definition VARCHAR(500) NOT NULL,
    sort_order INT          NOT NULL DEFAULT 0,
    is_deleted SMALLINT     NOT NULL DEFAULT 0,
    created_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_route_filter_route ON gw_route_filter (route_id);

CREATE TRIGGER trg_gw_route_filter_updated_at
    BEFORE UPDATE ON gw_route_filter
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_filter IS '路由级 SCG 原生过滤器';

-- ============================================================================
-- 5. gw_plugin - 插件定义（单链洋葱 + 位置模型）
-- ============================================================================

CREATE TABLE gw_plugin (
    id             BIGINT       NOT NULL,
    plugin_name    VARCHAR(50)  NOT NULL,
    plugin_id      VARCHAR(50)  NOT NULL,
    plugin_type    VARCHAR(20)  NOT NULL,
    status         VARCHAR(20)  NOT NULL DEFAULT 'DISABLED',
    config         JSONB        NOT NULL DEFAULT '{}'::jsonb,
    remark         VARCHAR(200) DEFAULT NULL,
    config_version BIGINT       NOT NULL DEFAULT 0,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_name ON gw_plugin (plugin_name) WHERE is_deleted = 0;
CREATE UNIQUE INDEX uk_plugin_id ON gw_plugin (plugin_id) WHERE is_deleted = 0;
CREATE INDEX idx_plugin_type ON gw_plugin (plugin_type);
CREATE INDEX idx_plugin_config ON gw_plugin USING GIN (config);

CREATE TRIGGER trg_gw_plugin_updated_at
    BEFORE UPDATE ON gw_plugin
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin IS '插件定义';

-- ============================================================================
-- 6. gw_plugin_jar - JAR 插件扩展表
-- ============================================================================

CREATE TABLE gw_plugin_jar (
    id          BIGSERIAL,
    plugin_id   BIGINT       NOT NULL,
    jar_path    VARCHAR(500) NOT NULL,
    jar_md5     VARCHAR(32)  NOT NULL,
    main_class  VARCHAR(200) NOT NULL,
    created_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted  SMALLINT     NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_jar_plugin_id ON gw_plugin_jar (plugin_id) WHERE is_deleted = 0;

CREATE TRIGGER trg_gw_plugin_jar_updated_at
    BEFORE UPDATE ON gw_plugin_jar
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin_jar IS 'JAR 插件';

-- ============================================================================
-- 7. gw_plugin_groovy - Groovy 插件扩展表
-- ============================================================================

CREATE TABLE gw_plugin_groovy (
    id             BIGSERIAL,
    plugin_id      BIGINT      NOT NULL,
    script_content TEXT        NOT NULL,
    script_md5     VARCHAR(32) NOT NULL,
    compile_status VARCHAR(20) NOT NULL DEFAULT 'PENDING',
    compile_error  TEXT        DEFAULT NULL,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT    NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_plugin_groovy_plugin_id ON gw_plugin_groovy (plugin_id) WHERE is_deleted = 0;

CREATE TRIGGER trg_gw_plugin_groovy_updated_at
    BEFORE UPDATE ON gw_plugin_groovy
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_plugin_groovy IS 'Groovy 插件';

-- ============================================================================
-- 8. gw_plugin_group_item - 分组插件成员表
-- ============================================================================

CREATE TABLE gw_plugin_group_item (
    id               BIGSERIAL,
    group_plugin_id  BIGINT      NOT NULL,
    member_plugin_id BIGINT      NOT NULL,
    sort_order       INT         NOT NULL DEFAULT 0,
    created_at       TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id),
    UNIQUE (group_plugin_id, member_plugin_id)
);

CREATE INDEX idx_group_plugin ON gw_plugin_group_item (group_plugin_id);

COMMENT ON TABLE gw_plugin_group_item IS '分组插件项';

-- ============================================================================
-- 9. gw_route_plugin_binding - 插件放置（route_id NULL = 共享段，非空 = 路由段）
-- ============================================================================

CREATE TABLE gw_route_plugin_binding (
    id             BIGSERIAL,
    route_id       BIGINT      DEFAULT NULL,
    plugin_id      BIGINT      NOT NULL,
    sort_order     INT         NOT NULL DEFAULT 0,
    binding_config JSONB       NOT NULL DEFAULT '{}'::jsonb,
    created_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP,
    is_deleted     SMALLINT    NOT NULL DEFAULT 0,
    PRIMARY KEY (id)
);

CREATE UNIQUE INDEX uk_binding_shared_plugin
    ON gw_route_plugin_binding (plugin_id) WHERE route_id IS NULL AND is_deleted = 0;
CREATE UNIQUE INDEX uk_binding_route_plugin
    ON gw_route_plugin_binding (route_id, plugin_id) WHERE route_id IS NOT NULL AND is_deleted = 0;
CREATE INDEX idx_binding_route ON gw_route_plugin_binding (route_id);
CREATE INDEX idx_binding_config ON gw_route_plugin_binding USING GIN (binding_config);

CREATE TRIGGER trg_gw_route_plugin_binding_updated_at
    BEFORE UPDATE ON gw_route_plugin_binding
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_route_plugin_binding IS '插件位置绑定（NULL=共享段，非空=路由段）';

-- ============================================================================
-- 10. gw_ui_layout - 路由拓扑节点布局持久化
-- ============================================================================

CREATE TABLE gw_ui_layout (
    layout_key  VARCHAR(40)  PRIMARY KEY,
    layout_json JSONB        NOT NULL DEFAULT '{"v":1,"positions":{}}',
    version     BIGINT       NOT NULL DEFAULT 1,
    updated_by  VARCHAR(64),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

CREATE TRIGGER trg_gw_ui_layout_updated_at
    BEFORE UPDATE ON gw_ui_layout
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_ui_layout IS 'UI 拓扑布局存储';

-- ============================================================================
-- 11. gw_import_snapshot - 路由导入快照
-- ============================================================================

CREATE TABLE gw_import_snapshot (
    id            BIGSERIAL   PRIMARY KEY,
    snapshot_data JSONB       NOT NULL,
    route_count   INT         NOT NULL DEFAULT 0,
    created_at    TIMESTAMPTZ NOT NULL DEFAULT CURRENT_TIMESTAMP
);

COMMENT ON TABLE gw_import_snapshot IS '导入快照';

-- ============================================================================
-- 12. gw_config_push_log - 配置推送日志
-- ============================================================================

CREATE TABLE gw_config_push_log (
    id             BIGSERIAL,
    config_type    VARCHAR(20)  NOT NULL,
    config_id      BIGINT       NOT NULL,
    config_version BIGINT       NOT NULL,
    change_type    VARCHAR(20)  NOT NULL,
    instance_id    VARCHAR(50)  NOT NULL,
    push_status    VARCHAR(20)  NOT NULL DEFAULT 'PENDING',
    error_message  VARCHAR(500) DEFAULT NULL,
    retry_count    INT          NOT NULL DEFAULT 0,
    confirmed_at   TIMESTAMPTZ  DEFAULT NULL,
    created_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    updated_at     TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    PRIMARY KEY (id, created_at)
) PARTITION BY RANGE (created_at);

CREATE TABLE gw_config_push_log_default PARTITION OF gw_config_push_log DEFAULT;

CREATE INDEX idx_push_status ON gw_config_push_log (push_status, created_at);
CREATE INDEX idx_push_instance ON gw_config_push_log (instance_id, config_version);

CREATE TRIGGER trg_gw_config_push_log_updated_at
    BEFORE UPDATE ON gw_config_push_log
    FOR EACH ROW EXECUTE FUNCTION set_updated_at();

COMMENT ON TABLE gw_config_push_log IS '配置推送日志';

-- ============================================================================
-- 13. audit_log - 管理面审计日志（framework4j-audit JdbcAuditSink）
-- ============================================================================

CREATE TABLE audit_log (
    id            BIGSERIAL    PRIMARY KEY,
    action        VARCHAR(128) NOT NULL,
    target_type   VARCHAR(64),
    target_id     VARCHAR(128),
    actor         VARCHAR(128),
    result        VARCHAR(32),
    error_message TEXT,
    args_json     TEXT,
    result_json   TEXT,
    ip            VARCHAR(64),
    user_agent    VARCHAR(255),
    trace_id      VARCHAR(64),
    "timestamp"   TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP,
    prev_hash     VARCHAR(64),
    hash          VARCHAR(64)  NOT NULL,
    created_at    TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX idx_audit_log_created_at ON audit_log (created_at);
CREATE INDEX idx_audit_log_action_ts ON audit_log (action, "timestamp");

COMMENT ON TABLE audit_log IS '管理面审计日志';

-- ============================================================================
-- 初始内置插件种子（单链模型 + 共享段默认放置）
-- ============================================================================

INSERT INTO gw_plugin (id, plugin_id, plugin_name, plugin_type, status, config, remark) VALUES
    (-1,           'security',     '安全插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, 'IP 黑白名单与请求头校验'),
    (-2,           'cache',        '缓存插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, '响应缓存'),
    (-3,           'rate-limiter', '限流插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, '令牌桶限流'),
    (-4,           'sharing',      '共享插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, '跨插件上下文数据共享'),
    (-5,           'logging',      '日志插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, '结构化访问日志与脱敏'),
    (-6,           'tracing',      '跟踪插件',     'BUILTIN', 'DISABLED', '{}'::jsonb, 'W3C Trace Context 链路追踪'),
    (-20,          'dingtalk',     '钉钉认证插件', 'BUILTIN', 'DISABLED', '{}'::jsonb, '钉钉 SSO 登录'),
    (-21,          'watermark',    '安全水印插件', 'BUILTIN', 'DISABLED', '{}'::jsonb, 'HTML 安全水印注入'),
    (202610280001, 'metrics',      '指标采集插件', 'BUILTIN', 'ENABLED',  '{"enabled": true, "metricsPrefix": "gateway4j"}'::jsonb, '监控大盘指标采集');

INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config) VALUES
    (NULL, -1,           1,   '{}'::jsonb),
    (NULL, -2,           2,   '{}'::jsonb),
    (NULL, -3,           3,   '{}'::jsonb),
    (NULL, -4,           4,   '{}'::jsonb),
    (NULL, -5,           5,   '{}'::jsonb),
    (NULL, -6,           6,   '{}'::jsonb),
    (NULL, -20,          900, '{}'::jsonb),
    (NULL, -21,          901, '{}'::jsonb),
    (NULL, 202610280001, 990, '{}'::jsonb);
