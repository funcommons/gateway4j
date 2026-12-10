<template>
  <!-- S26-F1: moved verbatim from views-v2/overview/Overview.vue (canvas L29-102);
       root element is .topo-scroll — DOM / classes / testids unchanged.
       S26-F3: optional pan/zoom mode (panZoom prop, route-topology page only) adds
       is-panzoom/is-panning classes, pointer + wheel handlers and a floating toolbar;
       with panZoom=false none of that is rendered or bound (byte-identical output). -->
  <div ref="topoScrollEl" class="topo-scroll" :class="{ 'is-fitted': fitScale < 1, 'is-panzoom': panZoom, 'is-panning': pzPanning }">
    <div ref="viewportEl" class="topo-viewport" :style="viewportStyle" @wheel="onPzWheel" @pointerdown="onPzPointerDown">
      <div class="topo-stage" :style="stageStyle">
      <div class="topo-dots" aria-hidden="true"></div>
      <svg class="topo-edges" :width="canvasW" :height="canvasH" aria-hidden="true">
        <g v-for="e in edges" :key="e.key" class="topo-edge" :data-testid="e.key">
          <path :d="e.d" />
          <text v-if="e.label" :x="e.mx" :y="e.my - 7" text-anchor="middle" class="topo-edge-label">{{ e.label }}</text>
        </g>
      </svg>
      <!-- OPT-1: route nodes (routeId non-null) drill down on dblclick/Enter; chain node
           navigates via click/Enter (role=link); single click on a route node = select (parent
           decides); Space = click-equivalent (.prevent). aria-label / title / selected state
           follow the original Overview contract; node geometry is pinned by Overview.test.ts. -->
      <div
        v-for="n in nodes"
        :key="n.key"
        class="topo-node"
        :class="[`is-${n.kind}`, { 'is-dim': n.kind === 'client', 'is-drillable': n.routeId != null || n.kind === 'chain', 'is-draft': isDraftDim(n), 'is-selected': n.routeId != null && n.routeId === selectedRouteId }, n.compact ? 'is-compact' : '']"
        :style="{ left: `${n.x}px`, top: `${n.y}px`, width: `${n.w}px`, height: `${n.h}px` }"
        :data-testid="`topo-node-${n.key}`"
        :data-selected="n.routeId != null && n.routeId === selectedRouteId ? 'true' : undefined"
        :role="n.kind === 'chain' ? 'link' : undefined"
        :tabindex="n.routeId != null || n.kind === 'chain' ? 0 : undefined"
        :aria-label="n.kind === 'chain' ? t('v2.overview.chainAria') : n.routeId != null ? t('v2.routes.viewDetail', { name: n.name }) : undefined"
        :title="n.routeId != null ? nodeHint : undefined"
        @dblclick="emit('nodeDblclick', n)"
        @click="onNodeClick(n)"
        @keydown.enter="emit('nodeEnter', n)"
        @keydown.space.prevent="emit('nodeSpace', n)"
      >
        <!-- S17-U3 S-10: draft badge (default). showLifecycle=true replaces it with the
             lifecycle status badge (S26-F1, for S26-F2; text via lifecycleText prop). -->
        <span v-if="n.draft && !showLifecycle" class="tn-draft" data-testid="topo-draft-tag">{{ t('v2.routes.statusDraft') }}</span>
        <span v-else-if="lifecycleLabel(n) != null" class="tn-draft" data-testid="topo-status-tag" :data-state="n.routeStatus ?? undefined">{{ lifecycleLabel(n) }}</span>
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
        <!-- Upstream chip: single upstream endpoint (S2); health dot rides the chip -->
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
    <!-- S26-F3: pan/zoom toolbar (panZoom only) — floats bottom-right; pointer-events pass
         through except the button bar, so map dragging and node clicks are never blocked.
         All labels come from the zoomLabels prop (component never hardcodes copy). -->
    <div v-if="panZoom" class="pz-ui" data-testid="topo-zoom-toolbar">
      <span class="pz-hint" data-testid="topo-zoom-hint">{{ zoomLabels?.hint }}</span>
      <div class="pz-bar">
        <button type="button" class="pz-btn" data-testid="topo-zoom-out" :disabled="pzAtMin" :aria-label="zoomLabels?.zoomOut" :title="zoomLabels?.zoomOut" @click="pzZoomStep(-1)">
          <FcIcon name="ri-subtract-line" :size="14" />
        </button>
        <span class="pz-level" data-testid="topo-zoom-level" aria-live="polite">{{ pzPercent }}</span>
        <button type="button" class="pz-btn" data-testid="topo-zoom-in" :disabled="pzAtMax" :aria-label="zoomLabels?.zoomIn" :title="zoomLabels?.zoomIn" @click="pzZoomStep(1)">
          <FcIcon name="ri-add-line" :size="14" />
        </button>
        <button type="button" class="pz-btn" data-testid="topo-zoom-fit" :aria-label="zoomLabels?.zoomFit" :title="zoomLabels?.zoomFit" @click="pzFitNow()">
          <FcIcon name="ri-aspect-ratio-line" :size="14" />
        </button>
      </div>
    </div>
  </div>
