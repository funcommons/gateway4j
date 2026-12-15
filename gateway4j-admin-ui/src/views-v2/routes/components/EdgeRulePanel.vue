<template>
  <div class="erp-panel" data-testid="rt-edge-panel">
    <div class="erp-head">
      <b class="erp-title">{{ t('v2.edgeRule.editTitle') }}</b>
      <FcTag color="primary" size="sm">{{ condType }}</FcTag>
    </div>

    <div class="erp-flow">
      <span class="erp-node is-route" :title="edge.sourceName">{{ edge.sourceName }}</span>
      <FcIcon name="ri-arrow-right-line" :size="14" class="erp-arrow" />
      <span class="erp-node is-target" :title="edge.targetName">{{ edge.targetName }}</span>
    </div>

    <div class="erp-form">
      <div class="erp-grid">
        <div class="erp-field">
          <label class="erp-label">{{ t('v2.routeCreate.branchTypeLabel') }}</label>
          <FcSelect v-model="condType" :options="typeOptions" :disabled="!canEdit" data-testid="erp-type" />
        </div>
        <div class="erp-field">
          <label class="erp-label">{{ t('v2.routeCreate.operatorLabel') }}</label>
          <FcSelect v-model="operator" :options="operatorOptions" :disabled="!canEdit" data-testid="erp-operator" />
        </div>
      </div>

      <div v-if="condType !== 'PATH'" class="erp-field">
        <label class="erp-label" for="erp-key">{{ t('v2.routeCreate.keyLabel') }}</label>
        <el-input
          id="erp-key"
          v-model="condKey"
          class="fc-input"
          size="small"
          :disabled="!canEdit"
          :placeholder="condType === 'HEADER' ? 'X-Tenant' : 'version'"
          data-testid="erp-key"
        />
      </div>

      <div class="erp-field">
        <label class="erp-label" for="erp-value">{{ t('v2.routeCreate.valueLabel') }}</label>
        <el-input
          id="erp-value"
          v-model="condValue"
          class="fc-input"
          size="small"
          :disabled="!canEdit"
          :placeholder="condType === 'PATH' ? '/api/user/**' : 'canary'"
          data-testid="erp-value"
        />
      </div>

      <div class="erp-field">
        <label class="erp-label" for="erp-priority">{{ t('route.sort') }}</label>
        <el-input-number
          id="erp-priority"
          v-model="priority"
          :min="0"
          :max="9999"
          size="small"
          controls-position="right"
          :disabled="!canEdit"
          style="width: 100%"
        />
      </div>

      <p v-if="errorMsg" class="erp-error" role="alert">{{ errorMsg }}</p>

      <div v-if="canEdit" class="erp-actions">
        <FcButton
          v-if="edge.conditionId"
          variant="danger"
          size="sm"
          :loading="deleting"
          :disabled="saving"
          data-testid="erp-delete"
          @click="onDisconnect"
        >
          {{ t('v2.edgeRule.disconnect') }}
        </FcButton>
        <FcButton
          variant="primary"
          size="sm"
          :loading="saving"
          :disabled="!canSubmit || deleting"
          data-testid="erp-save"
          @click="onSave"
        >
          {{ t('common.save') }}
        </FcButton>
      </div>
    </div>

    <!-- 所属路由的 SCG 谓词（可直接在此调整入口谓词） -->
    <div v-if="sourceRoute" class="erp-pred-section">
      <div class="erp-head">
        <b class="erp-title">{{ t('v2.routeFilter.predicatesTitle') }}</b>
        <span class="erp-count">{{ predicates.length }}</span>
      </div>

      <p v-if="canEdit && !sourceEditable" class="erp-notice" role="status">
        <FcIcon name="ri-information-line" :size="13" />
        <span>{{ t('v2.routeOverview.publishedReadonly') }}</span>
      </p>

      <p v-if="predicates.length === 0" class="erp-empty">{{ t('v2.routeFilter.predicatesEmpty') }}</p>

      <div v-for="(def, idx) in predicates" :key="`${idx}-${def}`" class="erp-pred-row">
        <div class="erp-pred-main">
          <span class="erp-pred-name">{{ predLabelOf(def) }}</span>
          <span class="erp-pred-def" :title="def">{{ def }}</span>
        </div>
        <div v-if="canEditPred" class="erp-pred-btns">
          <button type="button" class="erp-icon-btn" :title="t('common.edit')" @click="openPredEdit(idx)">
            <FcIcon name="ri-settings-3-line" :size="14" />
          </button>
          <button type="button" class="erp-icon-btn is-danger" :title="t('common.delete')" @click="removePred(idx)">
            <FcIcon name="ri-delete-bin-line" :size="14" />
          </button>
        </div>
      </div>

      <button v-if="canEditPred" type="button" class="erp-add" :disabled="predSaving" @click="openPredAdd">
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ t('v2.routeFilter.addPredicate') }}</span>
      </button>
    </div>

    <FcDialog
      :open="predDialogOpen"
      :title="predEditIdx === null ? t('v2.routeFilter.addPredTitle') : t('v2.routeFilter.editPredTitle')"
      width="460px"
      :show-close="!predSaving"
      @update:open="(v) => !predSaving && (predDialogOpen = v)"
    >
      <div class="erp-form">
        <div class="erp-field">
          <label class="erp-label">{{ t('v2.routeFilter.predTypeLabel') }}</label>
          <FcSelect v-model="predName" :options="predOptions" filterable @change="onPredTypeChange" />
          <p v-if="activePredEntry" class="erp-doc">{{ activePredEntry.doc }}</p>
        </div>
        <template v-if="activePredEntry && !predRawMode">
          <div v-for="(arg, ai) in activePredEntry.args" :key="arg.key" class="erp-field">
            <label class="erp-label">{{ arg.label }}</label>
            <el-input v-model="predArgValues[ai]" class="fc-input" :placeholder="arg.placeholder" />
          </div>
        </template>
        <div v-else class="erp-field">
          <label class="erp-label">{{ t('v2.routeFilter.rawLabel') }}</label>
          <el-input v-model="predRawValue" class="fc-input" placeholder="Method=GET,POST" />
        </div>
      </div>
      <template #footer>
        <FcButton variant="secondary" :disabled="predSaving" @click="predDialogOpen = false">{{ t('common.cancel') }}</FcButton>
        <FcButton variant="primary" :loading="predSaving" @click="savePredDialog">{{ t('common.save') }}</FcButton>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'EdgeRulePanel' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcSelect, FcTag, toast } from '@/components'
