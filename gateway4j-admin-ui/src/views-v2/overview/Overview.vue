<template>
  <div class="v2-overview">
    <FcSection>
      <!-- 快照兜底提示条：凡任一路由 source=snapshot 即提示（S6 契约比 S3 宽松，不等 quantile_fallback，勿回退）。
           S13-U1：全宽横幅收成紧凑状态点（说明与接入指引在 FcPopover 展开层） -->
      <div v-if="showSnapshotHint" class="ov-src-row">
        <MetricSourceBadge testid="overview-source-hint" />
      </div>
      <!-- traffic-summary 加载失败：错误条 + 重试 + KPI 全 —；拓扑/事件独立拉取互不拖垮（S13-U1） -->
      <LoadErrorBar v-if="trafficFailed" testid="overview-error" message-key="v2.overview.loadFailed" @retry="loadTraffic" />

      <!-- KPI 4 卡：Σhits 缩写 / Σqps 取整 / 非 null P95 均值 / 上游可达占比 -->
      <div class="kpi-grid">
        <div v-for="k in kpiCards" :key="k.tid" class="kpi-card" :data-testid="k.tid">
          <span class="kpi-lb"><FcIcon :name="k.icon" :size="13" />{{ k.label }}</span>
          <span class="kpi-v">{{ k.value }}</span>
        </div>
      </div>

      <div class="ov-grid">
        <!-- 左：拓扑画布（testid 挂卡片根，标题/提示在容器内 —— S6-T 契约） -->
        <div class="ov-canvas-card" data-testid="topo-canvas">
          <div class="ov-card-h">
            <b>{{ t('v2.overview.canvasTitle') }}</b>
            <span class="ov-card-hint">{{ t('v2.overview.canvasHint') }}</span>
          </div>
          <!-- S13-U1：拓扑加载失败显式化（不再静默吞错只画 client→gw 两节点） -->
          <LoadErrorBar v-if="topoFailed" testid="topo-error" message-key="v2.overview.topoLoadFailed" @retry="loadTopology" />
          <!-- S26-F1: the topology map itself moved to components-v2/topology/TopologyGraph.vue
               (shared with the upcoming route-topology page); DOM / classes / testids and pixel
               output are unchanged — this page keeps data loading and selection orchestration. -->
          <TopologyGraph
            :nodes="nodes"
            :edges="edges"
            :canvas-w="canvasW"
            :canvas-h="canvasH"
            :selected-route-id="selectedRouteId"
            :chain-text="chainText"
            :chain-title="chainTitle"
            :plugins-degraded="pluginsDegraded"
            :node-hint="t('v2.overview.nodeHint')"
            @node-click="onNodeClick"
            @node-dblclick="openNodeDetail"
            @node-enter="onNodeEnter"
            @node-space="onNodeSpace"
          />
        </div>

        <!-- 右 30%：路由插件侧栏（S25-F2b：选中路由时置顶；原地侧栏不遮罩不挤占画布，
             三张原有卡片不删只是下移）→ 待处理 / 实时事件 / 上游健康 -->
        <div class="ov-side">
          <!-- S25-F2b：路由插件面板（自包含组件，自己取数自己发写请求）。v-model:routeId
               供面板内切换路由（画布选中态跟随）；@changed → 重拉拓扑（节点插件 chips 随之
               刷新，选中态按 routeId 存不受重拉影响）；@open-chain → 链页路由视图深链。 -->
          <RoutePluginPanel
            v-if="selectedRouteId"
            v-model:route-id="selectedRouteId"
            @close="closeRoutePanel"
            @changed="loadTopology"
            @open-chain="openChainFromPanel"
          />
          <div class="ov-card" data-testid="pending-card">
            <div class="ov-card-h">
              <b>{{ t('v2.overview.pendingTitle') }}</b>
              <span v-if="pendingTotal > 0" class="ov-badge" data-testid="pending-count">{{ pendingTotal }}</span>
            </div>
            <div class="ov-card-b" data-testid="pending-list">
              <template v-if="pendingTotal > 0">
                <div v-if="pendingPublish > 0" class="pending-item" data-testid="pending-publish">
                  <FcIcon name="ri-flag-line" :size="14" />
                  <span>{{ t('v2.overview.pendingPublish', { n: pendingPublish }) }}</span>
                </div>
                <div v-if="pendingUpstreamN > 0" class="pending-item is-bad" data-testid="pending-upstream">
                  <FcIcon name="ri-database-2-line" :size="14" />
                  <span>{{ t('v2.overview.pendingUpstream', { n: pendingUpstreamN }) }}</span>
                </div>
              </template>
              <!-- S13-U1：traffic 失败时不得渲染「暂无待处理事项」空态（overview-error 已如实降级） -->
              <span v-else-if="!trafficFailed" class="ov-empty">{{ t('v2.overview.pendingEmpty') }}</span>
            </div>
          </div>

          <div class="ov-card" data-testid="events-card">
            <div class="ov-card-h"><b>{{ t('v2.overview.eventsTitle') }}</b></div>
            <div class="ov-card-b">
              <!-- S13-U1：事件加载失败显式化，失败时不再渲染「暂无事件」空态 -->
              <LoadErrorBar v-if="eventsFailed" testid="events-error" message-key="v2.overview.eventsLoadFailed" @retry="loadEvents" />
              <!-- S17-U4 S-9：同动作+同目标类别【连续】事件聚合为组行（×N · 最新 actor · 时间），
                   点击展开逐条、再点收起；非连续同质不聚合（连续段序进 testid 防撞）；单条保持普通行 -->
              <template v-for="g in eventGroups" :key="g.key">
                <button
                  v-if="g.count > 1"
                  type="button"
                  class="event-group"
                  :data-testid="`topo-evt-group-${g.key}`"
                  :aria-expanded="expandedGroups.has(g.key) ? 'true' : 'false'"
                  @click="toggleGroup(g.key)"
                >
                  <span class="event-action" :title="g.action">{{ g.label }}</span>
                  <!-- S28-U1：时间单独成元素——今天 HH:mm / 非今天带日期，悬停 title 精确到秒 -->
                  <span class="event-meta">{{ g.metaLead }}<span class="event-time" :title="g.timeTitle">{{ g.time }}</span></span>
                </button>
                <div v-else class="event-item" data-testid="event-item">
                  <span class="event-action" :title="g.action">{{ g.label }}</span>
                  <!-- S28-U1：同组行口径（单条 metaLead = actor · ） -->
                  <span class="event-meta">{{ g.metaLead }}<span class="event-time" :title="g.timeTitle">{{ g.time }}</span></span>
                </div>
                <template v-if="g.count > 1 && expandedGroups.has(g.key)">
                  <div v-for="ev in g.items" :key="ev.id" class="event-item is-sub" :data-testid="`topo-evt-item-${ev.id}`">
                    <span class="event-action" :title="ev.action">{{ auditActionLabel(ev.action) }}</span>
                    <span class="event-meta">{{ eventMetaLead(ev) }}<span class="event-time" :title="fmtTimeTitle(ev.created_at)">{{ fmtTime(ev.created_at) }}</span></span>
                  </div>
                </template>
              </template>
              <span v-if="!eventsFailed && !events.length" class="ov-empty">{{ t('v2.overview.eventsEmpty') }}</span>
            </div>
          </div>

          <div class="ov-card" data-testid="upstream-card">
            <div class="ov-card-h">
              <b>{{ t('v2.overview.healthTitle') }}</b>
              <RouterLink class="ov-link" to="/v2/routes">{{ t('v2.overview.seeAll') }}</RouterLink>
            </div>
            <div class="ov-card-b">
              <div v-for="r in upstreamRows" :key="r.id" class="up-row" :data-testid="`upstream-row-${r.id}`">
                <span class="topo-dot" :data-state="r.state" aria-hidden="true"></span>
                <span class="up-name">{{ r.name }}</span>
                <span class="up-state" :class="{ 'is-bad': r.state === 'warn' }">{{ r.label }}</span>
              </div>
              <div v-if="upTotal > 0" class="pbar-track" aria-hidden="true">
                <i class="pbar-fill" data-testid="upstream-pbar" :style="{ width: upstreamPct }"></i>
              </div>
              <span v-if="!trafficFailed && !upstreamRows.length" class="ov-empty">{{ t('v2.routes.placeholder') }}</span>
            </div>
          </div>
        </div>
      </div>
    </FcSection>
  </div>
