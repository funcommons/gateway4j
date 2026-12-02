/**
 * S10a-T：v2 插件链页测试（全局 scope 五泳道）—— 契约 docs/ui-v2/实施契约.md §4 S10 行
 * （S10a/S10b 拆步裁决 10 条，2026-11-04）+ 视觉参照 prototype-v2/06-plugin-chain.html
 * 与 shots/06-plugin-chain.png。测试基座：Publish.test.ts（vi.hoisted/factory/it.each/dig）
 * + DecisionTree.test.ts（头注模式 + 源码 grep）。
 * 先红是预期：页面由 S10a-C 实现（当前为 V2PagePlaceholder 占位）。
 * S10b（路由级 scope 的 binding 泳道/排序/启停/join）测试在本文件尾部 S10b-T 追加段；
 * H16 的「点击路由级 tab 后五泳道保持渲染」语义被 S10b 保留（路由级也不卸载五泳道）。
 *
 * ── 数据源侦察（已裁决，C 按此实现）────────────────────────────────────────
 * ① 泳道 = 前端派生（引擎 PluginPhase 只有 PRE/POST，PluginExecutionFilter 为序权威）：
 *    lane1=GLOBAL+PRE、lane2=路由绑定+PRE、lane3=静态转发卡（网关核心·不可插拔）、
 *    lane4=绑定+POST、lane5=GLOBAL+POST。S10a 只填 lane1/lane5，lane2/lane4 留空占位。
 * ② 缺口不造数：每插件 p95/泳道耗时/合计开销/转发延迟/QPS 剩余/命中率/实例数一律不渲染；
 *    stats 仅 executed/skipped/error 计数（Long→String 兼容，原样字符串渲染，不做千分位）。
 * ③ 全局泳道数据 = listPlugins({ scope:'GLOBAL', ... })（分页形状 records/total，全状态含
 *    DISABLED——置灰排后），【不用】listGlobalPlugins（只回 ENABLED）。
 * ④ 无「保存编排」两段式：enable/disable + sortGlobalPlugins 即时落库（后端即时生效 + 配置
 *    推送），页面只放一句 syncHint 如实文案；「模拟一次执行」归 S11 不做。
 * ⑤ 市场区 = listBuiltinTypes()（按 builtinCategories 7 组分组；server category 优先，
 *    缺省 getBuiltinCategory(plugin_id) 兜底）∪ listPlugins 返回行的 JAR/GROOVY/GROUP 卡；
 *    已装判定 = gw_plugin 行 plugin_id 与 builtin type 的 plugin_id 比对 → 安装钮 disabled；
 *    安装 = createPlugin（payload 至少含 plugin_id + scope:'GLOBAL'，canEdit('plugin') 控制，
 *    成功后 reload 让新卡落泳道）；管理 = 跳旧路由 /plugins/:id/edit（导航不改动）。
 * ⑥ runtime 徽标 = getRuntimeStatus()（items 按 plugin_id 接线；registered→已接线）；
 *    available=false 或接口异常 → 静默降级无徽标不崩；JAR/GROOVY/GROUP 卡与接线无关不渲染
 *    徽标（沿用 Builtin.vue 先例）；stats 仅引擎上报的 item 渲染。
 * ⑦ 拖拽排序 = 手写 HTML5 DnD（搬 Global.vue:152-179）：@dragstart/@drop 绑定在
 *    chn-card-<id> 卡元素本身（jsdom 无坐标、事件无 dataTransfer，onDragStart 必须容错）；
 *    成功 → sortGlobalPlugins(phase, ids) 后 reload；失败 → reload 回滚 + action-error；
 *    loadEpoch 竞态防陈旧覆盖（随迁 Global.vue:97-117 模式）。
 * ⑧ 启停 = FcSwitch（testid 落根 button，FcSwitch inheritAttrs:false）：disable 需
 *    useFcConfirm().confirm({ variant:'danger' })，enable 直接；失败 → chn-action-error。
 * ⑨ 布局 = 纯 CSS grid 五列（1fr 1fr 200px 1fr 1fr）+ 375 横滚容器 chn-scroll
 *    （overflow-x:auto，包住五泳道 grid；无 SVG 需求）。
 *
 * ── API mock 面（vi.mock('@/api/plugins') 全量导出 = 页面允许的 import 面，头注固化）──
 * listPlugins / listBuiltinTypes / enablePlugin / disablePlugin / sortGlobalPlugins /
 * createPlugin / getRuntimeStatus
 * 禁用名单（页面 import 即红）：listGlobalPlugins（裁决③）/ getPlugin / updatePlugin /
 *   deletePlugin / validateConfig / getBuiltinSchema / validateGroovy。
 * 另 mock：@/composables/useFcConfirm（confirm）、@/composables/usePermission
 *   （hasPermission/hasAnyPermission/canEdit）—— 照 DecisionTree.test.ts 模式。
 *
 * ── i18n key 全表（v2.chain.*，zh/en 同步加，铁律 6；34 个 = 27 核心 + 7 分类结构性开销）──
 * subtitle / scopeGlobal / scopeRoute / routeScopeWip /
 * lanePreGlobal / lanePreRoute / laneForward / lanePostRoute / lanePostGlobal /
 * forwardCore / forwardNotPluggable / badgeGlobal / disabledLabel / addFromMarket /
 * marketTitle / marketBuiltin / marketInstall / marketInstalled / marketManage / marketCustom /
 * runtimeWired / runtimeUnwired / statsLabel('执行 {executed} · 跳过 {skipped} · 错误 {error}') /
 * syncHint / loadFailed / retry / actionFailed /
 * catSecurity / catRateLimit / catTrafficRewrite / catObservability / catTrafficControl /
 * catResponse / catOther
 * （cat* 与 src/views/plugins/builtinCategories.ts 的 BUILTIN_CATEGORIES 一一对应；
 *   不引用 plugin.category* 旧树 —— 契约 ⑨。）
 *
 * ── DOM 契约（data-testid 前缀 chn-，全表）────────────────────────────────
 * chn-page（根，加载失败也在）
 * chn-error / chn-retry（listPlugins 失败态错误条 + 重试按钮；retry 在重试挂起期间保持
 *   渲染可点 —— H12 竞态依赖，成功后错误态一并清除）
 * chn-action-error（启停/排序/安装失败错误条，文案优先取 e?.message，兜底 actionFailed）
 * chn-scope-tabs（作用域 tab 容器）；chn-scope-global / chn-scope-route（data-active="true"
 *   标激活；S10a 只激活 global；route tab 点击无动作或渲染 routeScopeWip 占位 —— S10b 实现）
 * chn-scroll（375 横滚容器，overflow-x:auto，包住五泳道 grid）
 * chn-lane-pre-global / chn-lane-pre-route / chn-lane-forward / chn-lane-post-route /
 *   chn-lane-post-global（五泳道，DOM 顺序 = 执行顺序；可插拔泳道头含 lane 标签 + 「×N」
 *   计数，N = 泳道卡数含停用；转发泳道无计数无插件卡）
 * chn-forward-card（转发静态卡：forwardCore + forwardNotPluggable 文案，无耗时数字）
 * chn-card-<plugin.id>（泳道插件卡：plugin_name + badgeGlobal 徽标；data-state=
 *   "enabled|disabled"；disabled 卡置灰类名含 'disabled' 且排 ENABLED 后；可编辑时卡元素
 *   draggable="true" 且绑定 @dragstart/@drop —— 可编程 reorder 入口，jsdom 直接 trigger）
 * chn-switch-<plugin.id>（启停 FcSwitch，click 触发 toggle；canEdit=false 不渲染）
 * chn-runtime-<plugin.id>（数据面接线徽标：runtimeWired/runtimeUnwired；仅 BUILTIN 卡；
 *   available=false / 自定义类型不渲染）
 * chn-stats-<plugin.id>（执行计数 statsLabel，字符串原样；item 无 stats 不渲染）
 * chn-add-<laneKey>（「从市场添加」dashed 占位，恒渲染 —— 对齐原型 06 非空泳道也渲染；
 *   laneKey ∈ pre-global|pre-route|post-route|post-global，转发泳道无）
 * chn-market（市场区根，头 marketTitle）
 * chn-market-cat-<BuiltinCategoryKey>（内置分组容器，头 = cat* 文案；无货分组不渲染）
 * chn-mkt-<plugin_id>（市场卡：名称 + 描述 + 类型徽标（内置 = marketBuiltin 文案；
 *   自定义 = plugin_type 原文 GROOVY/JAR/GROUP））
 * chn-mkt-install-<plugin_id>（安装钮；已装 disabled + marketInstalled 文案；
 *   canEdit=false 不渲染）
 * chn-mkt-manage-<plugin_id>（管理钮 → /plugins/<id>/edit；恒渲染 —— 只读导航）
 *
 * ── fixtures（与 src/api/plugins.ts 类型一致，snake_case）────────────────────
 * makePlugin({ plugin_id, plugin_name?, plugin_phase, scope, status, plugin_type, sort_order })
 *   → PluginItem（id 默认取 plugin_id，便于 testid/排序断言；listPlugins 回 Page 形状）；
 * makeBuiltinType(plugin_id, { plugin_name?, plugin_phase?, description?, category? })
 *   → BuiltinTypeMeta（category 缺省 = 服务端不下发，页面走 PLUGIN_CATEGORY_MAP 兜底）；
 * makeRuntimeStatus({ available?, items? }) → PluginRuntimeStatusResponse
 *   （stats 用字符串数字，验证 Long→String 直通）。
 *
 * ══════════ S10b-T 追加段（路由级 scope：选择器/绑定泳道/排序/启停/join）══════════
 * 契约：§4 S10 行 S10b 半步（~500 行）。上方 S10a 面保持不变；以下裁决只约束文件尾部的
 * S10b-* describe 块。先红是预期：当前页面为 S10a 实现（路由级 tab 点击只置 routeWip 占位）。
 *
 * ── API 面裁决（src/api/routes.ts 实际存在，已对 RouteController/RouteBindingService 核实）──
 * listRoutes()：路由选择器数据源。RouteNode 嵌入 plugins 数组无 binding_id → 不作绑定泳道
 *   数据源；惰性拉取 = 首次进入路由级 scope 才调，全局 scope 不发请求。
 * listBindings(routeId)：绑定泳道数据源 → GET /v1/routes/{id}/plugins。后端实际返回
 *   binding_id / route_id / plugin_id / plugin_name / plugin_phase / sort_order / binding_config，
 *   其中 plugin_id = gw_plugin 行主键（Long→String 后与 PluginItem.id 同域）。
 * sortRoutePlugins(routeId, pluginPhase, bindingIds)：绑定排序 → PUT /v1/routes/{id}/plugins/sort，
 *   body { plugin_phase, binding_ids }；binding_ids = 全 lane【绑定主键】全量提交（同
 *   sortGlobalPlugins 语义），成功 reload、失败 reload 回滚 + chn-action-error（裁决⑦随迁）。
 * 启停裁决：gw_route_plugin_binding 无 status 列、RouteBindingService 无绑定级 enable/disable
 *   —— 引擎 ConfigService.getRouteBoundPluginRows 只吃底层行 ENABLED → 绑定卡启停 =
 *   enablePlugin/disablePlugin(底层 gw_plugin 行主键)（@/api/plugins 既有成员；disable 需
 *   confirm({ variant:'danger' }) 模式沿用裁决⑦）；底层行状态 = 页面 join 全量 listPlugins
 *   （【不带 scope】的第二取数，路由级选中路由后发起；mock 分支：params.scope==='GLOBAL' →
 *   全局泳道页，其余 → 绑定 join 行页，两分支 fixture 见 routeBoundRows/defaultGlobalRows）。
 * 禁用名单（页面 import 即红 —— vi.mock('@/api/routes') 不导出）：bindPlugin / updateBinding /
 *   unbindPlugin / getPluginChain / getRoute 等 —— S10b 无绑定增删改配置流，绑定泳道
 *   chn-add-* 占位保持 S10a 静态渲染。
 *
 * ── POST 相序裁决（PluginExecutionFilter.compose L237-255 为序权威）──
 * PRE = 全局先、路由绑定后；POST = 路由绑定先、全局后（与 PRE 镜像）。路由级不重排五泳道
 * DOM 序（lane4 整体先于 lane5 执行）；join 语义（路由级链插在全局帧内、执行完回到全局后置链）
 * 由 chn-join-hint + routeJoinHint 文案钉住。
 *
 * ── 绑定泳道卡序裁决（与全局泳道唯一差异）──
 * 卡序 = binding sort_order 升序，停用卡【不】沉尾：后端 listBindings orderByAsc(sort_order)
 * 即权威序，绑定 sort_order 是每路由泳道的持久化序，状态分桶会与 sortRoutePlugins 全量提交
 * 打架 —— 停用卡仅置灰 + data-state="disabled" 标记（fixture 903 sort_order=0 刻意小于 902
 * 且停用，仍居 lane4 首位，钉死该差异）。
 *
 * ── S10b 新增 testid（chn-* 前缀延续，并入上表）──
 * chn-route-picker（路由选择器容器，仅路由级 scope 渲染）
 * chn-route-search（搜索输入，route_name + path 客户端子串过滤）
 * chn-route-opt-<route.id>（路由选项行 = route_name + path；data-selected="true" 标选中）
 * chn-route-empty（未选路由空态 = routeSelectEmpty；选中后退场）
 * chn-join-hint（join 语义提示 = routeJoinHint，仅路由级 scope 渲染）
 * 绑定卡复用 chn-card-<binding_id> / chn-switch-<binding_id> —— testid key 是 binding_id，
 *   启停 API 参数是底层行主键：fixture 刻意错位（binding 90x / 行主键 8x），传错即红。
 *
 * ── S10b 新增 i18n key（v2.chain.* 树，zh/en 同步；不引用 plugin.* 旧树）──
 * routePickerLabel / routeSearchPlaceholder / routeSelectEmpty / routeJoinHint / badgeRoute
 * （routeScopeWip 保留在 locale —— 既有 KEYS it.each 依赖；S10b 起页面不再渲染该占位，
 *   S10b-B1 断言其退场。）
 *
 * ══════════ S12-T 追加段（C-1 市场直达钮 + C-5 路由 tab 计数诚实化）══════════
 * 契约：docs/ui-v2/实施契约.md §4 S12 行 ①⑤（2026-11-07 用户裁决五项之 Chain 两项）。
 * 先红是预期；本步不动业务文件，既有用例一字未动。
 *
 * ── C-1 跳转目标裁决（T 侦察结论）────────────────────────────────────────
 * 旧 UI 的 JAR 上传与 Groovy 编写【没有】独立 per-type 路由、也没有 dialog：唯一入口 =
 * /plugins/new（router name PluginNew → src/views/plugins/Editor.vue），JAR/GROOVY 由
 * Editor 页内 FcSegmented plugin_type 选择（缺省 GROOVY，JAR 选中后出 FcDropZone 上传页签），
 * Editor 只读 route.params.id、不读 query —— 无法（也不应，旧 UI 零改动铁律）按类型深链。
 * 故两钮均 router.push('/plugins/new')，形态 = 独立路由（非 dialog）。
 * - testid：chn-market-upload-jar / chn-market-new-groovy，落市场区头（chn-market 头部
 *   marketTitle 同排）；恒渲染（只读导航，同 chn-mkt-manage-* 先例，权限由旧路由 meta
 *   plugin:edit 的全局守卫把守）。
 * - i18n：v2.chain.marketUploadJar（上传 JAR）/ v2.chain.marketNewGroovy（编写 Groovy），
 *   zh/en 同步。
 *
 * ── C-5 路由级 tab 计数诚实化（现有 DOM 裁决）────────────────────────────
 * chn-scope-route 内加计数徽标 testid=chn-scope-route-count（class 沿全局 tab 的 scope-n）：
 * - listRoutes 未惰性拉取（routesLoaded=false）→ 徽标不渲染（tab 文本无数字，现状保持，
 *   不为此新增前置请求）；
 * - 拉取成功 → 徽标文本 = 路由总数（listRoutes 行数，fixture 3 条 → '3'）；切回全局 scope
 *   徽标保留（routesLoaded 不回退）；
 * - listRoutes 失败（routes=[] 且 routesLoaded 仍 false）→ 徽标不渲染（数量未知不造数）。
 *
 * ══════════ S14-1-T 追加段（插件链作用域隔离：单行模型四态选择器）══════════
 * 契约：docs/ui-v2/实施契约.md §12 S14-1（2026-11-30 用户裁决，单行模型修订版）。
 * 单行模型事实（实施前后端只读核实）：gw_plugin.plugin_id 全表唯一（uk_plugin_id WHERE
 * is_deleted=0 + PluginService.validatePluginIdUnique 不看 scope）→ 同一插件要么 GLOBAL 行、
 * 要么 ROUTE 行，不能两者兼有；引擎 PluginConfigCache 按 scope 分桶。
 * 本段【按 S14-1 裁决改写了 6 处既有断言】（作用域隔离是本步目的，旧语义作废）：
 *   1. H2 全局视图五泳道 → 三泳道（全局前置/转发/全局后置；路由泳道不渲染）+ chn-scope-route-hint
 *   2. H8 安装钮用例 → 市场目录语义（无 chn-mkt-install-*、已装带 chn-mkt-installed-*、配置保留）
 *   3. H14 路由泳道占位 → 全局视图只有 pre-global/post-global 两个可编辑泳道占位
 *   4. H16 点击路由级后的泳道存在性 → 根 testid 不变（V-fix）+ 泳道头 chn-lane-locked-pre-global
 *   5. S10b-B4 绑定卡开关启停 → 路由卡「解绑」（开关全退场，绝不调 enable/disablePlugin）
 *   6. S10b-B6 路由级五泳道 DOM 序 → 根 testid 恒定（V-fix 改回原五根），锁定 testid 在泳道头
 * 其余既有用例零改动。新增 S14-1-P 段覆盖选择器四态（见文末）。
 * mock 面随迁：vi.mock('@/api/routes') 解禁 bindPlugin/unbindPlugin（原 S10b 禁用名单成员，
 * S14-1 起页面 import）。
 * S14-1/V-fix（2026-11-30 V 实播回打）：①泳道根 testid 两种视图恒为 chn-lane-{key}，
 *   data-locked 落根、chn-lane-locked-{key} 挪到泳道头；②后端事实（实播抓到）：
 *   POST /v1/plugins 忽略请求 status（PluginCreateRequest 无该字段，实体缺省 DISABLED），
 *   deletePlugin 对 BUILTIN 行抛「内置插件不可删除」→ 路由卡加单侧「启用」
 *   chn-enable-{binding_id} → enablePlugin(行 id)，不给「停用」；选择器加 pickScopeNote 说明。
 *
 * ══════════ P4a-1-T 追加段（v2 编辑器深链反转 + 配置/删除）══════════
 * 契约：docs/ui-v2/实施契约.md §4 P4 表 P4a 行裁决①②③（2026-11-07）。先红是预期。
 * 本段【按 T 裁决权修改了 3 处既有断言】（深链反转是本步目的，旧页跳转语义作废）：
 *   1. H9 管理钮：/plugins/groovy-split/edit → /v2/plugins/editor/groovy-split
 *   2. S12-C1 上传 JAR：/plugins/new → /v2/plugins/editor/new?type=JAR
 *   3. S12-C1 编写 Groovy：/plugins/new → /v2/plugins/editor/new?type=GROOVY
 * 基础设施随改（非断言）：vi.mock('@/api/plugins') 解禁 updatePlugin/deletePlugin/
 *   validateConfig/getBuiltinSchema（上方 S10a「禁用名单」自 P4a-1 起缩窄为
 *   getPlugin / validateGroovy / listGlobalPlugins）；factory 路由表加
 *   /v2/plugins/editor/:id? stub；beforeEach 补四个 mock 复位。既有用例断言除此之外一字未动。
 *
 * ── 裁决要点（C 按此实现）────────────────────────────────────────────────
 * ④ 管理钮深链修正：Chain.vue managePlugin 现传 plugin_id ≠ 行主键（旧深链本就是坏的）→
 *    router.push(`/v2/plugins/editor/${p.id}`) 用【gw_plugin 行主键】；错位 fixture 见 P4A-K。
 * ⑤ 已装内置卡「配置」：chn-mkt-config-<plugin_id>（canEdit 控制，与安装钮同排）→
 *    FcDialog（title=configTitle）+ PluginDynamicForm（纯 Fc 零改动，:plugin-id=类型
 *    plugin_id，v-model=已装行 config JSON.parse 结果，parse 失败兜底 {}）→ 保存 =
 *    validateConfig(plugin_id, JSON.stringify(config)) 先行，is_valid=false → chn-cfg-error
 *    （error_message 优先，兜底 configInvalid）且不落库；通过 → updatePlugin(【行主键】,
 *    { config })（旧 Builtin.vue:221-242 语义随迁）→ 弹窗内容退场
 *    （chn-cfg-dialog 与 PluginDynamicForm 均卸载 —— 内容根 v-if 绑选中行；toast 可选，
 *    本文件不断言）。
 * ⑥ 自定义卡「删除」：chn-mkt-delete-<plugin_id>（canEdit 控制）→
 *    confirm({ variant:'danger', title:deleteConfirmTitle }) → deletePlugin(行主键) →
 *    reload；拒绝/失败（chn-action-error，e.message 优先）不落库。
 * ⑦ 深链反转：chn-mkt-manage-* → /v2/plugins/editor/{行主键}；chn-market-upload-jar /
 *    chn-market-new-groovy → /v2/plugins/editor/new?type=JAR|GROOVY（type 预选 query，
 *    编辑器页语义见 Editor.test.ts 头注裁决③）。
 *
 * ── 新增 testid（chn- 前缀延续）──────────────────────────────────────────
 * chn-mkt-config-<plugin_id>（已装内置卡配置钮；未装卡/只读不渲染）
 * chn-mkt-delete-<plugin_id>（自定义卡删除钮；只读不渲染）
 * chn-cfg-dialog（配置弹窗内容根，仅弹窗打开且选中行存在时渲染）
 * chn-cfg-save / chn-cfg-cancel（弹窗 footer 保存/取消）
 * chn-cfg-error（弹窗内保存错误条：校验不过/落库失败文案；无错不渲染）
 *
 * ── 新增 i18n key（v2.chain.* 树，zh/en 同步；common.save/common.cancel 沿用共享树）──
 * marketConfig（配置）/ marketDelete（删除）/ configTitle（配置插件）/
 * configInvalid（校验不过兜底文案）/ deleteConfirmTitle / deleteConfirmText
 */
