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
          <div ref="topoScrollEl" class="topo-scroll" :class="{ 'is-fitted': fitScale < 1 }">
            <div class="topo-viewport" :style="viewportStyle">
              <div class="topo-stage" :style="stageStyle">
              <div class="topo-dots" aria-hidden="true"></div>
              <svg class="topo-edges" :width="canvasW" :height="canvasH" aria-hidden="true">
                <g v-for="e in edges" :key="e.key" class="topo-edge" :data-testid="e.key">
                  <path :d="e.d" />
                  <text v-if="e.label" :x="e.mx" :y="e.my - 7" text-anchor="middle" class="topo-edge-label">{{ e.label }}</text>
                </g>
              </svg>
              <!-- OPT-1：路由节点（dispatch/backend，routeId 非空）双击/Enter 下钻路由详情；
                   client/gateway/chain 固定虚拟节点无 routeId，双击不下钻路由详情；
                   S25-F2b：单击路由节点从「无反应」改为「选中 + 打开侧栏管理路由段插件」
                   （兑现 OPT-1 裁决留下的「选中」语义空位；单击仍不导航），Space = 单击的
                   键盘等价（prevent 防页面滚动）—— 唯一导航例外仍是 S14-U2 插件链节点：
                   单击/Enter → /v2/plugins/chain（整节点可点 role=link）。
                   P3-c：可访问名与可点节点同体（路由节点名命名插值，与 monitor 慢路由行共享
                   v2.routes.viewDetail key），本票只加 title 提示（可访问名不变）；
                   client/gateway 固定节点无名保持 inert。选中态只走 is-selected 描边
                   （box-shadow 外圈，不占布局），节点几何被 Overview.test.ts 钉死 -->
              <div
                v-for="n in nodes"
                :key="n.key"
                class="topo-node"
                :class="[`is-${n.kind}`, { 'is-dim': n.kind === 'client', 'is-drillable': n.routeId != null || n.kind === 'chain', 'is-draft': n.draft, 'is-selected': n.routeId != null && n.routeId === selectedRouteId }]"
                :style="{ left: `${n.x}px`, top: `${n.y}px`, width: `${n.w}px`, height: `${n.h}px` }"
                :data-testid="`topo-node-${n.key}`"
                :data-selected="n.routeId != null && n.routeId === selectedRouteId ? 'true' : undefined"
                :role="n.kind === 'chain' ? 'link' : undefined"
                :tabindex="n.routeId != null || n.kind === 'chain' ? 0 : undefined"
                :aria-label="n.kind === 'chain' ? t('v2.overview.chainAria') : n.routeId != null ? t('v2.routes.viewDetail', { name: n.name }) : undefined"
                :title="n.routeId != null ? t('v2.overview.nodeHint') : undefined"
                @dblclick="openNodeDetail(n)"
                @click="onNodeClick(n)"
                @keydown.enter="onNodeEnter(n)"
                @keydown.space.prevent="onNodeSpace(n)"
              >
                <!-- S17-U3 S-10: draft route badge (route_status is optional; legacy backends
                     omit it and the node renders unchanged) -->
                <span v-if="n.draft" class="tn-draft" data-testid="topo-draft-tag">{{ t('v2.routes.statusDraft') }}</span>
                <div class="tn-title">
                  <FcIcon :name="n.icon" :size="13" />
                  <span class="tn-name">{{ n.name }}</span>
                  <span v-if="n.typeLabel" class="tn-type">{{ n.typeLabel }}</span>
                </div>
                <div v-if="n.meta" class="tn-meta">{{ n.meta }}</div>
                <!-- S14-U2 / S23-U2: chain node body — one line for the single list (title = full
                     names on hover) / one degraded line -->
                <template v-if="n.kind === 'chain'">
                  <div v-if="pluginsDegraded" class="tn-chain-degraded" data-testid="topo-chain-degraded">
                    {{ t('v2.overview.chainDegraded') }}
                  </div>
                  <div v-else class="tn-chain-line" data-testid="topo-chain-line" :title="chainTitle">{{ chainText }}</div>
                </template>
                <div v-if="n.showStats" class="tn-stats">
                  <span>{{ t('v2.overview.metricQps') }} <b data-testid="topo-qps">{{ n.qpsText }}</b></span>
                  <span>{{ t('v2.overview.metricP95') }} <b data-testid="topo-p95">{{ n.p95Text }}</b></span>
                </div>
                <!-- 上游 chip：单上游端点语义（S2），upstream!=null 才渲染；健康点随 chip -->
                <div v-if="n.up" class="tn-up" :data-testid="`topo-up-${n.eid}`">
                  <span class="topo-dot" data-testid="topo-dot" :data-state="dotState(n.up)"></span>
                  <span>{{ t('v2.overview.nodeUpstream') }}</span>
                  <span v-if="upMs(n.up)" class="tn-up-ms">{{ upMs(n.up) }}</span>
                </div>
                <!-- S14-U2 / S23-U2: route node bound plugins row — single-list chips (array order =
                     outer-to-inner execution); rendered only when non-empty (+22 height) -->
                <div v-if="n.plugins" class="tn-plugins" :data-testid="`topo-route-plugins-${n.eid}`">
                  <span class="tn-plugins-lb">{{ t('v2.overview.routePlugins') }}</span>
                  <span v-for="p in n.plugins" :key="p" class="tn-chip" :title="p">{{ p }}</span>
                </div>
              </div>
              </div>
            </div>
          </div>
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
                  <span class="event-meta">{{ g.meta }}</span>
                </button>
                <div v-else class="event-item" data-testid="event-item">
                  <span class="event-action" :title="g.action">{{ g.label }}</span>
                  <span class="event-meta">{{ g.meta }}</span>
                </div>
                <template v-if="g.count > 1 && expandedGroups.has(g.key)">
                  <div v-for="ev in g.items" :key="ev.id" class="event-item is-sub" :data-testid="`topo-evt-item-${ev.id}`">
                    <span class="event-action" :title="ev.action">{{ auditActionLabel(ev.action) }}</span>
                    <span class="event-meta">{{ eventMeta(ev) }}</span>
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
import { computed, nextTick, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcIcon, FcSection } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import MetricSourceBadge from '@/components-v2/feedback/MetricSourceBadge.vue'
import { fetchTrafficSummary, type RouteTrafficSummaryItem, type RouteTrafficUpstream } from '@/api/v2'
import { getTopology, listAuditLogs, type TopologyNode, type TopologyEdge, type AuditLogItem } from '@/api/misc'
import { withTransientRetry } from '@/api/http'
import { auditActionLabel, auditActorLabel } from '@/utils/auditLabels'
// S25-F2b：路由插件侧栏面板（S25-F2a/F2b 共用件；面板自取数，本页只管选中态与事件编排）
import RoutePluginPanel from '@/views-v2/plugins/components/RoutePluginPanel.vue'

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

