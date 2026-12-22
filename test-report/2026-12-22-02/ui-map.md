# gateway4j UI map — regression prep 2026-12-21-01

Scratch: `/tmp/gw4j-regression-20261221/` (probe.js / probe2.js / probe3.js, `state.json`, `probe/*.json`, `baseline.json`).
Evidence: `/Users/justin/codes/funcommons/gateway4j/test-report/2026-12-21-01/evidence/` (`00-smoke/` holds all prep screenshots; `baseline.json` beside it).
Env: admin 9301 UP, gateway 9300 UP, vite 9302 UP, pg-17 up. Load avg ~50–70: use generous timeouts (nav 60–90s, waits 3–9s after domcontentloaded).

## Login (Playwright, browser only — never curl login)
- `http://localhost:9302/login`. Inputs: first `input:not([type=password]):not([type=checkbox])` = username, `input[type=password]` = password. `remember` checkbox defaults checked. Button text `登录` (`getByRole('button',{name:/登\s*录|Login/i})`).
- Fill `admin` / `admin123`, click 登录, `waitForURL(/\/v2\//)` (lands `/v2/routes/topology`). Login page has only 2 buttons: `语言`, `登录`; headings `Gateway4j`, `欢迎回来`. Screenshot `01-auth-shell/login-page.png`, post-login `00-smoke/after-login.png`.
- localStorage keys: `gw4j_token` (JWT Bearer, 2h), `gw4j_refresh` (JWT, single-use, rotated on every refresh), `gw4j:ui-layout:route-topology`.
- **QUIRK — refresh rotation kills saved state**: on every full reload/boot (`auth.init()`), if `user` is null it calls `POST /v1/auth/refresh`; backend rotates the refresh token and revokes the family on replay (10211). A `storageState` saved right after login is stale after the first navigation → next run gets `401 /v1/auth/refresh` → logout + kicked (`auth-kicked`, "登录已过期" style alert). **Do one fresh UI login per run** (do not trust `state.json` across runs; probe2/3 both did fresh login). Limit 10/min/IP, single active session (a new login revokes the previous family).
- Rate limit note: our prep performed 3 logins total (04:20:52, 04:25, 04:26 UTC) spaced minutes apart; keep test agents' logins spaced.

## Navigation between pages
- Left sidebar `aside.fc-sidebar` (Element Plus `el-menu[role=menubar]`): `li[role=menuitem]` with `span.app-menu-item__label` texts: `路由拓扑` (→/v2/routes/topology), `插件管理` (→/v2/plugins), `监控大盘` (→/v2/monitor), `开发者` (submenu, expands to `在线 API 文档` →/v2/developer/api-docs and `SKILL` →/v2/developer/skill). Direct URL nav works and is faster.
- Topbar: `v2-lang-switch` (语言, zh-CN↔en-US), `v2-logout` (退出登录). Document title pattern e.g. `路由拓扑 · Gateway4j`.
- Wait anchors: topology `[data-testid="rt-root"]`, plugins `[data-testid="plg-page"]`, monitor `[data-testid="mon-page"]`, api-docs `[data-testid="developer-api-docs"]`, skill `[data-testid="developer-skill"]`, editor `[data-testid="ped-page"]`.