import { describe, it, expect, beforeEach, vi } from 'vitest'
import { setActivePinia, createPinia } from 'pinia'
import { createI18n } from 'vue-i18n'
import { createMemoryHistory, createRouter, type Router } from 'vue-router'
import { mount, flushPromises, type VueWrapper } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import fs from 'fs'
import path from 'path'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'

const mocks = vi.hoisted(() => ({
  listPlugins: vi.fn(),
  listBuiltinTypes: vi.fn(),
  enablePlugin: vi.fn(),
  disablePlugin: vi.fn(),
  sortGlobalPlugins: vi.fn(),
  createPlugin: vi.fn(),
  getRuntimeStatus: vi.fn(),
  // S10b-T 追加：路由级 binding 面（页面将 import 的全部成员 —— 契约⑩）
  listRoutes: vi.fn(),
  listBindings: vi.fn(),
  sortRoutePlugins: vi.fn(),
  // S14-1-T 追加：绑定增删（路由卡「解绑」+ 泳道选择器路由泳道「添加」）
  bindPlugin: vi.fn(),
  unbindPlugin: vi.fn(),
  // P4a-1-T 追加：配置/删除桥接面（原 S10a 禁用名单成员，P4a-1 起对 Chain 解禁 —— 见头注 P4a-1 段）
  updatePlugin: vi.fn(),
  deletePlugin: vi.fn(),
  validateConfig: vi.fn(),
  getBuiltinSchema: vi.fn(),
  fcConfirm: vi.fn(() => Promise.resolve(true)),
  hasPermission: vi.fn(() => true),
  hasAnyPermission: vi.fn(() => true),
  canEdit: vi.fn(() => true)
}))

vi.mock('@/api/plugins', () => ({
  listPlugins: mocks.listPlugins,
  listBuiltinTypes: mocks.listBuiltinTypes,
  enablePlugin: mocks.enablePlugin,
  disablePlugin: mocks.disablePlugin,
  sortGlobalPlugins: mocks.sortGlobalPlugins,
  createPlugin: mocks.createPlugin,
  getRuntimeStatus: mocks.getRuntimeStatus,
  // P4a-1-T：配置（FcDialog+PluginDynamicForm）/删除桥接 + PluginDynamicForm 自身 import 的 getBuiltinSchema
  updatePlugin: mocks.updatePlugin,
  deletePlugin: mocks.deletePlugin,
  validateConfig: mocks.validateConfig,
  getBuiltinSchema: mocks.getBuiltinSchema
}))
// S10b-T：路由级 binding 面；S14-1 起解禁 bindPlugin/unbindPlugin（路由卡解绑 + 泳道选择器
// 路由泳道添加；updateBinding/getPluginChain/getRoute 仍是禁用名单 —— 页面 import 即红）
vi.mock('@/api/routes', () => ({
  listRoutes: mocks.listRoutes,
  listBindings: mocks.listBindings,
  bindPlugin: mocks.bindPlugin,
  unbindPlugin: mocks.unbindPlugin,
  sortRoutePlugins: mocks.sortRoutePlugins
}))
vi.mock('@/composables/useFcConfirm', () => ({
  useFcConfirm: () => ({ confirm: mocks.fcConfirm })
}))
vi.mock('@/composables/usePermission', () => ({
  usePermission: () => ({
    hasPermission: mocks.hasPermission,
    hasAnyPermission: mocks.hasAnyPermission,
    canEdit: mocks.canEdit
  })
}))

