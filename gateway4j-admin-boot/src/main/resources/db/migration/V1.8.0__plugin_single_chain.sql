-- ============================================================================
-- V1.8.0__plugin_single_chain.sql
-- 行模型去相位（S23-B4a，契约 §16.6 目标模型 7 / 8，ADR-022 单链洋葱）：一个插件
-- 一行、一个 sort_order。gw_plugin.plugin_phase 列删除，成对内置插件已由 S23-B3
-- 在运行态合并为单类，本迁移把存量数据并到同一形态——'-post' 从此不再是合法
-- plugin_id。
--
-- 合并规则（按 plugin_id 配对，不看 scope——uk_plugin_id 全表唯一；q = '-post' 行，
-- p = 去掉 '-post' 后缀的基础行，双方 is_deleted=0）：
--   ① p.config = p.config || q.config（JSONB 并集，q 的同名键覆盖）；
--      status 按合并启用语义：cache 两半都 ENABLED 才 ENABLED（缓存活过来必须是
--      明示的），其余类型任一半 ENABLED 即 ENABLED（保留用户意图，补齐另一半观察）；
--      config_version +1（updated_at 由 trg_gw_plugin_updated_at 触发器维护）。
--   ② q 的绑定（gw_route_plugin_binding，is_deleted=0）：
--      p.scope='ROUTE'：该路由尚无 p 的绑定 → 就地改指（保留 binding id 与
--      sort_order）；该路由已有 p 的绑定 → q 绑定的 binding_config 合并进 p 的
--      那条绑定（q 同名键覆盖，与行 config 同口径）、物理删除 q 的绑定。
--      p.scope='GLOBAL' → 物理删除 q 的绑定（全局行对所有路由生效，绑定即双跑）。
--   ③ q 行物理删除；gw_plugin_group_item 里 member_plugin_id = q.id 的成员：
--      分组未包含 p → 改指 p，已包含 → 删该成员行（UNIQUE (group_plugin_id,
--      member_plugin_id) 挡重复成员，故先改指后删）。
--   ④ 孤儿 '-post' 行（无基础行）：plugin_id 去后缀；plugin_name 去掉「（后置）」
--      后缀，改名后与现存行重名（uk_plugin_name）则保留原名；status / scope /
--      sort_order / 绑定不动。
--   ⑤ 删 plugin_phase 列与 idx_plugin_scope_phase，建 idx_plugin_scope_sort
--      (scope, sort_order)；sort_order 列注释改单链口径。
--
-- 滚动升级注意：列删除后旧版网关的配置轮询会报「列不存在」，只影响其配置同步
-- （继续用内存里最后一份配置转发），须在 admin 升级后立刻升级网关。
--
-- 为何新增迁移而非改历史文件：V1.0.0 种子 10.2（-7…-10 四行）与 V1.3.3
-- （metrics-post）已在存量环境应用，就地编辑会破坏 Flyway checksum（照 V1.3.4 /
-- V1.5.2 / V1.6.1 前例 fix-forward）。新库按序执行到本迁移后同样收敛：种子成对行
-- 被合并掉，迁移结束时库里不残留任何 plugin_id LIKE '%-post' 的未删除行。
-- 语句尽量可重入（IF EXISTS / WHERE 限定 is_deleted=0 与 LIKE '%-post'，合并步骤
-- 在 q 行删除后自然收敛为零行 no-op）。
-- ============================================================================

-- ① 成对合并：config 并集（q 同名键覆盖）+ 合并启用语义 + 版本号 +1
UPDATE gw_plugin p
SET config         = p.config || q.config,
    status         = CASE
                         WHEN p.plugin_id = 'cache' THEN
                             CASE WHEN p.status = 'ENABLED' AND q.status = 'ENABLED'
                                      THEN 'ENABLED' ELSE 'DISABLED' END
                         ELSE CASE WHEN p.status = 'ENABLED' OR q.status = 'ENABLED'
                                       THEN 'ENABLED' ELSE p.status END
                     END,
    config_version = p.config_version + 1
FROM gw_plugin q
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0;

-- ②a ROUTE 作用域 p：该路由尚无 p 的绑定 → q 的绑定就地改指（保留 id 与 sort_order）

