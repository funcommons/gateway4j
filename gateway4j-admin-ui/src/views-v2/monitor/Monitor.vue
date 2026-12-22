<template>
  <div class="v2-monitor" data-testid="mon-page">
    <FcSectionHeader :title="t('v2.page.monitor')" :subtitle="t('v2.monitor.subtitle')">
      <template #actions>
        <div class="mon-header-actions">
          <FcSegmented v-model="timeRange" :options="rangeOpts" size="sm" data-testid="mon-range-seg" @change="loadTimeseries" />
          <FcTag v-if="tsSource" size="sm" :color="tsSource === 'snapshot' ? 'warning' : 'success'" data-testid="mon-ts-source" :data-state="tsSource">
            {{ tsSource === 'snapshot' ? t('v2.monitor.sourceSnapshot') : t('v2.monitor.sourcePrometheus') }}
          </FcTag>
          <FcButton
            variant="secondary"
            size="sm"
            data-testid="mon-refresh"
            :loading="manualRefreshing"
            @click="manualRefresh"
          >
            <FcIcon name="ri-refresh-line" :size="13" />
            <span>{{ t('common.refresh') }}</span>
          </FcButton>
          <label class="mon-autorefresh" data-testid="mon-autorefresh-switch">
            <FcSwitch v-model="autoRefresh" size="small" />
            <span>{{ t('v2.monitor.autoRefresh') }}</span>
          </label>
        </div>
      </template>
    </FcSectionHeader>

    <FcSectionCard padding="sm" shadow="sm" class="mon-stream-card">
      <div class="mon-stream" data-testid="mon-stream-badge" :data-state="streamState">
        <span class="mon-stream-title">{{ t('v2.monitor.streamSummaryTitle') }}</span>
        <span class="mon-stream-state">{{ streamState === 'live' ? t('v2.monitor.streamLive') : t('v2.monitor.streamPolling') }}</span>
        <span class="mon-badge" data-testid="mon-badge-routes">
          <span class="mon-badge-lb">{{ t('v2.monitor.streamRoutes') }}</span>
          <b class="mon-badge-val">{{ badgeRoutes }}</b>
        </span>
        <span class="mon-badge" data-testid="mon-badge-errors" :title="t('v2.monitor.streamErrorsTip')">
          <span class="mon-badge-lb">{{ t('v2.monitor.streamErrors') }}</span>
          <b class="mon-badge-val">{{ badgeErrors }}</b>
        </span>
        <span class="mon-badge" data-testid="mon-badge-requests">
          <span class="mon-badge-lb">{{ t('v2.monitor.streamRequests') }}</span>
          <b class="mon-badge-val">{{ badgeRequests }}</b>
        </span>
        <MetricSourceBadge v-if="showSnapshotHint" testid="mon-source-hint" class="mon-src-badge" />
        <span class="mon-last-refresh" data-testid="mon-last-refresh">{{ t('v2.monitor.lastRefresh', { time: lastRefresh }) }}</span>
      </div>
    </FcSectionCard>

    <LoadErrorBar v-if="trafficFailed" testid="mon-error" message-key="v2.monitor.loadFailed" @retry="loadTraffic" />
    <LoadErrorBar
      v-if="streamDegraded"
      testid="mon-degraded"
      :retryable="false"
      :message="degradedBannerText"
    />
    <LoadErrorBar v-if="tsFailed" testid="mon-ts-error" message-key="v2.monitor.tsLoadFailed" @retry="loadTimeseries" />
    <div v-if="tsQuantileFallback" class="hint-banner is-warn" data-testid="mon-quantile-fallback" role="status">
      <FcIcon name="ri-error-warning-line" :size="14" />
      <span>{{ t('v2.monitor.quantileFallbackHint') }}</span>
    </div>

    <!-- KPI row (StatisticsDemo.vue FcSectionCard style) -->
    <div class="kpi-grid">
      <FcSectionCard
        v-for="k in kpiCards"
        :key="k.tid"
        padding="md"
        shadow="sm"
        hover
        :data-testid="k.tid"
      >
        <div class="kpi-lb"><FcIcon :name="k.icon" :size="13" />{{ k.label }}</div>
        <div class="kpi-v">{{ k.value }}</div>
      </FcSectionCard>
      <FcSectionCard padding="md" shadow="sm" hover data-testid="mon-kpi-peak">
        <div class="kpi-lb"><FcIcon name="ri-arrow-up-line" :size="13" />{{ t('v2.monitor.peakQps') }}</div>
        <div class="kpi-v kpi-v-peak">
          <span>{{ peakInfo ? peakInfo.value : '—' }}</span>
          <span v-if="peakInfo" class="kpi-peak-time">@ {{ peakInfo.time }}</span>
        </div>
      </FcSectionCard>
    </div>

    <!-- Charts row (StatisticsDemo.vue 2-column chart-row) -->
    <div class="mon-two-col">
      <FcSection data-testid="mon-chart-qps">
        <template #header>
          <div class="mon-sec-hd">
            <span class="mon-sec-title">{{ t('v2.monitor.chartQpsTitle') }}</span>
            <span class="mon-card-hint">{{ t('v2.monitor.chartQpsHint') }}</span>
          </div>
        </template>
        <div class="mon-card-b">
          <svg v-if="qpsValues.length" class="ts-chart" viewBox="0 0 320 120" role="img" :aria-label="t('v2.monitor.chartQpsTitle')">
            <line class="ts-grid" x1="0" y1="30" x2="320" y2="30" />
            <line class="ts-grid" x1="0" y1="60" x2="320" y2="60" />
            <line class="ts-grid" x1="0" y1="90" x2="320" y2="90" />
            <path class="ts-area" :d="qpsArea" fill="currentColor" />
            <polyline class="ts-line is-primary" :points="qpsPointsStr" />
          </svg>
          <span v-else-if="!tsFailed" class="mon-empty">{{ t('v2.monitor.chartEmpty') }}</span>
        </div>
      </FcSection>

      <FcSection data-testid="mon-chart-latency">
        <template #header>
          <div class="mon-sec-hd">
            <span class="mon-sec-title">{{ t('v2.monitor.chartLatencyTitle') }}</span>
            <span class="mon-card-hint">{{ t('v2.monitor.chartLatencyHint') }}</span>
            <span v-if="quantileLines.length" class="ts-legend">
              <span v-for="q in quantileLines" :key="q.attr" class="ts-legend-item">
                <i class="ts-legend-dot" :class="q.cls" aria-hidden="true"></i>{{ q.label }}
              </span>
            </span>
          </div>
        </template>
        <div class="mon-card-b">
          <svg v-if="quantileLines.length" class="ts-chart" viewBox="0 0 320 120" role="img" :aria-label="t('v2.monitor.chartLatencyTitle')">
            <line class="ts-grid" x1="0" y1="30" x2="320" y2="30" />
            <line class="ts-grid" x1="0" y1="60" x2="320" y2="60" />
            <line class="ts-grid" x1="0" y1="90" x2="320" y2="90" />
            <polyline v-for="q in quantileLines" :key="q.attr" class="ts-line" :class="q.cls" :data-quantile="q.attr" :points="q.points" />
          </svg>
          <span v-else-if="!tsFailed" class="mon-empty">{{ t('v2.monitor.chartEmpty') }}</span>
        </div>
      </FcSection>
    </div>

    <!-- Upstream health + Status code donut -->
    <div class="mon-two-col">
      <FcSection data-testid="mon-upstream-card">
        <template #header>
          <div class="mon-sec-hd">
            <span class="mon-sec-title">{{ t('v2.monitor.upstreamTitle') }}</span>
          </div>
        </template>
        <div class="mon-card-b">
          <LoadErrorBar v-if="statusFailed" testid="mon-upstream-error" message-key="v2.monitor.upstreamFailed" @retry="loadStatus" />
          <template v-else>
            <div v-for="r in upRows" :key="r.id" class="up-row" :data-testid='"mon-up-row-" + r.id'>
              <span class="mon-dot" :data-state="r.state" aria-hidden="true"></span>
              <span class="up-name">{{ r.name }}</span>
              <span class="up-state" :class="{ 'is-bad': r.state === 'warn' }">{{ r.label }}</span>
              <span v-if="r.ms" class="up-ms">{{ r.ms }}</span>
              <FcButton
                variant="text"
                size="sm"
                class="up-locate-btn"
                :title="t('v2.diagnostics.locateInTopology')"
                :aria-label="t('v2.diagnostics.locateInTopology')"
                :data-testid='"mon-up-locate-" + r.id'
                @click="openRouteDetail(r.id)"
              >
                <FcIcon name="ri-node-tree" :size="13" />
              </FcButton>
            </div>
            <div v-if="upBadN > 0" class="up-bad" data-testid="mon-up-bad">
              <FcIcon name="ri-error-warning-line" :size="13" />
              <span>{{ t('v2.monitor.upBadCount', { n: upBadN }) }}</span>
            </div>
            <div v-if="upRows.length" class="pbar-track" aria-hidden="true">
              <i class="pbar-fill" data-testid="mon-up-pbar" :style="{ width: upPct }"></i>
            </div>
            <span v-if="!upRows.length" class="mon-empty" data-testid="mon-upstream-empty">{{ t('v2.monitor.upstreamEmpty') }}</span>
          </template>
        </div>
      </FcSection>

      <FcSection data-testid="mon-donut">
        <template #header>
          <div class="mon-sec-hd">
            <span class="mon-sec-title">{{ t('v2.monitor.donutTitle') }}</span>
            <span class="mon-card-hint">{{ t('v2.monitor.donutHint') }}</span>
          </div>
        </template>
        <div class="mon-card-b">
          <div v-if="donut" class="donut-body">
            <svg class="mon-ring" viewBox="0 0 74 74" role="img" :aria-label="t('v2.monitor.donutTitle')" data-testid="mon-ring">
              <circle class="mon-ring-track" cx="37" cy="37" r="30" />
              <g transform="rotate(-90 37 37)">
                <circle v-for="seg in donut.segs" :key="seg.key" class="mon-ring-seg" :class="seg.cls" cx="37" cy="37" r="30" :stroke-dasharray="seg.dash" :stroke-dashoffset="seg.offset" />
              </g>
              <text class="mon-ring-num" x="37" y="41" text-anchor="middle" data-testid="mon-ring-total">{{ donut.totalText }}</text>
            </svg>
            <div class="donut-buckets">
              <div v-for="seg in donut.segs" :key="seg.key" class="bucket" :data-testid='"mon-bucket-" + seg.key'>
                <i class="bucket-dot" :class="seg.cls" aria-hidden="true"></i>
                <span class="bucket-name">{{ seg.name }}</span>
                <b class="bucket-val">{{ seg.hits }}</b>
                <span class="bucket-pct">{{ seg.pct }}</span>
              </div>
            </div>
          </div>
          <span v-else-if="!trafficFailed" class="mon-empty" data-testid="mon-donut-empty">{{ t('v2.monitor.donutEmpty') }}</span>
        </div>
      </FcSection>
    </div>

    <!-- Slow routes Top5 -->
    <FcSection data-testid="mon-slow-card">
      <template #header>
        <div class="mon-sec-hd">
          <span class="mon-sec-title">{{ t('v2.monitor.slowTitle') }}</span>
          <span class="mon-card-hint">{{ t('v2.monitor.slowHint') }}</span>
        </div>
      </template>
      <div class="mon-card-b">
        <div
          v-for="(r, i) in slowRows"
          :key="r.id"
          class="slow-row"
          :data-testid='"mon-slow-row-" + r.id'
          tabindex="0"
          :aria-label="t('v2.routes.viewDetail', { name: r.name })"
          @click="openRouteDetail(r.id)"
          @keydown.enter="openRouteDetail(r.id)"
        >
          <span class="slow-rank">{{ i + 1 }}</span>
          <span class="slow-name">{{ r.name }}</span>
          <span class="slow-path">{{ r.path }}</span>
          <span class="slow-val" :data-testid='"mon-slow-val-" + r.id'>{{ r.val }}</span>
          <span class="slow-bar" aria-hidden="true">
            <i v-if="r.barPct" class="slow-bar-fill" :class="r.cls" :data-testid='"mon-slow-pbar-" + r.id' :style="{ width: r.barPct }"></i>
          </span>
          <FcButton
            variant="text"
            size="sm"
            class="slow-locate-btn"
            :title="t('v2.diagnostics.locateInTopology')"
            :aria-label="t('v2.diagnostics.locateInTopology')"
            :data-testid='"mon-slow-locate-" + r.id'
            @click.stop="openRouteDetail(r.id)"
          >
            <FcIcon name="ri-node-tree" :size="13" />
            <span class="slow-locate-label">{{ t('v2.diagnostics.locateInTopology') }}</span>
          </FcButton>
        </div>
        <span v-if="!trafficFailed && !slowRows.length" class="mon-empty" data-testid="mon-slow-empty">{{ t('v2.monitor.slowEmpty') }}</span>
      </div>
    </FcSection>

    <!-- 最近错误日志（gateway + admin 双端汇聚，支持点击 trace_id 查看 framework4j-tracelog 完整链路） -->
    <RecentErrorLogsCard />
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, onUnmounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcButton, FcIcon, FcSection, FcSectionCard, FcSectionHeader, FcSegmented, FcSwitch, FcTag } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import MetricSourceBadge from '@/components-v2/feedback/MetricSourceBadge.vue'
import RecentErrorLogsCard from './components/RecentErrorLogsCard.vue'
import { useMonitorStream, type MonitorStreamMetrics } from '@/composables/useMonitorStream'
import {
  fetchTrafficSummary, fetchGatewayTimeseries,
  type RouteTrafficSummaryItem, type GatewayTimeseriesPoint
} from '@/api/v2'
import { listRouteStatus, type RouteStatusItem } from '@/api/misc'
import { withTransientRetry } from '@/api/http'