import Chain from '@/views-v2/plugins/Chain.vue'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const stub = { template: '<div />' }

// dig: 按点路径取 locale 值；undefined = key 缺失（参照 Publish.test.ts / DecisionTree.test.ts）
function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function readSource(): string {
  return fs.readFileSync(path.resolve(__dirname, '../Chain.vue'), 'utf-8')
}
function readTemplate(): string {
  return readSource().match(/<template>[\s\S]*<\/template>/)?.[0] ?? ''
}

// ── fixtures（PluginItem / BuiltinTypeMeta / PluginRuntimeStatusResponse 原形状，snake_case）──

type PluginFixture = {
  plugin_id: string
  plugin_name?: string
  plugin_phase?: 'PRE' | 'POST'
  scope?: 'GLOBAL' | 'ROUTE'
  status?: 'ENABLED' | 'DISABLED'
  plugin_type?: 'BUILTIN' | 'JAR' | 'GROOVY' | 'GROUP'
  sort_order?: number
}

/** gw_plugin 行（PluginItem）：id 默认取 plugin_id（fixture 内唯一），断言与 testid 都好读 */
function makePlugin(f: PluginFixture) {
  return {
    id: f.plugin_id,
    plugin_name: f.plugin_name ?? f.plugin_id,
    plugin_id: f.plugin_id,
    plugin_type: f.plugin_type ?? 'BUILTIN',
    plugin_phase: f.plugin_phase ?? 'PRE',
    scope: f.scope ?? 'GLOBAL',
    status: f.status ?? 'ENABLED',
    sort_order: f.sort_order ?? 1,
    config: '{}',
    remark: ''
  }
}

/** listPlugins 分页返回形状（Page<PluginItem>：records/total/size/current/pages） */
function pageOf(records: ReturnType<typeof makePlugin>[]) {
  return { records, total: records.length, size: 20, current: 1, pages: 1 }
}

/**
 * 默认全局插件集（scope=GLOBAL 全状态）：
 * lane1（GLOBAL+PRE）= sign(1) + tracing(2) + security(DISABLED, sort_order=0) —— 停用卡
 *   sort_order 更小仍排最后，证明「置灰排后」不是 sort_order 顺序的副产品；
 * lane5（GLOBAL+POST）= logging(1) + groovy-split(2, GROOVY) + member-group(3, GROUP)
 *   + jar-retry(4, JAR) —— 后三张同时是市场自定义行；
 * lane2/lane4（路由绑定）= 空（S10a 只取 GLOBAL，天然空 → 占位断言）。
 */
function defaultGlobalRows() {
  return [
    makePlugin({ plugin_id: 'sign', plugin_name: '签名校验', plugin_phase: 'PRE', sort_order: 1 }),
    makePlugin({ plugin_id: 'tracing', plugin_name: '链路追踪', plugin_phase: 'PRE', sort_order: 2 }),
    makePlugin({ plugin_id: 'security', plugin_name: 'IP 黑名单', plugin_phase: 'PRE', status: 'DISABLED', sort_order: 0 }),
    makePlugin({ plugin_id: 'logging', plugin_name: '日志采样', plugin_phase: 'POST', sort_order: 1 }),
    makePlugin({ plugin_id: 'groovy-split', plugin_name: 'channel-split.groovy', plugin_phase: 'POST', plugin_type: 'GROOVY', sort_order: 2 }),
    makePlugin({ plugin_id: 'member-group', plugin_name: '聚合分组', plugin_phase: 'POST', plugin_type: 'GROUP', sort_order: 3 }),
    makePlugin({ plugin_id: 'jar-retry', plugin_name: 'upstream-retry.jar', plugin_phase: 'POST', plugin_type: 'JAR', sort_order: 4 })
  ]
}

/** BuiltinTypeMeta：category 缺省（不下发）时页面应走 PLUGIN_CATEGORY_MAP 兜底 */
function makeBuiltinType(pluginId: string, over: { plugin_name?: string; plugin_phase?: string; description?: string; category?: string } = {}) {
  const f: Record<string, unknown> = {
    plugin_id: pluginId,
    plugin_name: over.plugin_name ?? pluginId,
    plugin_phase: over.plugin_phase ?? 'PRE',
    description: over.description ?? '',
    config_schema: {}
  }
  if (over.category !== undefined) f.category = over.category
  return f
}

/** 默认内置类型：security 组 2 个（jwt 未装 / sign 已装）、observability 组 1 个（logging 已装）、
 *  cache 不带 category → 兜底 traffic-control 组（未装）。 */
function defaultBuiltinTypes() {
  return [
    makeBuiltinType('jwt', { plugin_name: 'JWT 鉴权', category: 'security', description: 'token 校验 + claims 注入' }),
    makeBuiltinType('sign', { plugin_name: '签名校验', category: 'security', description: 'HMAC 签名防重放' }),
    makeBuiltinType('logging', { plugin_name: '日志采样', category: 'observability', plugin_phase: 'POST', description: '访问日志记录' }),
    makeBuiltinType('cache', { plugin_name: '缓存', plugin_phase: 'POST', description: '响应缓存' })
  ]
}

/** PluginRuntimeStatusResponse：stats 用字符串数字（Long→String 直通契约） */
function makeRuntimeStatus(over: { available?: boolean; items?: unknown[] } = {}) {
  return {
    available: over.available ?? true,
    items: over.items ?? [
      { plugin_id: 'sign', phase: 'PRE', registered: true, updated_at: 1793750400000, stats: { executed: '1234', skipped: '5678', error: '9' } },
      { plugin_id: 'tracing', phase: 'PRE', registered: false, updated_at: 1793750400000 }
    ]
  }
}

async function factory(): Promise<{ wrapper: VueWrapper<any>; router: Router }> {
  const router = createRouter({
    history: createMemoryHistory(),
    routes: [
      { path: '/v2/plugins/chain', component: Chain as any },
      { path: '/plugins/:id/edit', component: stub },
      // S12-T：C-1 直达钮跳转目标（旧 UI 建插件唯一入口，静态段优先于 :id 动态段）
      { path: '/plugins/new', component: stub },
      { path: '/plugins', component: stub },
      // P4a-1-T：深链反转后的跳转目标（编辑器 v2 路由 stub；旧 /plugins/* 行保留供对照）
      { path: '/v2/plugins/editor/:id?', component: stub }
    ]
  })
  await router.push('/v2/plugins/chain')
  await router.isReady()
  const wrapper = mount(Chain, { global: { plugins: [ElementPlus, createPinia(), i18n, router] } })
  await flushPromises()
  return { wrapper, router }
}

const one = (w: VueWrapper<any>, tid: string) => w.find(`[data-testid="${tid}"]`)
/** 泳道内插件卡（chn-card-*）按 DOM 顺序取 id */
const laneCards = (w: VueWrapper<any>, laneTid: string) =>
  w.find(`[data-testid="${laneTid}"]`).findAll('[data-testid^="chn-card-"]')
    .map((c) => (c.attributes('data-testid') ?? '').replace('chn-card-', ''))

beforeEach(() => {
  setActivePinia(createPinia())
  mocks.listPlugins.mockReset().mockImplementation(() => Promise.resolve(pageOf(defaultGlobalRows().map((r) => ({ ...r })))))
  mocks.listBuiltinTypes.mockReset().mockImplementation(() => Promise.resolve(defaultBuiltinTypes()))
  mocks.enablePlugin.mockReset().mockResolvedValue({})
  mocks.disablePlugin.mockReset().mockResolvedValue({})
  mocks.sortGlobalPlugins.mockReset().mockResolvedValue({})
  mocks.createPlugin.mockReset().mockResolvedValue({})
  mocks.getRuntimeStatus.mockReset().mockImplementation(() => Promise.resolve(makeRuntimeStatus()))
  mocks.fcConfirm.mockReset().mockResolvedValue(true)
  mocks.canEdit.mockReturnValue(true)
})

// S10b-T 取数分支（后注册后执行，覆盖上一条 listPlugins 实现；对 S10a 用例行为等价 ——
// 它们只以 scope:'GLOBAL' 调用，走同一全局页分支）：
// scope:'GLOBAL' → 全局泳道页；其余（无 scope 全量 / scope:'ROUTE'）→ 绑定 join 行页
beforeEach(() => {
  mocks.listRoutes.mockReset().mockImplementation(() => Promise.resolve(defaultRoutes().map((r) => ({ ...r }))))
  mocks.listBindings.mockReset().mockImplementation(() => Promise.resolve(defaultBindings().map((b) => ({ ...b }))))
  mocks.sortRoutePlugins.mockReset().mockResolvedValue({})
  // S14-1-T：绑定增删默认成功
  mocks.bindPlugin.mockReset().mockResolvedValue({})
  mocks.unbindPlugin.mockReset().mockResolvedValue({})
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(defaultGlobalRows().map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(routeBoundRows().map((r) => ({ ...r }))))
  )
  // P4a-1-T：配置/删除桥接面默认行为
  mocks.updatePlugin.mockReset().mockResolvedValue({})
  mocks.deletePlugin.mockReset().mockResolvedValue({})
  mocks.validateConfig.mockReset().mockResolvedValue({ is_valid: true })
  mocks.getBuiltinSchema.mockReset().mockResolvedValue({})
})

const KEYS = ['subtitle', 'scopeGlobal', 'scopeRoute', 'routeScopeWip',
  'lanePreGlobal', 'lanePreRoute', 'laneForward', 'lanePostRoute', 'lanePostGlobal',
  'forwardCore', 'forwardNotPluggable', 'badgeGlobal', 'disabledLabel', 'addFromMarket',
  'marketTitle', 'marketBuiltin', 'marketInstall', 'marketInstalled', 'marketManage', 'marketCustom',
  'runtimeWired', 'runtimeUnwired', 'statsLabel', 'syncHint', 'loadFailed', 'retry', 'actionFailed',
  'catSecurity', 'catRateLimit', 'catTrafficRewrite', 'catObservability', 'catTrafficControl',
  'catResponse', 'catOther']
  .map((k) => `v2.chain.${k}`)

