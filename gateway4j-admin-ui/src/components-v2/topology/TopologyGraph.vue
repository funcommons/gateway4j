<template>
  <!-- S26-F1: moved verbatim from views-v2/overview/Overview.vue (canvas L29-102);
       root element is .topo-scroll — DOM / classes / testids unchanged.
       S26-F3: optional pan/zoom mode (panZoom prop, route-topology page only) adds
       is-panzoom/is-panning classes, pointer + wheel handlers and a floating toolbar;
       with panZoom=false none of that is rendered or bound (byte-identical output).
       S27-F1a: optional node drag / position override / key-based selection / focus /
       layout reset / node add button / context menu / shadow warning marker — all
       default-off, DOM identical when not enabled (edgesRendered === edges while idle). -->
  <div ref="topoScrollEl" class="topo-scroll" :class="{ 'is-fitted': fitScale < 1, 'is-panzoom': panZoom, 'is-panning': pzPanning }">
    <div
      ref="viewportEl"
      class="topo-viewport"
      :class="{ 'is-drop-active': paletteDropActive }"
      :style="viewportStyle"
      @wheel="onPzWheel"
      @pointerdown="onPzPointerDown"
      @dragover="onCanvasDragOver"
      @dragleave="onCanvasDragLeave"
      @drop="onCanvasDrop"
    >
      <div class="topo-stage" :style="stageStyle">
      <div class="topo-dots" aria-hidden="true"></div>
      <svg class="topo-edges" :width="canvasW" :height="canvasH" aria-hidden="true">
        <g
          v-for="e in edgesRendered"
          :key="e.key"
          class="topo-edge"
          :class="{ 'is-editable': connectable && e.editable }"
          :data-testid="e.key"
        >
          <path :d="e.d" />
          <path
            v-if="connectable && e.editable"
            class="topo-edge-hit"
            :d="e.d"
            @pointerdown.stop
          />
          <g
            v-if="connectable && e.editable"
            class="topo-edge-del"
            :transform="`translate(${e.mx}, ${e.my})`"
            :data-testid="`topo-edge-del-${e.from}-${e.to}`"
            @pointerdown.stop
            @click.stop="emit('edgeDisconnect', e)"
          >
            <circle r="9" class="topo-edge-del-bg" />
            <path d="M -3.2 -3.2 L 3.2 3.2 M 3.2 -3.2 L -3.2 3.2" class="topo-edge-del-x" />
            <title>{{ t('v2.edgeRule.disconnect') }}</title>
          </g>
        </g>
        <path
          v-if="connectPreviewD"
          class="topo-connect-preview"
          :d="connectPreviewD"
        />
      </svg>
      <!-- OPT-1: route nodes (routeId non-null) drill down on dblclick/Enter; chain node
           navigates via click/Enter (role=link); single click on a route node = select (parent
           decides); Space = click-equivalent (.prevent). aria-label / title / selected state
           follow the original Overview contract; node geometry is pinned by Overview.test.ts.
           S27-F1a: selectedNodeKey (when given) wins over selectedRouteId; is-dragging /
           is-focused are drag / focus extras; keydown also nudge-moves via Shift+Arrows. -->
      <div
        v-for="n in nodes"
        :key="n.key"
        class="topo-node"
        :class="[`is-${n.kind}`, n.nodeRole ? `is-role-${n.nodeRole}` : '', { 'is-dim': n.kind === 'client', 'is-drillable': n.routeId != null || n.kind === 'chain', 'is-draft': isDraftDim(n), 'is-selected': isNodeSelected(n), 'is-dragging': dragState != null && dragState.key === n.key, 'is-focused': focusedKey === n.key, 'is-connect-target': connectState != null && connectState.hoverTargetKey === n.key }, n.compact ? 'is-compact' : '']"
        :style="nodeStyle(n)"
        :data-testid="`topo-node-${n.key}`"
        :data-selected="isNodeSelected(n) ? 'true' : undefined"
        :role="n.kind === 'chain' ? 'link' : undefined"
        :tabindex="n.routeId != null || n.kind === 'chain' ? 0 : undefined"
        :aria-label="n.kind === 'chain' ? t('v2.overview.chainAria') : n.routeId != null ? t('v2.routes.viewDetail', { name: n.name }) : undefined"
        :title="n.routeId != null ? nodeHint : undefined"
        @dblclick="emit('nodeDblclick', n)"
        @click="onNodeClick(n)"
        @keydown="onNodeKeydown($event, n)"
        @keydown.enter="emit('nodeEnter', n)"
        @keydown.space.prevent="emit('nodeSpace', n)"
        @contextmenu="onNodeContextmenu($event, n)"
      >
        <!-- S27-F1a: shadow warning marker — red (certain) / amber (possible), title lists
             each message; only rendered when the layout passed shadowLevel for the node. -->
        <span
          v-if="n.shadowLevel"
          class="tn-shadow"
          :class="n.shadowLevel === 'certain' ? 'is-certain' : 'is-possible'"
          :data-testid="`topo-shadow-${n.key}`"
          :data-level="n.shadowLevel"
          :title="(n.shadowMessages ?? []).join('\n')"
        ></span>
        <!-- S17-U3 S-10: draft badge (default). showLifecycle=true replaces it with the
             lifecycle status badge (S26-F1, for S26-F2; text via lifecycleText prop). -->
        <span v-if="n.draft && !showLifecycle" class="tn-draft" data-testid="topo-draft-tag">{{ t('v2.routes.statusDraft') }}</span>
        <span v-else-if="lifecycleLabel(n) != null" class="tn-draft" data-testid="topo-status-tag" :data-state="n.routeStatus ?? undefined">{{ lifecycleLabel(n) }}</span>
        <div class="tn-title">
          <FcIcon :name="n.icon" :size="13" />
          <span class="tn-name">{{ n.name }}</span>
          <span v-if="n.typeLabel" class="tn-type">{{ n.typeLabel }}</span>
        </div>
        <div v-if="n.host" class="tn-host" :data-testid="`topo-host-${n.eid}`" :title="n.host">
          <FcIcon name="ri-global-line" :size="11" />
          <span class="tn-host-text">{{ n.host }}</span>
        </div>
        <div v-if="n.remark" class="tn-remark" :data-testid="`topo-remark-${n.eid}`" :title="n.remark">{{ n.remark }}</div>
        <div v-if="n.meta || (n.pluginCount ?? 0) > 0 || (n.filterCount ?? 0) > 0 || (n.predicateCount ?? 0) > 0 || (n.bypassCount ?? 0) > 0 || (n.diagnosticCount ?? 0) > 0" class="tn-sub">
          <span v-if="n.meta" class="tn-meta">{{ n.meta }}</span>
          <span
            v-if="(n.pluginCount ?? 0) > 0"
            class="tn-badge is-plugin"
            :data-testid="`topo-plugin-count-${n.eid}`"
            :title="n.pluginTitle || undefined"
          >
            <FcIcon name="ri-plug-line" :size="10" />
            <span>{{ t('v2.routeTopology.pluginCount', { n: n.pluginCount }) }}</span>
          </span>
          <span
            v-if="(n.filterCount ?? 0) > 0"
            class="tn-badge is-filter"
            :data-testid="`topo-filter-count-${n.eid}`"
            :title="n.filterTitle || undefined"
          >
            <FcIcon name="ri-filter-3-line" :size="10" />
            <span>{{ t('v2.routeTopology.filterCount', { n: n.filterCount }) }}</span>
          </span>
          <span
            v-if="(n.predicateCount ?? 0) > 0"
            class="tn-badge is-predicate"
            :data-testid="`topo-predicate-count-${n.eid}`"
            :title="n.predicateTitle || undefined"
          >
            <FcIcon name="ri-equalizer-line" :size="10" />
            <span>{{ t('v2.routeTopology.predicateCount', { n: n.predicateCount }) }}</span>
          </span>
          <span
            v-if="(n.bypassCount ?? 0) > 0"
            class="tn-badge is-bypass"
            :data-testid="`topo-bypass-count-${n.eid}`"
            :title="n.bypassTitle || undefined"
          >
            <FcIcon name="ri-shield-check-line" :size="10" />
            <span>{{ t('v2.routeTopology.bypassCount', { n: n.bypassCount }) }}</span>
          </span>
          <button
            v-if="(n.diagnosticCount ?? 0) > 0"
            type="button"
            class="tn-badge tn-badge-btn"
            :class="n.diagnosticSeverity === 'ERROR' ? 'is-diag-error' : 'is-diag-warn'"
            :data-testid="`topo-diag-count-${n.eid}`"
            :aria-label="t('v2.diagnostics.badgeAria', { n: n.diagnosticCount })"
            :title="n.diagnosticTitle || undefined"
            @pointerdown.stop
            @click.stop="onNodeClick(n)"
          >
            <FcIcon name="ri-alert-line" :size="10" />
            <span>{{ t('v2.diagnostics.badge', { n: n.diagnosticCount }) }}</span>
          </button>
        </div>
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
        <!-- S27-F1a: add button on the selected gateway / dispatch node only (backends and
             unselected nodes never get one). All events stop here: click never selects the
             node, pointerdown never starts a node drag, keydown never reaches node handlers.
             S28-U4b: activation (click / Enter / Space) emits nodeAdd(n, anchor) — anchor is
             the button's bottom-left corner +4px below, in viewport coords, so the parent can
             anchor a popup menu under the button; .prevent on Enter/Space suppresses the
             native button activation (no double fire). -->
        <button
          v-if="showAddButton && canAddFrom(n)"
          type="button"
          class="tn-add"
          :data-testid="`topo-node-add-${n.key}`"
          :aria-label="zoomLabels?.addNode"
          :title="zoomLabels?.addNode"
          @click.stop="onAddActivate($event, n)"
          @keydown.enter.stop.prevent="onAddActivate($event, n)"
          @keydown.space.prevent="onAddActivate($event, n)"
          @pointerdown.stop
          @dblclick.stop
          @keydown.stop
        >
          <FcIcon name="ri-add-line" :size="12" />
        </button>
        <!-- 拖线连接锚点：路由节点右侧圆点，拖向任意服务或子路由松开即弹窗配置路由规则 -->
        <span
          v-if="connectable && n.kind === 'dispatch'"
          class="tn-port-out"
          :data-testid="`topo-port-out-${n.key}`"
          :title="t('v2.routeTopology.dragConnectHint')"
          @pointerdown.stop.prevent="startConnect($event, n)"
          @click.stop
          @dblclick.stop
        />
        <!-- 右下角缩放手柄：拖动可放大/缩小节点宽高，连线锚点实时跟随 -->
        <span
          v-if="nodeDrag"
          class="tn-resize"
          :data-testid="`topo-resize-${n.key}`"
          @pointerdown.stop.prevent="startResize($event, n)"
          @click.stop
          @dblclick.stop
        />
      </div>
      <!-- S28-U2 R2：连线标签独立顶层 —— 在节点之后渲染，节点永远盖不住标签；整层
           pointer-events:none 不影响点节点 / 拖节点 / 右键。锚点 lx/ly 由布局侧沿曲线
           放置（R3），overlap=true 的标签画不透明底板（卡片底色 + 细边框）保证可读；
           完整文字 fullLabel 进 <title>（截断由布局侧完成）。
           S28-P：显式 z-index:3 —— 恒在节点（含拖动中 is-dragging=2）之上、低于浮动
           工具条（.pz-ui=5）；层级表见样式区注释，SCSS 改值须同步此处与 FV-P 测试。 -->
      <svg v-if="showEdgeLabels" class="topo-edge-labels" :width="canvasW" :height="canvasH" aria-hidden="true" style="position: absolute; top: 0; left: 0; pointer-events: none; z-index: 3">
        <g
          v-for="e in edgesRendered"
          :key="e.key"
          :class="{ 'is-selected-label': selectedEdgeKey !== '' && selectedEdgeKey === e.key }"
        >
          <rect v-if="e.overlap" class="topo-edge-label-plate" :x="e.lx - e.lw / 2 - 3" :y="e.ly - 21" :width="e.lw + 6" :height="20" rx="4" />
          <text
            v-if="e.label"
            :x="e.lx"
            :y="e.ly - 7"
            text-anchor="middle"
            class="topo-edge-label"
            :data-testid="`topo-edge-label-${e.key.slice('topo-edge-'.length)}`"
            :data-overlap="e.overlap ? 'true' : undefined"
          ><title>{{ e.fullLabel }}</title>{{ e.label }}</text>
        </g>
      </svg>
      </div>
    </div>
    <!-- S26-F3: pan/zoom toolbar (panZoom only) — floats bottom-right; pointer-events pass
         through except the button bar, so map dragging and node clicks are never blocked.
         All labels come from the zoomLabels prop (component never hardcodes copy). -->
    <div v-if="panZoom" class="pz-ui" data-testid="topo-zoom-toolbar">
      <span class="pz-hint" data-testid="topo-zoom-hint">{{ zoomLabels?.hint }}</span>
      <div class="pz-bar">
        <!-- S29-U1: auto-layout (replaces the S27-F1a icon-only "reset layout" button) —
             icon + text button, first in the bar (left of the zoom group). Disabled with the
             idle hint when props.positions has no manual entries (parent passes the same
             positions it feeds the layout composable, so this stays reactive). The parent
             owns run / undo semantics; the component never hardcodes copy. -->
        <button v-if="zoomLabels?.autoLayout" type="button" class="pz-btn pz-auto" data-testid="topo-auto-layout" :disabled="autoLayoutIdle" :aria-label="autoLayoutIdle ? zoomLabels.autoLayoutIdle : zoomLabels.autoLayout" :title="autoLayoutIdle ? zoomLabels.autoLayoutIdle : zoomLabels.autoLayout" @click="emit('autoLayout')">
          <FcIcon name="ri-magic-line" :size="14" />
          <span class="pz-auto-text">{{ zoomLabels.autoLayout }}</span>
        </button>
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
import { toNum, buildEdgeGeom, edgeLabelBox, type LabelBox, type LaidNode, type LaidEdge } from './useTopologyLayout'
import type { NodePosition } from '@/utils/topologyLayoutStore'