/**
 * P4b-1C：v2 监控大盘静态版（契约 docs/archive/ui-v2/实施契约.md §4 P4b 行 P4b-1；视觉参照原型 08）。
 * 两源两区独立降级（Overview 先例）：fetchTrafficSummary（KPI 四卡 + 慢路由 Top5 + donut）与
 * listRouteStatus（上游健康卡 + Σactive_connections）互不拖垮；砍除项（告警/环境/delta/实例矩阵）缺口不造数。
 * P4b-3C：实时化 —— useMonitorStream 零改动复用（页面只消费回调与 ref）；页头实时摘要条三徽标
 * （不覆盖五 KPI 卡，字段不同源不同）；降级 5s 轮询兜底 + autoRefresh 开关（单一 interval 三源各重拉）；
 * config_changed 已去抖回调定向重拉 traffic+timeseries（listRouteStatus 是运行态探测不随拉）。
 */
const { t } = useI18n()
const router = useRouter()

const traffic = ref<RouteTrafficSummaryItem[]>([])
const trafficFailed = ref(false)
const statuses = ref<RouteStatusItem[]>([])
const statusFailed = ref(false)

/** KPI/Top5/donut 数据源；失败降级为全 — 而非整页报错。每次拉取（含失败）后更新最近刷新时钟。
 *  S14-U4：套 withTransientRetry —— 瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）
 *  先退避重试至多 2 次，耗尽才落 mon-error 显式失败条（可点重试）；非瞬时失败不重试。 */
