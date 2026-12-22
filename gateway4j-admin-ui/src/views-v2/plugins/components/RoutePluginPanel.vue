<script setup lang="ts">
defineOptions({ name: 'V2RoutePluginPanel' })
/**
 * 路由节点插件面板：复用 NodePluginPanel，只管理当前路由节点的插件绑定。
 * 严格段隔离：不引用或调用任何共享段写接口。
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { toast } from '@/components'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import {
  listPlugins, listBuiltinTypes, enablePlugin, disablePlugin,
  type PluginItem, type BuiltinTypeMeta
} from '@/api/plugins'
import { listRoutes, listBindings, bindPlugin, unbindPlugin, updateBinding, sortRoutePlugins, type RouteNode, type BindingRow } from '@/api/routes'
import NodePluginPanel, { type NodePluginCard } from '@/views-v2/plugins/components/NodePluginPanel.vue'
import PluginPickerDialog, { type PickerPluginItem } from '@/views-v2/plugins/components/PluginPickerDialog.vue'
import PlacementConfigDialog from '@/views-v2/plugins/components/PlacementConfigDialog.vue'
import { useDefinitionRow } from '@/views-v2/plugins/composables/useDefinitionRow'

interface Props {
  routeId: string
  routeName?: string
  testidPrefix?: string
  showHeader?: boolean
  plain?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  testidPrefix: 'rpp',
  showHeader: true,
  plain: false
})

const emit = defineEmits<{
  'update:routeId': [string]
  close: []
  changed: []
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()
const canWrite = computed(() => canEdit('plugin'))

const loading = ref(false)
const loadedOnce = ref(false)
const failed = ref(false)
const actionError = ref('')

const routes = ref<RouteNode[]>([])
const routesLoaded = ref(false)
const rows = ref<PluginItem[]>([])
const bindings = ref<BindingRow[]>([])
const builtinTypes = ref<BuiltinTypeMeta[]>([])

let loadEpoch = 0

async function loadPanel() {
  const my = ++loadEpoch
  loading.value = true
  try {
    const needRoutes = !props.routeName && !routesLoaded.value
    const [routesRes, pageRes, bindingsRes, typesRes] = await Promise.all([
      needRoutes ? listRoutes().catch(() => null) : Promise.resolve(null),
      listPlugins({ page: 1, pageSize: 200 }).catch(() => null),
      listBindings(props.routeId),
      listBuiltinTypes().catch(() => null)
    ])
    if (my !== loadEpoch) return
    if (routesRes) {
      routes.value = routesRes ?? []
      routesLoaded.value = true
    }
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

async function reloadRows() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    rows.value = page?.records ?? []
  } catch {
    // 保留上次结果
  }
}

const { defByPluginId, ensureDefinitionRow } = useDefinitionRow(rows, reloadRows)

function findRouteName(nodes: RouteNode[], id: string): string | null {
  for (const n of nodes) {
    if (n.id === id) return n.route_name ?? null
    if (n.children?.length) {
      const hit = findRouteName(n.children, id)
      if (hit) return hit
    }
  }
  return null
}

const currentRouteName = computed(() => props.routeName || findRouteName(routes.value, props.routeId) || props.routeId)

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

const rowById = computed(() => new Map(rows.value.map((r) => [r.id, r])))

const routeCards = computed<NodePluginCard[]>(() =>
  [...bindings.value]
    .sort((a, b) => (Number.isFinite(Number(a.sort_order)) ? Number(a.sort_order) : 0) - (Number.isFinite(Number(b.sort_order)) ? Number(b.sort_order) : 0))
    .map((b) => {
      const def = rowById.value.get(b.plugin_id)
      const pluginTypeId = def?.plugin_id ?? null
      return {
        bindingId: b.binding_id,
        name: placementName(b.plugin_name, b.plugin_id),
        status: def?.status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
        targetId: b.plugin_id,
        pluginTypeId,
        bindingConfig: b.binding_config ?? '{}',
        effectiveConfig: b.effective_config,
        stage: stagesText(builtinTypes.value.find((bt) => bt.plugin_id === pluginTypeId)?.stages)
      }
    })
)

async function enableCard(card: NodePluginCard) {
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

async function unbindCard(card: NodePluginCard) {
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

async function reorderCards(nextIds: string[]) {
  if (!canWrite.value) return
  actionError.value = ''
  try {
    await sortRoutePlugins(props.routeId, nextIds)
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await loadPanel()
    actionError.value = msg
  }
}

// ── 添加选择器 ───────────────────────────────────────────────────────────
const pickerOpen = ref(false)
const pickerBusy = ref(false)

const boundIds = computed(() => new Set(bindings.value.map((b) => b.plugin_id)))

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
      state: row && boundIds.value.has(row.id) ? 'added' : 'none'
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
      state: boundIds.value.has(row.id) ? 'added' : 'none'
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

async function toggleCard(card: NodePluginCard) {
  if (!canWrite.value) return
  actionError.value = ''
  try {
    if (card.status === 'ENABLED') {
      await disablePlugin(card.targetId)
    } else {
      await enablePlugin(card.targetId)
    }
    await loadPanel()
    emit('changed')
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

async function pullBindings() {
  bindings.value = ((await listBindings(props.routeId)) ?? []) as BindingRow[]
}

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
    toast.success(t('common.success'))
    closePlaceCfg()
  } catch (e: any) {
    placeCfgSaveError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    placeCfgSaving.value = false
  }
}
</script>

<template>
  <div>
    <NodePluginPanel
      :title="currentRouteName"
      :panel-label="t('v2.routePanel.title')"
      :items="routeCards"
      :loading="loading"
      :loaded-once="loadedOnce"
      :failed="failed"
      :load-failed-text="t('v2.routePanel.loadFailed')"
      :action-error="actionError"
      :empty-text="t('v2.routePanel.routeEmpty')"
      :add-text="t('v2.routePanel.add')"
      :remove-tooltip="t('v2.chain.unbind')"
      :can-write="canWrite"
      :testid-prefix="testidPrefix"
      :show-header="showHeader"
      :plain="plain"
      :show-close="showHeader"
      show-switch
      remove-testid-suffix="unbind"
      @close="emit('close')"
      @retry="loadPanel"
      @add="openPicker"
      @reorder="reorderCards"
      @config="openPlaceCfg"
      @remove="unbindCard"
      @toggle="toggleCard"
      @enable="enableCard"
    />

    <PlacementConfigDialog
      v-model:open="placeCfgOpen"
      :name="placeCfgCard?.name ?? ''"
      :plugin-type-id="placeCfgCard?.pluginTypeId ?? undefined"
      :binding-config="placeCfgBindingText"
      :effective-config="placeCfgEffectiveText"
      :saving="placeCfgSaving"
      :save-error="placeCfgSaveError"
      :testid-prefix="testidPrefix"
      @save="savePlaceCfg"
    />

    <PluginPickerDialog
      v-model:open="pickerOpen"
      :title="t('v2.routePanel.add')"
      :items="pickerItems"
      :busy="pickerBusy"
      :testid-prefix="testidPrefix"
      @add="onPick"
    />
  </div>
</template>