// S27-F1a：addNode 可选；S29-U1：resetLayout 退役 → autoLayout / autoLayoutIdle 可选
//（有值才渲染「自动排版」钮；置灰提示文案同走 prop，组件不写死文案）
interface TopologyZoomLabels { zoomIn: string; zoomOut: string; zoomFit: string; hint: string; autoLayout?: string; autoLayoutIdle?: string; addNode?: string }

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
  nodeDrag?: boolean // S27-F1a 用：true = 节点可拖动（从节点起拖、位移 >4px、÷ 总缩放；需 panZoom 手势通道）；缺省 false
  positions?: Record<string, NodePosition> // S27-F1a 用：按节点 key 的渲染位置覆盖（拖动布局松手后父组件回写）；缺省 = 用节点自身 x/y
  selectedNodeKey?: string // S27-F1a 用：按节点 key 选中（网关等 routeId=null 的节点也能选中）；给出时优先于 selectedRouteId
  selectedEdgeKey?: string // 选中连线 key（高亮该连线及标签）
  focusKey?: string // S27-F1a 用：变化 → 该节点平移进视野（缩放不变）+ is-focused 约 2 秒脉冲
  showAddButton?: boolean // S27-F1a 用：true = 选中节点上的「＋」（仅网关/分发）；文案 zoomLabels.addNode
  contextMenu?: boolean // S27-F1a 用：true = 节点右键 → preventDefault + emit nodeContextmenu；缺省浏览器默认菜单
  connectable?: boolean // true = 路由节点右侧展示拖线锚点，可连线服务/子路由
  showEdgeLabels?: boolean // 是否在连线上渲染文字标签（默认 true；路由拓扑页传 false 保持画布极简）
}>(), {
  selectedRouteId: '',
  chainText: '',
  chainTitle: '',
  pluginsDegraded: false,
  nodeHint: '',
  showLifecycle: false,
  panZoom: false,
  nodeDrag: false,
  selectedNodeKey: '',
  selectedEdgeKey: '',
  showAddButton: false,
  contextMenu: false,
  connectable: false,
  showEdgeLabels: true
})

