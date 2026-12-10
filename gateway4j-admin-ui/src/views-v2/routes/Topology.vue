<template>
  <!-- S26-F2: route topology page — the overview map without metrics/health data.
       Root defines --ov-violet (dispatch node semantic violet alias, same as Overview).
       S26-F3: fixed two-column shell (map + always-present right panel), pan/zoom enabled,
       desktop viewport-fitting height (is-full, measured offset), gateway-origin compact map. -->
  <div
    ref="rootEl"
    class="v2-route-topology"
    data-testid="rt-root"
    :class="{ 'is-full': fullH != null }"
    :style="fullH != null ? { height: `${fullH}px` } : undefined"
  >
    <FcSection>
      <!-- Both topology and route-list must succeed before drawing; either failing shows one
           error bar with a retry that reloads both sources. -->
      <LoadErrorBar v-if="failed" testid="rt-error" message-key="v2.routeTopology.loadFailed" @retry="reloadAll" />

      <!-- S26-F3: fixed two columns on desktop (map + 336px panel, both viewport-fitting);
           ≤1100px collapses to one column with the panel below the map. -->
      <div class="rt-grid">
        <div class="rt-canvas-card" data-testid="rt-canvas">
          <div class="rt-card-h">
            <b>{{ t('v2.routeTopology.title') }}</b>
            <span class="rt-card-hint">{{ t('v2.routeTopology.hint') }}</span>
          </div>
          <!-- Both sources must succeed before drawing (ticket contract). pan-zoom (S26-F3):
               zoom/pan toolbar; the map container width no longer follows selection, so the
               component is mounted without a re-fit key (selection must not re-scale the map). -->
          <TopologyGraph
            v-if="!failed"
            pan-zoom
            :zoom-labels="zoomLabels"
            :nodes="nodes"
            :edges="edges"
            :canvas-w="canvasW"
            :canvas-h="canvasH"
            :selected-route-id="selRouteId"
            :plugins-degraded="pluginsDegraded"
            show-lifecycle
            :lifecycle-text="lifecycleText"
            @node-click="onNodeClick"
            @node-dblclick="openNodeDetail"
            @node-enter="onNodeEnter"
            @node-space="onNodeSpace"
          />
        </div>

        <!-- S26-F3: right panel column is always present. Route branch = RoutePluginPanel
             (S25-F2b shared component); empty selection = placeholder (an entry for the
             shared-chain panel will be added here in S26-F4). -->
        <div class="rt-side" data-testid="rt-side">
          <RoutePluginPanel
            v-if="sel?.kind === 'route'"
            v-model:route-id="selRouteId"
            @close="closeRoutePanel"
            @changed="reloadAll"
            @open-chain="openChainFromPanel"
          />
          <div v-else class="rt-side-ph" data-testid="rt-side-placeholder">
            <FcIcon name="ri-cursor-line" :size="22" />
            <p>{{ t('v2.routeTopology.sidePlaceholder') }}</p>
          </div>
        </div>
      </div>
    </FcSection>
  </div>
</template>

<script setup lang="ts">
// S26-F2：路由拓扑页 —— 以 S26-F1 共用拓扑地图（配置模式）为底、去指标/健康数据的只读页。
// 数据两源独立降级：getTopology()（节点/连线）+ listRoutes()（匹配 path 与名称的配置来源，
// 不碰 traffic-summary / 审计接口）；两份都成功才画图，任一失败 → rt-error 错误条 + 重试（重拉两份）。
// S26-F3：① pan-zoom 平移缩放地图（文案走 i18n，经 zoom-labels 传入，组件不写死）；
// ② 桌面高度用满（is-full = innerHeight − 根顶实测偏移 − 外壳 .v2-page 下内边距，窄屏回自然流）；
// ③ 右栏固定两列常驻（未选中 = 占位态，S26-F4 将加共享段面板入口）；选中不触发重新适应（不传再适应 key）；
// ④ gateway 起点模式（origin: 'gateway'，去掉客户端/插件链节点）+ 紧凑节点（compact: true）。
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcIcon, FcSection } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import { getTopology, type TopologyNode, type TopologyEdge } from '@/api/misc'
import { listRoutes, type RouteNode } from '@/api/routes'
import { withTransientRetry } from '@/api/http'
// S25-F2b：路由插件侧栏面板（自包含组件，自己取数自己发写请求；本页只管选中态与事件编排）
import RoutePluginPanel from '@/views-v2/plugins/components/RoutePluginPanel.vue'
// S26-F1：拓扑地图共用件（布局 composable 配置模式 + 纯展示组件）；LaidNode 供节点事件签名
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import { useTopologyLayout, type LaidNode } from '@/components-v2/topology/useTopologyLayout'

