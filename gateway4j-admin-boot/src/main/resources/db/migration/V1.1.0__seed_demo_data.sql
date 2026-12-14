-- ============================================================================
-- V1.1.0__seed_demo_data.sql
-- 示例路由、分发条件与插件绑定（无用户/角色表，管理员账密由 application.yml 配置）
-- ============================================================================

-- 1. 示例路由
INSERT INTO gw_route (id, route_name, route_type, path, upstream_url, status, parent_route_id, sort_order, remark)
VALUES
  (-100, 'api_gateway',     'DISPATCH', '/api/**',         NULL,                    'PUBLISHED', NULL, 1,  'API 网关总入口，按路径前缀分发到各微服务'),
  (-101, 'user_service',    'BACKEND',  '/api/user/**',    'http://localhost:8081', 'PUBLISHED', -100, 1,  '用户中心微服务'),
  (-102, 'order_service',   'BACKEND',  '/api/order/**',   'http://localhost:8082', 'PUBLISHED', -100, 2,  '订单微服务'),
  (-103, 'product_service', 'BACKEND',  '/api/product/**', 'http://localhost:8083', 'PUBLISHED', -100, 3,  '商品微服务'),
  (-104, 'payment_service', 'BACKEND',  '/api/pay/**',     'http://localhost:8084', 'DRAFT',     -100, 4,  '支付微服务（开发中）'),
  (-105, 'static_assets',   'BACKEND',  '/static/**',      'http://localhost:3000', 'PUBLISHED', NULL, 10, '静态资源代理'),
  (-106, 'internal_api',    'DISPATCH', '/internal/**',    NULL,                    'DRAFT',     NULL, 20, '内部 API 分发（开发中）')
ON CONFLICT (id) DO NOTHING;

-- 2. 分发条件
DELETE FROM gw_route_condition WHERE route_id = -100;
INSERT INTO gw_route_condition (route_id, target_route_id, condition_type, operator, condition_key, condition_value, priority)
VALUES
  (-100, -101, 'PATH', 'CONTAINS', '/api/user',    '/api/user',    1),
  (-100, -102, 'PATH', 'CONTAINS', '/api/order',   '/api/order',   2),
  (-100, -103, 'PATH', 'CONTAINS', '/api/product', '/api/product', 3),
  (-100, -104, 'PATH', 'CONTAINS', '/api/pay',     '/api/pay',     4);

-- 3. 路由段插件绑定（单链位置模型：仅对 -101 覆盖限流参数，-5 logging 已在共享段生效）
DELETE FROM gw_route_plugin_binding WHERE route_id = -101 AND is_deleted = 0;
INSERT INTO gw_route_plugin_binding (route_id, plugin_id, sort_order, binding_config)
VALUES
  (-101, -3, 1, '{"max_requests": 100, "window_seconds": 60}'::jsonb);

-- 4. 启用常用可观测内置插件
UPDATE gw_plugin SET status = 'ENABLED' WHERE plugin_id IN ('logging', 'tracing');

-- 5. 校准绑定表序列
SELECT setval(
    pg_get_serial_sequence('gw_route_plugin_binding', 'id'),
    GREATEST((SELECT COALESCE(MAX(id), 0) FROM gw_route_plugin_binding), 1));