const emit = defineEmits<{
  (e: 'nodeClick' | 'nodeDblclick' | 'nodeEnter' | 'nodeSpace', n: LaidNode): void
  (e: 'nodeMove', pos: { key: string; x: number; y: number; w?: number; h?: number }): void
  (e: 'nodeAdd', n: LaidNode, anchor: { x: number; y: number }): void
  (e: 'autoLayout'): void
  (e: 'nodeContextmenu', n: LaidNode, pos: { x: number; y: number }): void
  (e: 'edgeConnect', source: LaidNode, target: LaidNode): void
  (e: 'edgeDisconnect', edge: LaidEdge): void
  (e: 'nodeDrop', role: 'DOMAIN' | 'RULE' | 'SERVICE', pos: { x: number; y: number }): void
}>()

const { t } = useI18n()

/** S29-U1：无手动位置（positions 空）= 已是自动排版 → 按钮置灰（页面不发请求的兜底在页面层） */
const autoLayoutIdle = computed(() => {
  const p = props.positions
  return !p || Object.keys(p).length === 0
})

/** S28-U4b：「＋」激活（click / Enter / Space 共用）——上抛节点 + 菜单锚点 =
 *  按钮左下角下方 4px 的视口坐标（父层据此把弹出菜单钉在按钮下，越界翻转归父层菜单组件） */
function onAddActivate(e: MouseEvent | KeyboardEvent, n: LaidNode): void {
  const rect = (e.currentTarget as HTMLElement | null)?.getBoundingClientRect()
  emit('nodeAdd', n, { x: rect?.left ?? 0, y: (rect?.bottom ?? 0) + 4 })
}

/** S26-F3：平移拖动后的那次合成 click 不得触发节点选中（阈值逻辑在指针状态机里） */
function onNodeClick(n: LaidNode): void {
  if (pzClickSuppressed) {
    pzClickSuppressed = false
    return
  }
  emit('nodeClick', n)
}

// ── S27-F1a：选中判定 / 渲染位置 / 「＋」显隐（全部读 props，缺省行为与现状一致）───────
/** S27-F1a：selectedNodeKey 给出时按节点 key 优先（网关 routeId=null 也能选中）；否则维持 routeId 口径 */
function isNodeSelected(n: LaidNode): boolean {
  if (props.selectedNodeKey !== '') return n.key === props.selectedNodeKey
  return n.routeId != null && n.routeId === props.selectedRouteId
}

/** S27-F1a：「＋」只给选中的网关 / 分发节点（后置与固定虚拟节点不显示）。
 *  S27-FV-b（独立评审）：文案（可访问名）必须就位才渲染 —— 无名的纯图标按钮过不了 axe button-name */
function canAddFrom(n: LaidNode): boolean {
  return !!props.zoomLabels?.addNode && (n.kind === 'gateway' || n.kind === 'dispatch') && isNodeSelected(n)
}

/** S27-F1a：渲染位置 = 拖动中的临时位置 ‖ positions 覆盖 ‖ 自动布局 x/y（拖动不依赖父组件回写） */
function renderedPos(n: LaidNode): NodePosition {
  if (dragState.value != null && dragState.value.key === n.key) return dragState.value
  return props.positions?.[n.key] ?? { x: n.x, y: n.y }
}

/** S27-F1a：节点内联几何样式（缺省输出与原模板逐字符一致；支持右下角缩放临时尺寸） */
function nodeStyle(n: LaidNode): Record<string, string> {
  const p = renderedPos(n)
  const r = resizeState.value != null && resizeState.value.key === n.key ? resizeState.value : null
  const w = r ? r.w : n.w
  const h = r ? r.h : n.h
  return { left: `${p.x}px`, top: `${p.y}px`, width: `${w}px`, height: `${h}px` }
}

