<script setup lang="ts">
defineOptions({ name: 'V2SharedChainPanel' })
/**
 * 网关节点（共享段）插件面板：复用 NodePluginPanel，只管理全局共享段插件。
 * 严格段隔离：不引用或调用任何路由段写接口。
 */
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { toast } from '@/components'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import {
  listGlobalChain, listPlugins, listBuiltinTypes, enablePlugin, disablePlugin,
  sortGlobalChain, placeGlobal, updateGlobalPlacement, removeGlobalPlacement,
  type PluginItem, type BuiltinTypeMeta, type SharedChainItem
} from '@/api/plugins'
import NodePluginPanel, { type NodePluginCard } from '@/views-v2/plugins/components/NodePluginPanel.vue'
import PlacementConfigDialog from '@/views-v2/plugins/components/PlacementConfigDialog.vue'
import PluginPickerDialog, { type PickerPluginItem } from '@/views-v2/plugins/components/PluginPickerDialog.vue'
import { useDefinitionRow } from '@/views-v2/plugins/composables/useDefinitionRow'

interface Props {
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), { testidPrefix: 'scp' })

const emit = defineEmits<{
  changed: []
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()
const canWrite = computed(() => canEdit('plugin'))
const pfx = computed(() => props.testidPrefix || 'scp')

const loading = ref(false)
const loadedOnce = ref(false)
const failed = ref(false)
const actionError = ref('')

const sharedChain = ref<SharedChainItem[]>([])
const rows = ref<PluginItem[]>([])
const builtinTypes = ref<BuiltinTypeMeta[]>([])

let loadEpoch = 0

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

async function reloadRows() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    rows.value = page?.records ?? []
  } catch {
    // 保留上次结果
  }
}

const { defByPluginId, ensureDefinitionRow } = useDefinitionRow(rows, reloadRows)
const rowById = computed(() => new Map(rows.value.map((r) => [r.id, r])))

function placementName(name: string | undefined, rowId: string): string {
  const n = (name ?? '').trim()
  return n === '' ? t('v2.chain.deletedPlugin', { id: rowId }) : n
}

function stagesText(stages: unknown): string | null {
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}

const cards = computed<NodePluginCard[]>(() => {
  const rank = (i: SharedChainItem) => (Number.isFinite(Number(i.sort_order)) ? Number(i.sort_order) : 0)
  const enabled = sharedChain.value.filter((i) => i.plugin_status !== 'DISABLED').sort((a, b) => rank(a) - rank(b))
  const disabled = sharedChain.value.filter((i) => i.plugin_status === 'DISABLED').sort((a, b) => rank(a) - rank(b))
  return [...enabled, ...disabled].map((item) => ({
    bindingId: item.binding_id,
    name: placementName(item.plugin_name, item.plugin_id),
    status: item.plugin_status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
    targetId: item.plugin_id,
    pluginTypeId: rowById.value.get(item.plugin_id)?.plugin_id ?? null,
    bindingConfig: item.binding_config ?? '{}',
    effectiveConfig: item.effective_config,
    stage: stagesText(item.stages)
  }))
})

async function toggleCard(card: NodePluginCard) {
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

async function reorderCards(nextIds: string[]) {
  if (!canWrite.value) return
  actionError.value = ''
  try {
    await sortGlobalChain(nextIds)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await loadPanel()
    actionError.value = msg
  }
}

async function removeCard(card: NodePluginCard) {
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

// ── 位置配置弹窗 ─────────────────────────────────────────────────────────
const placeCfgOpen = ref(false)
const placeCfgCard = ref<NodePluginCard | null>(null)
const placeCfgSaving = ref(false)
const placeCfgSaveError = ref('')
const placeCfgBindingText = ref('')
const placeCfgEffectiveText = ref('')

function openPlaceCfg(card: NodePluginCard) {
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

async function savePlaceCfg(value: string) {
  const card = placeCfgCard.value
  if (!canWrite.value || !card || placeCfgSaving.value) return
  placeCfgSaving.value = true
  placeCfgSaveError.value = ''
  try {
    await updateGlobalPlacement(card.bindingId, { binding_config: value })
    await loadPanel()
    emit('changed')
    toast.success(t('common.success'))
    closePlaceCfg()
  } catch (e: any) {
    placeCfgSaveError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    placeCfgSaving.value = false
  }
}

// ── 添加选择器 ───────────────────────────────────────────────────────────
const pickerOpen = ref(false)
const pickerBusy = ref(false)

const sharedIds = computed(() => new Set(sharedChain.value.map((i) => i.plugin_id)))

const pickerItems = computed<PickerPluginItem[]>(() => {
  const seen = new Set<string>()
  const items: PickerPluginItem[] = []
  for (const item of builtinTypes.value) {
    if (seen.has(item.plugin_id)) continue
    seen.add(item.plugin_id)
    const row = defByPluginId(item.plugin_id)
    items.push({
      plugin_id: item.plugin_id,
      plugin_name: item.plugin_name,
      plugin_type: 'BUILTIN',
      description: item.description,
      state: row && sharedIds.value.has(row.id) ? 'added' : 'none'
    })
  }
  for (const row of rows.value) {
    if (row.status !== 'ENABLED') continue
    if (seen.has(row.plugin_id)) continue
    seen.add(row.plugin_id)
    items.push({
      plugin_id: row.plugin_id,
      plugin_name: row.plugin_name,
      plugin_type: row.plugin_type,
      description: row.remark || row.plugin_type,
      state: sharedIds.value.has(row.id) ? 'added' : 'none'
    })
  }
  return items
})

function openPicker() {
  if (!canWrite.value) return
  actionError.value = ''
  pickerOpen.value = true
}

async function onPick(pluginId: string) {
  if (!canWrite.value || pickerBusy.value) return
  const builtin = builtinTypes.value.find((b) => b.plugin_id === pluginId)
  const existing = defByPluginId(pluginId)
  if (!builtin && !existing) return
  pickerBusy.value = true
  actionError.value = ''
  try {
    const rowId = builtin ? await ensureDefinitionRow(builtin) : existing!.id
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
  <div>
    <NodePluginPanel
      :title="t('v2.sharedChainPanel.title')"
      :panel-label="t('v2.sharedChainPanel.title')"
      :items="cards"
      :loading="loading"
      :loaded-once="loadedOnce"
      :failed="failed"
      :load-failed-text="t('v2.sharedChainPanel.loadFailed')"
      :action-error="actionError"
      :empty-text="t('v2.sharedChainPanel.empty')"
      :add-text="t('v2.sharedChainPanel.add')"
      :remove-tooltip="t('v2.chain.removeShared')"
      :can-write="canWrite"
      :testid-prefix="pfx"
      show-switch
      remove-testid-suffix="remove"
      @retry="loadPanel"
      @add="openPicker"
      @reorder="reorderCards"
      @config="openPlaceCfg"
      @remove="removeCard"
      @toggle="toggleCard"
    />

    <PlacementConfigDialog
      v-model:open="placeCfgOpen"
      :name="placeCfgCard?.name ?? ''"
      :plugin-type-id="placeCfgCard?.pluginTypeId ?? undefined"
      :binding-config="placeCfgBindingText"
      :effective-config="placeCfgEffectiveText"
      :saving="placeCfgSaving"
      :save-error="placeCfgSaveError"
      :testid-prefix="pfx"
      @save="savePlaceCfg"
    />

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
