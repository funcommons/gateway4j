<template>
  <div class="rt-toolbar" data-testid="rt-toolbar">
    <div class="rt-toolbar-row">
      <!-- S27-X1: the config sync chip moved out of this toolbar to the map card header
           (SyncStatusChip.vue) so this row stays on one line in every sync state. -->
      <!-- Left: who serves this URL (predict-only; native select/input kept jsdom-drivable, list-page precedent) -->
      <span class="rt-who-title">{{ t('v2.routeToolbar.whoTitle') }}</span>
      <select v-model="whoMethod" class="rt-who-select" data-testid="rt-who-method" :aria-label="t('v2.routeToolbar.whoMethod')">
        <option v-for="m in WHO_METHODS" :key="m" :value="m">{{ m }}</option>
      </select>
      <input
        v-model="whoPath"
        class="rt-who-input"
        data-testid="rt-who-input"
        :placeholder="t('v2.routeToolbar.whoPlaceholder')"
        :aria-label="t('v2.routeToolbar.whoPlaceholder')"
        @keydown.enter="runWho"
      />
      <input
        v-model="whoHost"
        class="rt-who-host"
        data-testid="rt-who-host"
        :placeholder="t('v2.routeToolbar.whoHostPlaceholder')"
        :aria-label="t('v2.routeToolbar.whoHostPlaceholder')"
        @keydown.enter="runWho"
      />
      <!-- Empty path keeps the button disabled: no silent no-op clicks -->
      <FcButton variant="secondary" size="sm" data-testid="rt-who-go" :disabled="whoRunning || !whoPath.trim()" @click="runWho">
        {{ t('v2.routeToolbar.whoGo') }}
      </FcButton>
      <span v-if="whoError" class="rt-who-error" data-testid="rt-who-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="13" />
        <span>{{ t('v2.routeToolbar.whoError') }}</span>
        <FcButton variant="text" size="sm" data-testid="rt-who-retry" @click="runWho">
          {{ t('v2.routeToolbar.syncRetry') }}
        </FcButton>
      </span>

      <!-- Right: create entries as one non-breaking group pushed right (margin-left:auto);
           when the row cannot fit it the whole group wraps together and stays right-aligned
           (S27-W1 fix M1 — previously the last button wrapped alone to a left-aligned line) -->
      <!-- Right: draggable node palette (drag onto canvas to place & create, or click to create) -->
      <span v-if="canEdit" class="rt-toolbar-palette" data-testid="rt-palette">
        <span
          class="rt-palette-chip is-domain"
          draggable="true"
          data-testid="rt-create"
          :title="t('v2.routeToolbar.createDomain')"
          @dragstart="onPaletteDragStart($event, 'DOMAIN')"
          @click="emit('create')"
        >
          <FcIcon name="ri-global-line" :size="13" />
          <span>{{ t('v2.overview.nodeDomain') }}</span>
        </span>
        <span
          class="rt-palette-chip is-rule"
          draggable="true"
          data-testid="rt-create-rule"
          :title="t('v2.routeToolbar.createRule')"
          @dragstart="onPaletteDragStart($event, 'RULE')"
          @click="emit('createRule')"
        >
          <FcIcon name="ri-git-branch-line" :size="13" />
          <span>{{ t('v2.overview.nodeRule') }}</span>
        </span>
        <span
          class="rt-palette-chip is-service"
          draggable="true"
          data-testid="rt-create-service"
          :title="t('v2.routeToolbar.createService')"
          @dragstart="onPaletteDragStart($event, 'SERVICE')"
          @click="emit('createService')"
        >
          <FcIcon name="ri-server-line" :size="13" />
          <span>{{ t('v2.overview.nodeBackend') }}</span>
        </span>
      </span>
    </div>

    <!-- Result bar: winner name / via dispatch / no target / none + debug console deep link -->
    <div v-if="result" class="rt-who-result" data-testid="rt-who-result" role="status">
      <template v-if="result.matched">
        <span class="rt-who-req">{{ whoReqLine }}</span>
        <b class="rt-who-name" data-testid="rt-who-name">{{ result.primary }}</b>
        <span v-if="result.viaName" class="rt-who-via" data-testid="rt-who-via">{{ t('v2.routeToolbar.whoViaDispatch', { name: result.viaName }) }}</span>
        <span v-else-if="result.noTarget" class="rt-who-via" data-testid="rt-who-no-target">{{ t('v2.routeToolbar.whoDispatchNoTarget') }}</span>
      </template>
      <span v-else class="rt-who-none" data-testid="rt-who-none">{{ t('v2.routeToolbar.whoNone') }}</span>
    </div>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'V2RouteTopologyToolbar' })