/** S27-F1a：无障碍微调 —— 选中节点聚焦时 Shift+方向键 ±10px 上抛 nodeMove（父组件持有位置） */
function onNodeKeydown(e: KeyboardEvent, n: LaidNode): void {
  if (!props.nodeDrag || !e.shiftKey || !e.key.startsWith('Arrow')) return
  if (!isNodeSelected(n)) return
  const p = renderedPos(n)
  const dx = e.key === 'ArrowLeft' ? -10 : e.key === 'ArrowRight' ? 10 : 0
  const dy = e.key === 'ArrowUp' ? -10 : e.key === 'ArrowDown' ? 10 : 0
  e.preventDefault()
  const saved = props.positions?.[n.key]
  emit('nodeMove', {
    key: n.key,
    x: p.x + dx,
    y: p.y + dy,
    ...(saved?.w != null ? { w: saved.w } : {}),
    ...(saved?.h != null ? { h: saved.h } : {})
  })
}

/** S27-F1a：右键 —— 仅 contextMenu 开启时拦截浏览器默认菜单并上抛视口坐标 */
function onNodeContextmenu(e: MouseEvent, n: LaidNode): void {
  if (!props.contextMenu) return
  e.preventDefault()
  emit('nodeContextmenu', n, { x: e.clientX, y: e.clientY })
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
    // S26-F3：panzoom 模式的 refitKey = 重新适应（按节点真实包围盒自适应缩放居中）
    pzUserInteracted = false
    void nextTick(() => {
      if (pzMeasure()) {
        pzFitDone = true
        pzFitNow()
      }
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
let pzUserInteracted = false
let pzResizeObserver: ResizeObserver | null = null
let pzClickSuppressed = false
let pzPointerId: number | null = null
let pzStartX = 0
let pzStartY = 0
let pzBaseTx = 0
let pzBaseTy = 0
let pzDragged = false
let pzOnNode = false
// ── S27-F1a：节点拖动（nodeDrag=true 且从节点起拖）──
const dragState = ref<{ key: string; x: number; y: number } | null>(null) // 拖动中临时渲染位置（松手即清，位置归父组件）
const focusedKey = ref<string | null>(null) // focusKey 聚焦脉冲（约 2 秒）
let pzNodeEl: Element | null = null // 起拖命中的节点元素（key 从 data-testid 约定解析，不加新 DOM 属性）
let pzNodeDragKey: string | null = null // 本次手势拖动的节点 key（null = 平移或未拖动）
let pzNodeBase: NodePosition = { x: 0, y: 0 } // 起拖时节点的基准渲染位置（positions 覆盖 ‖ 自动布局）
let focusTimer: ReturnType<typeof setTimeout> | null = null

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

/** 计算节点真实包围盒，用于精确自适应缩放与居中 */
function computeNodesBounds(): { minX: number; minY: number; w: number; h: number } {
  const list = props.nodes
  if (!list || list.length === 0) {
    return { minX: 0, minY: 0, w: Math.max(1, props.canvasW), h: Math.max(1, props.canvasH) }
  }
  let minX = Infinity
  let minY = Infinity
  let maxX = -Infinity
  let maxY = -Infinity
  for (const n of list) {
    const p = renderedPos(n)
    if (p.x < minX) minX = p.x
    if (p.y < minY) minY = p.y
    if (p.x + n.w > maxX) maxX = p.x + n.w
    if (p.y + n.h > maxY) maxY = p.y + n.h
  }
  if (!Number.isFinite(minX) || !Number.isFinite(minY)) {
    return { minX: 0, minY: 0, w: Math.max(1, props.canvasW), h: Math.max(1, props.canvasH) }
  }
  return {
    minX,
    minY,
    w: Math.max(1, maxX - minX),
    h: Math.max(1, maxY - minY)
  }
}

/** 回到「适应」：按节点真实包围盒自适应缩放（留内边距、只缩小不模糊放大），并精确居中 */
function pzFitNow(): void {
  if (pzViewW.value <= 0 || pzViewH.value <= 0) return
  const pad = Math.max(PZ_PAD, 28)
  const box = computeNodesBounds()
  const availW = Math.max(80, pzViewW.value - pad * 2)
  const availH = Math.max(80, pzViewH.value - pad * 2)
  const ratio = Math.max(PZ_MIN, Math.min(1, Math.min(availW / box.w, availH / box.h)))
  pzScale.value = ratio
  pzTx.value = (pzViewW.value - box.w * ratio) / 2 - box.minX * ratio
  pzTy.value = (pzViewH.value - box.h * ratio) / 2 - box.minY * ratio
}

/** 以 (cx,cy)（视口坐标）为缩放中心乘上 factor；缩放后越界自动收回合法范围 */
function pzZoomAt(cx: number, cy: number, factor: number): void {
  if (pzViewW.value <= 0 || pzViewH.value <= 0) return
  pzUserInteracted = true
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

/** 指针落点是否在节点内（S26-F3 手势修正：平移只从空白背景起拖；S27-F1a 节点拖动复用本判定） */
function pzHitNode(target: EventTarget | null): Element | null {
  return target instanceof Element ? target.closest('.topo-node') : null
}

/** S27-F1a：节点元素 → key（解析 data-testid 约定 topo-node-<key>，不给节点加新 DOM 属性） */
function pzNodeKeyOf(el: Element | null): string | null {
  const tid = el?.getAttribute('data-testid')
  return tid != null && tid.startsWith('topo-node-') ? tid.slice('topo-node-'.length) : null
}

function onPzPointerDown(e: PointerEvent): void {
  if (!props.panZoom) return
  if (pzViewW.value <= 0 || pzViewH.value <= 0) pzMeasure()
  if (pzViewW.value <= 0 || pzViewH.value <= 0) return
  if (e.pointerType === 'mouse' && e.button !== 0) return
  pzPointerId = e.pointerId
  pzStartX = e.clientX
  pzStartY = e.clientY
  pzBaseTx = pzTx.value
  pzBaseTy = pzTy.value
  pzDragged = false
  pzClickSuppressed = false
  // 从节点上起拖：nodeDrag 开启 = 预备节点拖动（超阈值即拖节点）；关闭 = 不平移（S26-F3 现状）
  pzNodeEl = pzHitNode(e.target)
  pzOnNode = pzNodeEl != null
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
    // S27-F1a：nodeDrag 开启且从节点起拖 → 进入节点拖动（基准 = positions 覆盖 ‖ 自动布局）
    pzNodeDragKey = props.nodeDrag && pzOnNode ? pzNodeKeyOf(pzNodeEl) : null
    if (pzNodeDragKey != null) {
      const n = props.nodes.find((x) => x.key === pzNodeDragKey)
      pzNodeBase = (n && props.positions?.[n.key]) ?? (n ? { x: n.x, y: n.y } : { x: 0, y: 0 })
    }
    pzPanning.value = pzNodeDragKey == null && !pzOnNode
    if (pzPanning.value) pzUserInteracted = true
    if (!pzOnNode || pzNodeDragKey != null) {
      try {
        viewportEl.value?.setPointerCapture?.(e.pointerId)
      } catch {
        /* jsdom / 指针已释放 —— 平移不依赖捕获，window 监听兜底 */
      }
    }
  }
  if (!pzDragged) return
  // S27-F1a：节点拖动 —— 位移 ÷ 当前总缩放叠加在基准位置上（取整），连线跟随见 edgesRendered
  if (pzNodeDragKey != null) {
    dragState.value = {
      key: pzNodeDragKey,
      x: Math.round(pzNodeBase.x + dx / pzScale.value),
      y: Math.round(pzNodeBase.y + dy / pzScale.value)
    }
    return
  }
  if (pzOnNode) return
  pzTx.value = pzBaseTx + dx
  pzTy.value = pzBaseTy + dy
  pzClampPan()
}

function onPzPointerUp(e: PointerEvent): void {
  if (pzPointerId == null || e.pointerId !== pzPointerId) return
  finalizePzGesture(e.pointerId)
}

/** S27-FV-b（独立评审）：手势收尾——松手 / pointercancel / 窗口失焦三条路共用，
 *  任何中断路径都不残留 is-dragging、window 监听与拖动临时态 */
function finalizePzGesture(pointerId: number | null): void {
  pzPointerId = null
  pzPanning.value = false
  window.removeEventListener('pointermove', onPzPointerMove)
  window.removeEventListener('pointerup', onPzPointerUp)
  window.removeEventListener('pointercancel', onPzPointerUp)
  if (pzDragged) {
    // 超过阈值的拖动（无论起拖点）→ 松手后的那次 click 不触发节点选中
    pzClickSuppressed = true
    // S27-F1a：节点拖动松手 → 上抛最终舞台坐标（取整，保留自定义宽高）；父组件回写 positions 后接管渲染
    if (pzNodeDragKey != null && dragState.value != null) {
      const saved = props.positions?.[dragState.value.key]
      emit('nodeMove', {
        key: dragState.value.key,
        x: dragState.value.x,
        y: dragState.value.y,
        ...(saved?.w != null ? { w: saved.w } : {}),
        ...(saved?.h != null ? { h: saved.h } : {})
      })
    }
    if (pointerId != null && (!pzOnNode || pzNodeDragKey != null)) {
      try {
        viewportEl.value?.releasePointerCapture?.(pointerId)
      } catch {
        /* 同上，静默 */
      }
    }
  }
  dragState.value = null
  pzNodeDragKey = null
  pzNodeEl = null
}

/** S27-FV-b（独立评审）：拖动中窗口失焦（alt-tab 等）可能收不到 pointerup / pointercancel —— 同一收尾兜底 */
function onPzBlur(): void {
  if (pzPointerId != null) finalizePzGesture(null)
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

// ── 节点右下角拖拽缩放（w: 150..640, h: baseH..320；松手通过 nodeMove 持久化）──
const NODE_MIN_W = 150
const NODE_MAX_W = 640
const NODE_MIN_H = 52
const NODE_MAX_H = 320
const resizeState = ref<{ key: string; w: number; h: number } | null>(null)
let resizeOrigin: { key: string; x: number; y: number; startX: number; startY: number; baseW: number; baseH: number } | null = null

function startResize(e: PointerEvent, n: LaidNode): void {
  if (!props.nodeDrag) return
  if (e.pointerType === 'mouse' && e.button !== 0) return
  const p = renderedPos(n)
  resizeOrigin = {
    key: n.key,
    x: p.x,
    y: p.y,
    startX: e.clientX,
    startY: e.clientY,
    baseW: n.w,
    baseH: n.h
  }
  resizeState.value = { key: n.key, w: n.w, h: n.h }
  window.addEventListener('pointermove', onResizeMove)
  window.addEventListener('pointerup', onResizeEnd)
  window.addEventListener('pointercancel', onResizeEnd)
}

function onResizeMove(e: PointerEvent): void {
  if (!resizeOrigin) return
  const scale = props.panZoom ? (pzScale.value || 1) : (fitScale.value || 1)
  const dx = (e.clientX - resizeOrigin.startX) / scale
  const dy = (e.clientY - resizeOrigin.startY) / scale
  const w = Math.max(NODE_MIN_W, Math.min(NODE_MAX_W, Math.round(resizeOrigin.baseW + dx)))
  const h = Math.max(NODE_MIN_H, Math.min(NODE_MAX_H, Math.round(resizeOrigin.baseH + dy)))
  resizeState.value = { key: resizeOrigin.key, w, h }
}

function onResizeEnd(): void {
  window.removeEventListener('pointermove', onResizeMove)
  window.removeEventListener('pointerup', onResizeEnd)
  window.removeEventListener('pointercancel', onResizeEnd)
  const origin = resizeOrigin
  const cur = resizeState.value
  resizeOrigin = null
  resizeState.value = null
  if (!origin || !cur) return
  if (cur.w !== origin.baseW || cur.h !== origin.baseH) {
    emit('nodeMove', { key: origin.key, x: origin.x, y: origin.y, w: cur.w, h: cur.h })
  }
}

// ── S27-F1a：拖动 / 缩放中连线实时跟随 ──────────────────────────────────
const edgesRendered = computed<LaidEdge[]>(() => {
  const d = dragState.value
  const r = resizeState.value
  if (!d && !r) return props.edges
  const activeKey = d ? d.key : r!.key
  const moved = props.nodes.find((n) => n.key === activeKey)
  if (!moved) return props.edges
  const tempBox = d
    ? { x: d.x, y: d.y, w: moved.w, h: moved.h }
    : { x: moved.x, y: moved.y, w: r!.w, h: r!.h }
  const involved = (e: LaidEdge) => e.from === moved.eid || e.to === moved.eid
  const obstacles: LabelBox[] = props.nodes.map((n) => (n.key === moved.key ? tempBox : { x: n.x, y: n.y, w: n.w, h: n.h }))
  const occupied = props.edges.filter((e) => !involved(e) && e.lw > 0).map(edgeLabelBox)
  return props.edges.map((e) => {
    if (!involved(e)) return e
    const other = props.nodes.find((n) => n.eid === (e.from === moved.eid ? e.to : e.from))
    if (!other) return e
    const s = e.from === moved.eid ? tempBox : { x: other.x, y: other.y, w: other.w, h: other.h }
    const t = e.from === moved.eid ? { x: other.x, y: other.y, w: other.w, h: other.h } : tempBox
    const next = buildEdgeGeom({ key: e.key, from: e.from, to: e.to, s, t, fullLabel: e.fullLabel, obstacles, occupied })
    return {
      ...next,
      conditionId: e.conditionId,
      conditionType: e.conditionType,
      operator: e.operator,
      conditionKey: e.conditionKey,
      conditionValue: e.conditionValue,
      priority: e.priority,
      editable: e.editable
    }
  })
})

// ── 拖线连接：从路由节点右侧锚点拖向服务/子路由松开即触发 edgeConnect ────────
interface ConnectDragState {
  source: LaidNode
  sx: number
  sy: number
  tx: number
  ty: number
  hoverTargetKey: string | null
}
const connectState = ref<ConnectDragState | null>(null)

const connectPreviewD = computed(() => {
  const c = connectState.value
  if (!c) return ''
  const dx = Math.max(40, Math.abs(c.tx - c.sx) / 2)
  return `M ${c.sx} ${c.sy} C ${c.sx + dx} ${c.sy}, ${c.tx - dx} ${c.ty}, ${c.tx} ${c.ty}`
})

function clientToStage(clientX: number, clientY: number): { x: number; y: number } {
  const rect = viewportEl.value?.getBoundingClientRect()
  if (!rect) return { x: 0, y: 0 }
  if (props.panZoom) {
    const s = pzScale.value || 1
    return { x: (clientX - rect.left - pzTx.value) / s, y: (clientY - rect.top - pzTy.value) / s }
  }
  const s = fitScale.value || 1
  return { x: (clientX - rect.left) / s, y: (clientY - rect.top) / s }
}

function findConnectTarget(stageX: number, stageY: number, sourceEid: string): LaidNode | null {
  for (const n of props.nodes) {
    if (n.routeId == null || n.eid === sourceEid) continue
    const p = renderedPos(n)
    if (stageX >= p.x - 8 && stageX <= p.x + n.w + 8 && stageY >= p.y - 8 && stageY <= p.y + n.h + 8) {
      return n
    }
  }
  return null
}

function startConnect(e: PointerEvent, source: LaidNode): void {
  if (!props.connectable) return
  const p = renderedPos(source)
  const sx = p.x + source.w
  const sy = p.y + source.h / 2
  connectState.value = { source, sx, sy, tx: sx, ty: sy, hoverTargetKey: null }
  window.addEventListener('pointermove', onConnectMove)
  window.addEventListener('pointerup', onConnectEnd)
  window.addEventListener('pointercancel', onConnectEnd)
}

function onConnectMove(e: PointerEvent): void {
  const c = connectState.value
  if (!c) return
  const pt = clientToStage(e.clientX, e.clientY)
  const target = findConnectTarget(pt.x, pt.y, c.source.eid)
  connectState.value = {
    ...c,
    tx: target ? renderedPos(target).x : pt.x,
    ty: target ? renderedPos(target).y + target.h / 2 : pt.y,
    hoverTargetKey: target?.key ?? null
  }
}

function onConnectEnd(e: PointerEvent): void {
  window.removeEventListener('pointermove', onConnectMove)
  window.removeEventListener('pointerup', onConnectEnd)
  window.removeEventListener('pointercancel', onConnectEnd)
  const c = connectState.value
  connectState.value = null
  if (!c) return
  const pt = clientToStage(e.clientX, e.clientY)
  const target = findConnectTarget(pt.x, pt.y, c.source.eid)
  if (target) {
    emit('edgeConnect', c.source, target)
  }
}

// ── 工具栏节点拖入画布创建（HTML5 DnD → 舞台坐标）────────────────────────
const paletteDropActive = ref(false)

function readDroppedRole(e: DragEvent): 'DOMAIN' | 'RULE' | 'SERVICE' | null {
  const dt = e.dataTransfer
  if (!dt) return null
  const raw = dt.getData('application/x-gw4j-node-role') || dt.getData('text/plain')
  if (raw === 'DOMAIN' || raw === 'RULE' || raw === 'SERVICE') return raw
  // dragover 阶段部分浏览器屏蔽 getData，仅凭 types 判断是否允许放置
  if (dt.types.includes('application/x-gw4j-node-role')) return 'DOMAIN'
  return null
}

function onCanvasDragOver(e: DragEvent): void {
  if (!props.connectable) return
  if (!readDroppedRole(e)) return
  e.preventDefault()
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'copy'
  paletteDropActive.value = true
}

function onCanvasDragLeave(e: DragEvent): void {
  if (e.currentTarget === e.target) paletteDropActive.value = false
}

function onCanvasDrop(e: DragEvent): void {
  paletteDropActive.value = false
  if (!props.connectable) return
  const dt = e.dataTransfer
  const raw = dt?.getData('application/x-gw4j-node-role') || dt?.getData('text/plain')
  if (raw !== 'DOMAIN' && raw !== 'RULE' && raw !== 'SERVICE') return
  e.preventDefault()
  const pt = clientToStage(e.clientX, e.clientY)
  emit('nodeDrop', raw, { x: Math.max(0, Math.round(pt.x)), y: Math.max(0, Math.round(pt.y)) })
}

// ── S27-F1a：聚焦（focusKey 变化 → 平移进视野 + is-focused 约 2 秒脉冲）────────────
// 缩放不变；已在视野内（留 24px 内边距）不动；panzoom 未量到容器时只加脉冲类。
const FOCUS_PAD = 24

watch(() => props.focusKey, (k) => {
  if (!k) return
  const n = props.nodes.find((x) => x.key === k)
  if (!n) return
  if (props.panZoom && pzViewW.value > 0 && pzViewH.value > 0) {
    const p = renderedPos(n)
    const s = pzScale.value
    const nx = p.x * s + pzTx.value
    const ny = p.y * s + pzTy.value
    const nr = nx + n.w * s
    const nb = ny + n.h * s
    let dtx = 0
    let dty = 0
    if (nx < FOCUS_PAD) dtx = FOCUS_PAD - nx
    else if (nr > pzViewW.value - FOCUS_PAD) dtx = pzViewW.value - FOCUS_PAD - nr
    if (ny < FOCUS_PAD) dty = FOCUS_PAD - ny
    else if (nb > pzViewH.value - FOCUS_PAD) dty = pzViewH.value - FOCUS_PAD - nb
    if (dtx !== 0 || dty !== 0) {
      pzTx.value += dtx
      pzTy.value += dty
      pzClampPan()
    }
  }
  focusedKey.value = k
  if (focusTimer != null) clearTimeout(focusTimer)
  focusTimer = setTimeout(() => {
    focusedKey.value = null
    focusTimer = null
  }, 2000)
})

onMounted(() => {
  window.addEventListener('resize', onPzResize)
  window.addEventListener('blur', onPzBlur) // S27-FV-b：失焦收尾兜底
  // v-if 等数据到达后才挂载组件时，props.nodes watch 不会触发；挂载后主动量一次并适应视口
  if (props.panZoom && props.nodes.some((n) => n.routeId != null)) {
    void nextTick(() => {
      if (!pzMeasure()) return
      pzFitDone = true
      pzFitNow()
    })
  }
  if (props.panZoom && typeof ResizeObserver !== 'undefined' && topoScrollEl.value) {
    pzResizeObserver = new ResizeObserver(() => {
      if (!pzMeasure()) return
      if (!pzUserInteracted && props.nodes.some((n) => n.routeId != null)) {
        pzFitDone = true
        pzFitNow()
      } else {
        pzClampPan()
      }
    })
    pzResizeObserver.observe(topoScrollEl.value)
  }
})

onBeforeUnmount(() => {
  if (pzResizeObserver) {
    pzResizeObserver.disconnect()
    pzResizeObserver = null
  }
  window.removeEventListener('resize', onPzResize)
  window.removeEventListener('blur', onPzBlur)
  pzPointerId = null
  pzPanning.value = false
  if (focusTimer != null) {
    clearTimeout(focusTimer) // S27-F1a：聚焦脉冲计时器随组件回收
    focusTimer = null
  }
  dragState.value = null
  pzNodeDragKey = null
  pzNodeEl = null
  window.removeEventListener('pointermove', onPzPointerMove)
  window.removeEventListener('pointerup', onPzPointerUp)
  window.removeEventListener('pointercancel', onPzPointerUp)
  window.removeEventListener('pointermove', onConnectMove)
  window.removeEventListener('pointerup', onConnectEnd)
  window.removeEventListener('pointercancel', onConnectEnd)
  window.removeEventListener('pointermove', onResizeMove)
  window.removeEventListener('pointerup', onResizeEnd)
  window.removeEventListener('pointercancel', onResizeEnd)
  resizeState.value = null
  resizeOrigin = null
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

  &.is-drop-active {
    outline: 2px dashed var(--app-primary);
    outline-offset: -4px;
    background: color-mix(in srgb, var(--app-primary) 4%, transparent);
  }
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
  position: absolute; top: 0; left: 0; pointer-events: none;
}
.topo-edge path {
  fill: none;
  stroke: color-mix(in srgb, var(--app-border-strong) 55%, transparent);
  stroke-width: 1.6;
  transition: stroke 0.15s ease, stroke-width 0.15s ease;
}
.topo-edge.is-editable {
  .topo-edge-hit {
    fill: none;
    stroke: transparent;
    stroke-width: 16;
    pointer-events: stroke;
    cursor: pointer;
  }
  .topo-edge-del {
    opacity: 0;
    pointer-events: none;
    cursor: pointer;
    transition: opacity 0.14s ease;
  }
  .topo-edge-del-bg {
    fill: var(--app-bg-card);
    stroke: var(--app-border-strong);
    stroke-width: 1.4;
    transition: fill 0.14s ease, stroke 0.14s ease;
  }
  .topo-edge-del-x {
    fill: none;
    stroke: var(--app-text-secondary);
    stroke-width: 1.8;
    stroke-linecap: round;
    transition: stroke 0.14s ease;
  }
  &:hover {
    path:first-child {
      stroke: var(--app-primary);
      stroke-width: 2.2;
    }
    .topo-edge-del {
      opacity: 1;
      pointer-events: auto;
    }
  }
  .topo-edge-del:hover {
    .topo-edge-del-bg {
      fill: var(--app-color-danger);
      stroke: var(--app-color-danger);
    }
    .topo-edge-del-x {
      stroke: #fff;
    }
  }
}
.topo-connect-preview {
  fill: none;
  stroke: var(--app-primary);
  stroke-width: 2;
  stroke-dasharray: 5 4;
  pointer-events: none;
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
/* S28-U2 R2：标签顶层 svg（节点之后渲染 → 永不被节点盖住）不接指针事件已在模板 inline
   style 声明；overlap 标签的底板 = 卡片底色 + 细边框的小底板（保证压节点时仍可读）。
   S28-P 层级表（stage 内）：无 z-index 节点 < is-dragging 2 < 标签层 3（模板 inline）<
   .pz-ui 工具条 5 —— 标签恒在节点（含拖动中）之上、工具条仍可点；改值须同步 inline
   style 与 fv28.topology.test.ts 的 FV-P 钉。 */
.topo-edge-label-plate {
  fill: var(--app-bg-card);
  stroke: color-mix(in srgb, var(--app-border-strong) 40%, transparent);
}
.is-editable-label {
  pointer-events: auto;
  cursor: pointer;

  &:hover .topo-edge-label,
  &.is-selected-label .topo-edge-label {
    fill: var(--app-primary);
    font-weight: 600;
  }
  &:hover .topo-edge-label-plate,
  &.is-selected-label .topo-edge-label-plate {
    stroke: var(--app-primary);
  }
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
    border-color: color-mix(in srgb, var(--ov-violet) 48%, transparent);
    background: color-mix(in srgb, var(--ov-violet) 10%, var(--app-bg-card));

    .tn-type {
      color: color-mix(in srgb, var(--ov-violet) 72%, var(--app-text));
      background: color-mix(in srgb, var(--ov-violet) 16%, transparent);
    }
  }
  &.is-role-domain {
    border-color: color-mix(in srgb, var(--app-primary) 48%, transparent);
    background: color-mix(in srgb, var(--app-primary) 9%, var(--app-bg-card));

    .tn-type {
      color: var(--app-accent-text-on-tint);
      background: color-mix(in srgb, var(--app-primary) 15%, transparent);
    }
  }
  &.is-backend {
    border-color: color-mix(in srgb, var(--app-color-success) 45%, transparent);
    background: color-mix(in srgb, var(--app-color-success) 9%, var(--app-bg-card));

    .tn-type {
      color: var(--app-color-success-text);
      background: color-mix(in srgb, var(--app-color-success) 15%, transparent);
    }
  }
  &.is-gateway {
    border-color: color-mix(in srgb, var(--app-color-warning) 50%, transparent);
    background: color-mix(in srgb, var(--app-color-warning) 10%, var(--app-bg-card));
  }
  &.is-connect-target {
    border-color: var(--app-primary);
    box-shadow: 0 0 0 2px var(--app-primary), 0 0 0 6px color-mix(in srgb, var(--app-primary) 22%, transparent);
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
  /* S27-F1a：节点拖动中 —— 抬升阴影 + grabbing 光标 + 禁选中（选中圈随行不被覆盖） */
  &.is-dragging {
    cursor: grabbing;
    user-select: none;
    -webkit-user-select: none;
    z-index: 2;
    box-shadow: 0 0 0 2px var(--app-primary), 0 0 0 6px color-mix(in srgb, var(--app-primary) 18%, transparent), var(--app-shadow-lg);
  }
  /* S27-F1a：聚焦脉冲 —— focusKey 平移进视野后的 2 秒提示（动画结束回到既有阴影） */
  &.is-focused {
    animation: topo-focus-pulse 2s ease-out;
  }
  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 2px;
  }
}
@keyframes topo-focus-pulse {
  0% {
    box-shadow: 0 0 0 6px color-mix(in srgb, var(--app-primary) 32%, transparent);
  }
  100% {
    box-shadow: 0 0 0 6px color-mix(in srgb, var(--app-primary) 0%, transparent);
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
/* S27-F1a：遮蔽预警标记 —— 节点左上角小圆点（草稿角标在右上互不相碰），红 certain / 琥珀 possible，明细在 title */
.tn-shadow {
  position: absolute;
  top: -5px;
  left: 10px;
  width: 10px;
  height: 10px;
  border-radius: 50%;
  cursor: help;

  &.is-certain {
    background: var(--app-color-danger);
  }
  &.is-possible {
    background: var(--app-color-warning);
  }
}
/* S27-F1a：选中节点上的「＋」—— 右上角小圆钮（节点内绝对定位不占布局），点击不冒泡不选中 */
.tn-add {
  position: absolute;
  top: 3px;
  right: 3px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 20px;
  height: 20px;
  padding: 0;
  color: var(--app-primary);
  cursor: pointer;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-full);
  box-shadow: var(--app-shadow-sm);

  &:hover {
    background: var(--app-bg-muted);
  }
  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 1px;
  }
}
.tn-port-out {
  position: absolute;
  right: -6px;
  top: 50%;
  transform: translateY(-50%);
  width: 11px;
  height: 11px;
  border-radius: 50%;
  background: var(--app-bg-card);
  border: 2px solid var(--ov-violet);
  cursor: crosshair;
  z-index: 2;
  transition: transform 0.12s ease, background-color 0.12s ease, border-color 0.12s ease;

  &:hover {
    transform: translateY(-50%) scale(1.25);
    background: var(--app-primary);
    border-color: var(--app-primary);
  }
}
.tn-resize {
  position: absolute;
  right: 2px;
  bottom: 2px;
  width: 12px;
  height: 12px;
  cursor: nwse-resize;
  opacity: 0;
  transition: opacity 0.14s ease;
  z-index: 2;

  &::after {
    content: '';
    position: absolute;
    right: 2px;
    bottom: 2px;
    width: 7px;
    height: 7px;
    border-right: 1.5px solid var(--app-text-tertiary);
    border-bottom: 1.5px solid var(--app-text-tertiary);
    border-bottom-right-radius: 2px;
  }

  .topo-node:hover &,
  .topo-node.is-selected & {
    opacity: 0.7;
  }

  &:hover {
    opacity: 1 !important;

    &::after {
      border-color: var(--app-primary);
    }
  }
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
.tn-host {
  display: flex;
  align-items: center;
  gap: 4px;
  margin-top: 2px;
  font-size: 11px;
  color: var(--app-primary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  min-width: 0;

  .tn-host-text {
    min-width: 0;
    overflow: hidden;
    text-overflow: ellipsis;
    white-space: nowrap;
  }
}
.tn-remark {
  margin-top: 2px;
  font-size: 11px;
  line-height: 1.4;
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  min-width: 0;
}
.tn-sub {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-top: 4px;
  min-width: 0;
}
.tn-meta {
  flex: 1 1 auto;
  min-width: 0;
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.tn-badge {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 0 5px;
  font-size: 10px;
  font-weight: 500;
  font-variant-numeric: tabular-nums;
  border-radius: var(--app-radius-full);
  white-space: nowrap;

  &.is-plugin {
    color: var(--app-primary);
    background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  }
  &.is-filter {
    color: var(--app-info);
    background: color-mix(in srgb, var(--app-info) 12%, transparent);
  }
  &.is-predicate {
    color: var(--ov-violet);
    background: color-mix(in srgb, var(--ov-violet) 12%, transparent);
  }
  &.is-bypass {
    color: var(--app-color-success);
    background: color-mix(in srgb, var(--app-color-success) 14%, transparent);
  }
  &.is-diag-error {
    color: var(--app-color-danger);
    background: color-mix(in srgb, var(--app-color-danger) 14%, transparent);
  }
  &.is-diag-warn {
    color: var(--app-color-warning);
    background: color-mix(in srgb, var(--app-color-warning) 16%, transparent);
  }
}
.tn-badge-btn {
  border: none;
  cursor: pointer;
  font-family: inherit;
  line-height: 1.4;
  transition: filter 0.12s ease;

  &:hover {
    filter: brightness(0.92);
  }
  &:focus-visible {
    outline: 2px solid var(--app-focus-ring);
    outline-offset: 1px;
  }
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

  .tn-sub {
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
  /* S29-U1：加了带文字的「自动排版」钮后仍恒单行（flex 本就 nowrap，这里显式钉死 + 文字不折行） */
  white-space: nowrap;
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
.tn-port-out {
  position: absolute;
  right: -6px;
  top: 50%;
  transform: translateY(-50%);
  width: 11px;
  height: 11px;
  border-radius: 50%;
  background: var(--app-bg-card);
  border: 2px solid var(--ov-violet);
  cursor: crosshair;
  z-index: 2;
  transition: transform 0.12s ease, background-color 0.12s ease, border-color 0.12s ease;

  &:hover {
    transform: translateY(-50%) scale(1.25);
    background: var(--app-primary);
    border-color: var(--app-primary);
  }
}
.pz-level {
  min-width: 42px;
  font-size: 11px;
  text-align: center;
  color: var(--app-text-secondary);
  font-variant-numeric: tabular-nums;
}
/* S29-U1：「自动排版」图标 + 文字钮（宽度随文案；缩放钮仍定宽 26，本钮排在它们左侧） */
.pz-auto {
  width: auto;
  gap: 4px;
  padding: 0 8px;
  white-space: nowrap;
}
.pz-auto-text {
  font-size: 11px;
  color: inherit;
  white-space: nowrap;
}
</style>
