-- ============================================================================
-- V1.2.0__add_route_version.sql
-- 路由发布/下线/回滚版本快照表（用于 publish-diff 变更对比、版本历史与一键回滚）
-- ============================================================================

CREATE TABLE IF NOT EXISTS gw_route_version (
    id                 BIGSERIAL    PRIMARY KEY,
    route_id           BIGINT       NOT NULL,
    config_version     BIGINT       NOT NULL,
    change_type        VARCHAR(20)  NOT NULL,
    snapshot_data      JSONB        NOT NULL DEFAULT '{}'::jsonb,
    change_description VARCHAR(200) DEFAULT NULL,
    actor              VARCHAR(64)  NOT NULL DEFAULT 'system',
    published_at       TIMESTAMPTZ  NOT NULL DEFAULT CURRENT_TIMESTAMP
);

CREATE INDEX IF NOT EXISTS idx_route_version_route_ver
    ON gw_route_version (route_id, config_version DESC, id DESC);

CREATE INDEX IF NOT EXISTS idx_route_version_route_type
    ON gw_route_version (route_id, change_type, published_at DESC);

COMMENT ON TABLE gw_route_version IS '路由版本快照（发布/下线/回滚历史与 publish-diff 基线）';