// ── H1 ────────────────────────────────────────────────────────────────────
describe('v2 chain — i18n key 全表双语存在（铁律 6）', () => {
  it.each(KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── H2（S14-1 改写：全局视图三泳道 + 作用域提示句；原断言「五泳道恒渲染」随作用域隔离裁决作废）──
describe('H2 — 泳道列序（DOM 顺序 = 执行顺序；S14-1 全局视图只渲染全局泳道）', () => {
  it('S14-1: 全局视图三列固定顺序 全局前置 → 转发 → 全局后置；路由两条泳道不渲染；切换器下有作用域提示句 + 全局取数', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // 数据源 = listPlugins({ scope:'GLOBAL' })（裁决③；page/pageSize 不约束具体值）
    expect(mocks.listPlugins).toHaveBeenCalledWith(expect.objectContaining({ scope: 'GLOBAL' }))
    const lanes = wrapper.findAll('.chain-grid > [data-testid^="chn-lane-"]').map((l) => l.attributes('data-testid'))
    expect(lanes).toEqual(['chn-lane-pre-global', 'chn-lane-forward', 'chn-lane-post-global'])
    // 泳道头标签走 i18n
    expect(one(wrapper, 'chn-lane-pre-global').text()).toContain(t('v2.chain.lanePreGlobal'))
    expect(one(wrapper, 'chn-lane-forward').text()).toContain(t('v2.chain.laneForward'))
    expect(one(wrapper, 'chn-lane-post-global').text()).toContain(t('v2.chain.lanePostGlobal'))
    // S14-1：路由泳道在全局视图不渲染（绑定按路由装载，归路由级视图）
    expect(one(wrapper, 'chn-lane-pre-route').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-post-route').exists()).toBe(false)
    // S14-1：作用域切换器下的提示句
    const hint = one(wrapper, 'chn-scope-route-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.scopeRouteHint'))
    // 裁决④：无「保存编排」两段式，只有一句如实 syncHint
    expect(one(wrapper, 'chn-page').text()).toContain(t('v2.chain.syncHint'))
  })
})

// ── H3 ────────────────────────────────────────────────────────────────────
describe('H3 — lane1/lane5 归位与排序', () => {
  it('GLOBAL+PRE → lane1、GLOBAL+POST → lane5，各按 sort_order 升序', async () => {
    const { wrapper } = await factory()
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
    expect(laneCards(wrapper, 'chn-lane-post-global')).toEqual(['logging', 'groovy-split', 'member-group', 'jar-retry'])
  })
})

// ── H4 ────────────────────────────────────────────────────────────────────
describe('H4 — DISABLED 卡置灰并排后', () => {
  it('security（DISABLED，sort_order=0 仍排最后）：data-state=disabled + 置灰类；ENABLED 卡 data-state=enabled', async () => {
    const { wrapper } = await factory()
    const disabledCard = one(wrapper, 'chn-card-security')
    expect(disabledCard.exists()).toBe(true)
    expect(disabledCard.attributes('data-state')).toBe('disabled')
    expect(disabledCard.classes().some((c) => c.includes('disabled')), '停用卡需带置灰类（类名含 disabled）').toBe(true)
    expect(disabledCard.text()).toContain(t('v2.chain.disabledLabel'))
    // 排在 ENABLED 之后（fixture 的 sort_order=0 比 sign/tracing 都小 → 证明是状态分桶而非数值序）
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
    expect(one(wrapper, 'chn-card-sign').attributes('data-state')).toBe('enabled')
  })
})

// ── H5 ────────────────────────────────────────────────────────────────────
describe('H5 — 转发泳道（静态卡）', () => {
  it('lane3 只有静态转发卡（网关核心 / 不可插拔），无插件卡、无「从市场添加」占位', async () => {
    const { wrapper } = await factory()
    const lane = one(wrapper, 'chn-lane-forward')
    expect(lane.exists()).toBe(true)
    expect(one(wrapper, 'chn-forward-card').exists()).toBe(true)
    expect(lane.text()).toContain(t('v2.chain.forwardCore'))
    expect(lane.text()).toContain(t('v2.chain.forwardNotPluggable'))
    expect(lane.findAll('[data-testid^="chn-card-"]').length).toBe(0)
    expect(lane.find('[data-testid^="chn-add-"]').exists()).toBe(false)
  })
})

// ── H6 ────────────────────────────────────────────────────────────────────
describe('H6 — 泳道头 ×N 计数与「缺口不造数」', () => {
  it('lane1 ×3 / lane5 ×4（含停用卡）；泳道区无 p95 / 无耗时数字（裁决②）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-lane-pre-global').text()).toMatch(/×3/)
    expect(one(wrapper, 'chn-lane-post-global').text()).toMatch(/×4/)
    const lanesText = one(wrapper, 'chn-scroll').text()
    expect(lanesText).not.toMatch(/p95/i)
    expect(lanesText).not.toMatch(/\d+(?:\.\d+)?\s*ms/)
  })
})

// ── H7 ────────────────────────────────────────────────────────────────────
describe('H7 — runtime 接线徽标与执行计数', () => {
  it('registered→已接线 / 未按 registered→未接线；JAR/GROOVY/GROUP 卡不渲染徽标', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-runtime-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-runtime-sign').text()).toContain(t('v2.chain.runtimeWired'))
    expect(one(wrapper, 'chn-runtime-tracing').exists()).toBe(true)
    expect(one(wrapper, 'chn-runtime-tracing').text()).toContain(t('v2.chain.runtimeUnwired'))
    // 自定义类型与数据面接线无关（Builtin.vue 先例）
    expect(one(wrapper, 'chn-card-groovy-split').find('[data-testid="chn-runtime-groovy-split"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-card-jar-retry').find('[data-testid="chn-runtime-jar-retry"]').exists()).toBe(false)
  })

  it('stats 计数按字符串原样渲染（Long→String：executed "1234"）；无 stats 的 item 不渲染', async () => {
    const { wrapper } = await factory()
    const stats = one(wrapper, 'chn-stats-sign')
    expect(stats.exists()).toBe(true)
    expect(stats.text()).toContain('1234')
    expect(stats.text()).toContain('5678')
    // tracing 的 runtime item 没有 stats 字段 → 不渲染计数位
    expect(one(wrapper, 'chn-stats-tracing').exists()).toBe(false)
  })

  it('available=false → 静默降级：无徽标无 stats、页面不崩（泳道照常渲染）', async () => {
    mocks.getRuntimeStatus.mockResolvedValue({ available: false, items: [] })
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-runtime-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-stats-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-card-sign').exists()).toBe(true)
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
  })
})

// ── H8 ────────────────────────────────────────────────────────────────────
describe('H8 — 市场·内置（listBuiltinTypes 按 category 分组）', () => {
  it('按分组渲染：security 组含 jwt+sign、observability 组含 logging；cache 无 category → 兜底 traffic-control 组；内置徽标', async () => {
    const { wrapper } = await factory()
    const market = one(wrapper, 'chn-market')
    expect(market.exists()).toBe(true)
    expect(market.text()).toContain(t('v2.chain.marketTitle'))
    const sec = one(wrapper, 'chn-market-cat-security')
    expect(sec.exists()).toBe(true)
    expect(sec.text()).toContain(t('v2.chain.catSecurity'))
    expect(sec.find('[data-testid="chn-mkt-jwt"]').exists()).toBe(true)
    expect(sec.find('[data-testid="chn-mkt-sign"]').exists()).toBe(true)
    const obs = one(wrapper, 'chn-market-cat-observability')
    expect(obs.exists()).toBe(true)
    expect(obs.text()).toContain(t('v2.chain.catObservability'))
    expect(obs.find('[data-testid="chn-mkt-logging"]').exists()).toBe(true)
    // server 不下发 category → getBuiltinCategory(plugin_id) 兜底（'cache' → traffic-control）
    const tc = one(wrapper, 'chn-market-cat-traffic-control')
    expect(tc.exists()).toBe(true)
    expect(tc.text()).toContain(t('v2.chain.catTrafficControl'))
    expect(tc.find('[data-testid="chn-mkt-cache"]').exists()).toBe(true)
    // 内置卡类型徽标 = marketBuiltin 文案
    expect(one(wrapper, 'chn-mkt-jwt').text()).toContain(t('v2.chain.marketBuiltin'))
  })

  it('S14-1: 市场是目录——无安装钮（chn-mkt-install-* 全退场）；已装内置带「已安装」tag（chn-mkt-installed-*）；「配置」保留', async () => {
    const { wrapper } = await factory()
    // S14-1：安装钮整体拆除（原「已装 disabled + marketInstalled / 未装可装」语义作废）
    expect(wrapper.find('[data-testid^="chn-mkt-install-"]').exists()).toBe(false)
    // 已装内置（sign 有 GLOBAL 行）→「已安装」tag；未装（jwt）无 tag
    const tag = one(wrapper, 'chn-mkt-installed-sign')
    expect(tag.exists()).toBe(true)
    expect(tag.text()).toContain(t('v2.chain.installedTag'))
    expect(one(wrapper, 'chn-mkt-installed-jwt').exists()).toBe(false)
    // 「配置」保留（P4a-1 语义不变；defaultGlobalRows 里 sign 行 id='sign'，openBuiltinConfig 可命中）
    expect(one(wrapper, 'chn-mkt-config-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-config-sign').text()).toContain(t('v2.chain.marketConfig'))
  })
})

// ── H9 ────────────────────────────────────────────────────────────────────
describe('H9 — 市场·自定义（listPlugins 的 JAR/GROOVY/GROUP 行）', () => {
  it('三行自定义卡带 plugin_type 原文徽标 + 「管理」跳 v2 编辑器深链 /v2/plugins/editor/{行主键}（P4a-1 深链反转，T 裁决修改）', async () => {
    const { wrapper, router } = await factory()
    for (const [id, type] of [['groovy-split', 'GROOVY'], ['member-group', 'GROUP'], ['jar-retry', 'JAR']] as const) {
      const card = one(wrapper, `chn-mkt-${id}`)
      expect(card.exists(), `自定义市场卡 chn-mkt-${id}`).toBe(true)
      expect(card.text()).toContain(type)
      expect(one(wrapper, `chn-mkt-manage-${id}`).exists()).toBe(true)
    }
    expect(one(wrapper, 'chn-market').text()).toContain(t('v2.chain.marketCustom'))
    await one(wrapper, 'chn-mkt-manage-groovy-split').trigger('click')
    await flushPromises()
    // P4a-1 裁决②：管理钮 → /v2/plugins/editor/{行主键 id}（原断言 /plugins/groovy-split/edit 已按
    // T 裁决权修改 —— 深链反转是本步目的，旧页跳转语义作废；本 fixture id=plugin_id，行主键深链
    // 的错位防错参断言在文末 P4A-K）
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/groovy-split')
  })
})

// ── H10 ───────────────────────────────────────────────────────────────────
describe('H10 — 启停（FcSwitch，disable 需 confirm）', () => {
  it('ENABLED 卡点击 → confirm({ variant:\'danger\' }) + disablePlugin(id) + reload；DISABLED 卡点击 → enablePlugin(id) 无 confirm', async () => {
    const { wrapper } = await factory()
    await one(wrapper, 'chn-switch-sign').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.disablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.disablePlugin).toHaveBeenCalledWith('sign')
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)

    await one(wrapper, 'chn-switch-security').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('security')
  })

  it('启停失败 → chn-action-error 显示（文案取 e?.message）', async () => {
    mocks.disablePlugin.mockRejectedValueOnce(new Error('engine push failed'))
    const { wrapper } = await factory()
    await one(wrapper, 'chn-switch-sign').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('engine push failed')
  })
})

// ── H11 ───────────────────────────────────────────────────────────────────
describe('H11 — 拖拽排序（chn-card 自带 @dragstart/@drop 可编程入口）', () => {
  it('同 lane reorder：卡 0 拖到卡 1 → sortGlobalPlugins(\'PRE\', [新序 ids]) + 成功 reload', async () => {
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-pre-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).toHaveBeenCalledTimes(1)
    // phase 用引擎 PluginPhase 原值（PRE/POST）；ids = 全 lane 新序（含置灰卡，后端全量提交）
    expect(mocks.sortGlobalPlugins).toHaveBeenCalledWith('PRE', ['tracing', 'sign', 'security'])
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('排序失败 → reload 回滚（服务端序恢复）+ chn-action-error', async () => {
    mocks.sortGlobalPlugins.mockRejectedValueOnce(new Error('sort rejected'))
    const { wrapper } = await factory()
    const cards = one(wrapper, 'chn-lane-pre-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').text()).toContain('sort rejected')
    // 回滚 = 重新拉取服务端全量（initial + rollback reload）
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
  })
})

// ── H12 ───────────────────────────────────────────────────────────────────
describe('H12 — loadEpoch 竞态', () => {
  it('慢 retry 挂起期间再点 retry（快）→ 快的生效；慢的后到不覆盖最新数据', async () => {
    // call#1 失败 → 错误态；call#2 慢（挂起）；call#3 快
    mocks.listPlugins.mockRejectedValueOnce(new Error('first down'))
    let resolveSlow!: (v: unknown) => void
    mocks.listPlugins.mockImplementationOnce(() => new Promise((r) => { resolveSlow = r }))
    const FAST_B = [makePlugin({ plugin_id: 'fresh-one', plugin_name: '新数据', plugin_phase: 'PRE', sort_order: 1 })]
    mocks.listPlugins.mockImplementationOnce(() => Promise.resolve(pageOf(FAST_B.map((r) => ({ ...r })))))

    const { wrapper } = await factory()
    await flushPromises()
    expect(one(wrapper, 'chn-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(false)

    await one(wrapper, 'chn-retry').trigger('click') // load#2 慢，挂起
    await flushPromises()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    // retry 挂起期间保持可点（契约见头注 chn-retry 行）
    expect(one(wrapper, 'chn-retry').exists()).toBe(true)

    await one(wrapper, 'chn-retry').trigger('click') // load#3 快，立即生效
    await flushPromises()
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['fresh-one'])

    resolveSlow(pageOf([makePlugin({ plugin_id: 'stale-one', plugin_name: '陈旧数据', plugin_phase: 'PRE', sort_order: 1 })]))
    await flushPromises()
    // 陈旧响应后到，不得覆盖最新数据
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['fresh-one'])
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
  })
})

