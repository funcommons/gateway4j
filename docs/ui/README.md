# 管理界面（v2）事实源

> **本文档为 v2 界面当前事实源；历史方案见 `docs/archive/ui-v2/`**（界面重构方案 / v2 优化建议 / 实施契约 S1–S29 过程账本 / 巡检报告，均为只读历史，不再作为参考依据）。
> 基线：2026-12-18 `eceb7d3`（fc-web-sdk 壳 + 开发者门户）及当时工作树；路由与导航以 `gateway4j-admin-ui/src/router/index.ts` 与 `src/layouts/LayoutV2.vue` 为准，页面增删请同步本文。

## 1. 当前路由表

来源：`gateway4j-admin-ui/src/router/index.ts:5-23`（createWebHistory，全部挂在 `/v2` 下，`meta.requireAuth`）。

| 路径 | 名称 | 组件 | 说明 |
|---|---|---|---|
| `/login` | Login | `views-v2/auth/Login.vue` | 登录页 |
| `/` | — | — | 重定向 `/v2/routes/topology` |
| `/v2` | — | `layouts/LayoutV2.vue` | 布局壳，`meta.requireAuth: true`；`''` 子路径重定向拓扑页 |
| `/v2/routes/topology` | V2RouteTopology | `views-v2/routes/Topology.vue` | 路由拓扑（4 层树 + 画布，`meta.fullBleed`） |
| `/v2/routes` | — | — | **重定向到拓扑页**（路由列表已并入拓扑；`views-v2/routes/List.vue` 仍在仓库但未挂载路由） |
| `/v2/plugins` | V2PluginList | `views-v2/plugins/List.vue` | 插件管理列表 |
| `/v2/plugins/editor/:id?` | V2PluginEditor | `views-v2/plugins/Editor.vue` | 插件编辑器（`id` 可选 = 新建） |
| `/v2/monitor` | V2Monitor | `views-v2/monitor/Monitor.vue` | 监控大盘 |
| `/v2/developer` | — | — | 重定向 `/v2/developer/api-docs` |
| `/v2/developer/api-docs` | V2DeveloperApiDocs | `views-v2/developer/ApiDocs.vue` | 在线 API 文档（开发者门户，2026-12-18 新增） |
| `/v2/developer/skill` | V2DeveloperSkill | `views-v2/developer/SkillDocs.vue` | SKILL 文档页（渲染 `src/docs/developer/SKILL.md`） |
| `/:pathMatch(.*)*` | NotFound | `views-v2/error/NotFound.vue` | 404 |

路由守卫：`beforeEach` 首次调用先 `auth.init()`；`meta.requireAuth` 且未登录 → 跳 `/login?redirect=<fullPath>`。页面标题经 `afterEach` 用 `meta.title` 的 i18n key 动态设置（静态扫描会误报这些 key 未使用）。

## 2. 导航结构

来源：`gateway4j-admin-ui/src/layouts/LayoutV2.vue:123-157`（侧栏 `navItems`）。

- **3 个主页面**：路由拓扑（`/v2/routes/topology`）、插件管理（`/v2/plugins`）、监控大盘（`/v2/monitor`）。
- **开发者分组 2 个叶子**：在线 API 文档（`/v2/developer/api-docs`）、SKILL（`/v2/developer/skill`）。
- `/v2/plugins/editor` 激活时高亮「插件管理」。
- 没有第 5 个一级页；`v2.nav.pluginChain` / `v2.nav.pluginEditor` 等 locale 键为旧导航残留（勿新增引用）。

## 3. 鉴权模型

- **YML 单管理员**：`gateway4j.admin.username/password`（env `GATEWAY4J_ADMIN_USERNAME/PASSWORD`，明文或 BCrypt，见 `gateway4j-admin-boot/src/main/resources/application.yml:221-223`）。
- **无前端权限矩阵**：`src/composables/usePermission.ts` 恒定返回 `auth.isLogin`；路由 `meta` 无 `permission` 字段。文档与代码不得再引用 RBAC / 权限码 / 用户角色表（历史归档除外）。
- 登录态与 token 由 `src/store/auth.ts` 管理（admin `/v1/auth` 端点，统一 ApiResponse 信封，token 在 `data.access_token`）。

## 4. 端口与代理