</template>

<script setup lang="ts">
// S26-F1：拓扑地图纯展示组件（总览 / S26-F2 路由拓扑页共用）；模板与样式自 Overview.vue
// 原样搬入（DOM / class / testid 不变），缩放适配（一次性 latch）随迁，量本组件的 .topo-scroll。
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcIcon } from '@/components'
import { toNum, type LaidNode, type LaidEdge } from './useTopologyLayout'

interface TopologyZoomLabels { zoomIn: string; zoomOut: string; zoomFit: string; hint: string }

const props = withDefaults(defineProps<{
  nodes: LaidNode[]
  edges: LaidEdge[]
  canvasW: number
  canvasH: number
  selectedRouteId?: string // 选中路由 id（按 routeId 比；'' = 未选中）
  chainText?: string // 链节点正文（父层拼装，组件不写死文案）
  chainTitle?: string // 链节点悬停全名单
  pluginsDegraded?: boolean // 插件链数据降级位（true → 链节点正文换降级提示行）
  nodeHint?: string // 路由节点 title 提示文案（父层给 i18n 文案）
  refitKey?: string | number // S26-F2 用：变化 → nextTick 后清 latch 重新量宽一次；总览不传
  showLifecycle?: boolean // S26-F2 用：true = 生命周期角标（草稿/离线/变更中）；缺省 = 现状（只有草稿角标）
  lifecycleText?: (status: string) => string // 生命周期角标文案函数（父层提供，组件不写死文案）
  panZoom?: boolean // S26-F3 用：true = 平移缩放模式（容器 overflow hidden + 工具条 + 指针/滚轮手势）；缺省 false = 现状一字不变
  zoomLabels?: TopologyZoomLabels // S26-F3 用：工具条与提示文案（父层给 i18n 文案，组件不写死）
}>(), {
  selectedRouteId: '',
  chainText: '',
  chainTitle: '',
  pluginsDegraded: false,
  nodeHint: '',
  showLifecycle: false,
  panZoom: false
})

const emit = defineEmits<{
  (e: 'nodeClick' | 'nodeDblclick' | 'nodeEnter' | 'nodeSpace', n: LaidNode): void
}>()

const { t } = useI18n()

/** S26-F3：平移拖动后的那次合成 click 不得触发节点选中（阈值逻辑在指针状态机里） */
function onNodeClick(n: LaidNode): void {
  if (pzClickSuppressed) {
    pzClickSuppressed = false
    return
  }
  emit('nodeClick', n)
}

// ── 上游 chip / 降饱和辅助（自 Overview 原样随迁；S26-F1）───────────────────
function dotState(up: NonNullable<LaidNode['up']>): 'ok' | 'warn' {
  return up.reachable === false ? 'warn' : 'ok'
}

