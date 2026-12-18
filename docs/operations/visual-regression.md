# 视觉回归基线使用说明

> **状态：套件当前失效（遗留项，2026-12-18 核对）**——基线与 spec 描述的页面
> 大多已随 UI v2 精简（`2f31b12` / `ca2b16e`）下线，本套件需要按当前页面重写后
> 才能再当门禁用。本文如实记录现状与修复方向，**不宣称已修复**。

## 现状（读码核实）

- **资产还在**：`gateway4j-admin-ui/e2e-regression/visual.spec.ts`（8 个 `test(`）
  与基线 PNG `gateway4j-admin-ui/e2e-regression/visual.spec.ts-snapshots/`
  （8 张，随仓库提交）：
  `login-page-light` / `routes-list-light` / `dashboard-light` / `route-canvas-light` /
  `builtin-plugins-light` / `settings-light` / `login-page-dark` / `dashboard-dark`
  （均为 `-chromium-darwin.png` 平台后缀）。
- **套件失效原因**：`visual.spec.ts`（:102-152 一带）仍访问已删除的页面/路径并断言
  已不存在的 DOM——
  - `GET /v2/routes/canvas/-100`（编排画布页已删，路由表无 `/v2/routes/canvas/:id`），
    且断言 `.vue-flow`（项目已无 Vue Flow 依赖）；
  - `/v2/plugins/chain`（链路页已删，现为 `/v2/plugins` 单页）；
  - `/v2/settings`（系统设置页已删）；
  - `/v2/routes` 现在只是 redirect 到 `/v2/routes/topology`（独立路由列表页已删，
    spec 断言的 `[data-testid^="route-row-"]` 表体随之不存在）；
  - 设置页断言 `set-input-site_name` 同页同删。
  - 路由测试 `src/router/v2.routing.test.ts` 明确断言无 `V2Routes`/`V2Canvas`/
    `V2Settings` 等旧视图——spec 与路由表的事实源相反。
- **默认不爆红的原因**：套件挂了 `GW_VISUAL` 门控——不设 `GW_VISUAL=1` 时整文件
  skip（nightly 全量回归只会多出 8 条 skipped）。因此失效是「静默失效」：
  opt-in 本地跑才会暴露（访问已删路径超时/断言失败）。

```ts
test.skip((process.env.GW_VISUAL ?? '') !== '1', '...')
```

## 常用命令（修复后适用）

```bash
cd gateway4j-admin-ui

# 生成 / 比对（需要 admin-boot:9301 与 vite dev:9302 已在跑）
GW_VISUAL=1 npx playwright test --config=playwright.regression.config.ts \
  --reporter=list visual.spec.ts

# UI 有意改版后，重建基线
GW_VISUAL=1 npx playwright test --config=playwright.regression.config.ts \
  --reporter=list visual.spec.ts --update-snapshots
```

`--reporter=list` 是刻意的：CLI 传 reporter 会整体覆盖 config 的 reporters，
避免这 8 条用例的结果覆盖全量回归 json reporter 的 `results.json`（验证证据经
CI artifact 留存（ADR-019），本地 test-report/ 已于 2026-12-18 清除）。

## 修复方向（待立项，勿按本文当作可用门禁）

1. **按当前页面重写 spec**：现在只有 3 个主页面 + 开发者分组——
   `/v2/routes/topology`（拓扑工作台）、`/v2/plugins`、`/v2/monitor`、
   `/v2/developer/api-docs`、`/v2/developer/skill`（事实源
   `src/router/index.ts` + `src/layouts/LayoutV2.vue`）；删除
   路由列表/画布/链路/设置四类用例。
2. **删 Vue Flow 相关**：等待（首帧 JS 动画 1.5s）、`.vue-flow` 断言全部移除
   （拓扑画布是自研 `components-v2/topology/TopologyGraph.vue`）；拓扑页如纳入
   基线，改等自研画布的稳定锚点（如 `data-testid` 节点出现）。
3. **重做 mask 清单**：活数据区域按新页面来——大盘（KPI 数值、趋势 canvas、
   最近刷新时间）、拓扑（可能自动布局/连线动画区域）、插件页 runtime 计数器；
   `maxDiffPixelRatio` 小容差策略保留。
4. **基线全部重建**：旧 8 张里 `routes-list` / `route-canvas` / `settings` 与
   已删页面对应，直接删除；`login` / `dashboard` 页面虽在但 UI 已改版，旧基线
   同样不可用——在 macOS chromium 上 `--update-snapshots` 重新生成全套；
   `builtin-plugins` 用例改名对准 `/v2/plugins` 现页面。
5. **Linux CI 化（可选）**：基线带平台后缀（`-chromium-darwin.png`）；要在
   Linux runner 比对需先在 Linux 容器生成 `-linux` 基线再纳入（历史遗留：
   视觉基线 CI Linux 重生成一直未做）。

## 稳定性设计（修复时沿用）

- **动画/光标**：`animations: 'disabled'` + `caret: 'hide'`，截图前等
  networkidle + 800ms。
- **活数据区域一律 mask**（共享演示库里并行测试会持续增删数据），另配
  `maxDiffPixelRatio` 小容差（0.01~0.02）吸收亚像素噪声。
- **基线文件带平台后缀**：默认 snapshotPathTemplate 产物，macOS 与 Linux 基线
  互不干扰、可共存提交。
- **dark 态**：`addInitScript` 预写 `fc-theme-provider` 的 localStorage
  （`{"v":1,"brand":"ldx2","theme":"dark"}`），`FcThemeProvider` setup 阶段同步
  恢复，无首屏闪烁。
- **语言固定**：spec 显式固定 `locale: 'zh-CN'`（页面语言跟随应用默认）。
- **基线是「环境快照」**：换机器 / 换显示器缩放 / element-plus 升级后首跑会红，
  属预期——肉眼确认无回归后 `--update-snapshots` 重建即可。**不允许**把红着
  比对当基线重建的借口——先肉眼确认三联图（`test-results/**-actual.png /
  -expected.png / -diff.png`）再重建。