</template>

<script setup lang="ts">
import { computed, nextTick, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcIcon, FcSection } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import MetricSourceBadge from '@/components-v2/feedback/MetricSourceBadge.vue'
import { fetchTrafficSummary, type RouteTrafficSummaryItem, type RouteTrafficUpstream } from '@/api/v2'
import { getTopology, listAuditLogs, type TopologyNode, type TopologyEdge, type AuditLogItem } from '@/api/misc'
import { withTransientRetry } from '@/api/http'
import { auditActionLabel, auditActorLabel } from '@/utils/auditLabels'
// S28-U1：事件非今天的时间口径对齐全站 formatDate（YYYY-MM-DD HH:mm）
import { formatDate } from '@/utils'
// S25-F2b：路由插件侧栏面板（S25-F2a/F2b 共用件；面板自取数，本页只管选中态与事件编排）
import RoutePluginPanel from '@/views-v2/plugins/components/RoutePluginPanel.vue'
// S26-F1：拓扑地图抽为共用件（布局 composable + 纯展示组件），总览改为消费方；
// LaidNode 类型供节点事件处理函数沿用原签名
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import { useTopologyLayout, toNum, formatMs, type LaidNode } from '@/components-v2/topology/useTopologyLayout'

/**
 * S6-C：v2 拓扑总览。数据三源独立降级（traffic-summary / topology / audit），任一失败不拖垮整页。
 * 连线为前端 derivation（后端 topology 无固定网关/客户端节点）：
 * client→gw→chain 固定 2 条（S14-U2 起 gw→根改锚 chain→根）+ topology.edges 条件边。
 * 边标签优先 traffic-summary.path（S2 口径），无流量数据回退 edge.condition。
 */