function upMs(up: NonNullable<LaidNode['up']>): string {
  const ms = toNum(up.latency_ms)
  return Number.isFinite(ms) ? `${ms} ms` : ''
}

/** 降饱和判定：草稿（既有）；showLifecycle=true 时离线同降饱和（S26-F2） */
function isDraftDim(n: LaidNode): boolean {
  return n.draft || (props.showLifecycle && n.routeStatus === 'OFFLINE')
}

// ── 生命周期角标（S26-F1 新增，S26-F2 开 showLifecycle）：草稿/离线/变更中；文案由 lifecycleText 提供 ──
const LIFECYCLE_SHOWN = new Set(['DRAFT', 'OFFLINE', 'CHANGING'])

function lifecycleLabel(n: LaidNode): string | null {
  if (!props.showLifecycle || !props.lifecycleText || !n.routeStatus || !LIFECYCLE_SHOWN.has(n.routeStatus)) return null
  return props.lifecycleText(n.routeStatus)
}

// ── S17-U3 S-1：进页一次性缩放适配（fitView 等价，自 Overview 随迁）──
// 首图就绪后量一次容器宽，超宽则 stage 整体降比（scale 原点左上），一次性 latch；此后刷新/resize 不重算。
// S26-F3：panzoom 模式走下方独立的平移缩放状态机，本 latch（含 legacy 两个 watcher）整体旁路。
const topoScrollEl = ref<HTMLElement | null>(null)
const viewportEl = ref<HTMLElement | null>(null)
const fitScale = ref(1)
let topoFitDone = false

const viewportStyle = computed(() => {
  // S26-F3：panzoom 模式视口高度钉在量到的容器高（jsdom 量不到时交给 min-height 480 兜底）
  if (props.panZoom) return pzViewH.value > 0 ? { height: `${pzViewH.value}px` } : {}
  return { height: `${Math.round(props.canvasH * fitScale.value)}px` }
})

const stageStyle = computed(() => {
  // S26-F3：panzoom 模式 = translate(tx,ty) scale(总缩放)，原点左上
  if (props.panZoom) {
    return {
      width: `${props.canvasW}px`,
      height: `${props.canvasH}px`,
      transform: `translate(${pzTx.value}px, ${pzTy.value}px) scale(${pzScale.value})`,
      transformOrigin: '0 0'
    }
  }
  return {
    width: `${props.canvasW}px`,
    height: `${props.canvasH}px`,
    transform: fitScale.value < 1 ? `scale(${fitScale.value})` : undefined,
    transformOrigin: '0 0'
  }
})

watch(() => props.nodes, (list) => {
  // S17-U3 打回修复随迁（S26-F1）：合成节点期 canvasW 落在下限 620，量宽必误判「放得下」并错封
  // latch——早退条件「真实节点未到」（原实现看 topoEdges 空，组件内等价判定 = 无 routeId 节点）。
  if (props.panZoom || topoFitDone || !list.some((n) => n.routeId != null)) return
  void nextTick(() => {
    const avail = topoScrollEl.value?.clientWidth ?? 0
    if (avail <= 0) {
      topoFitDone = false
      return
    }
    topoFitDone = true
    if (props.canvasW > avail) {
      // 上限 1（只缩小不放大）、下限 0.4（再小节点文字不可读，宁留横滚）
      fitScale.value = Math.max(0.4, Math.min(1, avail / props.canvasW))
    }
  })
})

// S26-F1 新增（S26-F2 用）：refitKey 变化 → nextTick 后清 latch 重新量宽一次（放得下回到不缩放），此后恢复 latch。
watch(() => props.refitKey, () => {
  if (props.panZoom) {
    // S26-F3：panzoom 模式的 refitKey = 重新适应（按容器宽高取较小比例）；固定两列下页面不再传
    void nextTick(() => {
      if (pzMeasure()) pzFitNow()
    })
    return
  }
  void nextTick(() => {
    topoFitDone = true
    const avail = topoScrollEl.value?.clientWidth ?? 0
    if (avail <= 0) {
      topoFitDone = false
      return
    }
    fitScale.value = props.canvasW > avail ? Math.max(0.4, Math.min(1, avail / props.canvasW)) : 1
  })
})

