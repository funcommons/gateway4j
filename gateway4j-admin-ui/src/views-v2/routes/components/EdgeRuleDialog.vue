<template>
  <FcDialog
    :open="open"
    :title="isEdit ? t('v2.edgeRule.editTitle') : t('v2.edgeRule.createTitle')"
    width="480px"
    :show-close="!saving && !deleting"
    @update:open="onToggle"
  >
    <div class="erd-body" data-testid="erd-dialog">
      <div class="erd-flow">
        <span class="erd-node is-route">{{ sourceName }}</span>
        <FcIcon name="ri-arrow-right-line" :size="14" class="erd-arrow" />
        <span class="erd-node is-target">{{ targetName }}</span>
      </div>

      <div class="erd-grid">
        <div class="erd-field">
          <label class="erd-label">{{ t('v2.routeCreate.branchTypeLabel') }}</label>
          <FcSelect v-model="condType" :options="typeOptions" data-testid="erd-type" />
        </div>
        <div class="erd-field">
          <label class="erd-label">{{ t('v2.routeCreate.operatorLabel') }}</label>
          <FcSelect v-model="operator" :options="operatorOptions" data-testid="erd-operator" />
        </div>
      </div>

      <div v-if="condType !== 'PATH'" class="erd-field">
        <label class="erd-label" for="erd-key">{{ t('v2.routeCreate.keyLabel') }}</label>
        <el-input
          id="erd-key"
          v-model="condKey"
          class="fc-input"
          data-testid="erd-key"
          :placeholder="condType === 'HEADER' ? 'X-Tenant' : 'version'"
        />
      </div>

      <div class="erd-field">
        <label class="erd-label" for="erd-value">{{ t('v2.routeCreate.valueLabel') }}</label>
        <el-input
          id="erd-value"
          v-model="condValue"
          class="fc-input"
          data-testid="erd-value"
          :placeholder="condType === 'PATH' ? '/api/user/**' : 'canary'"
        />
      </div>

      <p v-if="errorMsg" class="erd-error" role="alert" data-testid="erd-error">{{ errorMsg }}</p>
    </div>

    <template #footer>
      <div class="erd-footer">
        <FcButton
          v-if="isEdit"
          variant="danger"
          :loading="deleting"
          :disabled="saving"
          data-testid="erd-delete"
          @click="onDisconnect"
        >
          {{ t('v2.edgeRule.disconnect') }}
        </FcButton>
        <div class="erd-footer-right">
          <FcButton variant="secondary" :disabled="saving || deleting" @click="onToggle(false)">
            {{ t('common.cancel') }}
          </FcButton>
          <FcButton
            variant="primary"
            :loading="saving"
            :disabled="!canSubmit || deleting"
            data-testid="erd-submit"
            @click="onSave"
          >
            {{ t('common.save') }}
          </FcButton>
        </div>
      </div>
    </template>
  </FcDialog>
</template>

<script setup lang="ts">
defineOptions({ name: 'EdgeRuleDialog' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcSelect } from '@/components/sdk'
import { addCondition, updateCondition, deleteCondition } from '@/api/routes'

type CondType = 'PATH' | 'HEADER' | 'QUERY'
type CondOp = 'EQ' | 'NE' | 'CONTAINS' | 'REGEX' | 'EXISTS' | 'GT' | 'LT'

export interface EdgeRuleInitial {
  conditionId?: string
  sourceId: string
  sourceName: string
  targetId: string
  targetName: string
  conditionType?: string
  operator?: string
  conditionKey?: string | null
  conditionValue?: string | null
  priority?: number
}

const props = defineProps<{
  open: boolean
  initial: EdgeRuleInitial | null
}>()

const emit = defineEmits<{
  'update:open': [boolean]
  saved: []
  disconnected: []
}>()

const { t } = useI18n()

const condType = ref<CondType>('PATH')
const operator = ref<CondOp>('CONTAINS')
const condKey = ref('')
const condValue = ref('')
const saving = ref(false)
const deleting = ref(false)
const errorMsg = ref('')

const isEdit = computed(() => !!props.initial?.conditionId)
const sourceName = computed(() => props.initial?.sourceName || props.initial?.sourceId || '')
const targetName = computed(() => props.initial?.targetName || props.initial?.targetId || '')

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

const canSubmit = computed(() => {
  if (saving.value || !props.initial) return false
  const val = condValue.value.trim()
  if (condType.value === 'PATH') return val.startsWith('/')
  if (!condKey.value.trim()) return false
  return operator.value === 'EXISTS' || val.length > 0
})

watch(
  () => [props.open, props.initial] as const,
  ([open, init]) => {
    if (!open || !init) return
    const ct = init.conditionType
    condType.value = ct === 'HEADER' || ct === 'QUERY' ? ct : 'PATH'
    const op = init.operator as CondOp | undefined
    operator.value = op && op in OPERATOR_KEY ? op : 'CONTAINS'
    condKey.value = init.conditionKey ?? ''
    condValue.value = init.conditionValue ?? (condType.value === 'PATH' ? '/' : '')
    errorMsg.value = ''
  },
  { immediate: true }
)

function onToggle(v: boolean): void {
  if (!v && (saving.value || deleting.value)) return
  emit('update:open', v)
}

async function onSave(): Promise<void> {
  if (!canSubmit.value || !props.initial) return
  saving.value = true
  errorMsg.value = ''
  try {
    const val = condValue.value.trim()
    const payload = {
      condition_type: condType.value,
      operator: operator.value,
      condition_key: condType.value === 'PATH' ? val : condKey.value.trim(),
      condition_value: val,
      target_route_id: props.initial.targetId,
      priority: props.initial.priority ?? 1
    }
    if (props.initial.conditionId) {
      await updateCondition(props.initial.sourceId, props.initial.conditionId, payload)
    } else {
      await addCondition(props.initial.sourceId, payload)
    }
    emit('saved')
    emit('update:open', false)
  } catch (e: any) {
    errorMsg.value = e?.message || t('common.saveFailed')
  } finally {
    saving.value = false
  }
}

async function onDisconnect(): Promise<void> {
  if (!props.initial?.conditionId || deleting.value) return
  deleting.value = true
  errorMsg.value = ''
  try {
    await deleteCondition(props.initial.sourceId, props.initial.conditionId)
    emit('disconnected')
    emit('update:open', false)
  } catch (e: any) {
    errorMsg.value = e?.message || t('common.deleteFailed')
  } finally {
    deleting.value = false
  }
}
</script>

<style scoped lang="scss">
.erd-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.erd-flow {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
  font-size: 12.5px;
  font-weight: 600;
}
.erd-node {
  padding: 2px 8px;
  border-radius: var(--app-radius-sm);
  max-width: 180px;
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
.erd-arrow {
  color: var(--app-text-tertiary);
  flex: none;
}
.erd-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.erd-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.erd-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.erd-error {
  margin: 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.erd-footer {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  width: 100%;
}
.erd-footer-right {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}
</style>