// ── H13 ───────────────────────────────────────────────────────────────────
describe('H13 — 只读权限（canEdit(\'plugin\')=false）', () => {
  it('启停开关与安装钮不渲染；卡片不可拖（draggable≠true），dragstart/drop 不触发排序；市场与管理入口只读保留', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(wrapper.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(wrapper.find('[data-testid^="chn-mkt-install-"]').exists()).toBe(false)
    const card = one(wrapper, 'chn-card-sign')
    expect(card.exists()).toBe(true)
    expect(card.attributes('draggable')).not.toBe('true')
    await card.trigger('dragstart')
    await one(wrapper, 'chn-card-tracing').trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
    // 只读视图保留：泳道 + 市场 + 管理跳转（只读导航不受 canEdit 限制）
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
    expect(one(wrapper, 'chn-mkt-jwt').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-manage-jar-retry').exists()).toBe(true)
  })
})

// ── H14（S14-1 改写：占位升级为可点按钮 + 全局视图只有全局泳道带占位）─────────
describe('H14 — 泳道「从市场添加」可点占位（S14-1）', () => {
  it('S14-1: 全局视图可编辑泳道（pre-global/post-global）渲染可点占位 chn-add-*；路由泳道（不渲染）无占位', async () => {
    const { wrapper } = await factory()
    // 全局两条泳道恒渲染占位（原型 06：有卡也带「＋ 从市场添加」；S14-1 起可点击打开选择器）
    expect(one(wrapper, 'chn-add-pre-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-add-pre-global').text()).toContain(t('v2.chain.addFromMarket'))
    expect(one(wrapper, 'chn-add-post-global').exists()).toBe(true)
    // S14-1：路由泳道在全局视图不渲染 → 无占位
    expect(one(wrapper, 'chn-add-pre-route').exists()).toBe(false)
    expect(one(wrapper, 'chn-add-post-route').exists()).toBe(false)
  })
})

// ── H15 ───────────────────────────────────────────────────────────────────
describe('H15 — 加载失败与重试', () => {
  it('listPlugins reject → chn-error（loadFailed）+ chn-retry + 泳道不渲染；点重试重发成功后恢复', async () => {
    mocks.listPlugins.mockRejectedValueOnce(new Error('plugins down'))
    const { wrapper } = await factory()
    const err = one(wrapper, 'chn-error')
    expect(err.exists()).toBe(true)
    expect(err.text()).toContain(t('v2.chain.loadFailed'))
    expect(one(wrapper, 'chn-retry').text()).toContain(t('v2.chain.retry'))
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(false)
    await one(wrapper, 'chn-retry').trigger('click')
    await flushPromises()
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-error').exists()).toBe(false)
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(true)
  })
})

// ── H16 ───────────────────────────────────────────────────────────────────
describe('H16 — scope tab（S10a 只渲染，路由级内容归 S10b）', () => {
  it('全局 tab 激活（data-active="true"）+ 路由级 tab 存在未激活；点击路由级不崩、泳道保持', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-tabs').exists()).toBe(true)
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').text()).toContain(t('v2.chain.scopeGlobal'))
    const routeTab = one(wrapper, 'chn-scope-route')
    expect(routeTab.exists()).toBe(true)
    expect(routeTab.attributes('data-active')).not.toBe('true')
    await routeTab.trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-page').exists()).toBe(true)
    // S14-1/V-fix：根 testid 两种视图恒为 chn-lane-{key}（换视图不换 testid），
    // 锁定语义在根 data-locked + 泳道头 chn-lane-locked-* 上
    expect(one(wrapper, 'chn-lane-pre-global').exists()).toBe(true)
    expect(one(wrapper, 'chn-lane-locked-pre-global').exists()).toBe(true)
  })
})

// ── H17 ───────────────────────────────────────────────────────────────────
describe('H17 — SDK-only 与 375 横滚', () => {
  it('SDK-only：源码无 <el- 直用（铁律 2）；template 块无 CJK（文案一律 t()）', () => {
    expect(readSource()).not.toMatch(/<el-/)
    expect(readTemplate()).not.toMatch(/[\u4e00-\u9fff\u3000-\u303f\uff01-\uff5e]/)
  })

  it('chn-scroll 横滚容器包住五泳道 + 源码 overflow-x:auto（jsdom 无法实测 scrollWidth）', async () => {
    const { wrapper } = await factory()
    const scroller = one(wrapper, 'chn-scroll')
    expect(scroller.exists()).toBe(true)
    expect(scroller.find('[data-testid="chn-lane-pre-global"]').exists()).toBe(true)
    expect(scroller.find('[data-testid="chn-lane-post-global"]').exists()).toBe(true)
    expect(readSource()).toMatch(/overflow-x:\s*auto/)
  })
})

// ── H18 ───────────────────────────────────────────────────────────────────
describe('H18 — 模板无造数文案（裁决② 缺口不造数）', () => {
  it('template 块无 p95 / 实例 / QPS 剩余 / 合计开销 / 硬编码耗时数字', () => {
    const template = readTemplate()
    expect(template).not.toMatch(/p95/i)
    expect(template).not.toMatch(/实例/)
    expect(template).not.toMatch(/QPS\s*剩余/)
    expect(template).not.toMatch(/合计开销/)
    expect(template).not.toMatch(/\d+(?:\.\d+)?\s*ms/)
  })
})

// ═══════════════ S10b-T：路由级 scope（选择器/绑定泳道/排序/启停/join）═══════════════
// 契约：§4 S10 行 S10b 半步（~500 行）。裁决与 testid/i18n 契约见文件头注 S10b 追加段。

/** RouteNode fixture（Long→String 下 id 为字符串；嵌入 plugins/children 本步不用） */
function makeRouteNode(f: { id: string; route_name: string; route_type?: 'DISPATCH' | 'BACKEND'; path?: string }) {
  return {
    id: f.id,
    route_name: f.route_name,
    route_type: f.route_type ?? 'BACKEND',
    path: f.path,
    upstream_url: '',
    status: 'PUBLISHED',
    sort_order: 1,
    remark: '',
    tags: '',
    config_version: '7',
    created_at: 1793750400000,
    updated_at: 1793750400000,
    plugins: [] as unknown[],
    children: [] as unknown[]
  }
}

function defaultRoutes() {
  return [
    makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' }),
    makeRouteNode({ id: '5003', route_name: '商品服务', path: '/api/p/**' })
  ]
}

/** 绑定行（RouteBindingService.listBindings 实际返回形状；plugin_id = gw_plugin 行主键） */
function makeBinding(f: { binding_id: string; plugin_id: string; plugin_name: string; plugin_phase: 'PRE' | 'POST'; sort_order: number }) {
  return {
    binding_id: f.binding_id,
    route_id: '5001',
    plugin_id: f.plugin_id,
    plugin_name: f.plugin_name,
    plugin_phase: f.plugin_phase,
    sort_order: f.sort_order,
    binding_config: '{}'
  }
}

/** 5001 的绑定集：PRE ×1；POST ×2 —— 903（底层行停用、sort_order=0 更小）刻意排在 902 之前，
 *  钉死「绑定泳道停用卡不重排」（与全局泳道状态分桶规则相反，见头注裁决）。
 *  binding_id 用 90x、底层行主键用 8x —— 启停参数一旦传错（binding_id 当行 id）立刻红。 */
function defaultBindings() {
  return [
    makeBinding({ binding_id: '901', plugin_id: '81', plugin_name: '路由JWT校验', plugin_phase: 'PRE', sort_order: 1 }),
    makeBinding({ binding_id: '903', plugin_id: '83', plugin_name: '路由重试(停用)', plugin_phase: 'POST', sort_order: 0 }),
    makeBinding({ binding_id: '902', plugin_id: '82', plugin_name: '路由日志采样', plugin_phase: 'POST', sort_order: 1 })
  ]
}

/** 绑定卡启停状态 join 源：binding.plugin_id（gw_plugin 行主键）→ 全量 listPlugins（无 scope）行 */
function routeBoundRows() {
  return [
    makePlugin({ plugin_id: '81', plugin_name: '路由JWT校验', plugin_phase: 'PRE', scope: 'ROUTE', sort_order: 1 }),
    makePlugin({ plugin_id: '82', plugin_name: '路由日志采样', plugin_phase: 'POST', scope: 'ROUTE', sort_order: 1 }),
    makePlugin({ plugin_id: '83', plugin_name: '路由重试(停用)', plugin_phase: 'POST', scope: 'ROUTE', status: 'DISABLED', sort_order: 0 })
  ]
}

async function enterRouteScope(w: VueWrapper<any>) {
  await one(w, 'chn-scope-route').trigger('click')
  await flushPromises()
}

async function selectRoute(w: VueWrapper<any>, id = '5001') {
  await enterRouteScope(w)
  await one(w, `chn-route-opt-${id}`).trigger('click')
  await flushPromises()
}

const S10B_KEYS = ['routePickerLabel', 'routeSearchPlaceholder', 'routeSelectEmpty', 'routeJoinHint', 'badgeRoute']
  .map((k) => `v2.chain.${k}`)

// ── S10b i18n ─────────────────────────────────────────────────────────────
describe('S10b-i18n — 路由级新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S10B_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── S10b-B1 ───────────────────────────────────────────────────────────────
describe('S10b-B1 — scope 切换与路由选择器（惰性拉取）', () => {
  it('进入路由级：激活态翻转 + 选择器/join 提示渲染 + WIP 占位退场 + listRoutes 惰性首拉', async () => {
    const { wrapper } = await factory()
    // 全局 scope：选择器不渲染、路由清单不拉
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(true)
    expect(one(wrapper, 'chn-join-hint').exists()).toBe(true)
    // S10a 的 routeScopeWip 占位在 S10b 实装后退场（key 留在 locale 供既有 it.each）
    expect(one(wrapper, 'chn-page').text()).not.toContain(t('v2.chain.routeScopeWip'))
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
  })

  it('路由级切回全局：全局 tab 复活 + 选择器退场 + 五泳道保持全局内容（H16 语义延续）', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    await one(wrapper, 'chn-scope-global').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-scope-global').attributes('data-active')).toBe('true')
    expect(one(wrapper, 'chn-scope-route').attributes('data-active')).toBe('false')
    expect(one(wrapper, 'chn-route-picker').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-pre-global')).toEqual(['sign', 'tracing', 'security'])
  })
})

// ── S10b-B2 ───────────────────────────────────────────────────────────────
describe('S10b-B2 — 路由搜索与选中', () => {
  it('搜索按 route_name/path 客户端过滤、清空恢复；选项行含名称与路径', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-5002', 'chn-route-opt-5003'])
    expect(one(wrapper, 'chn-route-opt-5001').text()).toContain('用户服务分发')
    expect(one(wrapper, 'chn-route-opt-5001').text()).toContain('/api/u/**')
    await one(wrapper, 'chn-route-search').setValue('订单')
    expect(optIds()).toEqual(['chn-route-opt-5002'])
    await one(wrapper, 'chn-route-search').setValue('')
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-5002', 'chn-route-opt-5003'])
  })

  it('选中路由：data-selected 标记 + listBindings(route.id) + lane2/lane4 出现绑定卡 + 空态退场', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(true)
    expect(mocks.listBindings).not.toHaveBeenCalled()
    await one(wrapper, 'chn-route-opt-5001').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-route-opt-5001').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'chn-route-opt-5002').attributes('data-selected')).not.toBe('true')
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
    expect(mocks.listBindings).toHaveBeenCalledWith('5001')
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(false)
    expect(laneCards(wrapper, 'chn-lane-pre-route')).toEqual(['901'])
    expect(laneCards(wrapper, 'chn-lane-post-route')).toEqual(['903', '902'])
  })
})

// ── S10b-B3 ───────────────────────────────────────────────────────────────
describe('S10b-B3 — 绑定卡归位/卡序/徽标', () => {
  it('PRE→lane2、POST→lane4；卡序 = binding sort_order 升序且停用卡不重排（903 停用仍居首）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    expect(laneCards(wrapper, 'chn-lane-pre-route')).toEqual(['901'])
    expect(laneCards(wrapper, 'chn-lane-post-route')).toEqual(['903', '902'])
    const disabled = one(wrapper, 'chn-card-903')
    expect(disabled.attributes('data-state')).toBe('disabled')
    expect(disabled.text()).toContain(t('v2.chain.disabledLabel'))
    expect(one(wrapper, 'chn-card-902').attributes('data-state')).toBe('enabled')
  })

  it('绑定卡徽标 = badgeRoute（不带 badgeGlobal）；泳道 ×N 计数含停用；chn-add-* 占位沿用', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const card = one(wrapper, 'chn-card-901')
    expect(card.text()).toContain(t('v2.chain.badgeRoute'))
    expect(card.text()).not.toContain(t('v2.chain.badgeGlobal'))
    expect(one(wrapper, 'chn-lane-pre-route').text()).toMatch(/×1/)
    expect(one(wrapper, 'chn-lane-post-route').text()).toMatch(/×2/)
    expect(one(wrapper, 'chn-add-pre-route').exists()).toBe(true)
    expect(one(wrapper, 'chn-add-post-route').exists()).toBe(true)
  })
})

