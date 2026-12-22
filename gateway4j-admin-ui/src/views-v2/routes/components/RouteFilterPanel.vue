<template>
  <div class="rfp-panel" :data-testid="mode === 'predicates' ? 'rt-predicate-panel' : 'rt-filter-panel'">
    <p v-if="!hideReadonlyBanner && readonlyReason" class="rfp-notice" role="status">
      <FcIcon name="ri-information-line" :size="13" />
      <span>{{ readonlyReason }}</span>
    </p>

    <template v-if="mode !== 'predicates'">
    <div v-if="mode === 'all'" class="rfp-head">
      <b class="rfp-title">{{ t('v2.routeTopology.tabFilters') }}</b>
      <span class="rfp-count">{{ filters.length }}</span>
    </div>

    <div class="rfp-body">
      <p v-if="filters.length === 0" class="rfp-empty" data-testid="rfp-empty">
        {{ t('v2.routeFilter.empty') }}
      </p>

      <div
        v-for="(def, idx) in filters"
        :key="`${idx}-${def}`"
        class="rfp-row"
        :class="{
          'is-draggable': canModify && filters.length > 1,
          'is-dragging': dragIndex === idx,
          'is-drag-over': dragOverIndex === idx && dragIndex !== idx
        }"
        :draggable="canModify && filters.length > 1"
        :data-testid="`rfp-row-${idx}`"
        @dragstart="onDragStart($event, idx)"
        @dragover="onDragOver($event, idx)"
        @drop="onDrop($event, idx)"
        @dragend="onDragEnd"
      >
        <span v-if="canModify && filters.length > 1" class="rfp-drag" aria-hidden="true">
          <FcIcon name="ri-draggable" :size="13" />
        </span>
        <div class="rfp-main">
          <span class="rfp-name" :title="def">{{ labelOf('filter', def) }}</span>
          <span class="rfp-def" :title="def">{{ def }}</span>
        </div>
        <div v-if="canModify" class="rfp-actions">
          <button
            type="button"
            class="rfp-icon-btn fc-button-ghost"
            :title="t('common.edit')"
            :aria-label="t('common.edit')"
            :disabled="saving"
            :data-testid="`rfp-edit-${idx}`"
            @click="openEdit('filter', idx)"
          >
            <FcIcon name="ri-settings-3-line" :size="14" />
          </button>
          <button
            type="button"
            class="rfp-icon-btn is-danger fc-button-ghost"
            :title="t('common.delete')"
            :aria-label="t('common.delete')"
            :disabled="saving"
            :data-testid="`rfp-del-${idx}`"
            @click="onRemove(idx)"
          >
            <FcIcon name="ri-delete-bin-line" :size="14" />
          </button>
        </div>
      </div>

      <button
        v-if="canModify"
        type="button"
        class="rfp-add fc-button-ghost"
        :disabled="saving"
        data-testid="rfp-add"
        @click="openAdd('filter')"
      >
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ t('v2.routeFilter.add') }}</span>
      </button>
    </div>
    </template>

    <!-- SCG 谓词（独立分栏或仅路径/条件节点展示） -->
    <template v-if="mode === 'predicates' || (mode === 'all' && nodeRole === 'rule')">
    <div v-if="mode === 'all'" class="rfp-head rfp-head--sub">
      <b class="rfp-title">{{ t('v2.routeFilter.predicatesTitle') }}</b>
      <span class="rfp-count">{{ predicates.length }}</span>
    </div>

    <div class="rfp-body">
      <p v-if="predicates.length === 0" class="rfp-empty" data-testid="rfp-pred-empty">
        {{ t('v2.routeFilter.predicatesEmpty') }}
      </p>

      <div
        v-for="(def, idx) in predicates"
        :key="`p-${idx}-${def}`"
        class="rfp-row"
        :data-testid="`rfp-pred-row-${idx}`"
      >
        <div class="rfp-main">
          <span class="rfp-name" :title="def">{{ labelOf('pred', def) }}</span>
          <span class="rfp-def" :title="def">{{ def }}</span>
        </div>
        <div v-if="canModify" class="rfp-actions">
          <button
            type="button"
            class="rfp-icon-btn fc-button-ghost"
            :title="t('common.edit')"
            :aria-label="t('common.edit')"
            :disabled="saving"
            @click="openEdit('pred', idx)"
          >
            <FcIcon name="ri-settings-3-line" :size="14" />
          </button>
          <button
            type="button"
            class="rfp-icon-btn is-danger fc-button-ghost"
            :title="t('common.delete')"
            :aria-label="t('common.delete')"
            :disabled="saving"
            @click="onRemovePred(idx)"
          >
            <FcIcon name="ri-delete-bin-line" :size="14" />
          </button>
        </div>
      </div>

      <button
        v-if="canModify"
        type="button"
        class="rfp-add fc-button-ghost"
        :disabled="saving"
        data-testid="rfp-pred-add"
        @click="openAdd('pred')"
      >
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ t('v2.routeFilter.addPredicate') }}</span>
      </button>
    </div>
    </template>

    <FcDialog
      :open="dialogOpen"
      :title="dialogTitle"
      width="480px"
      :show-close="!saving"
      @update:open="onDialogToggle"
    >
      <div class="rfp-form" data-testid="rfp-dialog">
        <div class="rfp-field">
          <label class="rfp-label">{{ dialogKind === 'pred' ? t('v2.routeFilter.predTypeLabel') : t('v2.routeFilter.typeLabel') }}</label>
          <FcSelect
            v-model="selectedName"
            :options="activeOptions"
            filterable
            :placeholder="dialogKind === 'pred' ? t('v2.routeFilter.predTypePlaceholder') : t('v2.routeFilter.typePlaceholder')"
            data-testid="rfp-select"
            @change="onTypeChange"
          />
          <p v-if="activeEntry" class="rfp-doc">{{ activeEntry.doc }}</p>
        </div>

        <template v-if="activeEntry && !rawMode">
          <div v-for="(arg, ai) in activeEntry.args" :key="arg.key" class="rfp-field">
            <label class="rfp-label">
              {{ arg.label }}
              <span v-if="arg.required" class="rfp-req">*</span>
            </label>
            <FcSelect
              v-if="arg.type === 'enum' && arg.enum"
              v-model="argValues[ai]"
              :options="arg.enum.map((v) => ({ value: v, label: v }))"
              :placeholder="arg.placeholder"
            />
            <FcSelect
              v-else-if="arg.type === 'boolean'"
              v-model="argValues[ai]"
              :options="[{ value: 'true', label: 'true' }, { value: 'false', label: 'false' }]"
              :placeholder="arg.placeholder"
            />
            <el-input
              v-else
              v-model="argValues[ai]"
              class="fc-input"
              :placeholder="arg.placeholder"
            />
          </div>
        </template>

        <div v-else class="rfp-field">
          <label class="rfp-label">{{ t('v2.routeFilter.rawLabel') }}</label>
          <el-input
            v-model="rawValue"
            class="fc-input"
            placeholder="StripPrefix=1"
            data-testid="rfp-raw"
          />
        </div>

        <p v-if="dialogError" class="rfp-error" role="alert">{{ dialogError }}</p>
      </div>

      <template #footer>
        <FcButton variant="secondary" :disabled="saving" @click="onDialogToggle(false)">
          {{ t('common.cancel') }}
        </FcButton>
        <FcButton
          variant="primary"
          :loading="saving"
          :disabled="!canSaveDialog"
          data-testid="rfp-save"
          @click="onDialogSave"
        >
          {{ t('common.save') }}
        </FcButton>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'RouteFilterPanel' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcSelect, toast } from '@/components'
