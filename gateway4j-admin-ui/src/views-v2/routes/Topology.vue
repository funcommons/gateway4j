<template>
  <!-- S26-F2: route topology page — the overview map without metrics/health data.
       Root defines --ov-violet (dispatch node semantic violet alias, same as Overview). -->
  <div class="v2-route-topology" data-testid="rt-root">
    <FcSection>
      <!-- Both topology and route-list must succeed before drawing; either failing shows one
           error bar with a retry that reloads both sources. -->
      <LoadErrorBar v-if="failed" testid="rt-error" message-key="v2.routeTopology.loadFailed" @retry="reloadAll" />

      <!-- Full-row map by default; selecting a route switches to map + 336px side panel. -->
      <div class="rt-grid" :class="{ 'is-split': selectedRouteId }">
        <div class="rt-canvas-card" data-testid="rt-canvas">
          <div class="rt-card-h">
            <b>{{ t('v2.routeTopology.title') }}</b>
            <span class="rt-card-hint">{{ t('v2.routeTopology.hint') }}</span>
          </div>
          <!-- Both sources must succeed before drawing (ticket contract). -->
          <TopologyGraph
            v-if="!failed"
            :nodes="nodes"
            :edges="edges"
            :canvas-w="canvasW"
            :canvas-h="canvasH"
            :selected-route-id="selectedRouteId"
            :chain-text="chainText"
            :chain-title="chainTitle"
            :plugins-degraded="pluginsDegraded"
            :node-hint="t('v2.overview.nodeHint')"
            show-lifecycle
            :lifecycle-text="lifecycleText"
            :refit-key="selectedRouteId ? 1 : 0"
            @node-click="onNodeClick"
            @node-dblclick="openNodeDetail"
            @node-enter="onNodeEnter"
            @node-space="onNodeSpace"
          />
        </div>

        <!-- Route plugin side panel (S25-F2b shared component; self-contained data + writes).
             changed → re-pull topology and route list; open-chain → chain page deep link. -->
        <div v-if="selectedRouteId" class="rt-side" data-testid="rt-side">
          <RoutePluginPanel
            v-model:route-id="selectedRouteId"
            @close="closeRoutePanel"
            @changed="reloadAll"
            @open-chain="openChainFromPanel"
          />
        </div>
      </div>
    </FcSection>
  </div>
</template>

<script setup lang="ts">
// S26-F2：路由拓扑页 —— 以 S26-F1 共用拓扑地图（配置模式）为底、去指标/健康数据的只读页。
// 数据两源独立降级：getTopology()（节点/连线/全局链）+ listRoutes()（匹配 path 与名称的配置来源，
// 不碰 traffic-summary / 审计接口）；两份都成功才画图，任一失败 → rt-error 错误条 + 重试（重拉两份）。
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcSection } from '@/components'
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
/** S23-U2（契约 §16.6）：global_chain = string[] 单列表（外→内名字序） */
const chainInfo = ref<string[] | null>(null)
const pluginsDegraded = ref(false)
const routes = ref<RouteNode[]>([])
const routesFailed = ref(false)

/** 两份都成功才画图；任一失败 → 单一错误条（重试重拉两份，口径同票面） */
const failed = computed(() => topoFailed.value || routesFailed.value)

onMounted(() => {
  void reloadAll()
})

