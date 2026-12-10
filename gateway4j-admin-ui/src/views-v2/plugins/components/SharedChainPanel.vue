<script setup lang="ts">
defineOptions({ name: 'V2SharedChainPanel' })
/**
 * S26-F4a：路由拓扑右侧固定面板的「插件链（共享段）」配置面板（自包含：自己取数、自己发写
 * 请求）。用户诉求「插件链 也是右面板配置」——路由拓扑页地图上不再有共享段节点（S26-F3），
 * 共享段的管理语义整段搬进右侧面板（接线由后续票做）。
 *
 * 职责：只管共享段（route_id IS NULL 的位置行）——本组件对路由段零写操作，绝不 import /
 * 调用 bindPlugin / unbindPlugin / updateBinding / sortRoutePlugins（哨兵测试钉死）。
 * 链页（Chain.vue）共享段泳道语义随迁一字不改：
 * - 顺序 = ENABLED 按 sort_order 升序在前、DISABLED 置灰排尾（状态分桶）；↑↓ 提交全量
 *   binding_ids（sortGlobalChain，新序 = 显示序互换），失败重拉回滚。
 * - 定义总开关 = enablePlugin / disablePlugin(定义行主键)（停用 confirm(danger)、启用直发），
 *   对该定义的所有位置生效；开关 testid = 定义行主键，与卡片 binding_id 刻意错位，传错即红。
 * - 位置配置 = PlacementConfigDialog → updateGlobalPlacement(binding_id, { binding_config })
 *   → 重拉并按 binding_id 回读生效配置（位置被并发移出 → 弹窗关闭）；失败弹窗保持、不重拉。
 * - 移出共享段 = confirm(danger)（链页同款文案）→ removeGlobalPlacement(binding_id)——只删
 *   位置行、定义保留；失败重拉回滚。
 * - 添加 = PluginPickerDialog（共享段判态只有两种：该定义已在共享段 = added 置灰无钮，其余
 *   none）→ useDefinitionRow.ensureDefinitionRow（无定义先 createPlugin 恰五键）→
 *   placeGlobal(定义行主键) → 重拉。
 * - 每次写成功：重拉本面板 + emit changed（父页面据此重拉拓扑与路由清单）；写失败：错误条
 *   （e.message）。
 * - 取数：listGlobalChain() + listPlugins({page:1,pageSize:200}) + listBuiltinTypes()；
 *   共享段失败 → scp-error + scp-retry（共享段状态未知即整面板错误条，同链页口径，失败清空
 *   不造数）；定义行 / 目录失败软降级为空（链页同款口径，不拖垮面板）；loadEpoch 丢弃过期
 *   响应（快速重拉不被旧响应覆盖）。
 * - 权限：canEdit('plugin') false → 只读（无开关 / ↑↓ / 位置配置 / 移出 / 添加）；
 *   「在插件链页打开」只读导航保留（链页市场「管理」先例）。
 *
 * ── props / emits ──
 * props: { testidPrefix?: string（缺省 'scp'） }
 * emits: changed（任一写成功）/ openChain（去链页，无参——跳转归父页面）
 *
 * ── testid 全表（前缀缺省 scp；弹窗内 testid 由共用弹窗组件按前缀派生）──
 * scp-panel / scp-error / scp-retry / scp-action-error / scp-open-chain
 * scp-card-{binding_id}（data-state='enabled'|'disabled'）/ scp-stage-{binding_id} /
 * scp-switch-{定义行主键} / scp-up-{binding_id} / scp-down-{binding_id} /
 * scp-placecfg-{binding_id} / scp-remove-{binding_id} / scp-add / scp-forward
 */
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import { FcButton, FcIcon, FcSkeleton, FcSwitch, FcTag } from '@/components'
import {
  listGlobalChain, listPlugins, listBuiltinTypes, enablePlugin, disablePlugin,
  sortGlobalChain, placeGlobal, updateGlobalPlacement, removeGlobalPlacement,
  type PluginItem, type BuiltinTypeMeta, type SharedChainItem
} from '@/api/plugins'
import PlacementConfigDialog from '@/views-v2/plugins/components/PlacementConfigDialog.vue'
import PluginPickerDialog, { type PickerPluginItem } from '@/views-v2/plugins/components/PluginPickerDialog.vue'
import { useDefinitionRow } from '@/views-v2/plugins/composables/useDefinitionRow'