// ── S10b-B4（S14-1 改写：绑定卡开关拆除 →「解绑」；开关实际关底层全局行，绑定表无 enabled 列）──
describe('S10b-B4 — 路由卡「解绑」（S14-1：无开关，confirm(danger) → unbindPlugin → 重拉绑定）', () => {
  it('S14-1: 路由级视图无任何 chn-switch-*；路由卡有 chn-unbind-{binding_id}；点击 → confirm(danger) → unbindPlugin(\'5001\',\'902\')（binding_id）→ 绑定重拉；绝不调 enable/disablePlugin', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    // S14-1：开关全退场（路由卡 + 锁定的全局泳道卡都没有）
    expect(wrapper.find('[data-testid^="chn-switch-"]').exists()).toBe(false)
    expect(one(wrapper, 'chn-unbind-902').exists()).toBe(true)
    expect(one(wrapper, 'chn-unbind-902').text()).toContain(t('v2.chain.unbind'))
    mocks.listBindings.mockClear()
    await one(wrapper, 'chn-unbind-902').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({ variant: 'danger' }))
    expect(mocks.unbindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.unbindPlugin).toHaveBeenCalledWith('5001', '902')
    // S14-1 铁律：解绑绝不触碰底层插件行启停
    expect(mocks.disablePlugin).not.toHaveBeenCalled()
    expect(mocks.enablePlugin).not.toHaveBeenCalled()
    // 成功后重拉绑定
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
  })

  it('S14-1: confirm 拒绝 → unbindPlugin 不调；解绑失败 → chn-action-error 文案取 e?.message', async () => {
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-unbind-901').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()

    mocks.fcConfirm.mockResolvedValue(true) // 恢复确认通过（同一 mock 供 w2 使用）
    const { wrapper: w2 } = await factory()
    await selectRoute(w2)
    mocks.unbindPlugin.mockRejectedValueOnce(new Error('binding locked'))
    await one(w2, 'chn-unbind-901').trigger('click')
    await flushPromises()
    expect(one(w2, 'chn-action-error').exists()).toBe(true)
    expect(one(w2, 'chn-action-error').text()).toContain('binding locked')
  })
})

// ── S10b-B5 ───────────────────────────────────────────────────────────────
describe('S10b-B5 — 绑定拖拽排序（sortRoutePlugins，失败回滚）', () => {
  it('lane4 启用卡拖到首位 → sortRoutePlugins(\'5001\', \'POST\', 新序 binding_ids) + 成功重拉；不误调 sortGlobalPlugins', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    mocks.listBindings.mockClear()
    const cards = one(wrapper, 'chn-lane-post-route').findAll('[data-testid^="chn-card-"]')
    await cards[1].trigger('dragstart')
    await cards[0].trigger('drop')
    await flushPromises()
    expect(mocks.sortRoutePlugins).toHaveBeenCalledTimes(1)
    expect(mocks.sortRoutePlugins).toHaveBeenCalledWith('5001', 'POST', ['902', '903'])
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
    expect(mocks.listBindings).toHaveBeenCalledTimes(1)
  })

  it('排序失败 → 重拉回滚（卡序恢复 903→902）+ chn-action-error', async () => {
    mocks.sortRoutePlugins.mockRejectedValueOnce(new Error('binding sort rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const cards = one(wrapper, 'chn-lane-post-route').findAll('[data-testid^="chn-card-"]')
    await cards[1].trigger('dragstart')
    await cards[0].trigger('drop')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('binding sort rejected')
    expect(laneCards(wrapper, 'chn-lane-post-route')).toEqual(['903', '902'])
  })
})

// ── S10b-B6 ───────────────────────────────────────────────────────────────
describe('S10b-B6 — join 语义与 POST 相序（PluginExecutionFilter.compose 为权威）', () => {
  it('chn-join-hint 钉住「执行完回到全局后置链」；五泳道 DOM 序不变（post-route 先于 post-global）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const hint = one(wrapper, 'chn-join-hint')
    expect(hint.exists()).toBe(true)
    expect(hint.text()).toContain(t('v2.chain.routeJoinHint'))
    // join 语义本体钉在文案里（引擎 compose：POST = 路由绑定先、全局后）
    expect(String(dig(zhCN, 'v2.chain.routeJoinHint'))).toContain('全局后置')
    expect(String(dig(enUS, 'v2.chain.routeJoinHint'))).toMatch(/global POST/i)
    // S14-1/V-fix：泳道根 testid 两种视图恒为 chn-lane-{key}（执行顺序 = DOM 序不变）；
    // 选择器取 grid 直接子节点（section 根），排除泳道头上的 chn-lane-locked-* 嵌套 testid
    const lanes = wrapper.findAll('.chain-grid > [data-testid^="chn-lane-"]').map((l) => l.attributes('data-testid'))
    expect(lanes).toEqual([
      'chn-lane-pre-global', 'chn-lane-pre-route', 'chn-lane-forward', 'chn-lane-post-route', 'chn-lane-post-global'
    ])
  })
})

// ── S10b-B7 ───────────────────────────────────────────────────────────────
describe('S10b-B7 — 未选路由空态', () => {
  it('路由级已激活未选路由：chn-route-empty（routeSelectEmpty）+ 绑定泳道无卡 + 不发 listBindings', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-route-empty').exists()).toBe(true)
    expect(one(wrapper, 'chn-route-empty').text()).toContain(t('v2.chain.routeSelectEmpty'))
    expect(one(wrapper, 'chn-lane-pre-route').findAll('[data-testid^="chn-card-"]').length).toBe(0)
    expect(one(wrapper, 'chn-lane-post-route').findAll('[data-testid^="chn-card-"]').length).toBe(0)
    expect(mocks.listBindings).not.toHaveBeenCalled()
  })
})

// ═══════════════ S12-T：C-1 市场直达钮 + C-5 路由 tab 计数诚实化 ═══════════════
// 契约：§4 S12 行 ①⑤；裁决要点见文件头注 S12 追加段。既有用例一字未动，先红是预期。

const S12_KEYS = ['marketUploadJar', 'marketNewGroovy'].map((k) => `v2.chain.${k}`)

// ── S12 i18n ──────────────────────────────────────────────────────────────
describe('S12 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S12_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── S12-C1 ────────────────────────────────────────────────────────────────
describe('S12-C1 — 市场头「上传 JAR / 编写 Groovy」直达 v2 编辑器（P4a-1 深链反转后目标，见头注 P4a-1 段）', () => {
  it('两钮落市场区头（marketTitle 同排）+ 文案 i18n（marketUploadJar / marketNewGroovy）', async () => {
    const { wrapper } = await factory()
    const market = one(wrapper, 'chn-market')
    const jar = one(wrapper, 'chn-market-upload-jar')
    const groovy = one(wrapper, 'chn-market-new-groovy')
    expect(jar.exists()).toBe(true)
    expect(groovy.exists()).toBe(true)
    expect(jar.text()).toContain(t('v2.chain.marketUploadJar'))
    expect(groovy.text()).toContain(t('v2.chain.marketNewGroovy'))
    // 落市场区头（不在泳道/市场卡内）
    expect(market.find('[data-testid="chn-market-upload-jar"]').exists()).toBe(true)
    expect(market.find('[data-testid="chn-market-new-groovy"]').exists()).toBe(true)
  })

  it('点击 chn-market-upload-jar → /v2/plugins/editor/new?type=JAR（P4a-1 深链反转，T 裁决修改）', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-market-upload-jar').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/new')
    expect(router.currentRoute.value.query.type).toBe('JAR')
  })

  it('点击 chn-market-new-groovy → /v2/plugins/editor/new?type=GROOVY（P4a-1 深链反转，T 裁决修改）', async () => {
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-market-new-groovy').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/new')
    expect(router.currentRoute.value.query.type).toBe('GROOVY')
  })

  it('只读（canEdit=false）恒渲染（只读导航，同 chn-mkt-manage-* 先例）', async () => {
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-market-upload-jar').exists()).toBe(true)
    expect(one(wrapper, 'chn-market-new-groovy').exists()).toBe(true)
  })
})

// ── S12-C5 ────────────────────────────────────────────────────────────────
describe('S12-C5 — 路由级 tab 计数徽标诚实化（chn-scope-route-count）', () => {
  it('未拉取（全局 scope）→ 徽标不渲染且路由级 tab 文本无数字（现状保持，不新增前置请求）', async () => {
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(false)
    expect(one(wrapper, 'chn-scope-route').text()).not.toMatch(/\d/)
    expect(mocks.listRoutes).not.toHaveBeenCalled()
  })

  it('惰性拉取成功（3 条路由）→ 徽标 = 路由总数 3；切回全局徽标保留（routesLoaded 不回退）', async () => {
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const count = one(wrapper, 'chn-scope-route-count')
    expect(count.exists()).toBe(true)
    expect(count.text()).toBe('3')
    await one(wrapper, 'chn-scope-global').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(true)
    expect(one(wrapper, 'chn-scope-route-count').text()).toBe('3')
    // 诚实化不新增前置请求：整个往返只发这一次惰性拉取
    expect(mocks.listRoutes).toHaveBeenCalledTimes(1)
  })

  it('listRoutes 失败 → 徽标不渲染（数量未知不造数，routesLoaded 仍 false）', async () => {
    mocks.listRoutes.mockRejectedValue(new Error('routes down'))
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    expect(one(wrapper, 'chn-scope-route-count').exists()).toBe(false)
    expect(one(wrapper, 'chn-scope-route').text()).not.toMatch(/\d/)
  })
})


// ═══════════════ P4a-1-T：v2 编辑器深链反转 + 市场区配置/删除 ═══════════════
// 契约与裁决见文件头注 P4a-1 追加段。既有用例除头注列明的 3 处深链断言外一字未动。
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'

/** P4a-1 深链 fixture：行主键（id）≠ plugin_id（S10b 90x/8x 错位先例）——
 *  sign 已装（行主键 7001，config 待配置）、groovy-x / jar-y 自定义卡（7002/7003）。
 *  深链/落库参数一旦错传 plugin_id（'sign'/'groovy-x'）而非行主键立刻红。 */
function p4aGlobalRows() {
  return [
    { ...makePlugin({ plugin_id: 'sign', plugin_name: '签名校验', plugin_phase: 'PRE', sort_order: 1 }), id: '7001', config: '{"mode":"strict"}' },
    { ...makePlugin({ plugin_id: 'groovy-x', plugin_name: 'channel-split.groovy', plugin_phase: 'POST', plugin_type: 'GROOVY', sort_order: 2 }), id: '7002' },
    { ...makePlugin({ plugin_id: 'jar-y', plugin_name: 'upstream-retry.jar', plugin_phase: 'POST', plugin_type: 'JAR', sort_order: 3 }), id: '7003' }
  ]
}

/** P4a-1 取数分支：全局页换错位 fixture，路由级 join 分支沿用既有 routeBoundRows */
function mockP4aListPlugins() {
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(p4aGlobalRows().map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(routeBoundRows().map((r) => ({ ...r }))))
  )
}

/** 打开 sign 的配置弹窗（先钉配置钮存在再点，RED 时错误信息可读） */
async function openCfgDialog(w: VueWrapper<any>) {
  expect(one(w, 'chn-mkt-config-sign').exists(), '已装内置卡需有配置钮 chn-mkt-config-sign').toBe(true)
  await one(w, 'chn-mkt-config-sign').trigger('click')
  await flushPromises()
  expect(one(w, 'chn-cfg-dialog').exists(), '点击配置后需渲染 chn-cfg-dialog').toBe(true)
}

const P4A_KEYS = ['marketConfig', 'marketDelete', 'configTitle', 'configInvalid', 'deleteConfirmTitle', 'deleteConfirmText']
  .map((k) => `v2.chain.${k}`)

// ── P4A i18n ──────────────────────────────────────────────────────────────
describe('P4a-1 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(P4A_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })
})

// ── P4A-B/C/D/E/F/G：已装内置卡「配置」（FcDialog + PluginDynamicForm + validateConfig + updatePlugin）
describe('P4a-1-B — 已装内置卡配置钮（渲染边界）', () => {
  it('已装内置卡（sign）渲染 chn-mkt-config-sign；未装卡（jwt）不渲染；只读（canEdit=false）不渲染', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-config-sign').exists()).toBe(true)
    expect(one(wrapper, 'chn-mkt-config-sign').text()).toContain(t('v2.chain.marketConfig'))
    expect(one(wrapper, 'chn-mkt-config-jwt').exists()).toBe(false)
    mocks.canEdit.mockReturnValue(false)
    const { wrapper: w2 } = await factory()
    expect(one(w2, 'chn-mkt-config-sign').exists()).toBe(false)
  })
})

describe('P4a-1-C — 配置弹窗（FcDialog + PluginDynamicForm 纯 Fc）', () => {
  it('点击配置 → chn-cfg-dialog 渲染 + PluginDynamicForm(:plugin-id=类型 plugin_id, v-model=行 config 解析对象) + 标题 configTitle', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(false)
    expect(one(wrapper, 'chn-mkt-config-sign').exists(), '已装内置卡需有配置钮 chn-mkt-config-sign').toBe(true)
    await one(wrapper, 'chn-mkt-config-sign').trigger('click')
    await flushPromises()
    const dlg = one(wrapper, 'chn-cfg-dialog')
    expect(dlg.exists()).toBe(true)
    const form = wrapper.findComponent(PluginDynamicForm)
    expect(form.exists()).toBe(true)
    expect(form.props('pluginId')).toBe('sign')
    expect(form.props('modelValue')).toEqual({ mode: 'strict' })
    expect(wrapper.find('.fc-dialog__title').text()).toContain(t('v2.chain.configTitle'))
  })
})