/**
 * S27-F3a：路由拓扑页工具条（自包含单行组件，放地图卡片上方；接线由后续票做）。
 * S27-X1（用户裁决「工具条任何状态下单行」）：配置同步 chip 挪出本组件 → 地图卡卡头
 * SyncStatusChip（三态/testid 不变；页内唯一同步轮询实例随迁，本组件不再起轮询、
 * 不再 expose restartSync——页面发布类动作成功后改经卡头 chip 的 expose 重启）。
 * 左 = 「谁会接这个 URL」只预测（routeSimulate 动态 import，List.vue S13-U8-E 同款）：成功 emit
 *     whoResolved 供页面高亮赢家节点并移入视野；失败显式错误条 + 重试（失败 ≠ 空态）；输入
 *     变化清结果并补发 routeId=null 事件让页面摘除节点高亮（陈旧答案比没有答案更误导）。
 * 右 = 新建路由 / 新建分发路由入口（canEdit=false 不渲染；导航归页面）。本组件不做筛选、
 *     不做批量、无指标 / 健康数据（S27 批既定约束）。
 * props: { canEdit: boolean }（= canEdit('route')）
 * emits: create / createDispatch（无参）/ whoResolved({ routeId, viaDispatch, noTarget })——
 *     预测成功必发；预测失败与结果被输入变化废弃时发 routeId=null（页面摘高亮）。
 * expose: 无（S27-X1 起 restartSync 归 SyncStatusChip）
 * testid: rt-toolbar / rt-who-method / rt-who-input / rt-who-go / rt-who-error / rt-who-retry /
 *     rt-who-result / rt-who-name / rt-who-via / rt-who-no-target / rt-who-none / rt-who-debug /
 *     rt-create / rt-create-dispatch
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon } from '@/components'

function onPaletteDragStart(e: DragEvent, role: 'DOMAIN' | 'RULE' | 'SERVICE') {
  if (!e.dataTransfer) return
  e.dataTransfer.effectAllowed = 'copy'
  e.dataTransfer.setData('application/x-gw4j-node-role', role)
  e.dataTransfer.setData('text/plain', role)
}
// routeSimulate 运行时走动态 import（见 runWho——List.vue S13-U8-E 同款）；形状归纳在 whoSimulate
import { WHO_METHODS, summarizeWho, type WhoOutcome, type WhoResolvedPayload } from './whoSimulate'

export interface ToolbarSimulatePayload {
  path: string
  method: string
  host: string
  query: Record<string, string>
}

interface Props {
  /** 是否可编辑（接线票传 canEdit('route')；false 时两个新建入口都不渲染） */
  canEdit: boolean
  /** 委托父页面发起单次 routeSimulate（避免父子双发重复请求） */
  delegateSimulate?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  delegateSimulate: false
})

const emit = defineEmits<{
  create: []
  createDispatch: []
  createRule: []
  createService: []
  whoResolved: [payload: WhoResolvedPayload]
  simulate: [payload: ToolbarSimulatePayload]
}>()

const { t } = useI18n()

// ── 左：「谁会接这个 URL」（只预测，不发真实流量）──
const whoMethod = ref<string>('GET')
const whoPath = ref('')
const whoHost = ref('')
const whoRunning = ref(false)
const whoError = ref(false)
const result = ref<WhoOutcome | null>(null)

function parseSimulateTarget(rawPath: string, rawHost: string): { path: string; host: string; query: Record<string, string> } {
  const trimmed = rawPath.trim()
  let host = rawHost.trim()
  let path = trimmed
  const query: Record<string, string> = {}
  if (/^https?:\/\//i.test(trimmed)) {
    try {
      const parsed = new URL(trimmed)
      if (!host) host = parsed.host
      path = parsed.pathname || '/'
      parsed.searchParams.forEach((v, k) => {
        query[k] = v
      })
    } catch {
      /* keep raw */
    }
  }
  return { path, host, query }
}

/** 请求行「{method} {path} →」（箭头字形在 script 侧产出，模板不落裸文本——List.vue 先例） */
const whoReqLine = computed(() => (result.value?.matched ? `${result.value.method} ${result.value.path} →` : ''))

/** whoResolved 载荷（viaDispatch = DISPATCH 赢家且解析到目标） */
function payloadOf(out: WhoOutcome): WhoResolvedPayload {
  return { routeId: out.routeId, viaDispatch: out.viaName != null, noTarget: out.noTarget }
}

// 输入变化即清结果与错误（有上一轮结果时补发 routeId=null 让页面摘高亮；无结果时打字不发噪音事件）
watch([whoPath, whoHost, whoMethod], () => {
  const had = result.value !== null || whoError.value
  result.value = null
  whoError.value = false
  if (had) emit('whoResolved', { routeId: null, viaDispatch: false, noTarget: false })
})

