<script setup lang="ts">
defineOptions({ name: 'V2RoutePluginPanel' })
/**
 * S25-F2b：拓扑总览侧栏「路由插件面板」（自包含：自己取数、自己发写请求）。
 * 用户诉求「拓扑总览也要可以管理路由级插件」，交互裁决 = 原地侧栏（不离开地图）。
 *
 * 职责：对一条路由呈现两段链视图并管理【路由段】——共享段只读（契约 §16.7 目标模型 8：
 * 路由视图只看只改路由段；本组件对共享段零写操作，绝不引用 placeGlobal /
 * updateGlobalPlacement / removeGlobalPlacement / sortGlobalChain）。
 * 链页（Chain.vue）路由段语义随迁一字不改：
 * - 路由段顺序 = 绑定 sort_order 升序、停用不沉尾；共享段顺序 = ENABLED 按 sort 升序在前、
 *   DISABLED 置灰排尾（状态分桶）。
 * - 添加 = useDefinitionRow.ensureDefinitionRow → bindPlugin(routeId, { plugin_id: 行主键,
 *   binding_config: '{}' })；判态同链页路由泳道（已绑置灰 / 共享段定义未绑 =「绑定即覆盖」）。
 * - 启用（单向无停用）= enablePlugin(定义行主键)——新建定义行一律 DISABLED，唯一入口。
 * - 解绑 = confirm(danger) → unbindPlugin；位置配置 = PlacementConfigDialog +
 *   updateBinding 后重拉回读生效配置（绑定被并发移出 → 弹窗关闭）。
 * - 上下移 = sortRoutePlugins(routeId, 全量 binding_ids)；失败重拉回滚。
 * - 每次写成功：重拉本面板数据 + emit changed（父页面据此重拉拓扑，节点插件 chips 随之刷新）；
 *   写失败：错误条（e.message）。
 * - 取数：listRoutes()（首拉缓存，供路由切换下拉与头部路由名）+ listGlobalChain() +
 *   listBindings(routeId) + listPlugins({page:1,pageSize:200}) + listBuiltinTypes()；
 *   loadEpoch 丢弃过期响应（快速切换路由不被旧响应覆盖）。
 * - 权限：canEdit('plugin') false → 不渲染任何操作钮与添加入口，只读展示（深链钮保留，
 *   只读导航同链页市场「管理」先例）。
 *
 * ── props / emits ──
 * props: { routeId: string; testidPrefix?: string（缺省 'rpp'） }
 * emits: update:routeId(id)（侧栏内切换路由）/ close（rpp-close / 面板内 Esc）/
 *        changed（任一写成功）/ openChain(routeId)（「在插件链页打开」）
 *
 * ── testid 全表（弹窗内 testid 由共用弹窗组件按前缀派生）──
 * rpp-panel / rpp-close / rpp-error / rpp-retry / rpp-action-error / rpp-route-name /
 * rpp-route-select / rpp-open-chain / rpp-shared / rpp-shared-row-{binding_id} /
 * rpp-stage-{binding_id} / rpp-overridden-{plugin_id} / rpp-route-segment / rpp-route-empty /
 * rpp-card-{binding_id}（data-state='enabled'|'disabled'）/ rpp-enable-{binding_id} /
 * rpp-up-{binding_id} / rpp-down-{binding_id} / rpp-placecfg-{binding_id} /
 * rpp-unbind-{binding_id} / rpp-add / rpp-forward
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import { FcButton, FcIcon, FcSelect, FcSkeleton, FcTag } from '@/components'
import {
  listGlobalChain, listPlugins, listBuiltinTypes, enablePlugin,
  type PluginItem, type BuiltinTypeMeta, type SharedChainItem
} from '@/api/plugins'
import { listRoutes, listBindings, bindPlugin, unbindPlugin, updateBinding, sortRoutePlugins, type RouteNode, type BindingRow } from '@/api/routes'
import PluginPickerDialog, { type PickerPluginItem } from '@/views-v2/plugins/components/PluginPickerDialog.vue'
import PlacementConfigDialog from '@/views-v2/plugins/components/PlacementConfigDialog.vue'
import { useDefinitionRow } from '@/views-v2/plugins/composables/useDefinitionRow'

interface Props {
  /** 管理对象路由（v-model:routeId，侧栏内可切换） */
  routeId: string
  /** testid 前缀（缺省 'rpp'） */
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), { testidPrefix: 'rpp' })