const { t } = useI18n()
const router = useRouter()

const topoNodes = ref<TopologyNode[]>([])
const topoEdges = ref<TopologyEdge[]>([])
const topoFailed = ref(false)
const pluginsDegraded = ref(false)
const routes = ref<RouteNode[]>([])
const routesFailed = ref(false)

/** 两份都成功才画图；任一失败 → 单一错误条（重试重拉两份，口径同票面） */
const failed = computed(() => topoFailed.value || routesFailed.value)

onMounted(() => {
  measureFull()
  window.addEventListener('resize', onResize)
  void reloadAll()
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onResize)
})

function onResize(): void {
  measureFull()
}

// ── S26-F3 追加 ②：桌面高度用满 —— 根钉到「视口高 − 根顶实测偏移 − 外壳下内边距」，页面不出
// 纵向滚动条；窄屏（≤1100px 单列、侧栏下沉）保持自然流（地图靠组件 min-height 480 兜底）。
const rootEl = ref<HTMLElement | null>(null)
const fullH = ref<number | null>(null)

function measureFull(): void {
  const el = rootEl.value
  const inner = window.innerHeight
  const narrow = typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 1100px)').matches
  if (!el || narrow || !(inner > 0)) {
    fullH.value = null
    return
  }
  // 偏移全走实测：根顶 y（已含 body UA 上外边距的既有偏移）+ 外壳 .v2-page 下内边距。
  // 注：全站页面 scrollHeight = 100vh + 16（body UA 外边距 8 + .v2-side 100vh 自 body 偏移起量）
  // —— 这是外壳全局性状（总览页同值），不属本页可修；本页保证「内容不再额外撑出滚动」。
  const page = document.querySelector('.v2-page')
  const padBottom = page ? parseFloat(getComputedStyle(page).paddingBottom) || 0 : 0
  const h = Math.round(inner - el.getBoundingClientRect().top - padBottom)
  // 过矮（窗口极端矮/被遮挡）不启用，回自然流
  fullH.value = h >= 320 ? h : null
}

/** 拓扑主体；失败 → topoFailed（瞬时故障先自动退避重试至多 2 次，同总览口径） */
async function loadTopology() {
  try {
    const res = await withTransientRetry(() => getTopology())
    topoNodes.value = res?.nodes ?? []
    topoEdges.value = res?.edges ?? []
    pluginsDegraded.value = res?.plugins_degraded === true
    topoFailed.value = false
  } catch {
    topoNodes.value = []
    topoEdges.value = []
    pluginsDegraded.value = false
    topoFailed.value = true
  }
}

/** 路由清单树（匹配 path / 名称的配置来源）；失败 → routesFailed */
async function loadRoutes() {
  try {
    routes.value = await withTransientRetry(() => listRoutes())
    routesFailed.value = false
  } catch {
    routes.value = []
    routesFailed.value = true
  }
}

/** 面板 changed / 错误条重试共用：两份各重拉一次（互不拖垮，各自落各自的失败位） */
function reloadAll() {
  void loadTopology()
  void loadRoutes()
}

/** S26-F2：listRoutes 树拍平成 id → { name, path } 索引（useTopologyLayout 配置模式数据源） */
const routeInfo = computed(() => {
  const map = new Map<string, { name?: string; path?: string }>()
  const walk = (list: RouteNode[]) => {
    for (const n of list ?? []) {
      map.set(n.id, { name: n.route_name, path: n.path })
      if (n.children?.length) walk(n.children)
    }
  }
  walk(routes.value)
  return map
})

// ── S26-F3 追加 B/C：gateway 起点模式（无客户端/插件链节点，网关→根路由合成边）+ 紧凑节点 ──
const { nodes, edges, canvasW, canvasH } = useTopologyLayout({
  topoNodes,
  topoEdges,
  text: t,
  routeInfo,
  origin: 'gateway',
  compact: true
})