async function loadTraffic() {
  try {
    traffic.value = await withTransientRetry(() => fetchTrafficSummary())
    trafficFailed.value = false
  } catch {
    traffic.value = []
    trafficFailed.value = true
  }
  lastRefresh.value = fmtClock(new Date())
}

/** 上游健康 + 连接数数据源；失败只降级上游卡与连接数卡，traffic 区不被污染。
 *  S14-U4：瞬时故障先自动退避重试至多 2 次（同 loadTraffic 口径），耗尽才出错误条。 */
async function loadStatus() {
  try {
    statuses.value = await withTransientRetry(() => listRouteStatus())
    statusFailed.value = false
  } catch {
    statuses.value = []
    statusFailed.value = true
  }
  lastRefresh.value = fmtClock(new Date())
}

/** Long→String 契约兜底：数值/数值字符串归一，null/undefined → NaN（展示为 — 或按 0 求和） */
function toNum(v: unknown): number {
  if (v == null) return NaN
  if (typeof v === 'number') return v
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

/** 命中量千分位缩写（Overview formatHits 同口径）：k 取整；M/B 一位小数去尾 0 */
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

// ── KPI 五卡 ─────────────────────────────────────────────────────────────
/** 原始叶子流量行：排除后端合并了后代和的父级聚合行（aggregated:true），避免 KPI/状态码分布双算 */
const leafTraffic = computed(() => traffic.value.filter((s) => s.aggregated !== true))
const sumHits = computed(() => leafTraffic.value.reduce((acc, s) => acc + (toNum(s.hits_24h) || 0), 0))
const sumQps = computed(() => leafTraffic.value.reduce((acc, s) => acc + (toNum(s.qps) || 0), 0))
const meanP95 = computed(() => {
  const vals = leafTraffic.value.map((s) => toNum(s.p95_latency_ms)).filter(Number.isFinite)
  return vals.length ? vals.reduce((a, b) => a + b, 0) / vals.length : NaN
})
/** 错误率 = Σ(c4xx+c5xx) ÷ Σhits × 100（status_codes 两桶推导，不造新字段）；Σhits=0 → — */
const sumErrors = computed(() => leafTraffic.value.reduce((acc, s) => {
  const sc = s.status_codes
  if (!sc) return acc
  return acc + (toNum(sc.c4xx) || 0) + (toNum(sc.c5xx) || 0)
}, 0))
const sumConn = computed(() => statuses.value.reduce((acc, s) => acc + (toNum(s.active_connections) || 0), 0))

interface KpiCard { tid: string; icon: string; label: string; value: string }

const kpiCards = computed<KpiCard[]>(() => [
  { tid: 'mon-kpi-hits', icon: 'ri-bar-chart-2-line', label: t('v2.monitor.kpiHits'), value: trafficFailed.value ? '—' : formatHits(sumHits.value) },
  { tid: 'mon-kpi-qps', icon: 'ri-flashlight-line', label: t('v2.monitor.kpiQps'), value: trafficFailed.value ? '—' : String(Math.round(sumQps.value)) },
  { tid: 'mon-kpi-p95', icon: 'ri-timer-line', label: t('v2.monitor.kpiP95'), value: trafficFailed.value || !Number.isFinite(meanP95.value) ? '—' : `${Math.round(meanP95.value)} ms` },
  { tid: 'mon-kpi-error', icon: 'ri-error-warning-line', label: t('v2.monitor.kpiErrorRate'), value: trafficFailed.value || !(sumHits.value > 0) ? '—' : `${((sumErrors.value / sumHits.value) * 100).toFixed(2)}%` },
  { tid: 'mon-kpi-connections', icon: 'ri-server-line', label: t('v2.monitor.kpiConnections'), value: statusFailed.value ? '—' : String(sumConn.value) }
])

// ── 快照提示（宽松口径：凡 snapshot 即显，不等 quantile_fallback）────────────
const showSnapshotHint = computed(() => traffic.value.some((s) => s.source === 'snapshot'))

// ── 上游健康（单上游降维；upstream!=null 才入行）────────────────────────────
type UpstreamHealth = NonNullable<RouteStatusItem['upstream']>
interface UpRow { id: string; name: string; state: 'ok' | 'warn'; label: string; ms: string }

const upRows = computed<UpRow[]>(() =>
  statuses.value
    .filter((s): s is RouteStatusItem & { upstream: UpstreamHealth } => s.upstream != null)
    .map((s) => {
      const ms = toNum(s.upstream.latency_ms)
      const bad = s.upstream.reachable === false
      return {
        id: s.route_id, name: s.route_name,
        state: bad ? 'warn' as const : 'ok' as const,
        label: bad ? t('v2.monitor.upBad') : t('v2.monitor.upOk'),
        ms: !bad && Number.isFinite(ms) ? `${ms} ms` : ''
      }
    })
)
const upBadN = computed(() => upRows.value.filter((r) => r.state === 'warn').length)
const upPct = computed(() => {
  const all = upRows.value.length
  return all ? `${Math.round(((all - upBadN.value) / all) * 100)}%` : '0%'
})

// ── 慢路由 Top5（p95 降序取 5；null 排后仍可入榜但无 bar 无值；宽度 ∝ 榜内最大）─
interface SlowRow { id: string; name: string; path: string; val: string; barPct: string; cls: string }

const SLOW_HOT_MS = 300

const slowRows = computed<SlowRow[]>(() => {
  if (trafficFailed.value) return []
  const ranked = leafTraffic.value
    .map((s) => ({ id: s.route_id, name: s.route_name, path: s.path, p95: toNum(s.p95_latency_ms) }))
    // null (NaN) 排榜尾；NaN 之间比较器恒 0，稳定排序保留原相对顺序
    .sort((a, b) => (Number.isFinite(b.p95) ? b.p95 : -1) - (Number.isFinite(a.p95) ? a.p95 : -1))
    .slice(0, 5)
  const max = Math.max(...ranked.filter((r) => Number.isFinite(r.p95)).map((r) => r.p95), 0)
  return ranked.map((r) => {
    // S17-U4 S-4：无样本（p95 null）→ 行内「暂无样本」（同一字段判空，依旧不画条、排榜尾）
    const has = Number.isFinite(r.p95)
    return {
      id: r.id, name: r.name, path: r.path,
      val: has ? `${r.p95} ms` : t('v2.monitor.slowNoSample'),
      barPct: has && max > 0 ? `${Math.round((r.p95 / max) * 100)}%` : '',
      cls: has && r.p95 >= SLOW_HOT_MS ? 'is-hot' : 'is-warm'
    }
  })
})

// ── 慢路由行下钻（OPT-1）：单击/Enter → /v2/routes/{id}/detail ─────────────
/** 行 id 即 route_id（List.vue act-detail 同款落点）；id 空/undefined 兜底不导航不 throw */
function openRouteDetail(id: string | null | undefined): void {
  if (!id) return
  void router.push({ path: '/v2/routes/topology', query: { select: id } })
}

// ── 状态码 donut（Σstatus_codes 三桶；Detail.vue dtl-ring 先例）──────────────
const RING_R = 30
const RING_C = 2 * Math.PI * RING_R
const round2 = (v: number): number => Math.round(v * 100) / 100
/** 占比一位小数（Math.round(p*10)/10），整数不带小数点（Detail pctText 同款） */
function pctText(p: number): string {
  const r = Math.round(p * 10) / 10
  return Number.isInteger(r) ? `${r}%` : `${r.toFixed(1)}%`
}

interface RingSeg { key: 'c2xx' | 'c4xx' | 'c5xx'; name: string; cls: string; hits: string; pct: string; dash: string; offset: number }

const donut = computed<{ totalText: string; segs: RingSeg[] } | null>(() => {
  const counts = leafTraffic.value.reduce<number[]>((acc, s) => {
    const sc = s.status_codes
    if (!sc) return acc
    return [acc[0] + (toNum(sc.c2xx) || 0), acc[1] + (toNum(sc.c4xx) || 0), acc[2] + (toNum(sc.c5xx) || 0)]
  }, [0, 0, 0])
  const total = counts[0] + counts[1] + counts[2]
  if (total <= 0) return null
  const keys = ['c2xx', 'c4xx', 'c5xx'] as const
  const names = ['2xx', '4xx', '5xx']
  const clss = ['is-2xx', 'is-4xx', 'is-5xx']
  let cumulative = 0
  const segs = counts.map((v, i): RingSeg => {
    const pct = (v / total) * 100
    const len = (Math.max(0, Math.min(100, pct)) / 100) * RING_C
    const seg: RingSeg = {
      key: keys[i], name: names[i], cls: clss[i],
      hits: formatHits(v), pct: pctText(pct),
      dash: `${round2(len)} ${round2(RING_C - len)}`,
      offset: round2(-(cumulative / 100) * RING_C)
    }
    cumulative += pct
    return seg
  })
  return { totalText: formatHits(total), segs }
})

// ── 网关级时序区（P4b-2b）：时间范围 seg → 聚合时序 → 峰值/双图卡 ────────────
const tsPoints = ref<GatewayTimeseriesPoint[]>([])
const tsSource = ref<'prometheus' | 'snapshot' | ''>('')
const tsQuantileFallback = ref(false)
const tsFailed = ref(false)
const timeRange = ref('24h')
const tsGranularity = ref('1h')

/** 时间范围 → (time_range, granularity) 双参显式映射（后端既有档位，均 ≤ 500 点上限） */
const RANGE_PARAMS: Record<string, [string, string]> = {
  '1h': ['1h', '1m'],
  '24h': ['24h', '1h'],
  '7d': ['7d', '1h']
}

const GRANULARITY_SECONDS: Record<string, number> = {
  '1m': 60,
  '5m': 300,
  '1h': 3600,
  '1d': 86400
}

const rangeOpts = computed(() => [
  { value: '1h', label: t('v2.monitor.range1h') },
  { value: '24h', label: t('v2.monitor.range24h') },
  { value: '7d', label: t('v2.monitor.range7d') }
])

/** loadEpoch 竞态守卫（plugins List.load-epoch 随迁）：慢请求挂起切档先返回者胜，
 * 陈旧响应后到不覆盖、不闪空 */
let tsEpoch = 0

/** S14-U4：瞬时故障先自动退避重试至多 2 次（Overview/Monitor 三源同口径），耗尽才出错误条。 */
async function loadTimeseries() {
  const myEpoch = ++tsEpoch
  const [range, granularity] = RANGE_PARAMS[timeRange.value] ?? ['24h', '1h']
  try {
    const res = await withTransientRetry(() => fetchGatewayTimeseries(range, granularity))
    if (myEpoch === tsEpoch) {
      tsPoints.value = res.data_points ?? []
      tsSource.value = res.source
      tsQuantileFallback.value = res.quantile_fallback === true
      tsGranularity.value = granularity
      tsFailed.value = false
    }
  } catch {
    if (myEpoch !== tsEpoch) return
    // 网关级无旧端点可回退：失败 = 错误条 + 图区空态 + 峰值 —，不混布旧路由级数据
    tsPoints.value = []
    tsSource.value = ''
    tsQuantileFallback.value = false
    tsFailed.value = true
  }
  lastRefresh.value = fmtClock(new Date())
}

// ── 图形几何（Detail 四联图缩放先例：viewBox 内留 pad，最低可见 2px）─────────
const TS_CHART_W = 320
const TS_CHART_H = 120
const TS_CHART_PAD = 10

function roundTs(v: number): number {
  return Math.round(v * 100) / 100
}

/** 序列 → polyline points（x,y 坐标对空格分隔；单点退化为水平短线） */
function tsLinePoints(values: number[]): string {
  if (!values.length) return ''
  const max = Math.max(...values, 1)
  const stepX = values.length > 1 ? (TS_CHART_W - TS_CHART_PAD * 2) / (values.length - 1) : 0
  return values
    .map((v, i) => {
      const x = TS_CHART_PAD + i * stepX
      const h = Math.max(2, (Math.max(0, v) / max) * (TS_CHART_H - TS_CHART_PAD * 2))
      return `${roundTs(x)},${roundTs(TS_CHART_H - TS_CHART_PAD - h)}`
    })
    .join(' ')
}

const qpsValues = computed(() => tsPoints.value.map((p) => Math.max(0, toNum(p.total_requests) || 0)))
const qpsPointsStr = computed(() => tsLinePoints(qpsValues.value))

/** QPS 面积 path：同序列闭包沿底线（y=H-PAD）回封、Z 收口（原型 08 形态） */
const qpsArea = computed(() => {
  const pairs = qpsPointsStr.value.split(' ').filter(Boolean)
  if (!pairs.length) return ''
  const baseY = roundTs(TS_CHART_H - TS_CHART_PAD)
  const firstX = pairs[0]?.split(',')[0] ?? ''
  const lastX = pairs[pairs.length - 1]?.split(',')[0] ?? ''
  return `M${pairs.join(' L')} L${lastX},${baseY} L${firstX},${baseY} Z`
})

/** 延迟分位三线：任一点缺值即放弃该线（Detail quantile 先例）。quantile_fallback=true
 * 时后端已按 avg 退化填充（有值，非 null 占位）→ 三线照画，语义见 mon-quantile-fallback */
const QUANTILE_DEFS = [
  { key: 'p50_latency_ms', attr: 'p50', label: 'P50', cls: 'is-q50' },
  { key: 'p95_latency_ms', attr: 'p95', label: 'P95', cls: 'is-q95' },
  { key: 'p99_latency_ms', attr: 'p99', label: 'P99', cls: 'is-q99' }
] as const

const quantileLines = computed(() => {
  if (!tsPoints.value.length) return []
  const lines: Array<{ attr: string; label: string; cls: string; points: string }> = []
  for (const def of QUANTILE_DEFS) {
    const series = tsPoints.value.map((p) => toNum(p[def.key]))
    if (!series.every(Number.isFinite)) continue
    lines.push({ attr: def.attr, label: def.label, cls: def.cls, points: tsLinePoints(series.map((n) => Math.max(0, n))) })
  }
  return lines
})

// ── 峰值 @ 时刻（序列 max 真实推导，非造数；并列取首个稳定）──────────────────
/** 同日 HH:mm / 跨天 MM-DD HH:mm（旧大盘 chart-axis「跨天带日期」口径随迁，精度到分） */
function tsPeakTime(d: Date): string {
  const p2 = (n: number) => String(n).padStart(2, '0')
  const hm = `${p2(d.getHours())}:${p2(d.getMinutes())}`
  const now = new Date()
  const sameDay = d.getFullYear() === now.getFullYear() && d.getMonth() === now.getMonth() && d.getDate() === now.getDate()
  return sameDay ? hm : `${p2(d.getMonth() + 1)}-${p2(d.getDate())} ${hm}`
}

function formatPeakQps(qps: number): string {
  if (!Number.isFinite(qps) || qps < 0) return '—'
  if (qps === 0) return '0/s'
  if (qps >= 1000) return `${formatHits(Math.round(qps))}/s`
  if (qps >= 10) return `${Math.round(qps)}/s`
  if (qps >= 0.1) return `${trimUnit(qps)}/s`
  if (qps >= 0.01) return `${qps.toFixed(2)}/s`
  const fixed2 = qps.toFixed(2)
  return Number(fixed2) > 0 ? `${fixed2}/s` : '<0.01/s'
}

const peakInfo = computed<{ value: string; time: string } | null>(() => {
  if (tsFailed.value) return null
  let best: { v: number; d: Date } | null = null
  for (const p of tsPoints.value) {
    const v = toNum(p.total_requests)
    const d = new Date(p.timestamp)
    // timestamp 解析失败 / 值缺失的点不参与峰值
    if (!Number.isFinite(v) || Number.isNaN(d.getTime())) continue
    if (!best || v > best.v) best = { v, d }
  }
  if (!best) return null
  const stepSec = GRANULARITY_SECONDS[tsGranularity.value] ?? 3600
  const qps = best.v / stepSec
  return {
    value: formatPeakQps(qps),
    time: tsPeakTime(best.d)
  }
})

// ── 实时化（P4b-3）：useMonitorStream 零改动复用，页面只消费回调与 ref ─────
const autoRefresh = ref(true)
const manualRefreshing = ref(false)
const lastRefresh = ref('')
const streamSummary = ref<MonitorStreamMetrics | null>(null)
// ── S16-U3：SSE 指标降级（metrics 事件恒带 degraded；reason 映射表放前端展示层）──
const streamDegraded = ref(false)
const degradedReason = ref('')
/** 降级原因人话：已知码走 i18n，未知值原样透出，缺省兜「未知原因」 */
const DEGRADED_REASON_I18N: Record<string, string> = {
  redis_timeout: 'v2.monitor.degradedReasonRedis',
  sample_missing: 'v2.monitor.degradedReasonSample'
}
const degradedBannerText = computed(() =>
  t('v2.monitor.degradedBanner', { reason: degradedReasonText(degradedReason.value) }))
function degradedReasonText(reason: unknown): string {
  if (typeof reason === 'string' && reason) {
    const key = DEGRADED_REASON_I18N[reason]
    return key ? t(key) : reason
  }
  return t('v2.monitor.degradedReasonUnknown')
}
let refreshTimer: ReturnType<typeof setInterval> | null = null

/** 24 小时制 HH:mm:ss 手写 pad（项目无 dayjs；不用 locale 化时间 API —— 12 小时制/区域漂移防回归，旧大盘 P0-2 先例） */
function fmtClock(d: Date): string {
  const pad = (n: number) => (n < 10 ? '0' + n : '' + n)
  return `${pad(d.getHours())}:${pad(d.getMinutes())}:${pad(d.getSeconds())}`
}

/** 单一 5s interval 三源各重拉（v2 大盘三源全是指标数据，无「只刷部分」的收窄对象） */
function loadAll() {
  void loadTraffic()
  void loadStatus()
  void loadTimeseries()
}

async function manualRefresh() {
  if (manualRefreshing.value) return
  manualRefreshing.value = true
  try {
    await Promise.all([loadTraffic(), loadStatus(), loadTimeseries()])
    lastRefresh.value = fmtClock(new Date())
  } finally {
    manualRefreshing.value = false
  }
}

function setupAutoRefresh() {
  clearRefreshTimer()
  if (autoRefresh.value) {
    refreshTimer = setInterval(() => loadAll(), 5000)
  }
}

function clearRefreshTimer() {
  if (refreshTimer) {
    clearInterval(refreshTimer)
    refreshTimer = null
  }
}

watch(autoRefresh, setupAutoRefresh)

const {
  mode: streamMode,
  start: startStream,
  dispose: disposeStream
} = useMonitorStream({
  // SSE metrics 摘要只进页头实时摘要条（不覆盖 traffic 源的五 KPI 卡，字段不同源不同）；
  // S16-U3：同一事件恒带 degraded —— 只置横幅旗标，KPI/徽标数据源零触碰（不清零不闪烁）
  onMetrics: (m) => {
    streamSummary.value = m
    streamDegraded.value = m?.degraded === true
    degradedReason.value = typeof m?.reason === 'string' ? m.reason : ''
  },
  // config_changed（composable 已按默认 2s 去抖，页面不得覆写 configDebounceMs）→ 定向重拉：
  // traffic + timeseries 恰一次各；listRouteStatus 不随拉（上游可达性是运行态探测非配置态）
  onConfigChanged: () => { void loadTraffic(); void loadTimeseries() },
  // 降级链：SSE 放弃（单向终态，无 SSE 恢复路径）→ 确保 5s 轮询在跑；
  // autoRefresh 关 = 用户已明确弃用自动刷新，降级不起轮询（不逆其意，旧 Index 同款门控）
  onFallback: () => { if (autoRefresh.value && !refreshTimer) setupAutoRefresh() }
})

// H1：降级到轮询兜底时保留最后已知推送摘要（不再清空回 — 闪烁），仅在主动暂停/未连接时维持原态
watch(streamMode, (m) => {
  if (m === 'idle') streamSummary.value = null
})

const streamState = computed(() => (streamMode.value === 'sse' ? 'live' : 'polling'))

/** 摘要徽标值：toNum 归一（Long→String 字符串数值同口径）+ formatHits；无摘要/字段缺省 '—'（不造数） */
const badgeRoutes = computed(() => (streamSummary.value ? formatHits(toNum(streamSummary.value.routes_total)) : '—'))
const badgeErrors = computed(() => (streamSummary.value ? formatHits(toNum(streamSummary.value.error_count)) : '—'))
const badgeRequests = computed(() => (streamSummary.value ? formatHits(toNum(streamSummary.value.total_requests)) : '—'))

onMounted(() => {
  loadAll()
  setupAutoRefresh()
  // 订阅监控 SSE（失败自动降级静默；页面隐藏暂停/可见重连归 composable 自带的文档可见性监听）
  startStream()
})

onUnmounted(() => {
  clearRefreshTimer()
  // 页面级断连（与真实 composable 内部 onUnmounted(dispose) 幂等共存）
  disposeStream()
})
</script>

<style scoped lang="scss">
.v2-monitor { min-width: 0; }

/* —— 页头 —— */
.mon-head {
  margin-bottom: 14px;

  h1 { margin: 0; font-size: 18px; font-weight: 700; letter-spacing: -0.01em; color: var(--app-text); }
}
.mon-head-sub { margin: 4px 0 0; font-size: 12px; color: var(--app-text-tertiary); }

/* —— 实时摘要条（单层卡片内联，不套双层灰框）—— */
.mon-stream {
  display: flex; flex-wrap: wrap; align-items: center; gap: 6px 14px;
  padding: 2px 4px;
  font-size: 12.5px;
}
.mon-stream-title { font-weight: 600; color: var(--app-text); }
.mon-src-badge { margin-left: auto; }
.mon-stream-state {
  display: inline-flex; align-items: center; padding: 2px 8px;
  border-radius: var(--app-radius-full); color: var(--app-text-secondary);
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);

  [data-state='live'] & { color: var(--app-color-success-text); }
  [data-state='polling'] & { color: var(--app-color-warning-text); }
}
.mon-badge { display: inline-flex; align-items: baseline; gap: 5px; }
.mon-badge-lb { color: var(--app-text-tertiary); }
.mon-badge-val { color: var(--app-text); font-variant-numeric: tabular-nums; }
.mon-last-refresh {
  margin-left: auto; color: var(--app-text-tertiary); font-variant-numeric: tabular-nums;
}
.mon-autorefresh {
  display: inline-flex; align-items: center; gap: 6px;
  cursor: pointer; white-space: nowrap; color: var(--app-text-secondary);
}