const { t } = useI18n()
const router = useRouter()

const traffic = ref<RouteTrafficSummaryItem[]>([])
const trafficFailed = ref(false)
const topoNodes = ref<TopologyNode[]>([])
const topoEdges = ref<TopologyEdge[]>([])
const topoFailed = ref(false)
// S14-U2：全局插件链 + 插件降级位（旧版后端不下发 → null/false，链节点按「前置 0 / 后置 0」渲染不崩）
/** S23-U2（契约 §16.6）：global_chain = string[] 单列表（外→内名字序） */
const chainInfo = ref<string[] | null>(null)
const pluginsDegraded = ref(false)
const events = ref<AuditLogItem[]>([])
const eventsFailed = ref(false)

onMounted(() => {
  void loadTraffic()
  void loadTopology()
  void loadEvents()
})

/** KPI/待处理/上游健康数据源；失败降级为全 — 而非整页报错。
 *  S14-U4：套 withTransientRetry —— 瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）
 *  先退避重试至多 2 次，耗尽才落 overview-error 显式失败条（可点重试）；非瞬时失败
 *  （普通 Error / 4xx / 校验类）不重试，首次失败即出错误条（既有语义不变）。 */
async function loadTraffic() {
  try {
    traffic.value = await withTransientRetry(() => fetchTrafficSummary())
    trafficFailed.value = false
  } catch {
    traffic.value = []
    trafficFailed.value = true
  }
}

/** 画布拓扑；失败 → topo-error 错误条 + 重试（S13-U1 显式化），画布仍渲染固定节点。
 *  S14-U4：瞬时故障先自动退避重试至多 2 次（同 loadTraffic 口径），耗尽才出错误条。 */