// ── S26-F3：缩放工具条文案（组件不写死文案，全经 zoom-labels 传入）──────────────
const zoomLabels = computed(() => ({
  zoomIn: t('v2.routeTopology.zoomIn'),
  zoomOut: t('v2.routeTopology.zoomOut'),
  zoomFit: t('v2.routeTopology.zoomFit'),
  hint: t('v2.routeTopology.zoomHint')
}))

// ── 生命周期角标（S26-F2 新增小增强）：文案复用 v2.routes.status* 既有 key；
// PUBLISHED 不出角标（TopologyGraph LIFECYCLE_SHOWN 只认 DRAFT/OFFLINE/CHANGING）──
const STATUS_KEYS: Record<string, string> = {
  DRAFT: 'v2.routes.statusDraft',
  OFFLINE: 'v2.routes.statusOffline',
  CHANGING: 'v2.routes.statusChanging'
}
function lifecycleText(status: string): string {
  const key = STATUS_KEYS[status]
  return key ? t(key) : ''
}

// ── 右栏选择对象（S26-F3 追加 A；S26-F4 结构预留）────────────────────────
// 本票只落 route 分支（RoutePluginPanel）与占位态；gateway 分支为下一票「共享段面板」预留，
// 本票网关节点不可选中（页面层忽略它的单击，组件照常上抛 nodeClick）。
type RtSelection = { kind: 'route'; routeId: string } | { kind: 'gateway' } | null
const sel = ref<RtSelection>(null)

/** RoutePluginPanel 的 v-model:route-id 接线（面板内切换路由 → 选中态跟随） */
const selRouteId = computed({
  get: () => (sel.value?.kind === 'route' ? sel.value.routeId : ''),
  set: (v: string) => {
    if (v) sel.value = { kind: 'route', routeId: v }
  }
})

// S26-FV（票面 A2.2）：失败后不得残留上一次成功时的半截地图与选中态 ——
// ① 任一源失败 → 地图已撤（v-if=!failed），选中态一并清（右栏回占位态）；
// ② 重拉成功但选中路由不在新拓扑（路由被删 / 拓扑不再含它）→ 同样回占位态。
// 与总览「重拉后仍保持选中」的差异是票面明定的收口：本页选中态跟随地图存活。
watch(failed, (isFailed) => {
  if (isFailed && sel.value) sel.value = null
})
watch(nodes, (list) => {
  const cur = sel.value
  if (cur?.kind !== 'route') return
  if (!list.some((n) => n.routeId != null && n.routeId === cur.routeId)) sel.value = null
})

/** id 空兜底不导航不 throw（Overview 同款落点） */
function openRouteDetail(id: string | null | undefined): void {
  if (!id) return
  void router.push(`/v2/routes/${id}/detail`)
}

function openNodeDetail(n: LaidNode): void {
  openRouteDetail(n.routeId)
}

/** 选中路由节点：打开右栏面板；≤1100px 单列下沉时把面板滚进视口（桌面双列无感） */
function selectRouteNode(routeId: string): void {
  if (!routeId) return
  sel.value = { kind: 'route', routeId }
  void nextTick(() => {
    if (typeof window.matchMedia !== 'function' || !window.matchMedia('(max-width: 1100px)').matches) return
    const scrollSide = () => (document.querySelector('.rt-side') as HTMLElement | null)?.scrollIntoView({ block: 'nearest' })
    scrollSide()
    // S26-FV（A2.4 真浏览器核验）：面板五源并发取数异步撑高侧栏——nextTick 一次 nearest
    // 量的是骨架高度（面板尚短不滚动），长高后大半落在折叠线下（1000×800 实测 top=553 不动，
    // 总览右列因自带三张静态卡不存在此问题）→ 撑高期间补滚，1.5s 后撤观察器兜底收敛。
    if (typeof ResizeObserver !== 'function') return
    const el = document.querySelector('.rt-side')
    if (!el) return
    const ro = new ResizeObserver(() => scrollSide())
    ro.observe(el)
    window.setTimeout(() => ro.disconnect(), 1500)
  })
}