const emit = defineEmits<{
  'update:routeId': [string]
  close: []
  changed: []
  openChain: [string]
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()
const canWrite = computed(() => canEdit('plugin'))

// ── 数据态 ───────────────────────────────────────────────────────────────
const loading = ref(false)
/** 首次加载成功才渲染正文（其后写操作重拉不再闪骨架） */
const loadedOnce = ref(false)
const failed = ref(false)
const actionError = ref('')

/** 路由清单（首拉缓存：下拉选项 + 头部路由名） */
const routes = ref<RouteNode[]>([])
const routesLoaded = ref(false)
/** 共享段位置行（listGlobalChain 的 chain，含 DISABLED，sort 升序） */
const sharedChain = ref<SharedChainItem[]>([])
/** 全量定义行（绑定卡停用态 join / 选择器判态 / ensureDefinitionRow 共用一份） */
const rows = ref<PluginItem[]>([])
/** 本路由绑定行（路由段，sort_order 即权威序） */
const bindings = ref<BindingRow[]>([])
const builtinTypes = ref<BuiltinTypeMeta[]>([])

let loadEpoch = 0

/**
 * 面板取数（mount / routeId 变化 / 写成功后重拉共用）：五源并发；listRoutes 首拉后缓存
 * 不再重发。核心三源（routes / global-chain / bindings）任一失败 → rpp-error + rpp-retry
 * （不白屏）；plugins / builtin-types 失败软降级为空（链页 loadBuiltinTypes 同款口径，
 * 停用态与选择器目录缺口不拖垮面板）；loadEpoch 丢弃过期响应。
 */
async function loadPanel() {
  const my = ++loadEpoch
  loading.value = true
  try {
    const [routesRes, chainRes, pageRes, bindingsRes, typesRes] = await Promise.all([
      routesLoaded.value ? Promise.resolve(null) : listRoutes(),
      listGlobalChain(),
      listPlugins({ page: 1, pageSize: 200 }).catch(() => null),
      listBindings(props.routeId),
      listBuiltinTypes().catch(() => null)
    ])
    if (my !== loadEpoch) return
    if (routesRes) {
      routes.value = routesRes ?? []
      routesLoaded.value = true
    }
    sharedChain.value = chainRes?.chain ?? []
    if (pageRes) rows.value = pageRes?.records ?? []
    bindings.value = ((bindingsRes ?? []) as BindingRow[])
    if (typesRes) builtinTypes.value = typesRes
    failed.value = false
    loadedOnce.value = true
  } catch {
    if (my !== loadEpoch) return
    failed.value = true
  } finally {
    if (my === loadEpoch) loading.value = false
  }
}

watch(() => props.routeId, () => { void loadPanel() }, { immediate: true })

/** 定义行重拉（静默：失败保留上次结果，不造数；ensureDefinitionRow 兜底共用） */
async function reloadRows() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    rows.value = page?.records ?? []
  } catch {
    // 定义行状态未知：保留上次结果
  }
}

const { defByPluginId, ensureDefinitionRow } = useDefinitionRow(rows, reloadRows)

// ── 头部：路由名 + 切换下拉（展平规则 = Chain.routeOptions：父在前子紧随、「父 › 子」）──
interface PanelRouteOption extends RouteNode {
  /** 子路由的链名（「父 › 子」，多层逐级拼接）；顶层 undefined */
  chainLabel?: string
  depth: number
}