describe('P4a-1-D — 配置保存（validateConfig 先行 → updatePlugin 行主键）', () => {
  it('保存 → validateConfig(\'sign\', JSON 串) 先于 updatePlugin(\'7001\', { config })，成功后弹窗内容退场', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    expect(one(wrapper, 'chn-cfg-save').exists(), '配置弹窗需有保存钮 chn-cfg-save').toBe(true)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(mocks.validateConfig).toHaveBeenCalledTimes(1)
    expect(mocks.validateConfig).toHaveBeenCalledWith('sign', '{"mode":"strict"}')
    // 校验先行于落库（旧 Builtin.saveConfig 语义）
    expect(mocks.validateConfig.mock.invocationCallOrder[0]).toBeLessThan(mocks.updatePlugin.mock.invocationCallOrder[0])
    expect(mocks.updatePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.updatePlugin).toHaveBeenCalledWith('7001', { config: '{"mode":"strict"}' })
    // 成功 → 弹窗内容退场（内容根 v-if 绑选中行）
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(false)
    expect(wrapper.findComponent(PluginDynamicForm).exists()).toBe(false)
  })

  it('validateConfig is_valid=false → chn-cfg-error（error_message 优先）+ 不落库 + 弹窗保持', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockResolvedValue({ is_valid: false, error_message: 'limit 必须 > 0' })
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-cfg-error').text()).toContain('limit 必须 > 0')
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-cfg-dialog').exists()).toBe(true)
  })

  it('validateConfig is_valid=false 且无 error_message → 兜底 configInvalid 文案', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockResolvedValue({ is_valid: false })
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').text()).toContain(t('v2.chain.configInvalid'))
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })

  it('validateConfig reject → chn-cfg-error（e.message）+ 不落库', async () => {
    mockP4aListPlugins()
    mocks.validateConfig.mockRejectedValue(new Error('validator down'))
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    await one(wrapper, 'chn-cfg-save').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-cfg-error').text()).toContain('validator down')
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })

  it('取消（chn-cfg-cancel）→ 不发 validateConfig / updatePlugin', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    await openCfgDialog(wrapper)
    expect(one(wrapper, 'chn-cfg-cancel').exists(), '配置弹窗需有取消钮 chn-cfg-cancel').toBe(true)
    await one(wrapper, 'chn-cfg-cancel').trigger('click')
    await flushPromises()
    expect(mocks.validateConfig).not.toHaveBeenCalled()
    expect(mocks.updatePlugin).not.toHaveBeenCalled()
  })
})

// ── P4A-H/I/J：自定义卡「删除」（confirm + deletePlugin 行主键 + reload）
describe('P4a-1-H — 自定义卡删除（confirm(danger) → deletePlugin 行主键 → reload）', () => {
  it('删除钮渲染 + 点击 → confirm({ variant:danger, title:deleteConfirmTitle }) → deletePlugin(\'7002\') → listPlugins 重拉', async () => {
    mockP4aListPlugins()
    const { wrapper } = await factory()
    const del = one(wrapper, 'chn-mkt-delete-groovy-x')
    expect(del.exists()).toBe(true)
    expect(del.text()).toContain(t('v2.chain.marketDelete'))
    await del.trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.fcConfirm).toHaveBeenCalledWith(expect.objectContaining({
      variant: 'danger',
      title: expect.stringContaining(t('v2.chain.deleteConfirmTitle'))
    }))
    expect(mocks.deletePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.deletePlugin).toHaveBeenCalledWith('7002')
    // reload（全局泳道重拉；初始 1 次 + 删除成功 1 次）
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('confirm 拒绝 → deletePlugin 不调', async () => {
    mockP4aListPlugins()
    mocks.fcConfirm.mockResolvedValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists(), '自定义卡需有删除钮 chn-mkt-delete-groovy-x').toBe(true)
    await one(wrapper, 'chn-mkt-delete-groovy-x').trigger('click')
    await flushPromises()
    expect(mocks.fcConfirm).toHaveBeenCalledTimes(1)
    expect(mocks.deletePlugin).not.toHaveBeenCalled()
  })

  it('删除失败 → chn-action-error（e.message）+ 回滚重拉', async () => {
    mockP4aListPlugins()
    mocks.deletePlugin.mockRejectedValueOnce(new Error('plugin in use'))
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists(), '自定义卡需有删除钮 chn-mkt-delete-groovy-x').toBe(true)
    await one(wrapper, 'chn-mkt-delete-groovy-x').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('plugin in use')
    expect(mocks.deletePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.listPlugins).toHaveBeenCalledTimes(2)
  })

  it('只读（canEdit=false）删除钮不渲染', async () => {
    mockP4aListPlugins()
    mocks.canEdit.mockReturnValue(false)
    const { wrapper } = await factory()
    expect(one(wrapper, 'chn-mkt-delete-groovy-x').exists()).toBe(false)
  })
})

// ── P4A-K：管理钮深链（行主键错位防错参；S12-C1/H9 的路径断言用 id=plugin_id 的既有 fixture）
describe('P4a-1-K — 管理钮深链修正（/v2/plugins/editor/{行主键}，行主键≠plugin_id）', () => {
  it('点击 chn-mkt-manage-groovy-x → /v2/plugins/editor/7002（行主键；传 plugin_id \'groovy-x\' 即红）', async () => {
    mockP4aListPlugins()
    const { wrapper, router } = await factory()
    await one(wrapper, 'chn-mkt-manage-groovy-x').trigger('click')
    await flushPromises()
    expect(router.currentRoute.value.path).toBe('/v2/plugins/editor/7002')
  })
})

// ═══════════════ S14-1-T：插件链作用域隔离（锁定泳道 + 单行模型四态选择器）═══════════════
// 契约：§12 S14-1（2026-11-30 用户裁决，单行模型修订版）；改写清单见文件头注 S14-1 段。

const S14_KEYS = ['scopeRouteHint', 'laneLockedNote', 'unbind', 'unbindConfirm', 'addPickerTitle',
  'pickAdd', 'pickAdded', 'installedTag', 'pickerEmpty', 'pickGlobalTag', 'pickGlobalNote',
  'pickRouteTag', 'pickRouteNote', 'pickScopeNote'].map((k) => `v2.chain.${k}`)

// ── S14 i18n ──────────────────────────────────────────────────────────────
describe('S14-1 — i18n 新增 key 双语存在（铁律 6，v2.chain.* 树）', () => {
  it.each(S14_KEYS)('%s 在 zh-CN 与 en-US 都存在', (key) => {
    expect(dig(zhCN, key), `zh-CN 缺少 ${key}`).toBeDefined()
    expect(dig(enUS, key), `en-US 缺少 ${key}`).toBeDefined()
  })

  it('addPickerTitle 带命名插值 {lane}（zh/en 同构）', () => {
    expect(String(dig(zhCN, 'v2.chain.addPickerTitle'))).toContain('{lane}')
    expect(String(dig(enUS, 'v2.chain.addPickerTitle'))).toContain('{lane}')
  })
})

// ── S14-L：路由级视图全局泳道灰显只读（V-fix：根 testid 恒定，锁定 testid 在泳道头）──
describe('S14-1-L — 路由级视图全局泳道锁定（根 data-locked=true，泳道头 chn-lane-locked-*）', () => {
  it('S14-1②: 泳道根恒为 chn-lane-{key} 且 data-locked=true；chn-lane-locked-{key} 挂在泳道头（锁标旁）；卡片无把手/无开关/不可拖，无「从市场添加」', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    for (const key of ['pre-global', 'post-global']) {
      // 根：testid 稳定（换视图不换 testid），锁定语义走 data-locked
      const lane = one(wrapper, `chn-lane-${key}`)
      expect(lane.exists(), `泳道根 chn-lane-${key}`).toBe(true)
      expect(lane.attributes('data-locked')).toBe('true')
      expect(lane.classes()).toContain('is-locked')
      expect(lane.text()).toContain(t('v2.chain.laneLockedNote'))
      expect(lane.find('[data-testid^="chn-add-"]').exists()).toBe(false)
      // 泳道头：chn-lane-locked-{key} 挂在 header.lane-h（锁图标旁）
      const head = lane.find(`[data-testid="chn-lane-locked-${key}"]`)
      expect(head.exists(), `泳道头 chn-lane-locked-${key}`).toBe(true)
      expect(head.classes()).toContain('lane-h')
      expect(head.text()).toContain(t(`v2.chain.lane${key === 'pre-global' ? 'PreGlobal' : 'PostGlobal'}`))
      // 只读卡
      const card = lane.find('[data-testid^="chn-card-"]')
      expect(card.exists(), '锁定泳道仍展示全局插件卡（只读）').toBe(true)
      expect(card.attributes('draggable')).not.toBe('true')
      expect(lane.find('.pg-grip').exists()).toBe(false)
    }
    // 锁定泳道全局卡只读展示（defaultGlobalRows 的 sign 在 pre-global）
    expect(one(wrapper, 'chn-lane-pre-global').find('[data-testid="chn-card-sign"]').exists()).toBe(true)
  })

  it('S14-1②: 锁定泳道卡片 dragstart/drop 不触发排序（guard 双保险）', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const cards = one(wrapper, 'chn-lane-pre-global').findAll('[data-testid^="chn-card-"]')
    await cards[0].trigger('dragstart')
    await cards[1].trigger('drop')
    await flushPromises()
    expect(mocks.sortGlobalPlugins).not.toHaveBeenCalled()
  })
})

// ── S14-E：路由卡「启用」（V-fix：新行落 DISABLED 且本页无开关 → 单侧启用入口）──
describe('S14-1-E — 路由卡「启用」（chn-enable-{binding_id} → enablePlugin(行 id) → 重拉绑定）', () => {
  it('S14-1/V-fix: 底层 DISABLED 的绑定卡（903 → 行 83）有「已停用」tag + chn-enable-903；点击 → enablePlugin(\'83\') → 绑定重拉；不调 bind/unbind/disablePlugin', async () => {
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    const card = one(wrapper, 'chn-card-903')
    expect(card.attributes('data-state')).toBe('disabled')
    expect(card.text()).toContain(t('v2.chain.disabledLabel'))
    const btn = one(wrapper, 'chn-enable-903')
    expect(btn.exists(), '底层停用的路由卡应有启用钮 chn-enable-903').toBe(true)
    expect(btn.text()).toContain(t('common.enable'))
    // ENABLED 底层的绑定卡（901/902）无启用钮
    expect(one(wrapper, 'chn-enable-901').exists()).toBe(false)
    expect(one(wrapper, 'chn-enable-902').exists()).toBe(false)
    mocks.listBindings.mockClear()
    await btn.trigger('click')
    await flushPromises()
    expect(mocks.enablePlugin).toHaveBeenCalledTimes(1)
    expect(mocks.enablePlugin).toHaveBeenCalledWith('83') // 行主键 targetId，非 binding_id 903
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.unbindPlugin).not.toHaveBeenCalled()
    expect(mocks.disablePlugin).not.toHaveBeenCalled() // 无「停用」侧
    expect(mocks.listBindings).toHaveBeenCalledTimes(1) // refreshRouteData 重拉
  })

  it('S14-1/V-fix: 启用失败 → chn-action-error（e.message）', async () => {
    mocks.enablePlugin.mockRejectedValueOnce(new Error('enable rejected'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-enable-903').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-action-error').exists()).toBe(true)
    expect(one(wrapper, 'chn-action-error').text()).toContain('enable rejected')
  })
})

// ── S14-P：泳道选择器（单行模型四态）──────────────────────────────────────
/** S14-P 取数分支：全局页/全量行页都可注入自定义行 */
function mockS14ListPlugins(globalRows: ReturnType<typeof makePlugin>[], allRows: ReturnType<typeof makePlugin>[]) {
  mocks.listPlugins.mockImplementation((params?: { scope?: string }) =>
    params?.scope === 'GLOBAL'
      ? Promise.resolve(pageOf(globalRows.map((r) => ({ ...r }))))
      : Promise.resolve(pageOf(allRows.map((r) => ({ ...r }))))
  )
}