import { addCondition, updateCondition, deleteCondition, updateRoute, type RouteNode } from '@/api/routes'
import { canEditRoute } from '@/composables/useRouteActions'
import {
  SCG_PREDICATE_CATALOG,
  buildDefinition,
  catalogEntry,
  parseTypedDefinition
} from '@/views-v2/routes/scgCatalog'
import { definitionName } from '@/views-v2/routes/scgModel'
import type { EdgeRuleInitial } from './EdgeRuleDialog.vue'

type CondType = 'PATH' | 'HEADER' | 'QUERY'
type CondOp = 'EQ' | 'NE' | 'CONTAINS' | 'REGEX' | 'EXISTS' | 'GT' | 'LT'

const props = defineProps<{
  edge: EdgeRuleInitial
  sourceRoute?: RouteNode | null
  canEdit: boolean
}>()

const emit = defineEmits<{
  saved: []
  disconnected: []
}>()

const { t } = useI18n()

const condType = ref<CondType>('PATH')
const operator = ref<CondOp>('CONTAINS')
const condKey = ref('')
const condValue = ref('')
const priority = ref(1)
const saving = ref(false)
const deleting = ref(false)
const errorMsg = ref('')

const typeOptions = computed(() => (['PATH', 'HEADER', 'QUERY'] as CondType[]).map((v) => ({ value: v, label: v })))
const OPERATOR_KEY: Record<CondOp, string> = {
  EQ: 'operatorEq',
  NE: 'operatorNe',
  CONTAINS: 'operatorContains',
  REGEX: 'operatorRegex',
  EXISTS: 'operatorExists',
  GT: 'operatorGt',
  LT: 'operatorLt'
}
const operatorOptions = computed(() =>
  (Object.keys(OPERATOR_KEY) as CondOp[]).map((op) => ({ value: op, label: t(`v2.edit.${OPERATOR_KEY[op]}`) }))
)