// ── S26-F3：平移缩放状态机（仅 panZoom=true）────────────────────────────
// 缩放：工具条按钮 ×1.25 以视口中心为中心；ctrl/⌘+滚轮（触控板捏合同通道）以光标为中心并
// preventDefault，普通滚轮放行。平移：只从地图空白背景起拖（落点在节点内不平移——该分支留给
// 后续「节点拖动」票），位移超 4px 才算拖动，拖动后的那次 click 抑制节点选中。限位：舞台与
// 视口的可见交集每轴不少于 120px（舞台该轴小于视口时居中）。状态不持久化：resize/refit 回适应。
const PZ_MIN = 0.2
const PZ_MAX = 4
const PZ_STEP = 1.25
const PZ_PAD = 16 // 适应时的内边距
const PZ_EDGE = 120 // 限位：每轴可见交集下限

const pzScale = ref(1) // 总缩放（百分比文本的口径，100% = 原始尺寸）
const pzTx = ref(0)
const pzTy = ref(0)
const pzViewW = ref(0)
const pzViewH = ref(0)
const pzPanning = ref(false)
let pzFitDone = false
let pzClickSuppressed = false
let pzPointerId: number | null = null
let pzStartX = 0
let pzStartY = 0
let pzBaseTx = 0
let pzBaseTy = 0
let pzDragged = false
let pzOnNode = false

const pzPercent = computed(() => `${Math.round(pzScale.value * 100)}%`)
const pzAtMin = computed(() => pzScale.value <= PZ_MIN + 1e-9)
const pzAtMax = computed(() => pzScale.value >= PZ_MAX - 1e-9)

/** 量容器宽高（jsdom / 首帧可能为 0 → 返回 false 留待重试） */
function pzMeasure(): boolean {
  const el = topoScrollEl.value
  const w = el?.clientWidth ?? 0
  const h = el?.clientHeight ?? 0
  if (w <= 0 || h <= 0) return false
  pzViewW.value = w
  pzViewH.value = h
  return true
}

/** 限位：舞台某轴 ≤ 视口 → 该轴居中；否则可见交集 ≥120px */
function pzClampPan(): void {
  const sw = props.canvasW * pzScale.value
  const sh = props.canvasH * pzScale.value
  pzTx.value = sw <= pzViewW.value
    ? (pzViewW.value - sw) / 2
    : Math.min(pzViewW.value - PZ_EDGE, Math.max(PZ_EDGE - sw, pzTx.value))
  pzTy.value = sh <= pzViewH.value
    ? (pzViewH.value - sh) / 2
    : Math.min(pzViewH.value - PZ_EDGE, Math.max(PZ_EDGE - sh, pzTy.value))
}

/** 回到「适应」：宽高取较小比例（下限 0.2、留 16px 内边距、上限 1 只缩小不放大），居中 */
function pzFitNow(): void {
  if (pzViewW.value <= 0 || pzViewH.value <= 0) return
  const ratio = Math.max(PZ_MIN, Math.min(1, Math.min((pzViewW.value - PZ_PAD * 2) / props.canvasW, (pzViewH.value - PZ_PAD * 2) / props.canvasH)))
  pzScale.value = ratio
  pzTx.value = (pzViewW.value - props.canvasW * ratio) / 2
  pzTy.value = (pzViewH.value - props.canvasH * ratio) / 2
  pzClampPan()
}