/** 关闭面板（rpp-close / 面板内 Esc）→ 清选中回占位态，焦点回来源路由节点（节点随重拉可能重建 → 按 routeId 现查） */
function closeRoutePanel(): void {
  const prev = sel.value
  sel.value = null
  if (prev?.kind !== 'route') return
  void nextTick(() => {
    const n = nodes.value.find((x) => x.routeId != null && x.routeId === prev.routeId)
    if (!n) return
    ;(document.querySelector(`[data-testid="topo-node-${n.key}"]`) as HTMLElement | null)?.focus()
  })
}

/** 单击：路由节点 = 选中开右栏面板（不导航，双击才是详情）；网关等其余节点本票不选中（S26-F4 预留） */
function onNodeClick(n: LaidNode): void {
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** 路由节点 Space = 单击语义（.prevent 防页面滚动） */
function onNodeSpace(n: LaidNode): void {
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** Enter：路由节点 = 双击的键盘等价 */
function onNodeEnter(n: LaidNode): void {
  openNodeDetail(n)
}

/** 面板「在插件链页打开」→ 链页路由视图并选中该路由（链页读 query 深链） */
function openChainFromPanel(routeId: string): void {
  void router.push(`/v2/plugins/chain?scope=route&route=${routeId}`)
}
</script>

<style scoped lang="scss">
/* 分发类型语义紫：与总览页同款收编（--app-secondary 第四色相档），页内保留 --ov-violet 别名
   ——TopologyGraph 的 is-dispatch 节点样式依赖页面根定义该别名（S26-F2 裁决②） */
.v2-route-topology {
  --ov-violet: var(--app-secondary);
  min-width: 0;
}

/* S26-F3 追加 ②：高度用满 —— 桌面（JS 量出 fullH）把根钉到视口，链路
   root → fc-section → fc-section__body → rt-grid 全部拉伸，页面不出纵向滚动条 */
.v2-route-topology.is-full {
  display: flex;
  flex-direction: column;

  > .fc-section {
    flex: 1;
    min-height: 0;
    display: flex;
    flex-direction: column;
    /* S26-FV3 修复：高度用满收口 —— FcSection 自带 16px 四向 padding 会把地图卡片底边
       顶离视口底 33px（16 外壳 + 16 section + 1 边框），票面口径是「只留外壳既有内边距」；
       is-full 下收掉 section 底部 padding（卡片底边 = 视口底 − 外壳 16 − 边框 1）。
       窄屏自然流（无 is-full）不受影响；不改动 FcSection 组件与全局样式。 */
    padding-bottom: 0;
  }
  :deep(.fc-section__body) {
    flex: 1;
    min-height: 0;
  }
}

/* —— 主栅格：桌面固定两列（地图 + 336px 右栏，S26-F3 追加 A 起常驻不随选中变化）；
   窄视口（≤1100px）单列、面板排在地图下方（自然流，不「用满」）—— */
.rt-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 336px;
  gap: 14px;
  flex: 1;
  min-height: 0;
}
.rt-canvas-card {
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);

  /* 拓扑页专属：地图吃掉卡头之外的剩余高度（is-full 链路的终点；自然流下为 no-op） */
  :deep(.topo-scroll) {
    flex: 1;
    min-height: 0;
  }
}
.rt-side {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
  min-height: 0;
  /* 桌面同高列内滚动（内容过长不把页面撑长）；自然流下高度自适应无效果 */
  overflow-y: auto;
}
.rt-card-h {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 12px 16px;
  border-bottom: 1px solid var(--app-border-extra-light);

  b {
    font-size: 13px;
    color: var(--app-text);
  }
}
.rt-card-hint {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* S26-F3 追加 A：右栏占位态（未选中）——S26-F4 会在此容器加「配置插件链（共享段）」入口 */
.rt-side-ph {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px 16px;
  color: var(--app-text-tertiary);
  border: 1px dashed color-mix(in srgb, var(--app-border-strong) 45%, transparent);
  border-radius: var(--app-radius-lg);

  p {
    margin: 0;
    font-size: 12px;
    text-align: center;
  }
}

/* 窄视口：侧栏下沉单列（选中后滚入视野由 selectRouteNode 负责）；占位态高度收小 */
@media (max-width: 1100px) {
  .rt-grid {
    grid-template-columns: 1fr;
  }
  .rt-side {
    overflow: visible;
  }
  .rt-side-ph {
    flex: none;
    min-height: 96px;
  }
}
</style>