watch(
  () => props.edge,
  (e) => {
    const ct = e.conditionType
    condType.value = ct === 'HEADER' || ct === 'QUERY' ? ct : 'PATH'
    const op = e.operator as CondOp | undefined
    operator.value = op && op in OPERATOR_KEY ? op : 'CONTAINS'
    condKey.value = e.conditionKey ?? ''
    condValue.value = e.conditionValue ?? (condType.value === 'PATH' ? '/' : '')
    priority.value = typeof e.priority === 'number' ? e.priority : 1
    errorMsg.value = ''
  },
  { immediate: true, deep: true }
)

const canSubmit = computed(() => {
  if (!props.canEdit || saving.value) return false
  const val = condValue.value.trim()
  if (condType.value === 'PATH') return val.startsWith('/')
  if (!condKey.value.trim()) return false
  return operator.value === 'EXISTS' || val.length > 0
})

async function onSave(): Promise<void> {
  if (!canSubmit.value) return
  saving.value = true
  errorMsg.value = ''
  try {
    const val = condValue.value.trim()
    const payload = {
      condition_type: condType.value,
      operator: operator.value,
      condition_key: condType.value === 'PATH' ? val : condKey.value.trim(),
      condition_value: val,
      target_route_id: props.edge.targetId,
      priority: priority.value
    }
    if (props.edge.conditionId) {
      await updateCondition(props.edge.sourceId, props.edge.conditionId, payload)
    } else {
      await addCondition(props.edge.sourceId, payload)
    }
    toast.success(t('common.success'))
    emit('saved')
  } catch (e: any) {
    errorMsg.value = e?.message || t('common.saveFailed')
  } finally {
    saving.value = false
  }
}

async function onDisconnect(): Promise<void> {
  if (!props.edge.conditionId || deleting.value) return
  deleting.value = true
  errorMsg.value = ''
  try {
    await deleteCondition(props.edge.sourceId, props.edge.conditionId)
    toast.success(t('common.success'))
    emit('disconnected')
  } catch (e: any) {
    errorMsg.value = e?.message || t('common.deleteFailed')
  } finally {
    deleting.value = false
  }
}

// ── 所属路由 SCG 谓词 ─────────────────────────────────────────────────────
const predicates = ref<string[]>([])
const predSaving = ref(false)
const predDialogOpen = ref(false)
const predEditIdx = ref<number | null>(null)
const predName = ref('')
const predArgValues = ref<string[]>([])
const predRawMode = ref(false)
const predRawValue = ref('')

const sourceEditable = computed(() => !!props.sourceRoute && canEditRoute(props.sourceRoute.status))
const canEditPred = computed(() => props.canEdit && sourceEditable.value)

watch(
  () => props.sourceRoute?.predicates,
  (list) => {
    predicates.value = Array.isArray(list) ? list.filter((d) => definitionName(d) !== 'Path') : []
  },
  { immediate: true, deep: true }
)

const predOptions = computed(() =>
  SCG_PREDICATE_CATALOG.filter((e) => e.name !== 'Path').map((e) => ({ value: e.name, label: `${e.label} (${e.name})` }))
)
const activePredEntry = computed(() => (predName.value ? catalogEntry('pred', predName.value) : undefined))

function predLabelOf(def: string): string {
  const name = definitionName(def)
  const entry = catalogEntry('pred', name)
  return entry ? entry.label : name || def
}

function onPredTypeChange(): void {
  const entry = activePredEntry.value
  predRawMode.value = !entry
  predArgValues.value = entry ? entry.args.map(() => '') : []
}