/** Long→String 契约兜底：数值/数值字符串归一，null/undefined → NaN（展示为 —） */
function toNum(v: unknown): number {
  if (v == null) return NaN
  if (typeof v === 'number') return v
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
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
  /** 展示行文案：组 = 「×N · actor · time」，单条 = 「actor · time」（script 拼装，模板零裸文本） */
  meta: string
}

const expandedGroups = ref<Set<string>>(new Set())

/** 事件行次级信息（actor · 时间；script 侧拼装，模板不落裸文本） */
function eventMeta(ev: AuditLogItem): string {
  return `${auditActorLabel(ev.actor)} · ${fmtTime(ev.created_at)}`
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
    const time = fmtTime(head.created_at)
    groups.push({
      key: `${base}-${seq}`,
      action: head.action,
      label: auditActionLabel(head.action),
      count: run.length,
      items: run,
      meta: run.length > 1 ? `×${run.length} · ${actor} · ${time}` : `${actor} · ${time}`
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

function formatMs(v: number): string {
  return Number.isFinite(v) ? `${v} ms` : '—'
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

function upMs(up: RouteTrafficUpstream): string {
  const ms = toNum(up.latency_ms)
  return Number.isFinite(ms) ? `${ms} ms` : ''
}

function fmtTime(v: string | number): string {
  const n = eventTs(v)
  if (!n) return t('v2.routes.placeholder')
  const d = new Date(n)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${p(d.getHours())}:${p(d.getMinutes())}`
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

// ── 拓扑布局：固定 client/gateway/chain + 动态节点分层（列=拓扑深度，行=同层序号）──
interface LaidNode {
  key: string // 节点 testid 后缀：client / gateway / chain-global / dispatch-<id> / backend-<id>
  eid: string // 边端点与上游 chip 名：client / gw / chain / <routeId>（gw 与 gateway testid 故意不同名）
  routeId: string | null // 下钻参数（OPT-1）：路由节点 = eid；client/gateway/chain 固定虚拟节点为 null 不走路由下钻
  kind: 'client' | 'gateway' | 'chain' | 'dispatch' | 'backend'
  name: string
  typeLabel: string
  icon: string
  meta: string
  showStats: boolean
  qpsText: string
  p95Text: string
  up: RouteTrafficUpstream | null
  /** S14-U2：路由绑定插件名（S23-U2 单列表 string[]；route_plugins 任一非空才有行）；固定节点与全空路由为 null 不渲染 */
  plugins: string[] | null
  /** S17-U3 S-10：草稿路由（topology.route_status==='DRAFT'，可选字段旧后端缺省 → false）
   *  —— 节点降饱和 + 「草稿」角标；草稿未注册到网关，画成同样执行节点会误导 */
  draft: boolean
  x: number
  y: number
  w: number
  h: number
}

const ROW_PITCH = 136
const TOP_PAD = 20
/** 列横坐标：client 第 0 列 / gateway 第 1 列 / chain 第 2 列（S14-U2 动态列整体右移一层）/ 动态根从第 3 列起逐层推进 */
const colX = (depth: number) => (depth === 0 ? 20 : depth === 1 ? 176 : 348 + (depth - 2) * 220)
const KIND_W: Record<LaidNode['kind'], number> = { client: 112, gateway: 148, chain: 188, dispatch: 168, backend: 188 }

const nodes = computed<LaidNode[]>(() => {
  const trafficById = new Map(traffic.value.map((s) => [s.route_id, s]))
  const parentOf = new Map<string, string>()
  for (const e of topoEdges.value) parentOf.set(e.target_id, e.source_id)

  // 深度 = 沿 parent 链逐跳 +1（无父 → 第 3 列，第 2 列让给 S14-U2 插件链节点；seen 防环）
  const depthOf = (id: string): number => {
    let d = 3
    let p = parentOf.get(id)
    const seen = new Set([id])
    while (p != null && !seen.has(p)) { seen.add(p); d += 1; p = parentOf.get(p) }
    return d
  }

  // 行号：client/gateway/chain 先占第 0/1/2 列第 0 行，动态层独立计数，同层按 topology.nodes 原序
  const layerRows = new Map<number, number>()
  const nextRow = (depth: number) => { const r = layerRows.get(depth) ?? 0; layerRows.set(depth, r + 1); return r }
  nextRow(0)
  nextRow(1)
  nextRow(2)

  // 固定节点缺省字段工厂
  const base = (p: Partial<LaidNode> & Pick<LaidNode, 'key' | 'eid' | 'kind' | 'name' | 'icon'>): LaidNode =>
    ({ typeLabel: '', meta: '', showStats: false, qpsText: '', p95Text: '', up: null, routeId: null, plugins: null, draft: false, x: colX(0), y: TOP_PAD, w: KIND_W.client, h: 40, ...p })

  const laid: LaidNode[] = [
    base({ key: 'client', eid: 'client', kind: 'client', name: t('v2.overview.clientLabel'), icon: 'ri-global-line' }),
    base({
      key: 'gateway', eid: 'gw', kind: 'gateway', name: t('v2.overview.nodeGateway'), icon: 'ri-cpu-line',
      showStats: true, x: colX(1), w: KIND_W.gateway, h: 76,
      qpsText: trafficFailed.value ? '—' : String(Math.round(sumQps.value)),
      p95Text: trafficFailed.value ? '—' : formatMs(Math.round(meanP95.value))
    }),
    // S14-U2：全局插件链节点，位于网关集群与路由根之间；正文两行/降级一行在模板按 chainInfo 渲染
    base({
      key: 'chain-global', eid: 'chain', kind: 'chain', name: t('v2.overview.nodeChain'), icon: 'ri-plug-line',
      x: colX(2), w: KIND_W.chain, h: 72
    })
  ]

  for (const raw of topoNodes.value) {
    if (raw.type !== 'DISPATCH' && raw.type !== 'BACKEND') continue
    const isDispatch = raw.type === 'DISPATCH'
    const kind = isDispatch ? 'dispatch' : 'backend'
    const s = trafficById.get(raw.id)
    const up = s?.upstream ?? null
    // S14-U2 / S23-U2：路由绑定插件（旧后端 route_plugins 缺省 → 按空，全空不渲染行不涨高）
    const rp = Array.isArray(raw.route_plugins) ? raw.route_plugins : []
    const hasPlugins = rp.length > 0
    laid.push({
      key: isDispatch ? `dispatch-${raw.id}` : `backend-${raw.id}`, eid: raw.id, kind, routeId: raw.id,
      name: raw.name || s?.route_name || raw.id,
      typeLabel: isDispatch ? t('v2.overview.nodeDispatch') : t('v2.overview.nodeBackend'),
      icon: isDispatch ? 'ri-git-merge-line' : 'ri-git-branch-line',
      meta: s?.path || t('v2.routes.placeholder'),
      showStats: true,
      qpsText: formatQps(s),
      p95Text: formatMs(toNum(s?.p95_latency_ms)),
      up,
      plugins: hasPlugins ? rp : null,
      // S17-U3 S-10：草稿视觉态（route_status 为后端待补可选字段；status 是流量健康位勿混用）
      draft: String((raw as { route_status?: unknown }).route_status ?? '') === 'DRAFT',
      x: colX(depthOf(raw.id)),
      y: TOP_PAD + nextRow(depthOf(raw.id)) * ROW_PITCH,
      w: KIND_W[kind],
      h: 84 + (up ? 34 : 0) + (hasPlugins ? 22 : 0)
    })
  }
  return laid
})

function formatQps(s?: RouteTrafficSummaryItem): string {
  const n = toNum(s?.qps)
  return Number.isFinite(n) ? String(Math.round(n)) : '—'
}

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

const canvasH = computed(() => Math.max(480, nodes.value.reduce((m, n) => Math.max(m, n.y + n.h), 0) + TOP_PAD))
const canvasW = computed(() => Math.max(620, nodes.value.reduce((m, n) => Math.max(m, n.x + n.w), 0) + 24))

// ── S17-U3 S-1：进页一次性缩放适配（手写拓扑的 fitView 等价）────────────────
// 巡检事实：首屏 1600px 下 user/order/product/payment 右半被 .topo-scroll 横滚裁掉，第一眼
// 像「图是破的」。本页拓扑不是 Vue Flow，fit 落成：首图就绪后量一次容器宽，画布超宽则
// stage 整体降比（transform scale 原点左上，边标签随整体等比缩放天然可见），一次性 latch；
// 此后 5s 轮询刷新 / 窗口 resize 都不重算——不抢视口。画布放得下时不缩放、不收横滚。
const topoScrollEl = ref<HTMLElement | null>(null)
const fitScale = ref(1)
let topoFitDone = false

const viewportStyle = computed(() => ({
  height: `${Math.round(canvasH.value * fitScale.value)}px`
}))

const stageStyle = computed(() => ({
  width: `${canvasW.value}px`,
  height: `${canvasH.value}px`,
  transform: fitScale.value < 1 ? `scale(${fitScale.value})` : undefined,
  transformOrigin: '0 0'
}))

watch(nodes, (list) => {
  // S17-U3 打回修复：合成节点（client/gateway/chain）先于拓扑数据渲染，此时 canvasW 落在
  // 下限 620——量宽必判「放得下」，latch 会挡住真实拓扑到达后的重算。早退条件加「真实
  // 节点未到」（topoEdges 空）；量到 avail=0（容器不可见等）同样不 latch，下次变化再量。
  if (topoFitDone || !list.length || !topoEdges.value.length) return
  void nextTick(() => {
    const avail = topoScrollEl.value?.clientWidth ?? 0
    if (avail <= 0) {
      topoFitDone = false
      return
    }
    topoFitDone = true
    if (canvasW.value > avail) {
      // 上限 1（只缩小不放大）、下限 0.4（再小节点文字不可读，宁留横滚）
      fitScale.value = Math.max(0.4, Math.min(1, avail / canvasW.value))
    }
  })
})

// ── 连线 derivation ──────────────────────────────────────────────────────
interface LaidEdge {
  key: string
  d: string
  mx: number
  my: number
  label: string
}

const edges = computed<LaidEdge[]>(() => {
  const nodeByEid = new Map(nodes.value.map((n) => [n.eid, n]))
  const trafficById = new Map(traffic.value.map((s) => [s.route_id, s]))
  const parented = new Set(topoEdges.value.map((e) => e.target_id))
  const out: LaidEdge[] = []

  // 水平贝塞尔：源右缘中点 → 目标左缘中点，控制点水平外推
  const push = (from: LaidNode, to: LaidNode, label: string) => {
    const sx = from.x + from.w
    const sy = from.y + from.h / 2
    const tx = to.x
    const ty = to.y + to.h / 2
    const dx = Math.max(36, (tx - sx) / 2)
    out.push({
      key: `topo-edge-${from.eid}-${to.eid}`,
      d: `M ${sx} ${sy} C ${sx + dx} ${sy}, ${tx - dx} ${ty}, ${tx} ${ty}`,
      mx: (sx + tx) / 2,
      my: (sy + ty) / 2,
      label
    })
  }

  const client = nodeByEid.get('client')
  const gw = nodeByEid.get('gw')
  const chain = nodeByEid.get('chain')
  if (client && gw) push(client, gw, '')
  // S14-U2：gw → 插件链（无标签）
  if (gw && chain) push(gw, chain, '')

  // chain → 每个根节点（无父的 DISPATCH / 无父直连 BACKEND），标签契约不变
  for (const n of nodes.value) {
    if (n.kind === 'client' || n.kind === 'gateway' || n.kind === 'chain' || parented.has(n.eid)) continue
    if (chain) push(chain, n, trafficById.get(n.eid)?.path || '')
  }

  // 分发→后置条件边（嵌套分发同样按 edges 走），标签优先 traffic.path，回退 condition 原文
  for (const e of topoEdges.value) {
    const from = nodeByEid.get(e.source_id)
    const to = nodeByEid.get(e.target_id)
    if (!from || !to) continue
    push(from, to, trafficById.get(e.target_id)?.path || e.condition || '')
  }
  return out
})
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

/* —— 画布：点阵背景 + SVG 边 + 绝对定位节点 —— */
.topo-scroll {
  overflow-x: auto;
  /* S17-U3 S-1：fit 后画布已整体缩放到位，横滚条只剩死区 → 收起 */
  &.is-fitted {
    overflow-x: hidden;
  }
}
.topo-viewport {
  position: relative; min-height: 480px;
}
/* S17-U3 S-1：stage = 节点/边的坐标面（原 canvasW×canvasH），fit 时整体 scale 缩放 */
.topo-stage {
  position: relative;
  transform-origin: 0 0;
}
.topo-dots {
  position: absolute; inset: 0; pointer-events: none; background-size: 18px 18px;
  background-image: radial-gradient(circle, color-mix(in srgb, var(--app-border-strong) 28%, transparent) 1px, transparent 1px);
}
.topo-edges {
  position: absolute; top: 0; left: 0;
}
.topo-edge path {
  fill: none;
  stroke: color-mix(in srgb, var(--app-border-strong) 55%, transparent);
  stroke-width: 1.6;
}
.topo-edge-label {
  font-size: 10.5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  fill: var(--app-text-secondary);
  /* 文字描边用卡片底色，压住穿过的连线保证可读 */
  paint-order: stroke;
  stroke: var(--app-bg-card);
  stroke-width: 3px;
}

/* 节点卡：白底圆角 + 类型色边框（violet=分发 / warning 暖色=网关 / 绿系 chip=上游） */
.topo-node {
  position: absolute;
  box-sizing: border-box;
  padding: 8px 10px;
  font-size: 12px;
  background: var(--app-bg-card);
  border: 1px solid color-mix(in srgb, var(--app-border-strong) 40%, transparent);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);

  &.is-dispatch {
    border-color: color-mix(in srgb, var(--ov-violet) 45%, transparent);
    background: color-mix(in srgb, var(--ov-violet) 4%, var(--app-bg-card));

    .tn-type {
      color: color-mix(in srgb, var(--ov-violet) 60%, var(--app-text));
      background: color-mix(in srgb, var(--ov-violet) 12%, transparent);
    }
  }
  &.is-gateway {
    border-color: color-mix(in srgb, var(--app-color-warning) 45%, transparent);
    background: color-mix(in srgb, var(--app-color-warning) 5%, var(--app-bg-card));
  }
  /* S14-U2：插件链节点 —— 主色淡染与分发/网关区分（正逢主色档第三空位） */
  &.is-chain {
    border-color: color-mix(in srgb, var(--app-primary) 45%, transparent);
    background: color-mix(in srgb, var(--app-primary) 4%, var(--app-bg-card));
  }
  /* S21-F3 axe: 旧 is-client/is-draft 的整节点 opacity（0.6/0.62）会把节点文字
     压到 4.5:1 以下（color-contrast serious）→ 已移除；草稿降饱和由 grayscale 滤镜承担 */
  /* S17-U3 S-10：草稿路由节点降饱和（未注册到网关，与执行节点区分；主题令牌灰阶走 */
  &.is-draft {
    filter: grayscale(0.55);
  }
  /* OPT-1：路由节点可双击下钻，指针 + focus-ring token（Wizard wiz-chip 同款，无新样式体系） */
  &.is-drillable {
    cursor: pointer;
  }
  /* S25-F2b：选中态 = 主色描边 + 淡外圈（box-shadow 不占布局，节点 left/top/w/h 被用例钉死）；
     data-selected="true" 为测试 / 读屏双通道 */
  &.is-selected {
    border-color: color-mix(in srgb, var(--app-primary) 60%, transparent);
    box-shadow: 0 0 0 2px var(--app-primary), 0 0 0 6px color-mix(in srgb, var(--app-primary) 18%, transparent);
  }
  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }
}
/* S17-U3 S-10：草稿角标（节点右上角小灰胶囊；令牌配色，不引入新色） */
.tn-draft {
  position: absolute;
  top: -9px;
  right: 8px;
  padding: 0 7px;
  font-size: 10px;
  font-weight: 600;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-full);
  white-space: nowrap;
}
.tn-title {
  display: flex; align-items: center; gap: 6px;
  font-size: 12.5px; font-weight: 600; color: var(--app-text); white-space: nowrap;

  .tn-name {
    min-width: 0; overflow: hidden; text-overflow: ellipsis;
  }
}
.tn-type {
  flex: none; padding: 1px 6px; font-size: 10px; font-weight: 500;
  color: var(--app-text-secondary); background: var(--app-bg-muted); border-radius: var(--app-radius-full);
}
.tn-meta {
  margin-top: 3px;
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tn-stats {
  display: flex; gap: 10px; margin-top: 6px; padding-top: 6px;
  font-size: 11px; color: var(--app-text-secondary);
  border-top: 1px dashed var(--app-border-extra-light);

  b {
    font-weight: 600; color: var(--app-text); font-variant-numeric: tabular-nums;
  }
}
.tn-up {
  display: flex; align-items: center; gap: 6px; margin-top: 8px; padding: 4px 8px;
  font-size: 11px; color: var(--app-text-secondary);
  background: color-mix(in srgb, var(--app-color-success) 8%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-success) 35%, transparent);
  border-radius: var(--app-radius-md);
}
.tn-up-ms {
  margin-left: auto; font-variant-numeric: tabular-nums;
}
/* S14-U2：插件链节点两行正文（数量 + 前 3 个名字，超宽省略号、全名单在 title 悬停） */
.tn-chain-line {
  margin-top: 4px;
  font-size: 11px;
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tn-chain-degraded {
  margin-top: 8px;
  font-size: 11px;
  color: var(--app-color-warning-text);
}
/* S14-U2：路由节点绑定插件 chips 行（单行不换行保高度确定性 +22，超宽裁切、全名在 title） */
.tn-plugins {
  display: flex; align-items: center; gap: 4px; margin-top: 6px;
  font-size: 10.5px; overflow: hidden; white-space: nowrap;
}
.tn-plugins-lb {
  flex: none; color: var(--app-text-tertiary);
}
.tn-chip {
  display: inline-flex; align-items: center; gap: 3px; flex: none;
  max-width: 86px; padding: 1px 6px;
  color: var(--app-text-secondary); background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  overflow: hidden; text-overflow: ellipsis;
}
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