interface Props {
  /** testid 前缀（缺省 'scp'） */
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), { testidPrefix: 'scp' })

const emit = defineEmits<{
  changed: []
  openChain: []
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()
const canWrite = computed(() => canEdit('plugin'))

/** tid：testidPrefix → 完整 testid（缺省 scp；接线票不需要换前缀，预留自检口） */
const pfx = computed(() => props.testidPrefix || 'scp')

// ── 数据态 ───────────────────────────────────────────────────────────────
const loading = ref(false)
/** 首次加载成功才渲染正文（其后写操作重拉不再闪骨架） */
const loadedOnce = ref(false)
const failed = ref(false)
const actionError = ref('')

/** 共享段位置行（listGlobalChain 的 chain，含 DISABLED，sort 升序） */
const sharedChain = ref<SharedChainItem[]>([])
/** 全量定义行（选择器判态 / ensureDefinitionRow 共用一份） */
const rows = ref<PluginItem[]>([])
const builtinTypes = ref<BuiltinTypeMeta[]>([])

let loadEpoch = 0

/**
 * 面板取数（mount / 写成功后重拉 / scp-retry 共用）：三源并发；listGlobalChain 失败 →
 * scp-error + scp-retry（共享段状态未知即整面板错误条，失败清空不造数，同链页 reload）；
 * plugins / builtin-types 失败软降级为空（链页 loadBuiltinTypes 同款口径，不拖垮面板）；
 * loadEpoch 丢弃过期响应。
 */
async function loadPanel() {
  const my = ++loadEpoch
  loading.value = true
  try {
    const [chainRes, pageRes, typesRes] = await Promise.all([
      listGlobalChain(),
      listPlugins({ page: 1, pageSize: 200 }).catch(() => null),
      listBuiltinTypes().catch(() => null)
    ])
    if (my !== loadEpoch) return
    sharedChain.value = chainRes?.chain ?? []
    if (pageRes) rows.value = pageRes?.records ?? []
    if (typesRes) builtinTypes.value = typesRes
    failed.value = false
    loadedOnce.value = true
  } catch {
    if (my !== loadEpoch) return
    failed.value = true
    sharedChain.value = []
  } finally {
    if (my === loadEpoch) loading.value = false
  }
}

onMounted(() => { void loadPanel() })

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

// ── 卡片视图模型：状态分桶（ENABLED 按 sort 升序在前、DISABLED 置灰排尾，链页 orderLane 随迁）──
interface ChainCard {
  bindingId: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  /** 启停参数 = 底层 gw_plugin 定义行主键（与 binding_id 刻意错位，传错即红） */
  targetId: string
  /** 位置覆盖配置（binding_config，'{}' = 全用定义配置） */
  bindingConfig: string
  /** 生效配置（后端 effective_config；旧后端缺失 → undefined，弹窗不造数） */
  effectiveConfig?: string
  /** 阶段徽章（位置行内联 stages；自定义 → [] 不渲染，缺口不造数） */
  stage: string | null
}

/** 卡名兜底（S23-U4 随迁：悬空位置行 plugin_name 空串 → 「已删除插件 (#行主键)」，绝不渲染空白卡） */
function placementName(name: string | undefined, rowId: string): string {
  const n = (name ?? '').trim()
  return n === '' ? t('v2.chain.deletedPlugin', { id: rowId }) : n
}

/** stages → 徽章文案（链页 stageBadge 随迁：PRE 前置 / POST 后置 / 双向前后；其余形态不渲染） */
function stagesText(stages: unknown): string | null {
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}

const cards = computed<ChainCard[]>(() => {
  const rank = (i: SharedChainItem) => (Number.isFinite(Number(i.sort_order)) ? Number(i.sort_order) : 0)
  const enabled = sharedChain.value.filter((i) => i.plugin_status !== 'DISABLED').sort((a, b) => rank(a) - rank(b))
  const disabled = sharedChain.value.filter((i) => i.plugin_status === 'DISABLED').sort((a, b) => rank(a) - rank(b))
  return [...enabled, ...disabled].map((item) => ({
    bindingId: item.binding_id,
    name: placementName(item.plugin_name, item.plugin_id),
    status: item.plugin_status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
    targetId: item.plugin_id,
    bindingConfig: item.binding_config ?? '{}',
    effectiveConfig: item.effective_config,
    stage: stagesText(item.stages)
  }))
})

// ── 写操作（每次成功：重拉面板 + emit changed；失败：错误条 e.message）────────
/**
 * 定义总开关（链页 toggleCard 随迁）：开关改的是 gw_plugin 定义行，对该定义的所有位置生效；
 * 停用需 confirm(danger)，启用直接。参数 = card.targetId（定义行主键）。
 */
async function toggleCard(card: ChainCard) {
  if (!canWrite.value) return
  const isDisabled = card.status === 'DISABLED'
  if (!isDisabled) {
    const ok = await confirm({ title: t('common.confirmDisablePlugin'), variant: 'danger' })
    if (!ok) return
  }
  actionError.value = ''
  try {
    if (isDisabled) await enablePlugin(card.targetId)
    else await disablePlugin(card.targetId)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

/** ↑↓：与显示序相邻项互换 → sortGlobalChain(全量 binding_ids)；失败重拉回滚（链页 saveSort 同款） */
async function moveCard(index: number, delta: number) {
  if (!canWrite.value) return
  const ids = cards.value.map((c) => c.bindingId)
  const target = index + delta
  if (target < 0 || target >= ids.length) return
  const next = [...ids]
  ;[next[index], next[target]] = [next[target], next[index]]
  actionError.value = ''
  try {
    await sortGlobalChain(next)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await loadPanel()
    actionError.value = msg
  }
}

/** 移出共享段（链页 removeShared 随迁）：confirm(danger) → 只删位置行、定义保留；失败重拉回滚 */
async function removeCard(card: ChainCard) {
  if (!canWrite.value) return
  const ok = await confirm({
    variant: 'danger',
    title: t('v2.chain.removeSharedConfirmTitle'),
    content: t('v2.chain.removeSharedConfirmText')
  })
  if (!ok) return
  actionError.value = ''
  try {
    await removeGlobalPlacement(card.bindingId)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await loadPanel()
    actionError.value = msg
  }
}

// ── 位置配置弹窗（PlacementConfigDialog 编排归本组件；链页 savePlaceCfg 共享段分支随迁）──
const placeCfgOpen = ref(false)
const placeCfgCard = ref<ChainCard | null>(null)
const placeCfgSaving = ref(false)
/** 父侧写接口失败信息（e.message / actionFailed 兜底），交组件展示（'' = 无） */
const placeCfgSaveError = ref('')
/** 打开时回填弹窗的位置覆盖配置文本（保存成功后换成落库值 → 组件文本跟随） */
const placeCfgBindingText = ref('')
/** 生效配置展示值（打开 = 位置行 effective_config；保存成功后从重拉结果刷新） */
const placeCfgEffectiveText = ref('')

function openPlaceCfg(card: ChainCard) {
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

/**
 * 保存（组件 emit save(value)，value 已过组件校验、空文本归一 '{}'）：
 * updateGlobalPlacement(binding_id, { binding_config }) → 重拉并按 binding_id 回读：
 * 生效配置刷新、文本换成落库值、弹窗保持打开；位置行已被并发移出 → 弹窗退场。
 * 两种成功形态都 emit changed；失败 → saveError（组件错误位展示）+ 弹窗保持、不重拉。
 */
async function savePlaceCfg(value: string) {
  const card = placeCfgCard.value
  if (!canWrite.value || !card || placeCfgSaving.value) return
  placeCfgSaving.value = true
  placeCfgSaveError.value = ''
  try {
    await updateGlobalPlacement(card.bindingId, { binding_config: value })
    await loadPanel()
    emit('changed')
    const fresh = sharedChain.value.find((i) => i.binding_id === card.bindingId)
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

// ── 添加选择器（判态 = 链页共享段两态：已在共享段置灰 / 其余可添加）────────────
const pickerOpen = ref(false)
const pickerBusy = ref(false)

/** 共享段已放置的定义行主键集合（判态数据源：listGlobalChain 结果） */
const sharedIds = computed(() => new Set(sharedChain.value.map((i) => i.plugin_id)))

/** 目录 = 内置类型全量（state 两态由 pickerState 就地算好，组件纯展示） */
const pickerItems = computed<PickerPluginItem[]>(() =>
  builtinTypes.value.map((item) => ({
    plugin_id: item.plugin_id,
    plugin_name: item.plugin_name,
    description: item.description,
    state: pickerState(item)
  }))
)

/** 共享段判态只有两种：该定义已在共享段 = added（置灰），其余 none（链页 pickerState 共享段分支） */
function pickerState(item: BuiltinTypeMeta): 'none' | 'added' {
  const row = defByPluginId(item.plugin_id)
  return row && sharedIds.value.has(row.id) ? 'added' : 'none'
}

function openPicker() {
  if (!canWrite.value) return
  actionError.value = ''
  pickerOpen.value = true
}

/**
 * 选择器「添加」·共享段（链页 placeShared 随迁）：ensureDefinitionRow（无定义先 createPlugin
 * 恰五键，请求体不带 scope/sort_order）→ placeGlobal(定义行主键)。后端契约：已在该段 →
 * 10402、定义不存在 → 10608。成功后关选择器 + 重拉 + changed；失败 action-error，选择器保持。
 */
async function onPick(pluginId: string) {
  if (!canWrite.value || pickerBusy.value) return
  const item = builtinTypes.value.find((b) => b.plugin_id === pluginId)
  if (!item) return
  pickerBusy.value = true
  actionError.value = ''
  try {
    const rowId = await ensureDefinitionRow(item)
    await placeGlobal(rowId)
    pickerOpen.value = false
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    pickerBusy.value = false
  }
}
</script>

<template>
  <!-- S26-F4a shared plugin chain panel (route topology side panel; shared-segment writes only,
       semantics mirror the chain page's shared-segment lane) -->
  <div class="scp" :data-testid="`${pfx}-panel`" role="complementary" :aria-label="t('v2.sharedChainPanel.title')">
    <div class="scp-head">
      <b class="scp-title">{{ t('v2.sharedChainPanel.title') }}</b>
      <FcButton variant="secondary" size="sm" :data-testid="`${pfx}-open-chain`" @click="emit('openChain')">
        <FcIcon name="ri-external-link-line" :size="13" />
        <span>{{ t('v2.sharedChainPanel.openChain') }}</span>
      </FcButton>
    </div>
    <p class="scp-sub" role="note">{{ t('v2.sharedChainPanel.subtitle') }}</p>

    <!-- load failure: in-panel error bar + retry (never a blank panel) -->
    <div v-if="failed" class="hint-banner is-error" :data-testid="`${pfx}-error`" role="alert">
      <FcIcon name="ri-error-warning-line" :size="14" />
      <span>{{ t('v2.sharedChainPanel.loadFailed') }}</span>
      <FcButton variant="secondary" size="sm" :data-testid="`${pfx}-retry`" @click="loadPanel">
        <FcIcon name="ri-refresh-line" :size="13" />
        <span>{{ t('v2.chain.retry') }}</span>
      </FcButton>
    </div>

    <FcSkeleton v-if="loading && !loadedOnce" variant="text" :rows="6" />

    <div v-if="loadedOnce" class="scp-body">
      <!-- write-failure bar (message passthrough) -->
      <div v-if="actionError" class="hint-banner is-error" :data-testid="`${pfx}-action-error`" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ actionError }}</span>
      </div>

      <!-- shared-segment cards: three fixed rows like RoutePluginPanel (name / badges + switch /
           actions); ENABLED first ordered by sort asc, DISABLED grayed at the tail -->
      <article
        v-for="(card, i) in cards"
        :key="card.bindingId"
        class="scp-card"
        :class="{ 'is-disabled': card.status === 'DISABLED' }"
        :data-state="card.status === 'DISABLED' ? 'disabled' : 'enabled'"
        :data-testid="`${pfx}-card-${card.bindingId}`"
      >
        <div class="scp-card-top">
          <b class="scp-card-name" :title="card.name">{{ card.name }}</b>
        </div>
        <div class="scp-card-meta">
          <FcTag v-if="card.stage" color="gray" size="sm" :data-testid="`${pfx}-stage-${card.bindingId}`">{{ card.stage }}</FcTag>
          <FcTag v-if="card.status === 'DISABLED'" color="warning" size="sm">{{ t('v2.chain.disabledLabel') }}</FcTag>
          <!-- definition total switch (edits the gw_plugin row, hits every placement of the
               definition). FcSwitch drops attrs (inheritAttrs:false): testid + click live on
               this wrapper span -->
          <span
            v-if="canWrite"
            class="scp-switch"
            :data-testid="`${pfx}-switch-${card.targetId}`"
            @click="toggleCard(card)"
          >
            <FcSwitch
              :model-value="card.status !== 'DISABLED'"
              size="small"
              :aria-label="t('v2.chain.switchAria', { name: card.name })"
            />
          </span>
        </div>
        <!-- actions row: move up/down + placement config + remove from shared segment -->
        <div v-if="canWrite" class="scp-card-actions">
          <FcButton
            variant="secondary"
            size="sm"
            :disabled="i === 0"
            :data-testid="`${pfx}-up-${card.bindingId}`"
            :aria-label="t('v2.sharedChainPanel.moveUp')"
            @click="moveCard(i, -1)"
          ><FcIcon name="ri-arrow-up-line" :size="13" /></FcButton>
          <FcButton
            variant="secondary"
            size="sm"
            :disabled="i === cards.length - 1"
            :data-testid="`${pfx}-down-${card.bindingId}`"
            :aria-label="t('v2.sharedChainPanel.moveDown')"
            @click="moveCard(i, 1)"
          ><FcIcon name="ri-arrow-down-line" :size="13" /></FcButton>
          <FcButton variant="secondary" size="sm" :data-testid="`${pfx}-placecfg-${card.bindingId}`" @click="openPlaceCfg(card)">{{ t('v2.chain.placeCfg') }}</FcButton>
          <FcButton variant="secondary" size="sm" :data-testid="`${pfx}-remove-${card.bindingId}`" @click="removeCard(card)">{{ t('v2.chain.removeShared') }}</FcButton>
        </div>
      </article>

      <button v-if="canWrite" type="button" class="scp-add" :data-testid="`${pfx}-add`" @click="openPicker">
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ t('v2.sharedChainPanel.add') }}</span>
      </button>

      <!-- chain tail: the shared segment feeds every route's route segment, then forward -->
      <div class="scp-forward" :data-testid="`${pfx}-forward`">
        <FcIcon name="ri-arrow-right-line" :size="13" />
        <span>{{ t('v2.sharedChainPanel.tailNote') }}</span>
      </div>
    </div>

    <!-- placement config dialog (testidPrefix default 'scp'); orchestration lives in this component -->
    <PlacementConfigDialog
      v-model:open="placeCfgOpen"
      :name="placeCfgCard?.name ?? ''"
      :binding-config="placeCfgBindingText"
      :effective-config="placeCfgEffectiveText"
      :saving="placeCfgSaving"
      :save-error="placeCfgSaveError"
      :testid-prefix="pfx"
      @save="savePlaceCfg"
    />

    <!-- lane-add picker (testidPrefix default 'scp'); two-state computation here like the chain
         shared lane (already placed = grayed out, everything else addable) -->
    <PluginPickerDialog
      v-model:open="pickerOpen"
      :title="t('v2.chain.addPickerTitle', { lane: t('v2.chain.laneGlobal') })"
      :items="pickerItems"
      :busy="pickerBusy"
      :testid-prefix="pfx"
      @add="onPick"
    />
  </div>
</template>

<style scoped lang="scss">
/* —— S26-F4a：共享段面板（路由拓扑右侧固定面板卡内；样式全走既有 token，
      紧凑排版沿 RoutePluginPanel 样式块先例）—— */
.scp {
  /* 卡片外观自包含（放进右栏即与路由插件面板同框同款） */
  display: flex; flex-direction: column; gap: 10px; min-width: 0;
  padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.scp :deep(:focus-visible) { outline: 2px solid var(--app-focus-ring); outline-offset: 2px; }

.scp-head { display: flex; align-items: center; gap: 8px; }
.scp-title { flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; font-size: 13px; color: var(--app-text); }
.scp-sub {
  margin: -4px 0 0; font-size: 11px; line-height: 1.5;
  color: var(--app-text-tertiary);
}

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

.scp-body { display: flex; flex-direction: column; gap: 8px; }

/* 卡片：停用置灰（视觉 + data-state 双通道，同链页配方） */
.scp-card {
  padding: 8px 9px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  &.is-disabled {
    background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
    border-style: dashed;
    .scp-card-name { color: var(--app-text-secondary); }
  }
}
.scp-card-top { display: flex; align-items: center; gap: 6px; }
.scp-card-name {
  flex: 1; min-width: 4em; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-size: 12px; font-weight: 600; color: var(--app-text);
}
/* 每卡固定三行之二：徽章行（阶段 / 已停用徽章靠左，定义总开关钉到行右缘） */
.scp-card-meta {
  display: flex; align-items: center; flex-wrap: wrap; gap: 6px; row-gap: 4px; margin-top: 6px;
  > .scp-switch { margin-left: auto; }
}
.scp-switch { flex: none; display: inline-flex; align-items: center; cursor: pointer; }
/* 每卡固定三行之三：操作行（↑↓ 在前，位置配置 / 移出共享段随后），独立一行 */
.scp-card-actions {
  display: flex; align-items: center; flex-wrap: wrap; gap: 6px; row-gap: 4px; margin-top: 6px;
}

.scp-add {
  display: flex; align-items: center; justify-content: center; gap: 5px;
  padding: 8px; width: 100%; font-size: 11.5px;
  color: var(--app-text-tertiary); background: transparent; text-align: center; cursor: pointer;
  border: 1px dashed var(--app-border-strong); border-radius: var(--app-radius-md);
  &:hover {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}

/* 段尾收束（共享段 → 各路由的路由段 → 转发，同 RoutePluginPanel 段尾配方） */
.scp-forward {
  display: flex; align-items: center; justify-content: center; gap: 6px;
  padding: 6px; font-size: 11.5px; color: var(--app-text-tertiary);
  background: color-mix(in srgb, var(--app-color-warning) 5%, var(--app-bg-card));
  border: 1px dashed var(--app-border); border-radius: var(--app-radius-md);
}
</style>
