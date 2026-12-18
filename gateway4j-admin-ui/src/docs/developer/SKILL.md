---
name: gateway4j
description: 通过 Gateway4j Admin REST API 管理四层路由拓扑（网关 → 域名 → 路径 → 服务）、插件链（钉钉认证、安全水印、限流、缓存等）与实时监控排错。
---

# Gateway4j 网关管理 Skill

## 1. 连接与鉴权

- 管理面基址：`GATEWAY4J_ADMIN_URL`（当前环境：`{{ADMIN_URL}}`）
- OpenAPI 契约：`GET {{ADMIN_URL}}/v1/api-docs`
- 登录换取 Bearer Token（响应为统一信封，token 在 `data` 内）：

```bash
TOKEN=$(curl -s -X POST "{{ADMIN_URL}}/v1/auth/login" \
  -H "Content-Type: application/json" \
  -d '{"username":"admin","password":"<ADMIN_PASSWORD>"}' \
  | python3 -c "
import sys, json
body = json.load(sys.stdin)
assert body.get('code') == 0, body
print(body['data']['access_token'])")
```

后续所有管理面请求均携带：`Authorization: Bearer $TOKEN`。

## 2. 四层拓扑模型

`网关共享段（插件） → 域名节点（DISPATCH/DOMAIN） → 路径节点（DISPATCH/RULE） → 服务节点（BACKEND/SERVICE）`

| 层级 | `route_type` | `metadata.node_role` | 核心字段 |
|---|---|---|---|
| 域名 | `DISPATCH` | `DOMAIN` | `host`（如 `*`、`*.example.com`）、`path: "/**"` |
| 路径 | `DISPATCH` | `RULE` | `path`（如 `/api/order/**`）、`filters`、`predicates` |
| 服务 | `BACKEND` | `SERVICE` | `upstream_url`（如 `http://10.0.0.11:8080`）、`route_name`（可选） |

> 插件继承规则：按 `网关共享段 → 域名 → 路径 → 服务` 叠加执行，**同一插件定义**内层位置的生效配置覆盖外层。
> 挂载规则：`parent_route_id` 只建立树嵌套；**实际分发连线来自分发条件**（`gw_route_condition`，即 `POST /v1/routes/{父id}/conditions`）——子节点不挂条件就是拓扑孤立节点，父分发不会向其转发流量。

## 3. 常用操作 API

### 查看拓扑与路由树
```bash
curl -s "{{ADMIN_URL}}/v1/routes" -H "Authorization: Bearer $TOKEN"
curl -s "{{ADMIN_URL}}/v1/monitor/topology" -H "Authorization: Bearer $TOKEN"
```

### 创建并发布服务节点（四层正确姿势）
```bash
# 0) 域名/路径分发节点已存在时省略；此处假设父分发节点 id = $PARENT_ID
# 1) 创建服务节点：必须带 parent_route_id（树嵌套）
curl -s -X POST "{{ADMIN_URL}}/v1/routes" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"route_name":"order-svc","route_type":"BACKEND","upstream_url":"http://10.0.0.11:8080","parent_route_id":"'"$PARENT_ID"'","metadata":{"node_role":"SERVICE"},"remark":"订单服务"}'
# 记下响应 data 中的 id -> $SVC_ID

# 2) 在父分发上挂条件（拓扑连线 + 实际分流的唯一来源，缺此步 = 孤立节点不分流）
curl -s -X POST "{{ADMIN_URL}}/v1/routes/$PARENT_ID/conditions" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"condition_type":"PATH","operator":"CONTAINS","condition_key":"/api/order","condition_value":"/api/order","target_route_id":"'"$SVC_ID"'","priority":1}'

# 3) 发布生效（触发 Redis 热更新，通常秒级生效）
curl -s -X POST "{{ADMIN_URL}}/v1/routes/$SVC_ID/publish" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"change_description":"上线订单服务"}'
```

### 查询 / 配置节点插件
```bash
# 查询内置插件 Schema（含必填项与默认值）
curl -s "{{ADMIN_URL}}/v1/plugins/builtin-types/{pluginId}/schema" -H "Authorization: Bearer $TOKEN"

# 查询某节点已绑定的插件
curl -s "{{ADMIN_URL}}/v1/routes/{routeId}/plugins" -H "Authorization: Bearer $TOKEN"

# 更新绑定配置（位置覆盖，浅合并进生效配置）
curl -s -X PUT "{{ADMIN_URL}}/v1/routes/{routeId}/plugins/{bindingId}" \
  -H "Authorization: Bearer $TOKEN" -H "Content-Type: application/json" \
  -d '{"binding_config":"{\"enabled\":true}"}'
```

插件放置索引：路由段绑定 `POST/PUT/DELETE /v1/routes/{id}/plugins[/{bindingId}]`（body 传插件定义行 id `plugin_id` 与可选 `binding_config`）；网关共享段 `GET/POST /v1/plugins/global-chain`、`PUT/DELETE /v1/plugins/global-chain/{bindingId}`、`PUT /v1/plugins/global-chain/sort`。字段与信封细节见仓库 `docs/reference/api-contract.md`，插件位置模型与配置合并规则见 `docs/reference/plugin-development.md`。

### 监控与错误日志排错
```bash
# 路由流量汇总（Prometheus / Redis）
curl -s "{{ADMIN_URL}}/v1/monitor/routes/traffic-summary" -H "Authorization: Bearer $TOKEN"

# 最近错误日志（level 缺省 ERROR，可选 ERROR/WARN/ALL；limit 1~200，缺省 50）
curl -s "{{ADMIN_URL}}/v1/monitor/error-logs?limit=50" -H "Authorization: Bearer $TOKEN"

# 按 trace_id 查看完整链路日志
curl -s "{{ADMIN_URL}}/v1/monitor/trace-logs/{traceId}" -H "Authorization: Bearer $TOKEN"
```

## 4. 安全与变更规范

1. **已发布节点只读**：修改已发布路由前需先调用 `POST /v1/routes/{id}/offline` 下线，改完后再 `publish`。
2. **禁止在 URL 或日志中泄露密钥**：钉钉 `appSecret`、`jwtSecret` 等敏感字段仅通过请求体传递并由服务端 AES-256-GCM 加密落库。
3. **变更前先导出备份**：批量变更前先调用 `GET /v1/routes/export` 备份拓扑 JSON。