import { updateRoute, type RouteNode } from '@/api/routes'
import { canEditRoute } from '@/composables/useRouteActions'
import {
  SCG_FILTER_CATALOG,
  SCG_PREDICATE_CATALOG,
  buildDefinition,
  catalogEntry,
  parseTypedDefinition
} from '@/views-v2/routes/scgCatalog'
import { definitionName } from '@/views-v2/routes/scgModel'

const props = withDefaults(
  defineProps<{
    route: RouteNode
    nodeRole?: 'domain' | 'rule' | 'service'
    canEdit: boolean
    mode?: 'all' | 'predicates' | 'filters'
    hideReadonlyBanner?: boolean
  }>(),
  {
    nodeRole: undefined,
    mode: 'all',
    hideReadonlyBanner: false
  }
)

const emit = defineEmits<{
  changed: []
}>()

const { t } = useI18n()

const filters = ref<string[]>([])
const predicates = ref<string[]>([])
const saving = ref(false)

watch(
  () => [props.route.id, props.route.filters, props.route.predicates] as const,
  () => {
    filters.value = Array.isArray(props.route.filters) ? [...props.route.filters] : []
    predicates.value = Array.isArray(props.route.predicates)
      ? props.route.predicates.filter((d) => definitionName(d) !== 'Path')
      : []
  },
  { immediate: true, deep: true }
)