function openPredAdd(): void {
  predEditIdx.value = null
  const list = SCG_PREDICATE_CATALOG.filter((e) => e.name !== 'Path')
  const first = list.find((e) => e.name === 'Method') ?? list[0]
  predName.value = first?.name ?? ''
  predRawMode.value = !first
  predArgValues.value = first ? first.args.map(() => '') : []
  predRawValue.value = ''
  predDialogOpen.value = true
}

function openPredEdit(idx: number): void {
  const def = predicates.value[idx] ?? ''
  predEditIdx.value = idx
  const name = definitionName(def)
  const entry = catalogEntry('pred', name)
  if (entry) {
    const parsed = parseTypedDefinition(entry, def)
    if (parsed.typed) {
      predName.value = entry.name
      predArgValues.value = [...parsed.values]
      predRawMode.value = false
      predRawValue.value = ''
    } else {
      predName.value = entry.name
      predArgValues.value = entry.args.map(() => '')
      predRawMode.value = true
      predRawValue.value = def
    }
  } else {
    predName.value = ''
    predArgValues.value = []
    predRawMode.value = true
    predRawValue.value = def
  }
  predDialogOpen.value = true
}

async function persistPreds(next: string[]): Promise<boolean> {
  if (!props.sourceRoute) return false
  predSaving.value = true
  try {
    const path = (props.sourceRoute.path ?? '').trim()
    const full = path ? [`Path=${path}`, ...next] : next
    await updateRoute(props.sourceRoute.id, { predicates: full })
    predicates.value = next
    toast.success(t('common.success'))
    emit('saved')
    return true
  } catch (e: any) {
    toast.error(e?.message || t('common.saveFailed'))
    return false
  } finally {
    predSaving.value = false
  }
}

async function savePredDialog(): Promise<void> {
  const def =
    predRawMode.value || !activePredEntry.value
      ? predRawValue.value.trim()
      : buildDefinition(activePredEntry.value, predArgValues.value)
  if (!def) return
  const next = [...predicates.value]
  if (predEditIdx.value === null) next.push(def)
  else next[predEditIdx.value] = def
  if (await persistPreds(next)) predDialogOpen.value = false
}

async function removePred(idx: number): Promise<void> {
  await persistPreds(predicates.value.filter((_, i) => i !== idx))
}
</script>

<style scoped lang="scss">
.erp-panel {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}
.erp-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}
.erp-title {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}
.erp-count {
  padding: 1px 7px;
  font-size: 11px;
  font-weight: 600;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
}
.erp-flow {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 7px 9px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
  font-size: 12px;
  font-weight: 600;
  min-width: 0;
}
.erp-node {
  padding: 2px 7px;
  border-radius: var(--app-radius-sm);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;

  &.is-route {
    color: color-mix(in srgb, var(--app-secondary) 75%, var(--app-text));
    background: color-mix(in srgb, var(--app-secondary) 14%, transparent);
  }
  &.is-target {
    color: var(--app-color-success-text);
    background: color-mix(in srgb, var(--app-color-success) 14%, transparent);
  }
}
.erp-arrow {
  flex: none;
  color: var(--app-text-tertiary);
}
.erp-form {
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.erp-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}
.erp-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
}
.erp-label {
  font-size: 11.5px;
  color: var(--app-text-secondary);
}
.erp-doc {
  margin: 2px 0 0;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}
.erp-error {
  margin: 0;
  padding: 7px 9px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.erp-notice {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 6px 9px;
  font-size: 11.5px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-warning) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.erp-actions {
  display: flex;
  justify-content: space-between;
  gap: 8px;
  padding-top: 4px;
}
.erp-pred-section {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 10px;
  border-top: 1px solid var(--app-border-extra-light);
}
.erp-empty {
  margin: 0;
  padding: 10px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}
.erp-pred-row {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border-radius: var(--app-radius-md);

  &:hover {
    background: var(--app-bg-muted);
  }
}
.erp-pred-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
}
.erp-pred-name {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}
.erp-pred-def {
  font-size: 11px;
  color: var(--app-text-tertiary);
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.erp-pred-btns {
  display: inline-flex;
  gap: 2px;
}
.erp-icon-btn {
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
.erp-add {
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
</style>
