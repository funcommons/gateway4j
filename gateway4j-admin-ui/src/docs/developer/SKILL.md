---
name: gateway4j
description: 通过 Gateway4j Admin REST API 管理四层路由拓扑（网关 → 域名 → 路径 → 服务）、插件链（钉钉认证、安全水印、限流、缓存等）与实时监控排错。
---

# Gateway4j 网关管理 Skill

## 1. 连接与鉴权

- 管理面基址：`GATEWAY4J_ADMIN_URL`（当前环境：`{{ADMIN_URL}}`）
- OpenAPI 契约：`GET {{ADMIN_URL}}/v1/api-docs`
- 登录换取 Bearer Token：

```bash
TOKEN=$(curl -s -X POST "{{ADMIN_URL}}/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"<ADMIN_PASSWORD>"}' \
  | python3 -c "import sys,json; print(json.load(sys.stdin)['access_token'])")
```

后续所有管理面请求均携带：`Authorization: Bearer $TOKEN`。

## 2. 四层拓扑模型

`网关集群（全局共享链） → 域名节点（DOMAIN） → 路径节点（RULE） → 服务节点（SERVICE）`

| 层级 | `route_type` | `metadata.node_role` | 核心字段 |
|---|---|---|---|
| 域名 | `DISPATCH` | `DOMAIN` | `host`（如 `*`、`*.example.com`）、`path: "/**"` |
| 路径 | `DISPATCH` | `RULE` | `path`（如 `/api/order/**`）、`filters`、`predicates` |
| 服务 | `BACKEND` | `SERVICE` | `upstream_url`（如 `http://10.0.0.11:8080`）、`route_name`（可选） |

> 插件继承规则：按 `全局共享链 → 域名 → 路径 → 服务` 叠加执行，同插件内层覆盖外层。

## 3. 常用操作 API

### 查看拓扑与路由树
```bash
curl -s "{{ADMIN_URL}}/v1/routes" -H "Authorization: Bearer $TOKEN"
curl -s "{{ADMIN_URL}}/v1/routes/topology" -H "Authorization: Bearer $TOKEN"
```

### 创建并发布服务节点
```bash
# 1) 创建服务
curl -s -X POST "{{ADMIN_URL}}/v1/routes" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"route_name":"order-svc","route_type":"BACKEND","upstream_url":"http://10.0.0.11:8080","metadata":{"node_role":"SERVICE"},"remark":"订单服务"}'

# 2) 发布生效（触发 Redis 热更新，数据面秒级生效）
curl -s -X POST "{{ADMIN_URL}}/v1/routes/{id}/publish" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"change_description":"上线订单服务"}'
```

### 查询 / 配置节点插件
```bash
# 查询内置插件 Schema（含必填项与默认值）
curl -s "{{ADMIN_URL}}/v1/plugins/builtin-types/{pluginId}/schema" -H "Authorization: Bearer $TOKEN"

# 查询某节点已绑定的插件
curl -s "{{ADMIN_URL}}/v1/routes/{routeId}/plugins" -H "Authorization: Bearer $TOKEN"

# 更新绑定配置
curl -s -X PUT "{{ADMIN_URL}}/v1/routes/{routeId}/plugins/{bindingId}" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"binding_config":"{\"enabled\":true}"}'
```

### 监控与错误日志排错
```bash
# 路由流量汇总（Prometheus / Redis）
curl -s "{{ADMIN_URL}}/v1/monitor/routes/traffic-summary" -H "Authorization: Bearer $TOKEN"

# 最近错误日志（支持 level / app / keyword 过滤）
curl -s "{{ADMIN_URL}}/v1/monitor/error-logs?limit=50" -H "Authorization: Bearer $TOKEN"

# 按 trace_id 查看完整链路日志
curl -s "{{ADMIN_URL}}/v1/monitor/trace-logs/{traceId}" -H "Authorization: Bearer $TOKEN"
```

## 4. 安全与变更规范

1. **已发布节点只读**：修改已发布路由前需先调用 `POST /v1/routes/{id}/offline` 下线，改完后再 `publish`。
2. **禁止在 URL 或日志中泄露密钥**：钉钉 `appSecret`、`jwtSecret` 等敏感字段仅通过请求体传递并由服务端 AES-256-GCM 加密落库。
3. **变更前先导出备份**：批量变更前先调用 `GET /v1/routes/export` 备份拓扑 JSON。