/** 以 (cx,cy)（视口坐标）为缩放中心乘上 factor；缩放后越界自动收回合法范围 */
function pzZoomAt(cx: number, cy: number, factor: number): void {
  if (pzViewW.value <= 0 || pzViewH.value <= 0) return
  const s0 = pzScale.value
  const s1 = Math.min(PZ_MAX, Math.max(PZ_MIN, s0 * factor))
  pzTx.value = cx - ((cx - pzTx.value) / s0) * s1
  pzTy.value = cy - ((cy - pzTy.value) / s0) * s1
  pzScale.value = s1
  pzClampPan()
}

function pzZoomStep(dir: number): void {
  pzZoomAt(pzViewW.value / 2, pzViewH.value / 2, dir > 0 ? PZ_STEP : 1 / PZ_STEP)
}

function onPzWheel(e: WheelEvent): void {
  if (!props.panZoom) return
  // 普通滚轮放行：页面照常滚动，不缩放
  if (!(e.ctrlKey || e.metaKey)) return
  e.preventDefault()
  const rect = viewportEl.value?.getBoundingClientRect()
  pzZoomAt(e.clientX - (rect?.left ?? 0), e.clientY - (rect?.top ?? 0), e.deltaY < 0 ? PZ_STEP : 1 / PZ_STEP)
}

/** 指针落点是否在节点内（S26-F3 手势修正：平移只从空白背景起拖；本函数留给后续「节点拖动」票复用） */
function pzHitNode(target: EventTarget | null): Element | null {
  return target instanceof Element ? target.closest('.topo-node') : null
}

function onPzPointerDown(e: PointerEvent): void {
  if (!props.panZoom || pzViewW.value <= 0 || pzViewH.value <= 0) return
  if (e.pointerType === 'mouse' && e.button !== 0) return
  pzPointerId = e.pointerId
  pzStartX = e.clientX
  pzStartY = e.clientY
  pzBaseTx = pzTx.value
  pzBaseTy = pzTy.value
  pzDragged = false
  pzClickSuppressed = false
  // 从节点上起拖：本票不平移（预留节点拖动），但阈值与 click 抑制照做
  pzOnNode = pzHitNode(e.target) != null
  window.addEventListener('pointermove', onPzPointerMove)
  window.addEventListener('pointerup', onPzPointerUp)
  window.addEventListener('pointercancel', onPzPointerUp)
}

function onPzPointerMove(e: PointerEvent): void {
  if (pzPointerId == null || e.pointerId !== pzPointerId) return
  const dx = e.clientX - pzStartX
  const dy = e.clientY - pzStartY
  if (!pzDragged && Math.hypot(dx, dy) > 4) {
    pzDragged = true
    pzPanning.value = !pzOnNode
    if (!pzOnNode) {
      try {
        viewportEl.value?.setPointerCapture?.(e.pointerId)
      } catch {
        /* jsdom / 指针已释放 —— 平移不依赖捕获，window 监听兜底 */
      }
    }
  }
  if (!pzDragged || pzOnNode) return
  pzTx.value = pzBaseTx + dx
  pzTy.value = pzBaseTy + dy
  pzClampPan()
}

function onPzPointerUp(e: PointerEvent): void {
  if (pzPointerId == null || e.pointerId !== pzPointerId) return
  pzPointerId = null
  pzPanning.value = false
  window.removeEventListener('pointermove', onPzPointerMove)
  window.removeEventListener('pointerup', onPzPointerUp)
  window.removeEventListener('pointercancel', onPzPointerUp)
  if (pzDragged) {
    // 超过阈值的拖动（无论起拖点）→ 松手后的那次 click 不触发节点选中
    pzClickSuppressed = true
    if (!pzOnNode) {
      try {
        viewportEl.value?.releasePointerCapture?.(e.pointerId)
      } catch {
        /* 同上，静默 */
      }
    }
  }
}

/** resize → nextTick 后重量并回到适应（未 fit 过则补首次适应；nextTick 保证页面高度修正先落地） */
function onPzResize(): void {
  if (!props.panZoom) return
  void nextTick(() => {
    if (!pzMeasure()) return
    pzFitDone = true
    pzFitNow()
  })
}