/** 拓扑主体；失败 → topoFailed（瞬时故障先自动退避重试至多 2 次，同总览口径） */
async function loadTopology() {
  try {
    const res = await withTransientRetry(() => getTopology())
    topoNodes.value = res?.nodes ?? []
    topoEdges.value = res?.edges ?? []
    chainInfo.value = res?.global_chain ?? null
    pluginsDegraded.value = res?.plugins_degraded === true
    topoFailed.value = false
  } catch {
    topoNodes.value = []
    topoEdges.value = []
    chainInfo.value = null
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

// ── S26-F1 配置模式：无指标（showStats 全 false / up 全 null / 网关不带统计），边标签 = 配置 path ──
const { nodes, edges, canvasW, canvasH } = useTopologyLayout({
  topoNodes,
  topoEdges,
  text: t,
  routeInfo
})

// ── S14-U2 / S23-U2：全局插件链节点正文（与总览同拼装：数量 + 前 3 个名字，悬停全名单）──
const chainNames = computed(() => (Array.isArray(chainInfo.value) ? chainInfo.value : []))
const chainText = computed(() => {
  const names = chainNames.value
  const label = t('v2.overview.chainCount', { n: names.length })
  if (!names.length) return label
  return `${label}：${names.slice(0, 3).join(' › ')}${names.length > 3 ? '…' : ''}`
})
const chainTitle = computed(() => chainNames.value.join(' › '))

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

// ── 节点事件编排（S25-F2b 交互随迁，与总览同语义）────────────────────────
/** id 空兜底不导航不 throw（Overview 同款落点） */
function openRouteDetail(id: string | null | undefined): void {
  if (!id) return
  void router.push(`/v2/routes/${id}/detail`)
}

function openNodeDetail(n: LaidNode): void {
  openRouteDetail(n.routeId)
}

/** 链节点单击 / Enter → 插件链页（整页共享段视图） */
function openChainDetail(): void {
  void router.push('/v2/plugins/chain')
}

/** 选中路由 id（按 routeId 存、不依赖节点对象——拓扑重拉后仍保持选中；'' = 未选中） */
const selectedRouteId = ref('')

// S26-FV（票面 A2.2）：失败后不得残留上一次成功时的半截地图与选中态 ——
// ① 任一源失败 → 地图已撤（v-if=!failed），选中态一并清（侧栏收起回整行）；
// ② 重拉成功但选中路由不在新拓扑（路由被删 / 拓扑不再含它）→ 侧栏同样收起。
// 与总览「重拉后仍保持选中」的差异是票面明定的收口：本页选中态跟随地图存活。
watch(failed, (isFailed) => {
  if (isFailed && selectedRouteId.value) selectedRouteId.value = ''
})
watch(nodes, (list) => {
  const cur = selectedRouteId.value
  if (!cur) return
  if (!list.some((n) => n.routeId != null && n.routeId === cur)) selectedRouteId.value = ''
})

/** 选中路由节点：打开侧栏面板；≤1100px 单列下沉时把侧栏滚进视口（桌面双列无感） */
function selectRouteNode(routeId: string): void {
  if (!routeId) return
  selectedRouteId.value = routeId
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

/** 关闭侧栏（rpp-close / 面板内 Esc）→ 焦点回到来源路由节点（节点随重拉可能重建 → 按 routeId 现查） */
function closeRoutePanel(): void {
  const prev = selectedRouteId.value
  selectedRouteId.value = ''
  void nextTick(() => {
    const n = nodes.value.find((x) => x.routeId != null && x.routeId === prev)
    if (!n) return
    ;(document.querySelector(`[data-testid="topo-node-${n.key}"]`) as HTMLElement | null)?.focus()
  })
}

/** 单击：路由节点 = 选中开侧栏（不导航，双击才是详情），链节点 = 插件链页 */
function onNodeClick(n: LaidNode): void {
  if (n.kind === 'chain') openChainDetail()
  else if (n.routeId != null) selectRouteNode(n.routeId)
}

/** 路由节点 Space = 单击语义（.prevent 防页面滚动）；链节点不另接（Enter 已是单击等价） */
function onNodeSpace(n: LaidNode): void {
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** Enter：链节点 = 单击语义；路由节点 = 双击的键盘等价 */
function onNodeEnter(n: LaidNode): void {
  if (n.kind === 'chain') openChainDetail()
  else openNodeDetail(n)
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

/* —— 主栅格：默认地图占满整行；选中路由后变「地图 + 右 336px 侧栏」，关闭恢复整行 —— */
.rt-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr);
  gap: 14px;
  align-items: start;

  &.is-split {
    grid-template-columns: minmax(0, 1fr) 336px;
  }
}
.rt-canvas-card {
  min-width: 0;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
}
.rt-side {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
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

/* 窄视口：侧栏下沉单列（选中后滚入视野由 selectRouteNode 负责） */
@media (max-width: 1100px) {
  .rt-grid.is-split {
    grid-template-columns: 1fr;
  }
}
</style>
