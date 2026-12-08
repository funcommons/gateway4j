-- ============================================================================
-- V1.9.0__plugin_placement.sql
-- 插件位置模型（S24-B2a，契约 §16.7 目标模型 1 / 2，ADR-023）：行 = 定义、位置 =
-- gw_route_plugin_binding 一行。gw_plugin 的 scope / sort_order 两列删除——顺序只
-- 属于位置；route_id 放开 NOT NULL（NULL = 共享段位置，对所有路由生效；非空 = 该
-- 路由的路由段位置），binding_config 从「引擎从未读过的死配置」转为位置覆盖配置。
--
-- 迁移规则：
--   ⓪ 绑定表 id 是 BIGSERIAL，而库里既有种子小 id（如 1、2）又有应用写的雪花 id
--      ——先 setval 到 max(id)，此后走默认值（nextval）不再撞已有 id。
--   ⓪½ route_id DROP NOT NULL——必须先于 ①（共享段位置 route_id 为 NULL，往
--      NOT NULL 列里插 NULL 会直接失败；列已可空时该语句是空操作，天然可重入）。
--   ① 每个 scope='GLOBAL' AND is_deleted=0 的行 → 插一条共享段位置：route_id NULL、
--      plugin_id = 行 id、sort_order = 行 sort_order、binding_config '{}'；
--      NOT EXISTS（同定义已有 route_id IS NULL 的活位置）防重。
--   ② 历史上绑到 GLOBAL 活行的绑定（route_id IS NOT NULL、is_deleted=0）：
--      COALESCE(binding_config,'{}') = '{}' 的物理删除（无配置意图，只会改执行
--      位置——全局行对所有路由生效，再绑一条空配置路由段属纯噪音）；非空的保留，
--      升级后即成为该路由的路由段覆盖位置（RUNBOOK 明示，RUNBOOK 由 S24-D1 补）。
--      只看 p.is_deleted=0 的 GLOBAL 行：绑到软删行的绑定（两侧都不再可见）不在
--      本迁移处置范围，留待数据清理。
--   ③ uk_binding_route_plugin (route_id, plugin_id) 拆成两条部分唯一索引：
--      uk_binding_shared_plugin (plugin_id) WHERE route_id IS NULL AND is_deleted=0
--      （共享段每定义至多一条）、uk_binding_route_plugin 同名重建为
--      WHERE route_id IS NOT NULL AND is_deleted=0（每路由每定义至多一条）。
--      route_id / binding_config / sort_order 三列注释改位置口径。
--   ④ gw_plugin 删 scope / sort_order 列与 idx_plugin_scope_sort。
--
-- 可重入：①② 读 scope 列——包在 DO $$ … IF EXISTS(information_schema.columns …
-- column_name='scope') THEN … END IF; $$ 里，迁移后重跑不报「列不存在」；其余语句
-- 均为 IF EXISTS / IF NOT EXISTS / 幂等形态。整文件单事务（Flyway 对 PostgreSQL
-- 默认；文件内无 CONCURRENTLY 形态）。
--
-- 滚动升级注意：gw_plugin 列删除后旧版网关的配置轮询会报「列不存在」（同 V1.8.0），
-- 只影响其配置同步（继续用内存里最后一份配置转发），须在 admin 升级后立刻升级网关。
--
-- 为何新增迁移而非改历史文件：V1.0.0（列定义）/ V1.8.0（单链化）已在存量环境应用，
-- 就地编辑会破坏 Flyway checksum（照 V1.3.4 / V1.5.2 / V1.6.1 / V1.8.0 前例
-- fix-forward）。新库按序执行到本迁移后同样收敛。
-- ============================================================================

-- ⓪ 绑定表 id 序列校准：GREATEST(…,1) 兜空表（setval 对 minvalue=1 的序列不接受 0）
SELECT setval(
    pg_get_serial_sequence('gw_route_plugin_binding', 'id'),
    GREATEST((SELECT COALESCE(MAX(id), 0) FROM gw_route_plugin_binding), 1));

-- ⓪½ route_id 放开 NOT NULL（先于 ①；列已可空时为空操作）
ALTER TABLE gw_route_plugin_binding ALTER COLUMN route_id DROP NOT NULL;

-- ①②（读 scope 列，包列存在性守卫；③④ 不读 scope，无需守卫）
DO $$
BEGIN
    IF EXISTS (SELECT 1 FROM information_schema.columns
               WHERE table_name = 'gw_plugin' AND column_name = 'scope') THEN

        -- ① GLOBAL 活行 → 共享段位置（NOT EXISTS 防重：同定义已有共享段活位置则跳过）
        INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config)
        SELECT NULL, p.id, p.sort_order, '{}'::jsonb
        FROM gw_plugin p
        WHERE p.scope = 'GLOBAL'
          AND p.is_deleted = 0
          AND NOT EXISTS (SELECT 1
                          FROM gw_route_plugin_binding b
                          WHERE b.plugin_id = p.id
                            AND b.route_id IS NULL
                            AND b.is_deleted = 0);

        -- ② 历史GLOBAL 绑定：空配置物理删除 / 非空保留为路由段覆盖位置
        DELETE FROM gw_route_plugin_binding b
        USING gw_plugin p
        WHERE b.plugin_id = p.id
          AND p.scope = 'GLOBAL'
          AND p.is_deleted = 0
          AND b.route_id IS NOT NULL
          AND b.is_deleted = 0
          AND COALESCE(b.binding_config, '{}'::jsonb) = '{}'::jsonb;

    END IF;
END $$;

-- ③ 唯一约束拆分 + 列注释改位置口径
DROP INDEX IF EXISTS uk_binding_route_plugin;
CREATE UNIQUE INDEX IF NOT EXISTS uk_binding_shared_plugin
    ON gw_route_plugin_binding (plugin_id) WHERE route_id IS NULL AND is_deleted = 0;
CREATE UNIQUE INDEX IF NOT EXISTS uk_binding_route_plugin
    ON gw_route_plugin_binding (route_id, plugin_id) WHERE route_id IS NOT NULL AND is_deleted = 0;

COMMENT ON COLUMN gw_route_plugin_binding.route_id
    IS '位置所属路由：NULL = 共享段位置（对所有路由生效）；非空 = 该路由的路由段位置';
COMMENT ON COLUMN gw_route_plugin_binding.binding_config
    IS '位置覆盖配置：{} = 全用定义配置；与 gw_plugin.config 浅合并，同名键位置覆盖';
COMMENT ON COLUMN gw_route_plugin_binding.sort_order
    IS '段内顺序（共享段 / 路由段各自升序，同值按 id 升序）';

-- ④ gw_plugin：列与索引退场（顺序只属于位置）
DROP INDEX IF EXISTS idx_plugin_scope_sort;
ALTER TABLE gw_plugin DROP COLUMN IF EXISTS scope;
ALTER TABLE gw_plugin DROP COLUMN IF EXISTS sort_order;