## Page inventory (all reachable, zero console errors, zero 4xx/5xx except noted)
### /v2/routes/topology (shot `topology.png`, `topology-node-selected.png`)
- Toolbar/header: `rt-root`, `rt-canvas`, `rt-toolbar`, `rt-palette`, `rt-create`, `rt-create-rule`, `rt-create-service`, `rt-export-json`, `rt-view-yml`, `rt-import-json`, `rt-pending-publish-btn` (text `待发布 (3)`), `rt-who-input`, `rt-who-method`, `rt-who-go`, `rt-sync-chip`, `topo-auto-layout`, `topo-zoom-toolbar/-in/-out/-fit/-level/-hint`, `topo-status-tag`, `topo-draft-tag` (conditional).
- Nodes: `topo-node-gateway`, `topo-node-add-gateway`, `topo-node-dispatch-<id>`, `topo-node-backend-<id>`, `topo-node-add-<key>`, `topo-remark-<id>`, `topo-resize-*`, `topo-port-out-dispatch-<id>`, `topo-diag-count-<id>`, `topo-predicate-count-<id>`, `topo-filter-count-<id>`, `topo-plugin-count-gw`, `topo-plugin-count-<id>`, `topo-route-plugins-<id>`. Edges: `topo-edge-<from>-<to>`, `topo-edge-del-<from>-<to>`, `topo-edge-gw-<id>`.
- Seed node keys: gateway; dispatch `--100,--101,--201,--202,--203,--204,2133463966228357122,2133464057878093826,2133489790939701249`; backend `--301,--302,--303,--304,2133464170897809410,2133490912433676289`.
- Side panel `rt-side` (selecting a route node): sections container `rt-sections`; collapsible buttons `rt-tab-overview` (概览), `rt-tab-predicates` (准入条件 — only for rule/path nodes; predicate panel `rt-predicate-panel`, rows `rfp-pred-row-*`), `rt-tab-filters` (过滤器 — `rt-filter-panel`, `rfp-empty`, `rfp-add`, `rfp-row-*`, `rfp-edit-*`, `rfp-del-*`), `rt-tab-plugins` (插件 — route segment `rpp-panel`, `rpp-route-segment`, `rpp-card-<bindingId>`, `rpp-drag-*`, `rpp-placecfg-*`, `rpp-unbind-*`, `rpp-switch-<pluginId>`, `rpp-add`, `rpp-route-empty`). Plus `route-version-panel` / `route-version-toggle` (历史版本, currently "暂无历史发布版本").
- Overview panel `rt-overview`: `rt-overview-name/-status/-type/-host/-path/-upstream/-actions`, `rt-overview-probe` (测活, backend nodes only), `rt-overview-probe-result`, edit fields `rt-overview-input-name/-host/-path/-upstream`, `rt-overview-save`, `rt-shadow-warn`/`rt-shadow-msg-*`.
- Per-node action buttons `rt-act-<key>`: PUBLISHED = `rt-act-offline` (下线) + `rt-act-copy` (复制配置) [read-only text bans: "已发布状态为只读，如需修改请先下线"]; DRAFT (-203) = `rt-act-quickPublish` (发布) + `rt-act-copy` + `rt-act-delete` (删除). Gateway node side shows shared chain panel `scp-panel` (`scp-count`, `scp-card-{1,2,3,4,5,6,9}`, `scp-placecfg-*`, `scp-remove-*`, `scp-switch-<pluginId>`, `scp-add`, `scp-route-name`, `scp-route-segment`); placeholder `rt-side-placeholder` + `rt-open-shared`.
- Node `-100`: tabs only overview/filters/plugins (no predicates tab, role = host/domain). `-201`/`-202`/`-203`: all 4 tabs. `*` (2133463966228357122) has route-segment plugins bindings 36 (watermark 后置), 37 (dingtalk 前置); `-201` has binding 10 (rate-limiter 前置).
- Dialogs (opened+cancelled in prep, never confirmed):
  - `rt-view-yml` → `rt-yml-dialog` (YAML preview; footer 关闭/复制/下载). Shot `dialog-view-yml.png`.
  - `rt-pending-publish-btn` → **PendingPublishDrawer**, NOT the publish-diff dialog: testids `pending-publish-drawer`, `pending-publish-desc`, `pending-publish-item--203`, `pending-publish-item--303`, `pending-publish-item--304`, `pending-publish-select-all`, `pending-publish-submit`. Shot `dialog-publish-diff.png`.
  - `rt-import-json` → `rid-dialog`, `rid-json`, `rid-pick-file`, `rid-submit`. Shot `dialog-import.png`.
  - Draft node `rt-act-quickPublish` → publish-confirm dialog `rt-publish-diff` (`rt-publish-diff-first` for -203 first publish, `rt-publish-diff-list` 7 items, `rt-publish-desc`, `rt-publish-confirm`); cancelling closes it cleanly. Shot `dialog-publish-diff-203.png`. `rt-publish-confirm` is the ONLY mutating click here.
- Other overlays: `rt-skeleton`, `rt-empty`/`rt-empty-create`, `rt-dryrun-overlay`, `rt-undo-bar`/`rt-layout-undo`/`rt-undo-*`, `rt-layout-sync`.