const routeOptions = computed<PanelRouteOption[]>(() => {
  const out: PanelRouteOption[] = []
  const walk = (nodes: RouteNode[], ancestors: string[], depth: number) => {
    for (const n of nodes) {
      const label = n.route_name ?? ''
      out.push({ ...n, depth, chainLabel: ancestors.length ? [...ancestors, label].join(' › ') : undefined })
      walk(n.children ?? [], [...ancestors, label], depth + 1)
    }
  }
  walk(routes.value, [], 0)
  return out
})

const currentRoute = computed(() => routeOptions.value.find((r) => r.id === props.routeId) ?? null)
const currentRouteName = computed(() => currentRoute.value?.route_name || props.routeId)

// S25-F2-FV：切换下拉换 FcSelect（v2 设计体系一致件，暗色 / 弹层主题随全局令牌；
// testid 挂外包 span——FcSelect 把 attrs 透传进 el-select 内部，外挂才稳定，链页 FcSwitch 先例）
const routeSelectOptions = computed(() =>
  routeOptions.value.map((r) => ({ value: r.id, label: r.chainLabel ?? r.route_name ?? r.id }))
)

function onRouteSwitch(id: unknown) {
  const v = String(id ?? '')
  if (v && v !== props.routeId) emit('update:routeId', v)
}

// ── 共享段（只读）：状态分桶（ENABLED 按 sort 升序在前、DISABLED 置灰排尾）─────────
const orderedShared = computed(() => {
  const rank = (i: SharedChainItem) => (Number.isFinite(Number(i.sort_order)) ? Number(i.sort_order) : 0)
  const enabled = sharedChain.value.filter((i) => i.plugin_status !== 'DISABLED').sort((a, b) => rank(a) - rank(b))
  const disabled = sharedChain.value.filter((i) => i.plugin_status === 'DISABLED').sort((a, b) => rank(a) - rank(b))
  return [...enabled, ...disabled]
})

/** 本路由绑定的定义行主键集合（覆盖判定 = 同名定义在路由段有位置） */
const boundDefIds = computed(() => new Set(bindings.value.map((b) => b.plugin_id)))
const isOverridden = (item: SharedChainItem) => boundDefIds.value.has(item.plugin_id)

/** 卡名兜底（S23-U4 随迁：悬空绑定/位置行 plugin_name 空串 → 「已删除插件 (#行主键)」） */
function placementName(name: string | undefined, rowId: string): string {
  const n = (name ?? '').trim()
  return n === '' ? t('v2.chain.deletedPlugin', { id: rowId }) : n
}

/** 共享段行阶段徽章：位置行内联 stages（自定义 → [] 不渲染；缺口不造数） */
function sharedStage(item: SharedChainItem): string | null {
  return stagesText(item.stages)
}

// ── 路由段（可改）：binding sort_order 升序、停用不沉尾（与共享段分桶刻意相反）────
interface RouteCard {
  bindingId: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  /** 启用参数 = 底层 gw_plugin 定义行主键（与 binding_id 刻意错位，传错即红） */
  targetId: string
  bindingConfig: string
  effectiveConfig?: string
  /** 阶段徽章查目录用的类型键（底层定义行 plugin_id；行被删 → null 不渲染） */
  stagePluginId: string | null
}

const rowById = computed(() => new Map(rows.value.map((r) => [r.id, r])))

const routeCards = computed<RouteCard[]>(() =>
  [...bindings.value]
    .sort((a, b) => (Number.isFinite(Number(a.sort_order)) ? Number(a.sort_order) : 0) - (Number.isFinite(Number(b.sort_order)) ? Number(b.sort_order) : 0))
    .map((b) => ({
      bindingId: b.binding_id,
      name: placementName(b.plugin_name, b.plugin_id),
      status: rowById.value.get(b.plugin_id)?.status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
      targetId: b.plugin_id,
      bindingConfig: b.binding_config ?? '{}',
      effectiveConfig: b.effective_config,
      stagePluginId: rowById.value.get(b.plugin_id)?.plugin_id ?? null
    }))
)