UPDATE gw_route_plugin_binding b
SET plugin_id = p.id
FROM gw_plugin q,
     gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0
  AND p.scope = 'ROUTE'
  AND b.plugin_id = q.id
  AND b.is_deleted = 0
  AND NOT EXISTS (SELECT 1
                  FROM gw_route_plugin_binding pb
                  WHERE pb.route_id = b.route_id
                    AND pb.plugin_id = p.id
                    AND pb.is_deleted = 0);

-- ②b ROUTE 作用域 p：该路由已有 p 的绑定 → q 绑定的 binding_config 合并进 p 的绑定
--（q 同名键覆盖）；q 的绑定随后由 ③ 物理删除
UPDATE gw_route_plugin_binding pb
SET binding_config = COALESCE(pb.binding_config, '{}'::jsonb)
                     || COALESCE(qb.binding_config, '{}'::jsonb)
FROM gw_route_plugin_binding qb,
     gw_plugin q,
     gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0
  AND p.scope = 'ROUTE'
  AND qb.plugin_id = q.id
  AND qb.is_deleted = 0
  AND pb.route_id = qb.route_id
  AND pb.plugin_id = p.id
  AND pb.is_deleted = 0;

-- ③ q 剩余绑定物理删除：GLOBAL 作用域 p 的全部绑定（②a/②b 已处理 ROUTE 作用域，
-- 此处对 ROUTE p 为零行 no-op，重复执行安全）
DELETE FROM gw_route_plugin_binding b
USING gw_plugin q,
      gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0
  AND b.plugin_id = q.id
  AND b.is_deleted = 0;

-- ③ 分组成员：分组未包含 p → 改指 p（NOT EXISTS 防 UNIQUE 冲突）；已包含 → 删成员行
UPDATE gw_plugin_group_item gi
SET member_plugin_id = p.id
FROM gw_plugin q,
     gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0
  AND gi.member_plugin_id = q.id
  AND NOT EXISTS (SELECT 1
                  FROM gw_plugin_group_item gp
                  WHERE gp.group_plugin_id = gi.group_plugin_id
                    AND gp.member_plugin_id = p.id);

DELETE FROM gw_plugin_group_item gi
USING gw_plugin q,
      gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0
  AND gi.member_plugin_id = q.id;

-- ④ 孤儿 '-post' 行（无基础行）：plugin_id 去后缀；plugin_name 去「（后置）」后缀，
-- 改名后与现存未删除行重名则保留原名（uk_plugin_name 为 is_deleted=0 部分唯一索引）
UPDATE gw_plugin q
SET plugin_id   = left(q.plugin_id, length(q.plugin_id) - 5),
    plugin_name = CASE
                      WHEN q.plugin_name NOT LIKE '%（后置）' THEN q.plugin_name
                      WHEN EXISTS (SELECT 1
                                   FROM gw_plugin other
                                   WHERE other.plugin_name =
                                         left(q.plugin_name, char_length(q.plugin_name) - 4)
                                     AND other.is_deleted = 0
                                     AND other.id <> q.id) THEN q.plugin_name
                      ELSE left(q.plugin_name, char_length(q.plugin_name) - 4)
                  END
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND NOT EXISTS (SELECT 1
                  FROM gw_plugin p
                  WHERE p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
                    AND p.is_deleted = 0);

-- ③ 收尾：q 行物理删除（①② 已合并完的成对行；孤儿行已被上面的 NOT EXISTS 排除）
DELETE FROM gw_plugin q
USING gw_plugin p
WHERE q.plugin_id LIKE '%-post'
  AND q.is_deleted = 0
  AND p.plugin_id = left(q.plugin_id, length(q.plugin_id) - 5)
  AND p.is_deleted = 0;

-- ⑤ 列与索引
ALTER TABLE gw_plugin DROP COLUMN IF EXISTS plugin_phase;
DROP INDEX IF EXISTS idx_plugin_scope_phase;
CREATE INDEX IF NOT EXISTS idx_plugin_scope_sort ON gw_plugin (scope, sort_order);

COMMENT ON COLUMN gw_plugin.sort_order
    IS '排序值（单链内执行顺序，升序：全局行在外、路由绑定行在内；同值按 id 升序）';