### /v2/plugins (shot `plugins-list.png`)
- `plg-page`, `plg-table-view`, `plg-view-toggle` (分组视图), `plg-pagination`, `plg-page`, `plg-create` (新建插件), `plg-open-shared` (配置插件链（共享段）), filters `plg-f-keyword/-type/-status/-placement`. Button groups: type 全部/内置/JAR 包/Groovy/分组; status 已启用/已停用/已卸载; placement 在共享段/有路由段/未放置.
- Rows (9): `plg-row-<id>`, `plg-name-*`, `plg-pid-*`, `plg-type-*`, `plg-status-*`, `plg-stage-*`, `plg-placement-*`, `plg-act-edit-*`, `plg-act-enable-*` / `plg-act-disable-*`, `plg-act-delete-*`. Heading `插件管理`. Action buttons per row: 编辑 / 停用|启用 / 删除 (disabled builtins have no delete).

### /v2/plugins/editor/<id> (shots `plugin-editor--21-builtin.png`, `plugin-editor-2133041391103598594.png`)
- `ped-page`; load error `ped-load-error`; skeleton `ped-skeleton`; when loaded: `ped-tabs`, `ped-f-name`, `ped-f-plugin-id`, `ped-f-type`, `ped-placement`, `ped-f-remark`, `ped-config-mode` (`ped-config-mode-form` / `ped-config-mode-json`), `ped-config-form`, `ped-config-guide`, `bypass-rules-editor`, `bypass-toggle` (动态放行/跳过条件), `ped-cancel`, `ped-save`, `ped-stage-<pluginId>`, `ped-f-config`.
- **Non-builtin editor anomaly**: DB has NO active non-builtin plugin; only soft-deleted GROOVY plugin `2133041391103598594` (e2e_bld4_groovy, is_deleted=1) + 5 stale `gw_plugin_groovy` rows. `/v2/plugins/editor/2133041391103598594` renders `ped-load-error` "插件加载失败 插件未找到". Use builtin `-21` (watermark) to test the editor; it renders fully (form mode, 配置指南, bypass editor).

### /v2/monitor (shot `monitor.png`)
- `mon-page`, `mon-autorefresh-switch`, `mon-range-seg` (近1小时/近24小时/近7天), `mon-last-refresh`, `mon-ts-source`, `mon-stream-badge`, `mon-refresh`, `mon-badge-requests/-errors/-routes`.
- KPIs: `mon-kpi-qps`, `mon-kpi-peak`, `mon-kpi-p95`, `mon-kpi-error`, `mon-kpi-hits`, `mon-kpi-connections`. Charts `mon-chart-qps`, `mon-chart-latency`, `mon-donut`/`mon-donut-empty`.
- Cards: `mon-upstream-card` (`mon-up-row--301/--302/--303/--304/2133464170897809410/2133490912433676289`, `mon-up-locate-*`, `mon-up-pbar`, `mon-up-bad`), `mon-slow-card` (`mon-slow-row-*`, `mon-slow-val-*`, `mon-slow-locate-*`).
- Errors: `mon-error-logs`, `mon-err-search`, `mon-err-level`, `mon-err-app`, `mon-err-refresh`. Alert `mon-quantile-fallback`: "Prometheus 分位序列缺失，P50/P95/P99 暂按均值（avg）退化绘制" (expected in dev; not a crash). Upstream probes show baidu/sina 可达, localhost services (8081–8085) 不可达. Live counters 0 requests (idle dev stack).

### /v2/developer/api-docs (shot `developer-api-docs.png`)
- `developer-api-docs`, `api-docs-search`, `api-docs-send`. Headings: `Gateway4j 管理面 API` (86 个接口, 1.0.0), `请求参数`, `请求体（application/json） *`, `返回说明与样例`. Buttons: 文档说明与错误码, 复制 OpenAPI URL, 下载 openapi.json, 刷新; groups 开放 API（HMAC 签名）5, 路由诊断与探测 4, 认证鉴权 2, …; operation buttons like `POST /v1/open/routes/{id}/publish`.
- Anomaly: `requestfailed GET /v1/monitor/stream?token=<JWT> net::ERR_ABORTED` observed here — this is the monitor SSE left over from the prior page being aborted on SPA nav (throttle by max 600ms, SSE URL embeds access token in query; not a page error).