| 环境 | 端口 | 说明 |
|---|---|---|
| admin-boot（Servlet/Tomcat） | 9301 | REST API（`/v1/**`） |
| gateway-boot（Reactive/Netty） | 9300 | 数据面 |
| admin-ui dev（Vite） | 9302 | `/v1` 与 `/api/logs` 代理到 `http://localhost:9301`（`vite.config.ts:10-15`） |
| docker-compose 宿主机 | 19300 / 19301 | gateway / admin（`deploy/docker-compose.yml:139-140,184-185`） |

常用脚本（`gateway4j-admin-ui/package.json`）：`dev` / `build`（`vue-tsc -b && vite build`）/ `preview` / `test`（vitest）/ `lint` / `type-check` / `check:permissions` / `check:contract`。没有 `verify`、`build:lib`。测试入口 `vitest.workspace.ts`（app + sdk 两个 project）；E2E 用 `playwright.regression.config.ts`（`e2e-regression`，baseURL 9302）与 `playwright.gateway.config.ts`（纯 API）。

## 5. 目录结构（前端关键路径）

```
gateway4j-admin-ui/
├── src/
│   ├── router/index.ts            # 路由表（§1）
│   ├── layouts/LayoutV2.vue       # 唯一布局壳（侧栏导航 + 头部）
│   ├── views-v2/                  # 全部页面（auth/ routes/ plugins/ monitor/ developer/ error/）
│   │   ├── routes/Topology.vue    # 拓扑主页面
│   │   ├── plugins/               # List.vue / Editor.vue / components/（PlacementConfigDialog、PluginGuideDrawer、RoutePluginPanel 等）
│   │   ├── monitor/               # Monitor.vue + components/（RecentErrorLogsCard 等）
│   │   └── developer/             # ApiDocs.vue / SkillDocs.vue
│   ├── components/sdk/            # fc-web-sdk 组件库（README.md 为组件用法说明）
│   ├── docs/                      # 产品内文档（§6）
│   ├── locales/zh-CN.ts / en-US.ts
│   ├── composables/usePermission.ts
│   └── store/auth.ts
├── e2e-regression/                # Playwright 回归 + visual.spec.ts-snapshots/
├── e2e-gateway/                   # 网关数据面 E2E（纯 API）
└── vite.config.ts                 # 9302 + 代理
```

## 6. 产品内文档体系

放在 `gateway4j-admin-ui/src/docs/`，随产品渲染，**不与 `docs/` 仓库级文档混放**：

- **插件配置指南**：`src/docs/plugins/<plugin-id>.md`（文件名 = `BuiltinPluginTypeRegistry` 的类型键；`_default.md` 兜底），由 `src/utils/pluginGuides.ts` 按 pluginId 加载，渲染于插件编辑器/位置配置弹窗里的 `PluginGuideDrawer`。渲染器仅支持 h1–h3、表格、列表、引用、围栏代码、粗体/行内码（不支持链接、图片、h4、嵌套列表）。目前已覆盖 cache / dingtalk / jwt / rate-limiter / security / watermark + `_default`；部分篇目字段与后端实现对齐工作仍在进行（以 `docs/reference/plugin-development.md` §3 清单为后端事实源）。
- **AI Agent SKILL**：`src/docs/developer/SKILL.md`，渲染于 `/v2/developer/skill` 页（供复制/下载）。

## 7. 视觉基线现状

- 基线位置：`gateway4j-admin-ui/e2e-regression/visual.spec.ts-snapshots/`，共 **8 张 `*-chromium-darwin.png`**（login-page light/dark、dashboard light/dark、routes-list、route-canvas、builtin-plugins、settings）。
- **部分页面已失效待修**：`visual.spec.ts` 仍 goto `/v2/routes/canvas/-100`、`/v2/plugins/chain`、`/v2/settings` 等已删除/重定向路径（现在落 404），`GW_VISUAL=1` 运行会失败；基线覆盖页与当前 3+2 页面不匹配。运行方式与重制计划见 `docs/operations/visual-regression.md`。
- Playwright 版本：`@playwright/test ^1.61.1`（本地实装 1.61.1）。

## 8. 历史文档

- `docs/archive/ui-v2/`：界面重构方案、gateway4j-v2 优化建议、实施契约（S1–S29 过程账本）、巡检/裁决记录——只读历史，其中的路由表/权限/页面清单均已过期。
- 仓库级 `CLAUDE.md` 中「极简 4 页导航」的说法已过期，以本文 §2 为准。