async function loadTopology() {
  try {
    const res = await withTransientRetry(() => getTopology())
    topoNodes.value = res?.nodes ?? []
    topoEdges.value = res?.edges ?? []
    // S14-U2：链数据与拓扑主体同源但独立降级（plugins_degraded=true 不拖垮节点/连线）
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

/** 实时事件：前端按 created_at 倒序取 5；失败 → events-error + 重试，不再渲染成「暂无事件」（S13-U1）。
 *  S14-U4：瞬时故障先自动退避重试至多 2 次（同 loadTraffic 口径），耗尽才出错误条。 */
async function loadEvents() {
  try {
    const page = await withTransientRetry(() => listAuditLogs({ page: 1, pageSize: 5 }))
    events.value = [...(page?.records ?? [])].sort((a, b) => eventTs(b.created_at) - eventTs(a.created_at)).slice(0, 5)
    eventsFailed.value = false
  } catch {
    events.value = []
    eventsFailed.value = true
  }
}

// ── S17-U4 S-9：实时事件同质连续聚合 ─────────────────────────────────────
// events 已按 created_at 倒序；把相邻同 (action, target_type) 的连续段并为组。组行 =
// 「{人话动作} ×N · 最新 actor · 最新时间」，点击展开逐条（组内倒序）、再点收起；
// 非连续同质各成一组（连续段序进 testid 防同键相撞）；单条段保持既有普通行渲染。
interface EventGroup {
  key: string
  action: string
  label: string
  count: number
  items: AuditLogItem[]
  /** 展示行文案（时间前段，含尾随「 · 」）：组 = 「×N · actor · 」，单条 = 「actor · 」
   *  （script 拼装、模板零裸文本——@intlify/no-raw-text 同 Publish.vue 口径） */
  metaLead: string
  /** 组内最新一条的时间展示（S28-U1：今天 HH:mm / 非今天 YYYY-MM-DD HH:mm） */
  time: string
  /** 悬停精确到秒（YYYY-MM-DD HH:mm:ss；解析失败 = ''，title 不出） */
  timeTitle: string
}

const expandedGroups = ref<Set<string>>(new Set())

/** S28-U1：组内展开逐条的时间前段（actor · ，含尾随分隔点——script 拼装、模板零裸文本） */
function eventMetaLead(ev: AuditLogItem): string {
  return `${auditActorLabel(ev.actor)} · `
}

function toggleGroup(key: string): void {
  const next = new Set(expandedGroups.value)
  if (next.has(key)) next.delete(key)
  else next.add(key)
  expandedGroups.value = next
}

const eventGroups = computed<EventGroup[]>(() => {
  const groups: EventGroup[] = []
  const runSeq = new Map<string, number>()
  let run: AuditLogItem[] = []
  const flushRun = () => {
    if (!run.length) return
    const head = run[0]
    // 段序按同 (action, target_type) 累计——非连续同质的第 N 段取 N，testid 稳定可定位
    const base = `${head.action}-${head.target_type}`
    const seq = runSeq.get(base) ?? 0
    runSeq.set(base, seq + 1)
    const actor = auditActorLabel(head.actor)
    groups.push({
      key: `${base}-${seq}`,
      action: head.action,
      label: auditActionLabel(head.action),
      count: run.length,
      items: run,
      metaLead: run.length > 1 ? `×${run.length} · ${actor} · ` : `${actor} · `,
      time: fmtTime(head.created_at),
      timeTitle: fmtTimeTitle(head.created_at)
    })
    run = []
  }
  for (const ev of events.value) {
    const tail = run[run.length - 1]
    if (tail && (tail.action !== ev.action || tail.target_type !== ev.target_type)) flushRun()
    run.push(ev)
  }
  flushRun()
  return groups
})

const eventTs = (v: string | number): number => { const n = typeof v === 'number' ? v : Date.parse(String(v)); return Number.isFinite(n) ? n : 0 }

/** 命中量千分位缩写（同 S3 formatHits 口径）：<1k 原样；k 取整；M/B 一位小数去尾 0 */
function formatHits(hits: number): string {
  if (!Number.isFinite(hits)) return '—'
  if (hits >= 1e9) return `${trimUnit(hits / 1e9)}B`
  if (hits >= 1e6) return `${trimUnit(hits / 1e6)}M`
  if (hits >= 1e3) return `${Math.round(hits / 1e3)}k`
  return String(hits)
}

function trimUnit(v: number): string {
  const s = v.toFixed(1)
  return s.endsWith('.0') ? s.slice(0, -2) : s
}

// ── KPI 聚合 ─────────────────────────────────────────────────────────────
const sumHits = computed(() => traffic.value.reduce((acc, s) => acc + (toNum(s.hits_24h) || 0), 0))
const sumQps = computed(() => traffic.value.reduce((acc, s) => acc + (toNum(s.qps) || 0), 0))
const meanP95 = computed(() => {
  const vals = traffic.value.map((s) => toNum(s.p95_latency_ms)).filter(Number.isFinite)
  return vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : NaN
})
const upTotal = computed(() => traffic.value.filter((s) => s.upstream != null).length)
const upOk = computed(() => traffic.value.filter((s) => s.upstream?.reachable === true).length)

const showSnapshotHint = computed(() => traffic.value.some((s) => s.source === 'snapshot'))

const kpiCards = computed(() => [
  { tid: 'kpi-requests', icon: 'ri-bar-chart-2-line', label: t('v2.overview.kpiRequests'), value: trafficFailed.value ? '—' : formatHits(sumHits.value) },
  { tid: 'kpi-qps', icon: 'ri-flashlight-line', label: t('v2.overview.kpiQps'), value: trafficFailed.value ? '—' : String(Math.round(sumQps.value)) },
  { tid: 'kpi-p95', icon: 'ri-timer-line', label: t('v2.overview.kpiP95'), value: trafficFailed.value ? '—' : formatMs(Math.round(meanP95.value)) },
  { tid: 'kpi-upstream', icon: 'ri-server-line', label: t('v2.overview.kpiUpstream'), value: trafficFailed.value || upTotal.value === 0 ? '—' : `${upOk.value}/${upTotal.value}` }
])

// ── 待处理 / 事件 / 上游健康行 ────────────────────────────────────────────
const pendingPublish = computed(() => traffic.value.filter((s) => s.status === 'DRAFT' || s.status === 'CHANGING').length)
const pendingUpstreamN = computed(() => traffic.value.filter((s) => s.upstream?.reachable === false).length)
const pendingTotal = computed(() => pendingPublish.value + pendingUpstreamN.value)

const upstreamRows = computed(() =>
  traffic.value
    .filter((s): s is RouteTrafficSummaryItem & { upstream: RouteTrafficUpstream } => s.upstream != null)
    .map((s) => ({ id: s.route_id, name: s.route_name, state: dotState(s.upstream), label: upstreamLabel(s.upstream) }))
)

const upstreamPct = computed(() => (upTotal.value ? `${Math.round((upOk.value / upTotal.value) * 100)}%` : '0%'))

function dotState(up: RouteTrafficUpstream): 'ok' | 'warn' {
  return up.reachable === false ? 'warn' : 'ok'
}

function upstreamLabel(up: RouteTrafficUpstream): string {
  const base = up.reachable === false ? t('v2.overview.upstreamBad') : t('v2.overview.upstreamOk')
  const ms = toNum(up.latency_ms)
  return Number.isFinite(ms) ? `${base} · ${ms} ms` : base
}

/** S28-U1：事件时间口径对齐全站 formatDate——今天（浏览器本地日）仍只显 HH:mm，
 * 非今天显 YYYY-MM-DD HH:mm（不带日期的跨天事件会读起来像今天刚发生）；缺失/解析失败维持占位 */
function fmtTime(v: string | number): string {
  const n = eventTs(v)
  if (!n) return t('v2.routes.placeholder')
  const d = new Date(n)
  const p = (x: number) => String(x).padStart(2, '0')
  const hm = `${p(d.getHours())}:${p(d.getMinutes())}`
  const now = new Date()
  const sameDay = d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()
  return sameDay ? hm : formatDate(d)
}

/** S28-U1：事件时间悬停 title 精确到秒（今天/非今天都给）；解析失败返回空串（title 落空） */
function fmtTimeTitle(v: string | number): string {
  const n = eventTs(v)
  if (!n) return ''
  const d = new Date(n)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

// ── S14-U2 / S23-U2：全局插件链节点正文（单列表一行：「插件 N」+ 前 3 个名字，悬停 title=全名单）──
const chainNames = computed(() => (Array.isArray(chainInfo.value) ? chainInfo.value : []))
/** 「插件 N」+ 前 3 个名字 › 连接；超 3 个末尾加 …；N=0 只显示数量（缺省按空处理不崩） */
const chainText = computed(() => {
  const names = chainNames.value
  const label = t('v2.overview.chainCount', { n: names.length })
  if (!names.length) return label
  return `${label}：${names.slice(0, 3).join(' › ')}${names.length > 3 ? '…' : ''}`
})
const chainTitle = computed(() => chainNames.value.join(' › '))

// ── S26-F1：拓扑布局抽为共用 composable（components-v2/topology/useTopologyLayout.ts）──
// 列坐标 / 行距 / 高度公式 / 网关统计 / 边标签口径随迁原样；总览走指标模式（traffic + trafficFailed）。
const { nodes, edges, canvasW, canvasH } = useTopologyLayout({
  topoNodes,
  topoEdges,
  text: t,
  traffic,
  trafficFailed
})

// ── 拓扑节点下钻（OPT-1）：双击/Enter → /v2/routes/{id}/detail ────────────
/** id 空/undefined 兜底不导航不 throw（List.vue act-detail 同款落点，字符串路径写法） */
function openRouteDetail(id: string | null | undefined): void {
  if (!id) return
  void router.push(`/v2/routes/${id}/detail`)
}

/** 节点激活：仅带 routeId 的路由节点（dispatch/backend）可下钻；client/gateway/chain 固定
 * 虚拟节点 routeId=null 不走路由下钻；单击 = 选中路由打开侧栏（S25-F2b 兑现本空位），
 * 双击仍是唯一详情导航——唯一例外 S14-U2 插件链节点：单击/Enter → /v2/plugins/chain */
function openNodeDetail(n: LaidNode): void {
  openRouteDetail(n.routeId)
}

/** S14-U2：链节点整节点可点（role=link + Enter 键盘等价，与路由下钻同款可访问性） */
function openChainDetail(): void {
  void router.push('/v2/plugins/chain')
}

// ── S25-F2b：选中路由 → 侧栏管理路由段插件（原地侧栏，不离开地图）────────────
/** 选中路由 id（按 routeId 存、不依赖节点对象——拓扑重拉后仍保持选中；'' = 未选中） */
const selectedRouteId = ref('')

/** 选中路由节点：打开侧栏面板；≤1100px 单列下沉时把侧栏滚进视口（桌面双列无感） */
function selectRouteNode(routeId: string): void {
  if (!routeId) return
  selectedRouteId.value = routeId
  void nextTick(() => {
    if (typeof window.matchMedia !== 'function' || !window.matchMedia('(max-width: 1100px)').matches) return
    ;(document.querySelector('.ov-side') as HTMLElement | null)?.scrollIntoView({ block: 'nearest' })
  })
}

/** S25-F2-FV：关闭侧栏（rpp-close / 面板内 Esc）→ 焦点回到来源路由节点（不丢到 body；
 *  节点键 = dispatch-<id> / backend-<id>，节点已随路由清单可能重建 → 按 routeId 现查） */
function closeRoutePanel(): void {
  const prev = selectedRouteId.value
  selectedRouteId.value = ''
  void nextTick(() => {
    const n = nodes.value.find((x) => x.routeId != null && x.routeId === prev)
    if (!n) return
    ;(document.querySelector(`[data-testid="topo-node-${n.key}"]`) as HTMLElement | null)?.focus()
  })
}

/** 单击：路由节点 = 选中并打开侧栏（仍不导航，OPT-1 双击裁决不变），仅链节点下钻插件链页 */
function onNodeClick(n: LaidNode): void {
  if (n.kind === 'chain') openChainDetail()
  else if (n.routeId != null) selectRouteNode(n.routeId)
}

/** S25-F2b：路由节点 Space = 单击语义（选中开侧栏；.prevent 防页面滚动）；
 *  链节点 Enter 已是单击等价，Space 不另接（保持最小改动面） */
function onNodeSpace(n: LaidNode): void {
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** S25-F2b：面板「在插件链页打开」→ 链页路由视图并选中该路由（链页读 query 深链） */
function openChainFromPanel(routeId: string): void {
  void router.push(`/v2/plugins/chain?scope=route&route=${routeId}`)
}

/** Enter：链节点 = 单击语义；路由节点 = 双击的键盘等价（OPT-1 既有裁决） */
function onNodeEnter(n: LaidNode): void {
  if (n.kind === 'chain') openChainDetail()
  else openNodeDetail(n)
}
</script>

<style scoped lang="scss">
.v2-overview {
  /* 分发类型语义紫：收编全局第四色相档 --app-secondary（P3-e 建档，S7-1 收编），
     页内保留 --ov-violet 别名；dark 下自动随 token 翻转为 #a38dff（向白走） */
  --ov-violet: var(--app-secondary);
  min-width: 0;
}

/* —— 提示条（快照兜底 / 流量加载失败）—— */
.hint-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 12px;
  border-radius: var(--app-radius-md);

  &.is-warn {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  }
  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

.ov-src-row {
  margin-bottom: 12px;
}

/* —— KPI 4 卡 —— */
.kpi-grid {
  display: grid;
  grid-template-columns: repeat(4, minmax(0, 1fr));
  gap: 12px;
  margin-bottom: 14px;
}
.kpi-card {
  display: flex; flex-direction: column; gap: 6px; padding: 14px 16px; min-width: 0;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.kpi-lb {
  display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--app-text-secondary);
}
.kpi-v {
  font-size: 22px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text); font-variant-numeric: tabular-nums;
}

/* —— 主栅格：左画布 + 右 336px 侧栏 —— */
.ov-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 336px;
  gap: 14px;
  align-items: start;
}
.ov-canvas-card,
.ov-card {
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.ov-canvas-card {
  min-width: 0;
}
.ov-side {
  display: flex; flex-direction: column; gap: 14px; min-width: 0;
}
.ov-card-h {
  display: flex; align-items: center; gap: 8px; padding: 12px 16px;
  border-bottom: 1px solid var(--app-border-extra-light);

  b {
    font-size: 13px; color: var(--app-text);
  }
}
.ov-card-hint {
  margin-left: auto; font-size: 11.5px; color: var(--app-text-tertiary);
}
.ov-card-b {
  display: flex; flex-direction: column; gap: 10px; padding: 12px 16px;
}
.ov-badge {
  min-width: 18px; height: 18px; padding: 0 6px; margin-left: auto;
  display: inline-flex; align-items: center; justify-content: center;
  font-size: 11px; font-weight: 600; color: var(--app-color-warning-text-on-tint);
  background: color-mix(in srgb, var(--app-color-warning) 14%, transparent);
  border-radius: var(--app-radius-full);
}
.ov-link {
  margin-left: auto; font-size: 12px; color: var(--app-text-link); text-decoration: none;

  &:hover {
    text-decoration: underline;
  }
}
.ov-empty {
  font-size: 12px; color: var(--app-text-tertiary);
}

/* —— 画布卡与拓扑地图样式（S26-F1）：topo-* 与 tn-* 各选择器已随地图抽进
   components-v2/topology/TopologyGraph.vue（scoped 随模板走）；本页仅保留右栏
   「上游健康」行仍在用的健康点 .topo-dot —— */
.topo-dot {
  flex: none;
  width: 8px;
  height: 8px;
  background: var(--app-text-quaternary);
  border-radius: 50%;

  &[data-state='ok'] {
    background: var(--app-color-success);
  }
  &[data-state='warn'] {
    background: var(--app-color-warning);
  }
}

/* —— 右栏：待处理 / 事件 / 上游健康 —— */
.pending-item {
  display: flex; align-items: center; gap: 8px; font-size: 12.5px; color: var(--app-text);

  .fc-icon {
    flex: none;
    color: var(--app-primary);
  }
  &.is-bad .fc-icon {
    color: var(--app-color-warning);
  }
}
.event-item {
  display: flex; flex-direction: column; gap: 2px; padding-bottom: 10px;
  border-bottom: 1px dashed var(--app-border-extra-light);

  &:last-of-type {
    padding-bottom: 0;
    border-bottom: none;
  }

  .event-action {
    font-size: 12px; font-weight: 600; color: var(--app-text);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  }
  .event-meta {
    font-size: 11px; color: var(--app-text-tertiary);
  }
  /* S17-U4 S-9：组内逐条（缩进一档 + 弱化，与组行区分） */
  &.is-sub {
    padding-left: 12px;
    padding-bottom: 8px;

    .event-action { font-weight: 500; color: var(--app-text-secondary); }
  }
}
/* S17-U4 S-9：聚合组行（可点展开/收起；形状对齐 event-item，语义 = 一组同类事件） */
.event-group {
  display: flex; flex-direction: column; gap: 2px; padding: 0 0 10px;
  border: none; background: none; cursor: pointer; text-align: left;
  border-bottom: 1px dashed var(--app-border-extra-light);
  font: inherit;

  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }

  .event-action {
    font-size: 12px; font-weight: 600; color: var(--app-text);
    font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  }
  .event-meta {
    font-size: 11px; color: var(--app-text-secondary); font-variant-numeric: tabular-nums;
  }
}
.up-row {
  display: flex; align-items: center; gap: 8px; font-size: 12.5px;
}
.up-name {
  flex: none; width: 96px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--app-text);
}
.up-state {
  margin-left: auto; font-size: 11.5px; color: var(--app-text-secondary); font-variant-numeric: tabular-nums;

  &.is-bad {
    color: var(--app-color-warning-text);
  }
}
.pbar-track {
  height: 6px; overflow: hidden; background: var(--app-bg-muted); border-radius: var(--app-radius-full);
}
.pbar-fill {
  display: block; height: 100%; background: var(--app-primary); border-radius: var(--app-radius-full);
}

/* 窄视口：右栏下沉、KPI 折两列（画布自身容器内横滚） */
@media (max-width: 1100px) {
  .ov-grid {
    grid-template-columns: 1fr;
  }
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
</style>