/* —— 提示条（快照兜底 / 流量加载失败 / 上游卡局部失败）—— */
.hint-banner {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px; margin-bottom: 12px;
  font-size: 12px; border-radius: var(--app-radius-md);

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

/* —— KPI 卡行（对齐 StatisticsDemo.vue）—— */
.v2-monitor {
  display: flex;
  flex-direction: column;
  gap: var(--app-block-mb, 16px);
}
.mon-header-actions {
  display: flex;
  align-items: center;
  gap: 10px;
  flex-wrap: wrap;
}
.mon-two-col {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: var(--app-block-mb, 16px);
}
.mon-sec-hd {
  display: flex;
  align-items: center;
  gap: 8px;
  padding-bottom: 10px;
}
.mon-sec-title {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
}
.kpi-grid {
  display: grid; grid-template-columns: repeat(6, minmax(0, 1fr)); gap: var(--app-block-mb, 16px);
}
@media (max-width: 1200px) {
  .kpi-grid {
    grid-template-columns: repeat(3, minmax(0, 1fr));
  }
}
@media (max-width: 768px) {
  .kpi-grid {
    grid-template-columns: repeat(2, minmax(0, 1fr));
  }
}
.kpi-lb { display: flex; align-items: center; gap: 6px; font-size: 12.5px; color: var(--app-text-secondary); margin-bottom: 8px; }
.kpi-v { font-size: 24px; font-weight: 700; letter-spacing: -0.02em; color: var(--app-text); font-variant-numeric: tabular-nums; white-space: nowrap; overflow: hidden; text-overflow: ellipsis; }
.kpi-v-peak {
  display: flex;
  flex-direction: column;
  gap: 2px;
  white-space: normal;
  overflow: visible;
  text-overflow: clip;
  line-height: 1.2;
}
.kpi-peak-time {
  font-size: 12px;
  font-weight: 500;
  color: var(--app-text-tertiary);
  letter-spacing: 0;
  white-space: nowrap;
}

.mon-card-hint { margin-left: auto; font-size: 11.5px; color: var(--app-text-tertiary); }
.mon-card-b { display: flex; flex-direction: column; gap: 10px; padding-top: 10px; }
.mon-empty { font-size: 12px; color: var(--app-text-tertiary); }

@media (max-width: 960px) {
  .mon-two-col {
    grid-template-columns: 1fr;
  }
}

/* —— 上游健康：Overview up-row 同形态 —— */
.up-row { display: flex; align-items: center; gap: 8px; font-size: 12.5px; }
.mon-dot {
  flex: none; width: 8px; height: 8px; background: var(--app-text-quaternary); border-radius: 50%;

  &[data-state='ok'] { background: var(--app-color-success); }
  &[data-state='warn'] { background: var(--app-color-warning); }
}
.up-name { flex: none; width: 160px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--app-text); }
.up-state {
  margin-left: auto; white-space: nowrap; font-size: 11.5px; color: var(--app-text-secondary); font-variant-numeric: tabular-nums;

  &.is-bad { color: var(--app-color-warning-text); }
}
.up-ms { flex: none; min-width: 52px; text-align: right; font-size: 11.5px; color: var(--app-text-tertiary); font-variant-numeric: tabular-nums; }
.up-locate-btn { flex: none; padding: 2px 4px; }
.up-bad { display: flex; align-items: center; gap: 6px; font-size: 12px; color: var(--app-color-warning-text); }
.pbar-track { height: 6px; overflow: hidden; background: var(--app-bg-muted); border-radius: var(--app-radius-full); }
.pbar-fill { display: block; height: 100%; background: var(--app-primary); border-radius: var(--app-radius-full); }