describe('S14-1-P1 — 路由泳道选择器：阶段过滤 + GLOBAL 行置灰 + 无行 create→bind', () => {
  it('S14-1④: 点 chn-add-post-route → chn-add-picker 打开（标题带泳道名）只列 POST 类型；GLOBAL 行置灰「全局生效」绝不入绑；无行项「添加」→ createPlugin(ROUTE/POST/ENABLED) 取新行 id → bindPlugin', async () => {
    mocks.createPlugin.mockResolvedValue({ data: { id: '95' } })
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-post-route').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists(), '选择器弹窗 chn-add-picker').toBe(true)
    // 标题带泳道名（t() helper 不插值，手工替换 {lane}）
    expect(one(wrapper, 'chn-page').text())
      .toContain(String(dig(zhCN, 'v2.chain.addPickerTitle')).replace('{lane}', t('v2.chain.lanePostRoute')))
    // V-fix：弹窗含作用域/默认停用说明句（pickScopeNote）
    expect(picker.text()).toContain(t('v2.chain.pickScopeNote'))
    // 阶段过滤：POST 类型（logging/cache）在列，PRE 类型（jwt/sign）不在
    expect(one(wrapper, 'chn-pick-global-logging').exists()).toBe(true)
    expect(one(wrapper, 'chn-pick-cache').exists()).toBe(true)
    expect(one(wrapper, 'chn-pick-jwt').exists()).toBe(false)
    expect(one(wrapper, 'chn-pick-sign').exists()).toBe(false)
    // GLOBAL 行（logging）置灰「全局生效」+ 说明句（说明在行内 note 位，弹窗根上断言），无添加钮
    const grey = one(wrapper, 'chn-pick-global-logging')
    expect(grey.text()).toContain(t('v2.chain.pickGlobalTag'))
    expect(picker.text()).toContain(t('v2.chain.pickGlobalNote'))
    expect(one(wrapper, 'chn-pick-logging').exists()).toBe(false)
    // 无行项（cache）点「添加」→ createPlugin(ROUTE 行, phase=泳道阶段) → bindPlugin(新行 id)
    mocks.bindPlugin.mockClear()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.createPlugin).toHaveBeenCalledWith(expect.objectContaining({
      plugin_id: 'cache', plugin_type: 'BUILTIN', plugin_phase: 'POST', scope: 'ROUTE', status: 'ENABLED', config: '{}'
    }))
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '95', binding_config: '{}' })
    // S14-1 铁律：绝不以 GLOBAL 行 id（logging 行）调 bindPlugin
    expect(mocks.bindPlugin).not.toHaveBeenCalledWith('5001', expect.objectContaining({ plugin_id: 'logging' }))
    // 成功后绑定重拉（refreshRouteData）+ 弹窗关闭
    expect(mocks.listBindings).toHaveBeenCalledTimes(2)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })

  it('S14-1④: createPlugin 失败 → bindPlugin 不调 + chn-action-error + 弹窗保持', async () => {
    mocks.createPlugin.mockRejectedValueOnce(new Error('plugin id taken'))
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-post-route').trigger('click')
    await flushPromises()
    await one(wrapper, 'chn-pick-cache').trigger('click')
    await flushPromises()
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(one(wrapper, 'chn-action-error').text()).toContain('plugin id taken')
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(true)
  })
})

describe('S14-1-P2/P3 — 路由泳道选择器：既有 ROUTE 行（未绑直绑 / 已绑置灰）', () => {
  /** ROUTE 行 fixture：行主键 820 ≠ plugin_id rt-post（错位防传参），POST 阶段落 post-route 泳道 */
  function rtRow(over: Record<string, unknown> = {}) {
    return { ...makePlugin({ plugin_id: 'rt-post', plugin_name: '路由后置插件', plugin_phase: 'POST', scope: 'ROUTE', sort_order: 1 }), id: '820', ...over }
  }
  function mockRtPost(bound: boolean) {
    mockS14ListPlugins(defaultGlobalRows(), [rtRow()])
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('rt-post', { plugin_name: '路由后置插件', plugin_phase: 'POST', description: 'route-scoped post plugin' })
    ])
    mocks.listBindings.mockResolvedValue(bound
      ? [{ binding_id: '910', route_id: '5001', plugin_id: '820', plugin_name: '路由后置插件', plugin_phase: 'POST', sort_order: 1, binding_config: '{}' }]
      : [])
  }

  it('S14-1④: ROUTE 行未绑 →「添加」直接用该行 id（820）bindPlugin，不 createPlugin', async () => {
    mockRtPost(false)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-post-route').trigger('click')
    await flushPromises()
    expect(one(wrapper, 'chn-pick-rt-post').exists()).toBe(true)
    expect(one(wrapper, 'chn-pick-added-rt-post').exists()).toBe(false)
    await one(wrapper, 'chn-pick-rt-post').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
    expect(mocks.bindPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.bindPlugin).toHaveBeenCalledWith('5001', { plugin_id: '820', binding_config: '{}' })
  })

  it('S14-1④: ROUTE 行已绑当前路由 → 置灰 chn-pick-added-*「已添加」，无添加钮不重绑', async () => {
    mockRtPost(true)
    const { wrapper } = await factory()
    await selectRoute(wrapper)
    await one(wrapper, 'chn-add-post-route').trigger('click')
    await flushPromises()
    const grey = one(wrapper, 'chn-pick-added-rt-post')
    expect(grey.exists()).toBe(true)
    expect(grey.text()).toContain(t('v2.chain.pickAdded'))
    expect(one(wrapper, 'chn-pick-rt-post').exists()).toBe(false)
    expect(mocks.bindPlugin).not.toHaveBeenCalled()
    expect(mocks.createPlugin).not.toHaveBeenCalled()
  })
})

describe('S14-1-P4 — 全局泳道选择器：无行安装 / GLOBAL 行置灰 / ROUTE 行置灰', () => {
  it('S14-1⑤: 点 chn-add-pre-global（全局视图）→ 选择器只列 PRE 类型；无行项「添加」= installBuiltin（createPlugin GLOBAL 行 + reload）；GLOBAL 行置灰「已安装」；ROUTE 行置灰「路由级插件」', async () => {
    mockS14ListPlugins(defaultGlobalRows(), [
      ...routeBoundRows(),
      // ROUTE 行的全局泳道形态：dingtalk 类（种子里即 ROUTE 行）
      makePlugin({ plugin_id: 'rt-pre', plugin_name: '路由级前置', plugin_phase: 'PRE', scope: 'ROUTE', sort_order: 5 })
    ])
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('jwt', { plugin_name: 'JWT 鉴权', plugin_phase: 'PRE', description: 'token 校验' }),
      makeBuiltinType('sign', { plugin_name: '签名校验', plugin_phase: 'PRE', description: 'HMAC 签名' }),
      makeBuiltinType('rt-pre', { plugin_name: '路由级前置', plugin_phase: 'PRE', description: 'route-scoped' }),
      makeBuiltinType('logging', { plugin_name: '日志采样', plugin_phase: 'POST', description: '访问日志' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-pre-global').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists()).toBe(true)
    // 阶段过滤：PRE 在列，POST（logging）不在
    expect(one(wrapper, 'chn-pick-jwt').exists()).toBe(true)
    expect(one(wrapper, 'chn-pick-logging').exists()).toBe(false)
    // GLOBAL 行（sign）置灰「已安装」（installedTag）
    const greyAdded = one(wrapper, 'chn-pick-added-sign')
    expect(greyAdded.exists()).toBe(true)
    expect(greyAdded.text()).toContain(t('v2.chain.installedTag'))
    expect(one(wrapper, 'chn-pick-sign').exists()).toBe(false)
    // ROUTE 行（rt-pre）置灰「路由级插件」+ 说明句（说明在行内 note 位，弹窗根上断言），无添加钮
    const greyRoute = one(wrapper, 'chn-pick-route-rt-pre')
    expect(greyRoute.exists()).toBe(true)
    expect(greyRoute.text()).toContain(t('v2.chain.pickRouteTag'))
    expect(picker.text()).toContain(t('v2.chain.pickRouteNote'))
    expect(one(wrapper, 'chn-pick-rt-pre').exists()).toBe(false)
    // 无行项（jwt）点「添加」= installBuiltin：createPlugin GLOBAL 行 + reload 落泳道
    await one(wrapper, 'chn-pick-jwt').trigger('click')
    await flushPromises()
    expect(mocks.createPlugin).toHaveBeenCalledTimes(1)
    expect(mocks.createPlugin).toHaveBeenCalledWith(expect.objectContaining({ plugin_id: 'jwt', scope: 'GLOBAL' }))
    // listPlugins 次数 = 挂载全局取数 1 + 打开全局选择器补拉全量行 1（S14-1 判态）+ 安装成功 reload 1
    expect(mocks.listPlugins).toHaveBeenCalledTimes(3)
    expect(one(wrapper, 'chn-add-picker').exists()).toBe(false)
  })
})

describe('S14-1-P5 — 选择器空目录', () => {
  it('S14-1: 该阶段无内置类型 → pickerEmpty 空态，无任何 pick 行', async () => {
    mocks.listBuiltinTypes.mockResolvedValue([
      makeBuiltinType('jwt', { plugin_name: 'JWT 鉴权', plugin_phase: 'PRE', description: 'token 校验' })
    ])
    const { wrapper } = await factory()
    await one(wrapper, 'chn-add-post-global').trigger('click')
    await flushPromises()
    const picker = one(wrapper, 'chn-add-picker')
    expect(picker.exists()).toBe(true)
    expect(picker.text()).toContain(t('v2.chain.pickerEmpty'))
    expect(wrapper.find('[data-testid^="chn-pick-"]').exists()).toBe(false)
  })
})

// ═══════════════ S17-U1 D-4：路由选择器展平 children（子路由可达）═══════════════
// 缺陷（第四轮巡检 D-4）：选择器用 listRoutes() 只取顶层，api_gateway 的子路由（含唯二有
// 路由级绑定的 user/order）进不了路由级链视图。裁决 A：展平 children，选项「父 › 子」，
// testid chn-route-opt-{id} 不变；顺序父在前、子紧随；默认选中仍为顶层第一条（本页无默认
// 选中，保持不自动选子）；搜索同时匹配父名与子名。
/** 带 2 条子路由的路由树（5001 DISPATCH 下挂 6001/6002） */
function s17RoutesWithChildren() {
  return [
    {
      ...makeRouteNode({ id: '5001', route_name: '用户服务分发', route_type: 'DISPATCH', path: '/api/u/**' }),
      children: [
        makeRouteNode({ id: '6001', route_name: '用户下单', path: '/api/u/order/**' }),
        makeRouteNode({ id: '6002', route_name: '用户查询', path: '/api/u/query/**' })
      ]
    },
    makeRouteNode({ id: '5002', route_name: '订单服务', path: '/api/o/**' }),
    makeRouteNode({ id: '5003', route_name: '商品服务', path: '/api/p/**' })
  ]
}

describe('S17-U1 D-4 — 路由选择器含子路由（展平 children）', () => {
  it('有 children 时选项数 = 顶层 + 子（父在前、子紧随）；子 testid 用子路由 id、显示「父 › 子」；点子项拉子路由绑定', async () => {
    mocks.listRoutes.mockResolvedValue(s17RoutesWithChildren())
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    expect(optIds()).toEqual([
      'chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002',
      'chn-route-opt-5002', 'chn-route-opt-5003'
    ])
    expect(one(wrapper, 'chn-route-opt-6001').text()).toContain('用户服务分发 › 用户下单')
    expect(one(wrapper, 'chn-route-opt-6001').text()).toContain('/api/u/order/**')
    // 顶层选项保持原名直显（无「›」链名前缀）
    expect(one(wrapper, 'chn-route-opt-5001').text()).not.toContain('›')
    // 子路由可进路由级链视图：点击子项 → listBindings(子 id) + 选中标记
    await one(wrapper, 'chn-route-opt-6001').trigger('click')
    await flushPromises()
    expect(mocks.listBindings).toHaveBeenCalledWith('6001')
    expect(one(wrapper, 'chn-route-opt-6001').attributes('data-selected')).toBe('true')
    expect(one(wrapper, 'chn-route-opt-5001').attributes('data-selected')).not.toBe('true')
  })

  it('搜索同时匹配父名与子名：搜父名出父 + 全部子；搜子名只出该子；清空恢复', async () => {
    mocks.listRoutes.mockResolvedValue(s17RoutesWithChildren())
    const { wrapper } = await factory()
    await enterRouteScope(wrapper)
    const optIds = () => wrapper.findAll('[data-testid^="chn-route-opt-"]').map((o) => o.attributes('data-testid'))
    await one(wrapper, 'chn-route-search').setValue('用户服务分发')
    expect(optIds()).toEqual(['chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002'])
    await one(wrapper, 'chn-route-search').setValue('用户下单')
    expect(optIds()).toEqual(['chn-route-opt-6001'])
    await one(wrapper, 'chn-route-search').setValue('')
    expect(optIds()).toEqual([
      'chn-route-opt-5001', 'chn-route-opt-6001', 'chn-route-opt-6002',
      'chn-route-opt-5002', 'chn-route-opt-5003'
    ])
  })
})
