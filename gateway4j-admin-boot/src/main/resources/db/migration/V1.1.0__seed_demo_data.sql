-- ============================================================================
-- V1.1.0__seed_demo_data.sql
-- 四层模型示例数据：网关 → 域名 → 路径/条件 → 服务
-- ============================================================================

-- 1. 示例节点（域名 / 路径条件 / 服务）
INSERT INTO gw_route (id, route_name, route_type, host, path, upstream_url, status, parent_route_id, sort_order, remark, metadata)
VALUES
  -- 域名节点（DOMAIN）
  (-100, 'api.example.com',    'DISPATCH', 'api.example.com',    '/**',            NULL,                    'PUBLISHED', NULL, 0, '业务 API 主域名入口',       '{"node_role":"DOMAIN"}'::jsonb),
  (-101, '*.demo.example.com', 'DISPATCH', '*.demo.example.com', '/**',            NULL,                    'PUBLISHED', NULL, 1, '泛域名演示入口',           '{"node_role":"DOMAIN"}'::jsonb),

  -- 路径/条件节点（RULE）
  (-201, '/api/user/**',       'DISPATCH', NULL,                 '/api/user/**',   NULL,                    'PUBLISHED', -100, 0, '用户中心接口路径',         '{"node_role":"RULE"}'::jsonb),
  (-202, '/api/order/**',      'DISPATCH', NULL,                 '/api/order/**',  NULL,                    'PUBLISHED', -100, 1, '订单接口路径（仅 GET/POST）', '{"node_role":"RULE"}'::jsonb),
  (-203, '/api/pay/**',        'DISPATCH', NULL,                 '/api/pay/**',    NULL,                    'DRAFT',     -100, 2, '支付接口路径（开发中）',    '{"node_role":"RULE"}'::jsonb),
  (-204, '/demo/**',           'DISPATCH', NULL,                 '/demo/**',       NULL,                    'PUBLISHED', -101, 3, '演示路径（复用订单服务）',  '{"node_role":"RULE"}'::jsonb),

  -- 服务节点（SERVICE，纯上游目标，无 path）
  (-301, 'user_service',       'BACKEND',  NULL,                 NULL,             'http://localhost:8081', 'PUBLISHED', -201, 0, '用户中心微服务',           '{"node_role":"SERVICE"}'::jsonb),
  (-302, 'order_service',      'BACKEND',  NULL,                 NULL,             'http://localhost:8082', 'PUBLISHED', -202, 1, '订单微服务（多路径复用）',  '{"node_role":"SERVICE"}'::jsonb),
  (-303, 'payment_service',    'BACKEND',  NULL,                 NULL,             'http://localhost:8084', 'DRAFT',     -203, 2, '支付微服务（开发中）',      '{"node_role":"SERVICE"}'::jsonb),
  (-304, 'search_service',     'BACKEND',  NULL,                 NULL,             'http://localhost:8085', 'DRAFT',     NULL, 3, '游离搜索服务（待拖线接入）','{"node_role":"SERVICE"}'::jsonb)
ON CONFLICT (id) DO NOTHING;

-- 2. 连线关系（域名 → 路径/条件 → 服务）
DELETE FROM gw_route_condition WHERE route_id IN (-100, -101, -201, -202, -203, -204);
INSERT INTO gw_route_condition (route_id, target_route_id, condition_type, operator, condition_key, condition_value, priority)
VALUES
  (-100, -201, 'PATH', 'CONTAINS', '/api/user',  '/api/user',  1),
  (-100, -202, 'PATH', 'CONTAINS', '/api/order', '/api/order', 2),
  (-100, -203, 'PATH', 'CONTAINS', '/api/pay',   '/api/pay',   3),
  (-101, -204, 'PATH', 'CONTAINS', '/demo',      '/demo',      1),
  (-201, -301, 'PATH', 'CONTAINS', '/api/user',  '/api/user',  1),
  (-202, -302, 'PATH', 'CONTAINS', '/api/order', '/api/order', 1),
  (-203, -303, 'PATH', 'CONTAINS', '/api/pay',   '/api/pay',   1),
  (-204, -302, 'PATH', 'CONTAINS', '/demo',      '/demo',      1);

-- 3. 示例 SCG 过滤器与谓词
DELETE FROM gw_route_filter WHERE route_id IN (-201, -202);
INSERT INTO gw_route_filter (route_id, definition, sort_order)
VALUES
  (-201, 'StripPrefix=1', 0);

DELETE FROM gw_route_predicate WHERE route_id IN (-202);
INSERT INTO gw_route_predicate (route_id, definition, sort_order)
VALUES
  (-202, 'Method=GET,POST', 0);

-- 4. 节点级插件绑定（-201 用户路径挂载限流插件）
DELETE FROM gw_route_plugin_binding WHERE route_id = -201 AND is_deleted = 0;
INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config)
VALUES
  (-201, -3, 1, '{"max_requests": 100, "window_seconds": 60}'::jsonb);

-- 5. 启用常用可观测内置插件
UPDATE gw_plugin SET status = 'ENABLED' WHERE plugin_id IN ('logging', 'tracing');

-- 6. 校准绑定表序列
SELECT setval(
    pg_get_serial_sequence('gw_route_plugin_binding', 'id'),
    GREATEST((SELECT COALESCE(MAX(id), 0) FROM gw_route_plugin_binding), 1));