/* —— 慢路由 Top5 —— */
.slow-row {
  display: grid; grid-template-columns: 20px 170px minmax(0, 1fr) 70px 160px auto;
  align-items: center; gap: 10px; font-size: 12.5px;
  /* OPT-1：行可单击下钻，指针 + focus-ring token（Wizard wiz-chip 同款，无新样式体系） */
  cursor: pointer;

  &:focus-visible { outline: 2px solid var(--app-focus-ring); outline-offset: 2px; }
}
.slow-locate-btn { padding: 2px 6px; font-size: 11.5px; gap: 4px; }
.slow-rank { font-size: 11px; color: var(--app-text-tertiary); font-variant-numeric: tabular-nums; }
.slow-name { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--app-text); font-weight: 500; }
.slow-path {
  overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 11px; color: var(--app-text-tertiary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.slow-val { text-align: right; color: var(--app-text); font-variant-numeric: tabular-nums; }
.slow-bar { height: 6px; overflow: hidden; background: var(--app-bg-muted); border-radius: var(--app-radius-full); }
.slow-bar-fill {
  display: block; height: 100%; border-radius: var(--app-radius-full);

  &.is-hot { background: var(--app-color-danger); }
  &.is-warm { background: var(--app-color-warning); }
}

/* —— 状态码 donut：Detail dtl-ring 同款 SVG 环 + 三桶行 —— */
.donut-body { display: flex; align-items: center; gap: 14px; }
.mon-ring { flex: none; width: 74px; height: 74px; }
.mon-ring-track { fill: none; stroke: var(--app-bg-muted); stroke-width: 10; }
.mon-ring-seg {
  fill: none; stroke-width: 10;

  &.is-2xx { stroke: var(--app-color-success); }
  &.is-4xx { stroke: var(--app-color-warning); }
  &.is-5xx { stroke: var(--app-color-danger); }
}
.mon-ring-num { font-size: 12px; font-weight: 600; fill: var(--app-text); font-variant-numeric: tabular-nums; }
.donut-buckets { display: flex; flex: 1; flex-direction: column; gap: 6px; min-width: 0; }
.bucket { display: flex; align-items: center; gap: 6px; font-size: 11.5px; color: var(--app-text-secondary); }
.bucket-dot {
  flex: none; width: 8px; height: 8px; border-radius: 2px;

  &.is-2xx { background: var(--app-color-success); }
  &.is-4xx { background: var(--app-color-warning); }
  &.is-5xx { background: var(--app-color-danger); }
}
.bucket-name { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
.bucket-val { margin-left: auto; color: var(--app-text); font-variant-numeric: tabular-nums; }
.bucket-pct { flex: none; min-width: 44px; text-align: right; color: var(--app-text-tertiary); font-variant-numeric: tabular-nums; }

/* —— 网关级时序区（P4b-2b：seg 工具行 + 峰值卡 + 双图卡）—— */
.ts-zone { margin-top: 14px; }
.ts-toolbar { display: flex; align-items: center; gap: 10px; margin-bottom: 12px; }
.ts-range-label { font-size: 12px; color: var(--app-text-secondary); }
.ts-source {
  display: inline-flex; align-items: center; gap: 6px; margin-left: auto; padding: 3px 10px;
  font-size: 11.5px; border-radius: var(--app-radius-full); font-variant-numeric: tabular-nums;
  color: var(--app-text-secondary); background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);

  &[data-state='prometheus'] {
    color: var(--app-color-success-text);
    background: color-mix(in srgb, var(--app-color-success) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-success) 28%, transparent);
  }
  &[data-state='snapshot'] {
    color: var(--app-color-warning-text);
    background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-warning) 28%, transparent);
  }
}
.ts-peak { margin-bottom: 14px; }
.ts-charts { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 14px; }
.ts-chart { display: block; width: 100%; height: auto; }
.ts-grid { stroke: var(--app-border-extra-light); stroke-width: 1; }
.ts-line {
  fill: none; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round;

  &.is-primary { stroke: var(--app-primary); }
  &.is-q50 { stroke: var(--app-text-quaternary); }
  &.is-q95 { stroke: var(--app-primary); }
  &.is-q99 { stroke: color-mix(in srgb, var(--app-color-warning) 80%, transparent); }
}
.ts-area { color: var(--app-primary); fill: currentColor; opacity: 0.08; }
.ts-legend { display: inline-flex; align-items: center; gap: 10px; }
.ts-legend-item {
  display: inline-flex; align-items: center; gap: 4px; font-size: 11px;
  color: var(--app-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
}
.ts-legend-dot {
  width: 8px; height: 8px; border-radius: 2px;

  &.is-q50 { background: var(--app-text-quaternary); }
  &.is-q95 { background: var(--app-primary); }
  &.is-q99 { background: color-mix(in srgb, var(--app-color-warning) 80%, transparent); }
}

/* 窄视口：5 卡折列（CSS-only，S6 同弃 jsdom 实测）。
   1280 档：慢路由行 name/bar 轨道改 minmax(0,N) 可收缩（≥761px 任一宽度不横向溢出；
   20px 序号/70px 耗值保留定宽 —— 内容仅数字符，且定宽让各行 pbar 左缘对齐）。 */
@media (max-width: 1280px) {
  .kpi-grid { grid-template-columns: repeat(3, minmax(0, 1fr)); }
  .slow-row { grid-template-columns: 20px minmax(0, 140px) minmax(0, 1fr) 70px minmax(0, 120px) auto; }
}
/* 760 档（手机）：上游行名称改弹性（ellipsis 让位给状态/耗时）；慢路由行藏 pbar、
   path 折到名称下方第二行 —— 375 视口五列单行放不下（实测 464px 溢出根因）。
   时序区：图卡满宽单列、工具行换行（P4b-2b 随 P4b-1 响应式模式）。 */
@media (max-width: 760px) {
  .kpi-grid { grid-template-columns: repeat(2, minmax(0, 1fr)); }
  .up-name { flex: 1 1 auto; width: auto; min-width: 0; }
  .slow-row { grid-template-columns: auto minmax(0, 1fr) auto auto; gap: 6px 8px; }
  .slow-bar { display: none; }
  .slow-locate-label { display: none; }
  .slow-path { grid-column: 2; grid-row: 2; }
  .ts-charts { grid-template-columns: minmax(0, 1fr); }
  .ts-toolbar { flex-wrap: wrap; }
  .ts-source { margin-left: 0; }
  .mon-last-refresh { margin-left: 0; }
}
</style>