watch(() => props.nodes, (list) => {
  // S26-F3：初始视图 = 适应 —— 真实拓扑到达（含路由节点）后量容器并整图居中完整显示
  if (!props.panZoom || pzFitDone || !list.some((n) => n.routeId != null)) return
  void nextTick(() => {
    if (!pzMeasure()) return // 量不到容器（0 宽）留给 resize / refitKey 重试
    pzFitDone = true
    pzFitNow()
  })
})

onMounted(() => {
  window.addEventListener('resize', onPzResize)
})

onBeforeUnmount(() => {
  window.removeEventListener('resize', onPzResize)
  pzPointerId = null
  pzPanning.value = false
  window.removeEventListener('pointermove', onPzPointerMove)
  window.removeEventListener('pointerup', onPzPointerUp)
  window.removeEventListener('pointercancel', onPzPointerUp)
})
</script>

<style scoped lang="scss">
/* —— 画布：点阵背景 + SVG 边 + 绝对定位节点（S26-F1 自 Overview 搬入）；--ov-violet 由页面根定义别名 var(--app-secondary)，本组件沿用继承 */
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
  /* S17-U3 S-10：草稿路由节点降饱和（未注册到网关，与执行节点区分；主题令牌灰阶走） */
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
/* S17-U3 S-10：草稿角标（节点右上角小灰胶囊；令牌配色）；S26-F1：showLifecycle=true 时复用为生命周期角标（topo-status-tag） */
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

/* —— S26-F3：panzoom 模式（仅 panZoom=true，路由拓扑页开启）——
   容器不再原生滚动（overflow hidden），舞台绝对定位由 translate+scale 摆放；
   高度链由页面负责（拓扑页 :deep 拉伸），这里只保证视口占满与光标语义 */
.topo-scroll.is-panzoom {
  position: relative;
  overflow: hidden;
  cursor: grab;
}
.topo-scroll.is-panzoom .topo-stage {
  position: absolute;
  top: 0;
  left: 0;
}
.topo-scroll.is-panzoom.is-panning {
  cursor: grabbing;
  user-select: none;
  -webkit-user-select: none;
}
.topo-scroll.is-panzoom.is-panning .topo-node {
  cursor: grabbing;
}
/* S26-F3 追加 C：紧凑路由节点（布局侧 h=52/74 不变，这里只收内边距与行距；字号不动） */
.topo-node.is-compact {
  padding: 5px 8px;

  .tn-meta {
    margin-top: 2px;
  }
  .tn-plugins {
    margin-top: 4px;
  }
}

/* S26-F3 工具条：浮在容器右下角；外层 pointer-events 穿透，只有按钮行可点，
   不挡地图拖动与节点点击；配色与圆角全走主题 token */
.pz-ui {
  position: absolute;
  right: 12px;
  bottom: 12px;
  z-index: 5;
  display: flex;
  align-items: center;
  gap: 10px;
  pointer-events: none;
}
.pz-hint {
  font-size: 11px;
  color: var(--app-text-tertiary);
}
.pz-bar {
  display: flex;
  align-items: center;
  gap: 2px;
  padding: 3px;
  pointer-events: auto;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-full);
  box-shadow: var(--app-shadow-sm);
}
.pz-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 24px;
  border: none;
  background: transparent;
  border-radius: var(--app-radius-sm);
  color: var(--app-text-secondary);
  cursor: pointer;

  &:hover:not(:disabled) {
    background: var(--app-bg-muted);
    color: var(--app-text);
  }
  &:disabled {
    opacity: 0.4;
    cursor: not-allowed;
  }
  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 1px;
  }
}
.pz-level {
  min-width: 42px;
  font-size: 11px;
  text-align: center;
  color: var(--app-text-secondary);
  font-variant-numeric: tabular-nums;
}
</style>