const isEditableLifecycle = computed(() => canEditRoute(props.route.status))
const canModify = computed(() => props.canEdit && isEditableLifecycle.value)
const readonlyReason = computed(() => {
  if (!props.canEdit) return ''
  if (!isEditableLifecycle.value) return t('v2.routeFilter.publishedReadonly')
  return ''
})

function labelOf(kind: 'filter' | 'pred', def: string): string {
  const name = definitionName(def)
  const entry = catalogEntry(kind, name)
  return entry ? entry.label : name || def
}

// ── 弹窗状态 ─────────────────────────────────────────────────────────────
const dialogOpen = ref(false)
const dialogKind = ref<'filter' | 'pred'>('filter')
const editIndex = ref<number | null>(null)
const selectedName = ref('')
const argValues = ref<string[]>([])
const rawMode = ref(false)
const rawValue = ref('')
const dialogError = ref('')

const filterOptions = computed(() =>
  SCG_FILTER_CATALOG.map((e) => ({ value: e.name, label: `${e.label} (${e.name})` }))
)
const predOptions = computed(() =>
  SCG_PREDICATE_CATALOG.filter((e) => e.name !== 'Path').map((e) => ({
    value: e.name,
    label: `${e.label} (${e.name})`
  }))
)
const activeOptions = computed(() => (dialogKind.value === 'pred' ? predOptions.value : filterOptions.value))

const dialogTitle = computed(() => {
  if (dialogKind.value === 'pred') {
    return editIndex.value === null ? t('v2.routeFilter.addPredTitle') : t('v2.routeFilter.editPredTitle')
  }
  return editIndex.value === null ? t('v2.routeFilter.addTitle') : t('v2.routeFilter.editTitle')
})

const activeEntry = computed(() => (selectedName.value ? catalogEntry(dialogKind.value, selectedName.value) : undefined))

function onTypeChange(): void {
  const entry = activeEntry.value
  rawMode.value = !entry
  argValues.value = entry ? entry.args.map(() => '') : []
  dialogError.value = ''
}

function openAdd(kind: 'filter' | 'pred'): void {
  dialogKind.value = kind
  editIndex.value = null
  const list = kind === 'pred' ? SCG_PREDICATE_CATALOG.filter((e) => e.name !== 'Path') : SCG_FILTER_CATALOG
  const first =
    kind === 'pred'
      ? list.find((e) => e.name === 'Method') ?? list[0]
      : list.find((e) => e.name === 'StripPrefix') ?? list[0]
  selectedName.value = first?.name ?? ''
  rawMode.value = !first
  argValues.value = first ? first.args.map((a) => (a.key === 'parts' ? '1' : '')) : []
  rawValue.value = ''
  dialogError.value = ''
  dialogOpen.value = true
}

function openEdit(kind: 'filter' | 'pred', idx: number): void {
  dialogKind.value = kind
  const list = kind === 'pred' ? predicates.value : filters.value
  const def = list[idx] ?? ''
  editIndex.value = idx
  const name = definitionName(def)
  const entry = catalogEntry(kind, name)
  if (entry) {
    const parsed = parseTypedDefinition(entry, def)
    if (parsed.typed) {
      selectedName.value = entry.name
      argValues.value = [...parsed.values]
      rawMode.value = false
      rawValue.value = ''
    } else {
      selectedName.value = entry.name
      argValues.value = entry.args.map(() => '')
      rawMode.value = true
      rawValue.value = def
    }
  } else {
    selectedName.value = ''
    argValues.value = []
    rawMode.value = true
    rawValue.value = def
  }
  dialogError.value = ''
  dialogOpen.value = true
}

const canSaveDialog = computed(() => {
  if (saving.value) return false
  if (rawMode.value || !activeEntry.value) return rawValue.value.trim().length > 0
  return activeEntry.value.args.every((arg, i) => !arg.required || String(argValues.value[i] ?? '').trim().length > 0)
})

function onDialogToggle(v: boolean): void {
  if (!v && saving.value) return
  dialogOpen.value = v
}

async function persistFilters(next: string[]): Promise<boolean> {
  saving.value = true
  try {
    await updateRoute(props.route.id, { filters: next })
    filters.value = next
    emit('changed')
    toast.success(t('common.success'))
    return true
  } catch (e: any) {
    const msg = e?.message || t('common.saveFailed')
    dialogError.value = msg
    toast.error(msg)
    return false
  } finally {
    saving.value = false
  }
}