/** 阶段徽章文案：["PRE"] 前置 / ["POST"] 后置 / ["PRE","POST"] 前后；其余形态不渲染 */
function stagesText(stages: unknown): string | null {
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}

/** 路由卡阶段徽章：按底层定义行类型键查目录（listBindings 不下发 stages） */
function cardStage(card: RouteCard): string | null {
  return stagesText(builtinTypes.value.find((b) => b.plugin_id === card.stagePluginId)?.stages)
}

// ── 写操作（每次成功：重拉面板 + emit changed；失败：错误条 e.message）────────
async function enableCard(card: RouteCard) {
  if (!canWrite.value) return
  actionError.value = ''
  try {
    await enablePlugin(card.targetId)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

async function unbindCard(card: RouteCard) {
  if (!canWrite.value) return
  const ok = await confirm({ title: t('v2.chain.unbindConfirm'), variant: 'danger' })
  if (!ok) return
  actionError.value = ''
  try {
    await unbindPlugin(props.routeId, card.bindingId)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

/** 上下移：与显示序相邻项互换 → sortRoutePlugins 全量提交；失败重拉回滚（链页 saveBindingSort 同款） */
async function moveCard(index: number, delta: number) {
  if (!canWrite.value) return
  const ids = routeCards.value.map((c) => c.bindingId)
  const target = index + delta
  if (target < 0 || target >= ids.length) return
  const next = [...ids]
  ;[next[index], next[target]] = [next[target], next[index]]
  actionError.value = ''
  try {
    await sortRoutePlugins(props.routeId, next)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await loadPanel()
    actionError.value = msg
  }
}

// ── 添加选择器（判态 = 链页路由泳道：已绑置灰 / 共享段定义未绑 = 绑定即覆盖）────────
const pickerOpen = ref(false)
const pickerBusy = ref(false)

const sharedIds = computed(() => new Set(sharedChain.value.map((i) => i.plugin_id)))

const pickerItems = computed<PickerPluginItem[]>(() =>
  builtinTypes.value.map((item) => ({
    plugin_id: item.plugin_id,
    plugin_name: item.plugin_name,
    description: item.description,
    state: pickerState(item)
  }))
)

function pickerState(item: BuiltinTypeMeta): 'none' | 'added' | 'override' {
  const row = defByPluginId(item.plugin_id)
  if (row) {
    if (bindings.value.some((b) => b.plugin_id === row.id)) return 'added'
    if (sharedIds.value.has(row.id)) return 'override'
  }
  return 'none'
}

function openPicker() {
  if (!canWrite.value) return
  actionError.value = ''
  pickerOpen.value = true
}

async function onPick(pluginId: string) {
  if (!canWrite.value || pickerBusy.value) return
  const item = builtinTypes.value.find((b) => b.plugin_id === pluginId)
  if (!item) return
  pickerBusy.value = true
  actionError.value = ''
  try {
    const rowId = await ensureDefinitionRow(item)
    await bindPlugin(props.routeId, { plugin_id: rowId, binding_config: '{}' })
    pickerOpen.value = false
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    pickerBusy.value = false
  }
}

// ── 位置配置弹窗（PlacementConfigDialog 编排归本组件；链页 savePlaceCfg 路由分支随迁）──
const placeCfgOpen = ref(false)
const placeCfgCard = ref<RouteCard | null>(null)
const placeCfgSaving = ref(false)
const placeCfgSaveError = ref('')
const placeCfgBindingText = ref('')
const placeCfgEffectiveText = ref('')

function openPlaceCfg(card: RouteCard) {
  if (!canWrite.value) return
  placeCfgCard.value = card
  placeCfgBindingText.value = card.bindingConfig ?? ''
  placeCfgEffectiveText.value = card.effectiveConfig ?? ''
  placeCfgSaveError.value = ''
  placeCfgOpen.value = true
}

function closePlaceCfg() {
  placeCfgOpen.value = false
  placeCfgCard.value = null
  placeCfgSaveError.value = ''
}

/** 绑定行单拉（位置配置保存回读 / 面板主取数共用；listBindings 不发 stages） */
async function pullBindings() {
  bindings.value = ((await listBindings(props.routeId)) ?? []) as BindingRow[]
}

/**
 * 保存（组件 emit save(value)）：updateBinding(routeId, binding_id, { binding_config }) →
 * 重拉绑定并按 binding_id 回读：生效配置刷新、文本换成落库值、弹窗保持打开；绑定已被并发
 * 移出 → 弹窗关闭。两种成功形态都 emit changed；失败 → saveError + 弹窗保持、不重拉。
 */
async function savePlaceCfg(value: string) {
  const card = placeCfgCard.value
  if (!canWrite.value || !card || placeCfgSaving.value) return
  placeCfgSaving.value = true
  placeCfgSaveError.value = ''
  try {
    await updateBinding(props.routeId, card.bindingId, { binding_config: value })
    await pullBindings()
    loadedOnce.value = true
    failed.value = false
    emit('changed')
    const fresh = bindings.value.find((b) => b.binding_id === card.bindingId)
    if (!fresh) {
      closePlaceCfg()
      return
    }
    placeCfgEffectiveText.value = fresh.effective_config ?? ''
    placeCfgBindingText.value = fresh.binding_config ?? '{}'
  } catch (e: any) {
    placeCfgSaveError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    placeCfgSaving.value = false
  }
}
</script>

<template>
  <!-- S25-F2b route plugin panel (topology sidebar card; placement-model route segment) -->
  <div class="rpp" data-testid="rpp-panel" role="complementary" :aria-label="t('v2.routePanel.title')" @keydown.esc="emit('close')">
    <div class="rpp-head">
      <b class="rpp-title">{{ t('v2.routePanel.title') }}</b>
      <span class="rpp-route-name" data-testid="rpp-route-name" :title="currentRouteName">{{ currentRouteName }}</span>
      <button type="button" class="rpp-close" data-testid="rpp-close" :aria-label="t('v2.routePanel.close')" :title="t('v2.routePanel.close')" @click="emit('close')">
        <FcIcon name="ri-close-line" :size="14" />
      </button>
    </div>

    <!-- route switcher (FcSelect, same flattening as the chain page picker) + chain-page deep
         link. testid lives on the wrapper span: FcSelect forwards attrs into el-select internals
         (FcSwitch precedent on the chain page) -->
    <div class="rpp-tools">
      <span class="rpp-tools-label">{{ t('v2.routePanel.switchRoute') }}</span>
      <span class="rpp-select-box" data-testid="rpp-route-select">
        <FcSelect
          :model-value="routeId"
          :options="routeSelectOptions"
          size="small"
          :aria-label="t('v2.routePanel.switchRoute')"
          @update:model-value="onRouteSwitch"
        />
      </span>
      <FcButton variant="secondary" size="sm" data-testid="rpp-open-chain" @click="emit('openChain', routeId)">
        <FcIcon name="ri-external-link-line" :size="13" />
        <span>{{ t('v2.routePanel.openChain') }}</span>
      </FcButton>
    </div>

    <!-- load failure: in-panel error bar + retry (never a blank panel) -->
    <div v-if="failed" class="hint-banner is-error" data-testid="rpp-error" role="alert">
      <FcIcon name="ri-error-warning-line" :size="14" />
      <span>{{ t('v2.routePanel.loadFailed') }}</span>
      <FcButton variant="secondary" size="sm" data-testid="rpp-retry" @click="loadPanel">
        <FcIcon name="ri-refresh-line" :size="13" />
        <span>{{ t('v2.chain.retry') }}</span>
      </FcButton>
    </div>

    <FcSkeleton v-if="loading && !loadedOnce" variant="text" :rows="6" />

    <div v-if="loadedOnce" class="rpp-body">
      <!-- write-failure bar (message passthrough) -->
      <div v-if="actionError" class="hint-banner is-error" data-testid="rpp-action-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ actionError }}</span>
      </div>

      <!-- shared segment: strictly read-only (zero write ops; overridden rows flagged) -->
      <section class="rpp-seg is-shared" data-testid="rpp-shared">
        <header class="rpp-seg-h">
          <FcIcon name="ri-lock-line" :size="12" />
          <b>{{ t('v2.routePanel.sharedTitle') }}</b>
          <span class="rpp-seg-n">{{ t('v2.chain.countPrefix') }}{{ orderedShared.length }}</span>
        </header>
        <p class="rpp-seg-note" role="note">{{ t('v2.routePanel.sharedNote') }}</p>
        <div
          v-for="item in orderedShared"
          :key="item.binding_id"
          class="rpp-row"
          :class="{ 'is-overridden': isOverridden(item), 'is-disabled': item.plugin_status === 'DISABLED' }"
          :data-testid="`rpp-shared-row-${item.binding_id}`"
        >
          <b class="rpp-row-name" :title="placementName(item.plugin_name, item.plugin_id)">{{ placementName(item.plugin_name, item.plugin_id) }}</b>
          <FcTag v-if="sharedStage(item)" color="gray" size="sm" :data-testid="`rpp-stage-${item.binding_id}`">{{ sharedStage(item) }}</FcTag>
          <FcTag v-if="item.plugin_status === 'DISABLED'" color="warning" size="sm">{{ t('v2.chain.disabledLabel') }}</FcTag>
          <FcTag v-if="isOverridden(item)" color="warning" size="sm" :data-testid="`rpp-overridden-${item.plugin_id}`">{{ t('v2.chain.overriddenTag') }}</FcTag>
        </div>
      </section>

      <!-- route segment: editable cards + add entry (permission-gated) -->
      <section class="rpp-seg" data-testid="rpp-route-segment">
        <header class="rpp-seg-h">
          <b>{{ t('v2.routePanel.routeTitle') }}</b>
          <span class="rpp-seg-n">{{ t('v2.chain.countPrefix') }}{{ routeCards.length }}</span>
        </header>
        <p v-if="routeCards.length === 0" class="rpp-empty" data-testid="rpp-route-empty" role="status">{{ t('v2.routePanel.routeEmpty') }}</p>
        <article
          v-for="(card, i) in routeCards"
          :key="card.bindingId"
          class="rpp-card"
          :class="{ 'is-disabled': card.status === 'DISABLED' }"
          :data-state="card.status === 'DISABLED' ? 'disabled' : 'enabled'"
          :data-testid="`rpp-card-${card.bindingId}`"
        >
          <div class="rpp-card-top">
            <b class="rpp-card-name" :title="card.name">{{ card.name }}</b>
          </div>
          <!-- S25-F2c badge row: stage/disabled tags left, move up/down pinned right -->
          <div class="rpp-card-meta">
            <FcTag v-if="cardStage(card)" color="gray" size="sm" :data-testid="`rpp-stage-${card.bindingId}`">{{ cardStage(card) }}</FcTag>
            <FcTag v-if="card.status === 'DISABLED'" color="warning" size="sm">{{ t('v2.chain.disabledLabel') }}</FcTag>
            <template v-if="canWrite">
              <FcButton
                variant="secondary"
                size="sm"
                :disabled="i === 0"
                :data-testid="`rpp-up-${card.bindingId}`"
                :aria-label="t('v2.routePanel.moveUp')"
                @click="moveCard(i, -1)"
              ><FcIcon name="ri-arrow-up-line" :size="13" /></FcButton>
              <FcButton
                variant="secondary"
                size="sm"
                :disabled="i === routeCards.length - 1"
                :data-testid="`rpp-down-${card.bindingId}`"
                :aria-label="t('v2.routePanel.moveDown')"
                @click="moveCard(i, 1)"
              ><FcIcon name="ri-arrow-down-line" :size="13" /></FcButton>
            </template>
          </div>
          <!-- S25-F2c actions row: fixed own line, left-aligned; order = placecfg -> enable -> unbind -->
          <div v-if="canWrite" class="rpp-card-actions">
            <FcButton variant="secondary" size="sm" :data-testid="`rpp-placecfg-${card.bindingId}`" @click="openPlaceCfg(card)">{{ t('v2.chain.placeCfg') }}</FcButton>
            <FcButton
              v-if="card.status === 'DISABLED'"
              variant="secondary"
              size="sm"
              :data-testid="`rpp-enable-${card.bindingId}`"
              @click="enableCard(card)"
            >{{ t('common.enable') }}</FcButton>
            <FcButton variant="secondary" size="sm" :data-testid="`rpp-unbind-${card.bindingId}`" @click="unbindCard(card)">{{ t('v2.chain.unbind') }}</FcButton>
          </div>
        </article>
        <button v-if="canWrite" type="button" class="rpp-add" data-testid="rpp-add" @click="openPicker">
          <FcIcon name="ri-add-line" :size="13" />
          <span>{{ t('v2.routePanel.add') }}</span>
        </button>
      </section>

      <!-- static forward tail (chain end, same as the chain page's forward lane) -->
      <div class="rpp-forward" data-testid="rpp-forward">
        <FcIcon name="ri-arrow-right-line" :size="13" />
        <span>{{ t('v2.chain.laneForward') }}</span>
      </div>
    </div>

    <!-- placement config dialog (testidPrefix 'rpp'); orchestration lives in this component -->
    <PlacementConfigDialog
      v-model:open="placeCfgOpen"
      :name="placeCfgCard?.name ?? ''"
      :binding-config="placeCfgBindingText"
      :effective-config="placeCfgEffectiveText"
      :saving="placeCfgSaving"
      :save-error="placeCfgSaveError"
      testid-prefix="rpp"
      @save="savePlaceCfg"
    />

    <!-- lane-add picker (testidPrefix 'rpp'); state computed here like the chain route lane -->
    <PluginPickerDialog
      v-model:open="pickerOpen"
      :title="t('v2.routePanel.add')"
      :items="pickerItems"
      :busy="pickerBusy"
      testid-prefix="rpp"
      @add="onPick"
    />
  </div>
</template>

<style scoped lang="scss">
/* —— S25-F2b：拓扑侧栏卡片内的两段链视图（336px 宽；样式全走既有 token；
      紧凑排版沿 Overview.vue 样式块先例）—— */
.rpp {
  /* 卡片外观自包含（放 .ov-side 顶位即与待处理 / 事件 / 上游三卡同框同款） */
  display: flex; flex-direction: column; gap: 10px; min-width: 0;
  padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.rpp :deep(:focus-visible) { outline: 2px solid var(--app-focus-ring); outline-offset: 2px; }

.rpp-head { display: flex; align-items: center; gap: 8px; }
.rpp-title { flex: none; font-size: 13px; color: var(--app-text); }
.rpp-route-name {
  flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-size: 12px; font-weight: 600; color: var(--app-primary);
}
.rpp-close {
  flex: none; display: inline-flex; align-items: center; justify-content: center;
  width: 24px; height: 24px; padding: 0;
  color: var(--app-text-secondary); background: transparent; border: none;
  border-radius: var(--app-radius-md); cursor: pointer;
  &:hover { background: var(--app-bg-muted); color: var(--app-text); }
}

/* 切换路由 + 深链工具行 */
.rpp-tools { display: flex; flex-direction: column; gap: 6px; }
.rpp-tools-label { font-size: 11px; color: var(--app-text-tertiary); }
/* S25-F2-FV：FcSelect 外壳（组件本身 width:100%，外壳只承接 testid 挂点） */
.rpp-select-box { display: block; min-width: 0; }

/* 提示条（加载失败 / 操作失败，同 v2 页配方） */
.hint-banner {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px; margin-bottom: 0;
  font-size: 12px; border-radius: var(--app-radius-md);
  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

.rpp-body { display: flex; flex-direction: column; gap: 10px; }
.rpp-seg { display: flex; flex-direction: column; gap: 6px; }
.rpp-seg-h {
  display: flex; align-items: center; gap: 6px;
  b { font-size: 12px; color: var(--app-text); }
}
.rpp-seg.is-shared .rpp-seg-h {
  color: var(--app-text-secondary);
  b { color: var(--app-text-secondary); }
}
.rpp-seg-n {
  padding: 1px 7px; font-size: 10.5px; color: var(--app-text-secondary);
  background: var(--app-bg-muted); border-radius: var(--app-radius-full);
  font-variant-numeric: tabular-nums;
}
.rpp-seg-note {
  margin: 0; padding: 6px 8px; font-size: 11px; line-height: 1.5;
  color: var(--app-text-tertiary); background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}

/* 共享段只读行：被覆盖位置降饱和底色 */
.rpp-row {
  display: flex; align-items: center; flex-wrap: wrap; gap: 6px; row-gap: 4px;
  padding: 7px 9px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  &.is-overridden { background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card)); }
  &.is-disabled {
    border-style: dashed;
    .rpp-row-name { color: var(--app-text-secondary); }
  }
}
.rpp-row-name {
  flex: 1; min-width: 4em; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-size: 12px; font-weight: 600; color: var(--app-text);
}

.rpp-empty {
  margin: 0; padding: 12px; font-size: 12px;
  color: var(--app-text-tertiary); text-align: center;
  background: var(--app-bg-muted); border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
}

.rpp-card {
  padding: 8px 9px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  &.is-disabled {
    background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
    border-style: dashed;
    .rpp-card-name { color: var(--app-text-secondary); }
  }
}
.rpp-card-top { display: flex; align-items: center; gap: 6px; }
.rpp-card-name {
  flex: 1; min-width: 4em; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-size: 12px; font-weight: 600; color: var(--app-text);
}
/* S25-F2c：每卡固定三行——①名称 ②徽章行（徽章靠左，首个按钮吃 auto 把 ↑↓ 钉到
   行右缘）③操作行（独立一行靠左：位置配置 →(启用)→ 解绑），不再自然折行无规律 */
.rpp-card-meta {
  display: flex; align-items: center; flex-wrap: wrap; gap: 6px; row-gap: 4px; margin-top: 6px;
  > button:first-of-type { margin-left: auto; }
}
.rpp-card-actions {
  display: flex; align-items: center; flex-wrap: wrap; gap: 6px; row-gap: 4px; margin-top: 6px;
}

.rpp-add {
  display: flex; align-items: center; justify-content: center; gap: 5px;
  padding: 8px; width: 100%; font-size: 11.5px;
  color: var(--app-text-tertiary); background: transparent; text-align: center; cursor: pointer;
  border: 1px dashed var(--app-border-strong); border-radius: var(--app-radius-md);
  &:hover {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}

/* 段尾转发收束（链终点静态行，同链页转发泳道口径） */
.rpp-forward {
  display: flex; align-items: center; justify-content: center; gap: 6px;
  padding: 6px; font-size: 11.5px; color: var(--app-text-tertiary);
  background: color-mix(in srgb, var(--app-color-warning) 5%, var(--app-bg-card));
  border: 1px dashed var(--app-border); border-radius: var(--app-radius-md);
}
</style>
