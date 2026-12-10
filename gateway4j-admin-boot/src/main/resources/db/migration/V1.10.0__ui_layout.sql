-- ============================================================================
-- V1.10.0__ui_layout.sql
-- UI 布局服务端存储（S27-B1）：新表 gw_ui_layout——路由拓扑页（/v2/routes/topology）
-- 节点位置的服务端持久化，多用户共用同一份布局（用户裁决：视图状态全局一份，不是
-- 每人一份）。
--
-- 定性（票面）：它是视图状态，不是网关配置——本表不参与配置同步（不发
-- ConfigChangeEvent、不进配置指纹）、不进快照 / 导入导出 / 回滚，网关引擎不读；
-- 写操作不审计（归因只落 updated_by）。无 is_deleted（DELETE 即物理删行，无软删态）、
-- 无 created_at（视图状态不记生命周期）、无雪花 id（业务主键 layout_key 直达）。
--
-- layout_json 形状：{"v":1,"positions":{"<nodeKey>":{"x":…,"y":…}}}；nodeKey 白名单
-- ^[A-Za-z0-9_.:-]{1,64}$（应用层校验）；version 每次 PATCH 在 upsert 的 SQL 内原子
-- +1（DELETE 物理删行，读侧缺行即 version 0）。
--
-- 幂等：CREATE TABLE IF NOT EXISTS + 触发器 DO $$ … $$ 块存在性守卫（V1.7.0 同款
-- 组织方式；注释内美元引号成对出现，行内无 ASCII 分号——迁移测试按字符流切语句）。
-- 列类型口径：TIMESTAMPTZ + set_updated_at() 触发器沿用 V1.0.0 的函数。
-- ============================================================================

CREATE TABLE IF NOT EXISTS gw_ui_layout (
    layout_key  VARCHAR(40)  PRIMARY KEY,
    layout_json JSONB        NOT NULL DEFAULT '{"v":1,"positions":{}}',
    version     BIGINT       NOT NULL DEFAULT 1,
    updated_by  VARCHAR(64),
    updated_at  TIMESTAMPTZ  NOT NULL DEFAULT now()
);

DO $$
BEGIN
    IF NOT EXISTS (SELECT 1 FROM pg_trigger WHERE tgname = 'trg_gw_ui_layout_updated_at') THEN
        CREATE TRIGGER trg_gw_ui_layout_updated_at
            BEFORE UPDATE ON gw_ui_layout
            FOR EACH ROW EXECUTE FUNCTION set_updated_at();
    END IF;
END $$;

COMMENT ON TABLE gw_ui_layout IS
    'UI 布局服务端存储（S27-B1）：layout_key 一行 = 一张布局画面（路由拓扑 route-topology），多用户共用一份；视图状态，不是网关配置';
COMMENT ON COLUMN gw_ui_layout.layout_key IS
    '布局键（业务主键）：^[a-z0-9][a-z0-9_-]{0,39}$，现仅 route-topology（路由拓扑页）';
COMMENT ON COLUMN gw_ui_layout.layout_json IS
    '布局 JSON：{"v":1,"positions":{"<nodeKey>":{"x":…,"y":…}}}；节点位置由 PATCH 合并；视图状态，不参与配置同步（不发事件、不进指纹、不进快照/导入导出/回滚）';
COMMENT ON COLUMN gw_ui_layout.version IS
    '乐观版本号：每次 PATCH 在 upsert 的 SQL 内原子 +1；行删除后读侧按 0 表达（缺行 = 空记录）';
COMMENT ON COLUMN gw_ui_layout.updated_by IS
    '最近操作人（OperatorResolver 归因口径）；不是审计，仅归因';
COMMENT ON COLUMN gw_ui_layout.updated_at IS
    '更新时刻（set_updated_at() 触发器维护）';
