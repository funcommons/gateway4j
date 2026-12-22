<template>
  <div class="rcp-panel" data-testid="rt-condition-panel">
    <p v-if="!hideReadonlyBanner && readonlyReason" class="rcp-notice" role="status">
      <FcIcon name="ri-information-line" :size="13" />
      <span>{{ readonlyReason }}</span>
    </p>

    <div v-if="loading" class="rcp-status" data-testid="rcp-loading">
      <FcIcon name="ri-loader-4-line" :size="13" class="rcp-spin" />
      <span>{{ t('common.loading') }}</span>
    </div>

    <div v-else-if="loadError" class="rcp-error-bar">
      <span>{{ loadError }}</span>
      <FcButton variant="text" size="sm" @click="loadConditions">
        {{ t('common.retry') }}
      </FcButton>
    </div>

    <div v-else class="rcp-body">
      <p v-if="conditions.length === 0" class="rcp-empty" data-testid="rcp-empty">
        {{ t('v2.routeCondition.empty') }}
      </p>

      <div
        v-for="(cond, idx) in conditions"
        :key="cond.id ?? `${idx}-${cond.condition_type}-${cond.target_route_id}`"
        class="rcp-row"
        :data-testid="`rcp-row-${idx}`"
      >
        <div class="rcp-main">
          <div class="rcp-tags">
            <FcTag size="sm" color="brand">{{ cond.condition_type }}</FcTag>
            <FcTag size="sm" color="gray">{{ cond.operator }}</FcTag>
            <span v-if="cond.priority != null" class="rcp-prio">P{{ cond.priority }}</span>
          </div>
          <div class="rcp-expr" :title="conditionSummary(cond)">
            <span v-if="cond.condition_key" class="rcp-mono">{{ cond.condition_key }}</span>
            <span v-if="cond.condition_key && cond.condition_value" class="rcp-sep">/</span>
            <span v-if="cond.condition_value" class="rcp-mono">{{ cond.condition_value }}</span>
            <span class="rcp-arrow">→</span>
            <span class="rcp-target" :title="targetNameOf(cond.target_route_id)">{{ targetNameOf(cond.target_route_id) }}</span>
          </div>
        </div>
        <div v-if="canModify" class="rcp-actions">
          <button
            type="button"
            class="rcp-icon-btn fc-button-ghost"
            :title="t('common.edit')"
            :aria-label="t('common.edit')"
            :disabled="saving"
            :data-testid="`rcp-edit-${idx}`"
            @click="openEdit(cond)"
          >
            <FcIcon name="ri-settings-3-line" :size="14" />
          </button>
          <button
            type="button"
            class="rcp-icon-btn is-danger fc-button-ghost"
            :title="t('common.delete')"
            :aria-label="t('common.delete')"
            :disabled="saving || !cond.id"
            :data-testid="`rcp-del-${idx}`"
            @click="onRemove(cond)"
          >
            <FcIcon name="ri-delete-bin-line" :size="14" />
          </button>
        </div>
      </div>

      <button
        v-if="canModify"
        type="button"
        class="rcp-add fc-button-ghost"
        :disabled="saving"
        data-testid="rcp-add"
        @click="openAdd"
      >
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ t('v2.routeCondition.add') }}</span>
      </button>
    </div>

    <FcDialog
      :open="dialogOpen"
      :title="editingId ? t('v2.routeCondition.editTitle') : t('v2.routeCondition.addTitle')"
      width="480px"
      :show-close="!saving"
      @update:open="onDialogToggle"
    >
      <div class="rcp-form" data-testid="rcp-dialog">
        <div class="rcp-row-2">
          <div class="rcp-field">
            <label class="rcp-label">{{ t('v2.routeCondition.typeLabel') }}</label>
            <FcSelect
              v-model="form.condition_type"
              :options="CONDITION_TYPE_OPTIONS"
              data-testid="rcp-type"
            />
          </div>
          <div class="rcp-field">
            <label class="rcp-label">{{ t('v2.routeCondition.operatorLabel') }}</label>
            <FcSelect
              v-model="form.operator"
              :options="OPERATOR_OPTIONS"
              data-testid="rcp-operator"
            />
          </div>
        </div>

        <div class="rcp-field">
          <label class="rcp-label" for="rcp-key">{{ t('v2.routeCondition.keyLabel') }}</label>
          <el-input
            id="rcp-key"
            v-model="form.condition_key"
            class="fc-input"
            :placeholder="t('v2.routeCondition.keyPlaceholder')"
            data-testid="rcp-key"
          />
        </div>

        <div v-if="form.operator !== 'EXISTS'" class="rcp-field">
          <label class="rcp-label" for="rcp-value">
            {{ t('v2.routeCondition.valueLabel') }}
            <span class="rcp-req">*</span>
          </label>
          <el-input
            id="rcp-value"
            v-model="form.condition_value"
            class="fc-input"
            :placeholder="t('v2.routeCondition.valuePlaceholder')"
            data-testid="rcp-value"
          />
        </div>

        <div class="rcp-row-2">
          <div class="rcp-field">
            <label class="rcp-label">{{ t('v2.routeCondition.targetLabel') }} <span class="rcp-req">*</span></label>
            <FcSelect
              v-model="form.target_route_id"
              :options="targetOptions"
              filterable
              :placeholder="t('v2.routeCondition.targetPlaceholder')"
              data-testid="rcp-target"
            />
          </div>
          <div class="rcp-field">
            <label class="rcp-label" for="rcp-priority">{{ t('v2.routeCondition.priorityLabel') }}</label>
            <el-input-number
              id="rcp-priority"
              v-model="form.priority"
              :min="0"
              :max="9999"
              controls-position="right"
              style="width: 100%"
              data-testid="rcp-priority"
            />
          </div>
        </div>

        <p v-if="dialogError" class="rcp-dialog-error" role="alert">{{ dialogError }}</p>
      </div>

      <template #footer>
        <FcButton variant="secondary" :disabled="saving" @click="onDialogToggle(false)">
          {{ t('common.cancel') }}
        </FcButton>
        <FcButton
          variant="primary"
          :loading="saving"
          :disabled="!canSaveDialog"
          data-testid="rcp-save"
          @click="onDialogSave"
        >
          {{ t('common.save') }}
        </FcButton>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'RouteConditionPanel' })
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcSelect, FcTag, toast } from '@/components'
import {
  addCondition,
  deleteCondition,
  getRoute,
  updateCondition,
  type RouteConditionDto,
  type RouteNode
} from '@/api/routes'
import { canEditRoute } from '@/composables/useRouteActions'
import { useFcConfirm } from '@/composables/useFcConfirm'