### /v2/developer/skill (shot `developer-skill.png`)
- `developer-skill`, `skill-copy`, `skill-download`; buttons 预览/源码/复制 SKILL.md/下载 SKILL.md. Headings: `AI Agent SKILL`, `Gateway4j 网关管理 Skill`, `1. 连接与鉴权`, `2. 四层拓扑模型`, `3. 常用操作 API`, `4. 安全与变更规范`. Shows install paths (Claude Code `~/.claude/skills/gateway4j/SKILL.md`, Antigravity, Cursor). No errors.

## Baseline (DB read-only, see `baseline.json`; unchanged after probes)
Counts: routes active 15 (147 total incl. soft-deleted), plugins active 9 (10 total), bindings active 10 (20 total), conditions 12, route_version 0, import_snapshot 0, flyway 1.0.0/1.1.0/1.2.0 all success, ui_layout 1 row (`route-topology` v5), gw_plugin_groovy 5 (orphans, deleted), gw_plugin_jar 0. **Drift vs memory baseline (7/9/10)** — do NOT assume 7 routes.
Routes (id | name | type | status | parent | upstream):
- `-100` api.example.com DISPATCH PUBLISHED; `-101` *.demo.example.com DISPATCH PUBLISHED
- `-201` /api/user/** DISPATCH PUBLISHED (parent -100); `-202` /api/order/** DISPATCH PUBLISHED (-100); `-203` /api/pay/** DISPATCH **DRAFT** (-100); `-204` /demo/** DISPATCH PUBLISHED (-101)
- `-301` user_service BACKEND PUBLISHED http://localhost:8081; `-302` order_service BACKEND PUBLISHED http://localhost:8082; `-303` payment_service BACKEND **DRAFT** http://localhost:8084; `-304` search_service BACKEND **DRAFT** http://localhost:8085
- `2133463966228357122` `*` DISPATCH PUBLISHED (root); `2133464057878093826` /baidu/** DISPATCH PUBLISHED; `2133464170897809410` https://www.baidu.com BACKEND PUBLISHED; `2133489790939701249` /sina/** DISPATCH PUBLISHED; `2133490912433676289` https://www.sina.com.cn BACKEND PUBLISHED
Plugins (id | plugin_id | name | type | status): `-1` security DISABLED; `-2` cache DISABLED; `-3` rate-limiter DISABLED; `-4` sharing DISABLED; `-5` logging ENABLED; `-6` tracing ENABLED; `-20` dingtalk ENABLED; `-21` watermark ENABLED; `202610280001` metrics ENABLED. Soft-deleted: `2133041391103598594` e2e_bld4_groovy GROOVY DISABLED.
Bindings active: shared segment (route_id NULL): 1(-1),2(-2),3(-3),4(-4),5(-5),6(-6),9(202610280001); route segment: 10 (route -201, plugin -3, cfg max_requests 100/window 60), 36 (route *, plugin -21, enabled), 37 (route *, plugin -20, enabled). Note: bindings 7,8 (shared dingtalk/watermark) are soft-deleted; draft routes -203/-303/-304 = the 3 pending-publish items.
Do NOT modify/delete any of the above seed records. Route `*` has non-empty dingtalk config (appKey/appSecret) — avoid publishing/altering it; gateway data-plane tests should remember it sits on root `*` with watermark+dingtalk.

## Files
- `/tmp/gw4j-regression-20261221/`: `probe.js`, `probe2.js`, `probe3.js`, `mkbaseline.py`, `baseline.json`, `state.json` (single-use; re-login instead), `probe/*.json` (raw inventories).
- Evidence `00-smoke/`: `after-login.png`, `topology.png`, `topology-node-selected.png`, `topology-tab-{overview,filters,plugins}.png`, `topology-draft-node-203.png`, `topology-gateway-shared-panel.png`, `topology-node--201.png`, `topology-node-2133463966228357122.png`, `topology-version-panel.png`, `dialog-{view-yml,import,publish-diff,publish-diff-203}.png`, `plugins-list.png`, `plugin-editor--21-builtin.png`, `plugin-editor-2133041391103598594.png`, `monitor.png`, `developer-api-docs.png`, `developer-skill.png`.
- `01-auth-shell/login-page.png`.