async function persistPredicates(next: string[]): Promise<boolean> {
  saving.value = true
  try {
    const path = (props.route.path ?? '').trim()
    const full = path ? [`Path=${path}`, ...next] : next
    await updateRoute(props.route.id, { predicates: full })
    predicates.value = next
    emit('changed')
    toast.success(t('common.success'))
    return true
  } catch (e: any) {
    const msg = e?.message || t('common.saveFailed')
    dialogError.value = msg
    toast.error(msg)
    return false
  } finally {
    saving.value = false
  }
}

async function onDialogSave(): Promise<void> {
  if (!canSaveDialog.value) return
  dialogError.value = ''
  const def =
    rawMode.value || !activeEntry.value
      ? rawValue.value.trim()
      : buildDefinition(activeEntry.value, argValues.value)
  if (dialogKind.value === 'pred') {
    const next = [...predicates.value]
    if (editIndex.value === null) next.push(def)
    else next[editIndex.value] = def
    const ok = await persistPredicates(next)
    if (ok) dialogOpen.value = false
  } else {
    const next = [...filters.value]
    if (editIndex.value === null) next.push(def)
    else next[editIndex.value] = def
    const ok = await persistFilters(next)
    if (ok) dialogOpen.value = false
  }
}

async function onRemove(idx: number): Promise<void> {
  if (!canModify.value || saving.value) return
  const next = filters.value.filter((_, i) => i !== idx)
  await persistFilters(next)
}

async function onRemovePred(idx: number): Promise<void> {
  if (!canModify.value || saving.value) return
  const next = predicates.value.filter((_, i) => i !== idx)
  await persistPredicates(next)
}

// ── 拖拽排序 ─────────────────────────────────────────────────────────────
const dragIndex = ref<number | null>(null)
const dragOverIndex = ref<number | null>(null)

function onDragStart(e: DragEvent, idx: number): void {
  if (!canModify.value) return
  dragIndex.value = idx
  e.dataTransfer?.setData('text/plain', String(idx))
}

function onDragOver(e: DragEvent, idx: number): void {
  if (dragIndex.value === null) return
  e.preventDefault()
  dragOverIndex.value = idx
}

async function onDrop(e: DragEvent, idx: number): Promise<void> {
  e.preventDefault()
  const from = dragIndex.value
  dragIndex.value = null
  dragOverIndex.value = null
  if (from === null || from === idx || saving.value) return
  const next = [...filters.value]
  const [moved] = next.splice(from, 1)
  next.splice(idx, 0, moved)
  await persistFilters(next)
}

function onDragEnd(): void {
  dragIndex.value = null
  dragOverIndex.value = null
}
</script>

<style scoped lang="scss">
.rfp-panel {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
}
.rfp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;

  &--sub {
    margin-top: 8px;
    padding-top: 10px;
    border-top: 1px solid var(--app-border-extra-light);
  }
}
.rfp-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}
.rfp-count {
  padding: 1px 7px;
  font-size: 11px;
  font-weight: 600;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
}
.rfp-notice {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 7px 10px;
  font-size: 11.5px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-warning) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.rfp-body {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rfp-empty {
  margin: 0;
  padding: 14px 10px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}
.rfp-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 9px;
  background: var(--app-bg-card);
  border-radius: var(--app-radius-md);
  transition: background-color 0.15s ease, opacity 0.15s ease, box-shadow 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
  }
  &.is-draggable {
    cursor: grab;
  }
  &.is-dragging {
    opacity: 0.45;
  }
  &.is-drag-over {
    box-shadow: 0 -2px 0 0 var(--app-primary);
  }
}
.rfp-drag {
  flex: none;
  display: inline-flex;
  color: var(--app-text-quaternary);
}
.rfp-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 1px;
}
.rfp-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rfp-def {
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rfp-actions {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.rfp-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 24px;
  height: 24px;
  padding: 0;
  color: var(--app-text-secondary);
  background: transparent;
  border: none;
  border-radius: var(--app-radius-sm);
  cursor: pointer;

  &:hover {
    background: var(--app-bg-muted);
    color: var(--app-text);
  }
  &.is-danger:hover {
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    color: var(--app-color-danger);
  }
}
.rfp-add {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 7px;
  width: 100%;
  font-size: 12px;
  color: var(--app-text-tertiary);
  background: transparent;
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
  cursor: pointer;

  &:hover {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}
.rfp-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.rfp-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rfp-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.rfp-req {
  color: var(--app-color-danger);
}
.rfp-doc {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
  line-height: 1.45;
}
.rfp-error {
  margin: 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border-radius: var(--app-radius-md);
}
</style>