export interface ConditionItem {
  id?: string
  condition_type: string
  operator: string
  condition_key?: string | null
  condition_value?: string | null
  target_route_id?: string | null
  priority?: number
}

const CONDITION_TYPES = ['PATH', 'HEADER', 'QUERY', 'BODY', 'GROOVY', 'WEIGHT'] as const
const OPERATORS = ['EQ', 'NE', 'CONTAINS', 'REGEX', 'EXISTS', 'GT', 'LT'] as const

const CONDITION_TYPE_OPTIONS = CONDITION_TYPES.map((v) => ({ value: v, label: v }))
const OPERATOR_OPTIONS = OPERATORS.map((v) => ({ value: v, label: v }))

const props = withDefaults(
  defineProps<{
    route: RouteNode
    routes: RouteNode[]
    canEdit: boolean
    hideReadonlyBanner?: boolean
    reloadKey?: number
    fallbackEdges?: Array<{
      id?: string
      target_id: string
      condition_type?: string
      operator?: string
      condition_key?: string | null
      condition_value?: string | null
      priority?: number
    }>
  }>(),
  {
    hideReadonlyBanner: false,
    reloadKey: 0,
    fallbackEdges: () => []
  }
)

const emit = defineEmits<{
  changed: []
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()

const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const conditions = ref<ConditionItem[]>([])

const isEditableLifecycle = computed(() => canEditRoute(props.route.status))
const canModify = computed(() => props.canEdit && isEditableLifecycle.value)
const readonlyReason = computed(() => {
  if (!props.canEdit) return ''
  if (!isEditableLifecycle.value) return t('v2.routeCondition.publishedReadonly')
  return ''
})

function flattenRoutes(list: RouteNode[]): RouteNode[] {
  const out: RouteNode[] = []
  const walk = (nodes: RouteNode[]) => {
    for (const n of nodes ?? []) {
      out.push(n)
      if (Array.isArray(n.children) && n.children.length > 0) walk(n.children)
    }
  }
  walk(list)
  return out
}

const allRoutes = computed(() => flattenRoutes(props.routes))
const routeNameMap = computed(() => {
  const m = new Map<string, string>()
  for (const r of allRoutes.value) {
    m.set(r.id, r.route_name || r.path || r.id)
  }
  return m
})

const targetOptions = computed(() =>
  allRoutes.value
    .filter((r) => r.id !== props.route.id)
    .map((r) => ({
      value: r.id,
      label: `${r.route_name || r.path || r.id} (${r.route_type})`
    }))
)

function targetNameOf(targetId?: string | null): string {
  if (!targetId) return '-'
  return routeNameMap.value.get(String(targetId)) ?? String(targetId)
}

function conditionSummary(c: ConditionItem): string {
  const kv = [c.condition_key, c.condition_value].filter(Boolean).join(' / ')
  return `[${c.condition_type}] ${c.operator} ${kv || '-'} → ${targetNameOf(c.target_route_id)}`
}

function normalizeList(raw: unknown): ConditionItem[] {
  if (!Array.isArray(raw)) return []
  return raw
    .map((c: any) => ({
      id: c?.id != null ? String(c.id) : undefined,
      condition_type: String(c?.condition_type ?? 'PATH'),
      operator: String(c?.operator ?? 'CONTAINS'),
      condition_key: c?.condition_key != null ? String(c.condition_key) : '',
      condition_value: c?.condition_value != null ? String(c.condition_value) : '',
      target_route_id: c?.target_route_id != null ? String(c.target_route_id) : '',
      priority: c?.priority != null ? Number(c.priority) : 1
    }))
    .sort((a, b) => (a.priority ?? 0) - (b.priority ?? 0))
}

let loadSeq = 0

async function loadConditions(): Promise<void> {
  const id = props.route?.id
  if (!id) {
    conditions.value = []
    return
  }
  const seq = ++loadSeq
  loading.value = true
  loadError.value = ''
  try {
    const detail = (await getRoute(id)) as any
    if (seq !== loadSeq) return
    if (detail && Array.isArray(detail.conditions)) {
      conditions.value = normalizeList(detail.conditions)
    } else if (props.fallbackEdges.length > 0) {
      conditions.value = normalizeList(
        props.fallbackEdges.map((e) => ({
          id: e.id,
          condition_type: e.condition_type ?? 'PATH',
          operator: e.operator ?? 'CONTAINS',
          condition_key: e.condition_key ?? '',
          condition_value: e.condition_value ?? '',
          target_route_id: e.target_id,
          priority: e.priority ?? 1
        }))
      )
    } else {
      conditions.value = []
    }
  } catch (e: unknown) {
    if (seq !== loadSeq) return
    if (props.fallbackEdges.length > 0) {
      conditions.value = normalizeList(
        props.fallbackEdges.map((edge) => ({
          id: edge.id,
          condition_type: edge.condition_type ?? 'PATH',
          operator: edge.operator ?? 'CONTAINS',
          condition_key: edge.condition_key ?? '',
          condition_value: edge.condition_value ?? '',
          target_route_id: edge.target_id,
          priority: edge.priority ?? 1
        }))
      )
      loadError.value = ''
    } else {
      conditions.value = []
      loadError.value = e instanceof Error ? e.message : t('v2.routeCondition.loadFailed')
    }
  } finally {
    if (seq === loadSeq) loading.value = false
  }
}

watch(
  () => [props.route.id, props.reloadKey] as const,
  () => {
    void loadConditions()
  },
  { immediate: true }
)

// ── 新增 / 编辑弹窗 ──────────────────────────────────────────────────────
const dialogOpen = ref(false)
const editingId = ref<string | null>(null)
const dialogError = ref('')
const form = reactive({
  condition_type: 'PATH',
  operator: 'CONTAINS',
  condition_key: '',
  condition_value: '',
  target_route_id: '',
  priority: 1
})

function nextPriority(): number {
  const max = conditions.value.reduce((m, c) => Math.max(m, Number(c.priority ?? 0)), 0)
  return max + 1
}

function openAdd(): void {
  editingId.value = null
  form.condition_type = 'PATH'
  form.operator = 'CONTAINS'
  form.condition_key = ''
  form.condition_value = ''
  form.target_route_id = ''
  form.priority = nextPriority()
  dialogError.value = ''
  dialogOpen.value = true
}

function openEdit(cond: ConditionItem): void {
  editingId.value = cond.id ?? null
  form.condition_type = cond.condition_type || 'PATH'
  form.operator = cond.operator || 'CONTAINS'
  form.condition_key = cond.condition_key ?? ''
  form.condition_value = cond.condition_value ?? ''
  form.target_route_id = cond.target_route_id ?? ''
  form.priority = cond.priority ?? 1
  dialogError.value = ''
  dialogOpen.value = true
}

function onDialogToggle(v: boolean): void {
  if (!v && saving.value) return
  dialogOpen.value = v
}

const canSaveDialog = computed(() => {
  if (saving.value) return false
  if (!form.target_route_id) return false
  if (form.operator !== 'EXISTS' && !form.condition_value.trim()) return false
  return true
})

async function onDialogSave(): Promise<void> {
  if (!canSaveDialog.value) return
  dialogError.value = ''
  saving.value = true
  try {
    const payload: RouteConditionDto = {
      condition_type: form.condition_type as RouteConditionDto['condition_type'],
      operator: form.operator as RouteConditionDto['operator'],
      condition_key: form.condition_key.trim() || undefined,
      condition_value: form.operator === 'EXISTS' ? undefined : form.condition_value.trim(),
      target_route_id: form.target_route_id,
      priority: Number(form.priority ?? 1)
    }
    if (editingId.value) {
      await updateCondition(props.route.id, editingId.value, payload)
    } else {
      await addCondition(props.route.id, payload)
    }
    toast.success(t('common.success'))
    dialogOpen.value = false
    await loadConditions()
    emit('changed')
  } catch (e: unknown) {
    const msg = e instanceof Error && e.message ? e.message : t('common.saveFailed')
    dialogError.value = msg
    toast.error(msg)
  } finally {
    saving.value = false
  }
}

async function onRemove(cond: ConditionItem): Promise<void> {
  if (!canModify.value || saving.value || !cond.id) return
  const ok = await confirm({
    title: t('v2.routeCondition.deleteConfirmTitle'),
    content: t('v2.routeCondition.deleteConfirmBody', { summary: conditionSummary(cond) }),
    variant: 'danger',
    confirmText: t('common.delete'),
    cancelText: t('common.cancel'),
    testid: 'route-condition-delete-confirm'
  })
  if (!ok) return

  saving.value = true
  try {
    await deleteCondition(props.route.id, cond.id)
    toast.success(t('common.success'))
    await loadConditions()
    emit('changed')
  } catch (e: unknown) {
    toast.error(e instanceof Error && e.message ? e.message : t('common.deleteFailed'))
  } finally {
    saving.value = false
  }
}
</script>

<style scoped lang="scss">
.rcp-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}
.rcp-notice {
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
.rcp-status,
.rcp-error-bar {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-muted);
}
.rcp-status {
  color: var(--app-text-secondary);
}
.rcp-error-bar {
  justify-content: space-between;
  color: var(--app-color-danger);
}
.rcp-spin {
  animation: rcp-rotate 1s linear infinite;
}
@keyframes rcp-rotate {
  from { transform: rotate(0deg); }
  to { transform: rotate(360deg); }
}
.rcp-body {
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rcp-empty {
  margin: 0;
  padding: 14px 10px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}
.rcp-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 9px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  transition: background-color 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
  }
}
.rcp-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rcp-tags {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
}
.rcp-prio {
  margin-left: auto;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--app-text-tertiary);
  font-variant-numeric: tabular-nums;
}
.rcp-expr {
  display: flex;
  align-items: center;
  gap: 4px;
  flex-wrap: wrap;
  font-size: 11.5px;
  color: var(--app-text-secondary);
  min-width: 0;
}
.rcp-mono {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  color: var(--app-text);
  word-break: break-all;
}
.rcp-sep,
.rcp-arrow {
  color: var(--app-text-tertiary);
}
.rcp-target {
  font-weight: 600;
  color: var(--app-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.rcp-actions {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
}
.rcp-icon-btn {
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

  &:hover:not(:disabled) {
    background: var(--app-bg-muted);
    color: var(--app-text);
  }
  &.is-danger:hover:not(:disabled) {
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    color: var(--app-color-danger);
  }
  &:disabled {
    opacity: 0.4;
    cursor: not-allowed;
  }
}
.rcp-add {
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

  &:hover:not(:disabled) {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}
.rcp-form {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.rcp-row-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.rcp-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.rcp-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.rcp-req {
  color: var(--app-color-danger);
}
.rcp-dialog-error {
  margin: 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border-radius: var(--app-radius-md);
}
</style>