async function runWho() {
  if (whoRunning.value) return
  const rawPath = whoPath.value.trim()
  if (!rawPath) return
  const { path, host, query } = parseSimulateTarget(rawPath, whoHost.value)
  if (props.delegateSimulate) {
    whoError.value = false
    result.value = null
    emit('simulate', { path, method: whoMethod.value, host, query })
    return
  }
  whoRunning.value = true
  whoError.value = false
  result.value = null
  try {
    // 动态 import（List.vue 同款：测试零 mock 负担；只读接口，失败显式可重试）
    const { routeSimulate } = await import('@/api/debug')
    const headers: Record<string, string> = host ? { Host: host } : {}
    const res = await routeSimulate({ path, method: whoMethod.value, headers, query })
    // 非对象载荷按失败处理，绝不伪装成「没有路由会接住」——未命中只来自后端权威的 matched=false
    if (!res || typeof res !== 'object') throw new Error('simulate empty payload')
    const outcome = summarizeWho(path, whoMethod.value, res)
    result.value = outcome
    emit('whoResolved', payloadOf(outcome))
  } catch {
    result.value = null
    whoError.value = true
    emit('whoResolved', { routeId: null, viaDispatch: false, noTarget: false })
  } finally {
    whoRunning.value = false
  }
}
</script>

<style scoped lang="scss">
/* S27-F3a toolbar: one row that wraps on narrow viewports; token only.
   S27-W1 fix M1: tighter gap + a shrinkable who-input let the row stay on one line at
   1440x900 (~758px available); below that the create group wraps as a whole. */
.rt-toolbar-row {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 5px;
  margin-bottom: 12px;
}

/* S27-W1 fix M1: create entries stick to the right and never split — the whole group
   wraps as a unit and margin-left:auto keeps it right-aligned on its own line */
.rt-toolbar-create {
  display: inline-flex;
  align-items: center;
  flex: none;
  gap: 6px;
  margin-left: auto;
}

/* Who serves this URL: native select + mono input */
.rt-who-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-secondary);
}

.rt-who-select,
.rt-who-input,
.rt-who-host {
  height: 28px;
  padding: 0 10px;
  font-size: 12px;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-sm);
}

.rt-who-select { padding: 0 6px; }

.rt-who-host {
  flex: 0 1 156px;
  width: 156px;
  min-width: 100px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;

  &:focus { border-color: var(--app-primary); outline: none; }
}

.rt-who-input {
  /* S27-W1 fix M1: flex line breaking uses the flex BASE size (shrink never anticipates a
     wrap), so the basis itself must leave room for the create group. S27-X1: the sync chip
     (and its delayed-state retry button) no longer share this row — it lives in the map
     card header — so every sync state keeps the same single-line geometry; grow lets the
     input take the leftover, min-width keeps it usable on narrow viewports. */
  flex: 1 1 90px;
  min-width: 90px;
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;

  &:focus { border-color: var(--app-primary); outline: none; }
}

.rt-who-error {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
}

/* Result bar below the toolbar row */
.rt-who-result {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 6px 12px;
  margin-top: 8px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
  background: color-mix(in srgb, var(--app-primary) 8%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 25%, transparent);
}

.rt-who-req {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  color: var(--app-text-secondary);
}

.rt-who-name,
.rt-who-none { color: var(--app-text); }

.rt-who-via { color: var(--app-text-tertiary); }

.rt-toolbar-palette {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
.rt-palette-chip {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  padding: 5px 12px;
  font-size: 12px;
  font-weight: 600;
  border-radius: var(--app-radius-lg);
  border: 1px solid transparent;
  cursor: grab;
  user-select: none;
  transition: transform 0.12s ease, box-shadow 0.12s ease;

  &:active {
    cursor: grabbing;
  }
  &:hover {
    transform: translateY(-1px);
    box-shadow: var(--app-shadow-sm);
  }
  &.is-domain {
    color: var(--app-accent-text-on-tint);
    background: color-mix(in srgb, var(--app-primary) 10%, var(--app-bg-card));
    border-color: color-mix(in srgb, var(--app-primary) 45%, transparent);
  }
  &.is-rule {
    color: color-mix(in srgb, var(--app-secondary) 75%, var(--app-text));
    background: color-mix(in srgb, var(--app-secondary) 11%, var(--app-bg-card));
    border-color: color-mix(in srgb, var(--app-secondary) 45%, transparent);
  }
  &.is-service {
    color: var(--app-color-success-text);
    background: color-mix(in srgb, var(--app-color-success) 10%, var(--app-bg-card));
    border-color: color-mix(in srgb, var(--app-color-success) 45%, transparent);
  }
}

.rt-who-debug {
  color: var(--app-accent-text-on-tint);
  text-decoration: none;

  &:hover { text-decoration: underline; }
}
</style>
