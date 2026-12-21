<script setup lang="ts">
defineOptions({ name: 'BypassRulesEditor' })
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcSegmented, FcSelect, FcSwitch, FcTag } from '@/components/sdk'
import { validateGroovy } from '@/api/plugins'
import { testBypassRules, type TestBypassResponse } from '@/api/monitor'

export interface BypassConditionItem {
  type: 'URL' | 'HOST' | 'METHOD' | 'HEADER' | 'QUERY' | 'COOKIE' | 'CLIENT_IP' | 'SPEL' | 'GROOVY'
  operator?: string
  key?: string
  value?: string
  script?: string
}

export interface BypassRuleItem {
  name: string
  enabled: boolean
  target?: string
  logic: 'AND' | 'OR'
  conditions: BypassConditionItem[]
}

const props = withDefaults(
  defineProps<{
    modelValue: BypassRuleItem[]
    defaultExpanded?: boolean
  }>(),
  {
    modelValue: () => [],
    defaultExpanded: false,
  },
)

const emit = defineEmits<{
  'update:modelValue': [rules: BypassRuleItem[]]
}>()

const { t } = useI18n()

const expanded = ref(props.defaultExpanded || (props.modelValue?.length ?? 0) > 0)
const groovyCheckMsg = ref<Record<string, { ok: boolean; msg: string }>>({})
const groovyChecking = ref<Record<string, boolean>>({})

const testUrl = ref('')
const testMethod = ref('GET')
const testing = ref(false)
const testResult = ref<TestBypassResponse | null>(null)
const testError = ref('')

const testMethodOptions = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'OPTIONS'] as const

type BypassTemplateKey = 'static' | 'health' | 'intranet' | 'internalHeader'

const templateOptions = computed<Array<{ key: BypassTemplateKey; label: string; icon: string }>>(() => [
  { key: 'static', label: t('v2.bypass.tplStatic'), icon: 'ri-file-code-line' },
  { key: 'health', label: t('v2.bypass.tplHealth'), icon: 'ri-heart-pulse-line' },
  { key: 'intranet', label: t('v2.bypass.tplIntranet'), icon: 'ri-shield-user-line' },
  { key: 'internalHeader', label: t('v2.bypass.tplInternalHeader'), icon: 'ri-key-2-line' },
])

const rules = computed<BypassRuleItem[]>(() => (Array.isArray(props.modelValue) ? props.modelValue : []))
const enabledCount = computed(() => rules.value.filter((r) => r.enabled && (r.conditions?.length ?? 0) > 0).length)

const logicOptions = computed(() => [
  { value: 'AND', label: t('v2.bypass.logicAnd') },
  { value: 'OR', label: t('v2.bypass.logicOr') },
])

const typeOptions = computed(() => [
  { value: 'URL', label: t('v2.bypass.typeUrl') },
  { value: 'HOST', label: t('v2.bypass.typeHost') },
  { value: 'METHOD', label: t('v2.bypass.typeMethod') },
  { value: 'HEADER', label: t('v2.bypass.typeHeader') },
  { value: 'QUERY', label: t('v2.bypass.typeQuery') },
  { value: 'COOKIE', label: t('v2.bypass.typeCookie') },
  { value: 'CLIENT_IP', label: t('v2.bypass.typeClientIp') },
  { value: 'SPEL', label: t('v2.bypass.typeSpel') },
  { value: 'GROOVY', label: t('v2.bypass.typeGroovy') },
])

function operatorsFor(type: string) {
  switch (type) {
    case 'URL':
      return [
        { value: 'PREFIX', label: t('v2.bypass.opPrefix') },
        { value: 'EXACT', label: t('v2.bypass.opExact') },
        { value: 'ANT', label: t('v2.bypass.opAnt') },
        { value: 'CONTAINS', label: t('v2.bypass.opContains') },
        { value: 'REGEX', label: t('v2.bypass.opRegex') },
        { value: 'EXT', label: t('v2.bypass.opExt') },
      ]
    case 'HOST':
      return [
        { value: 'WILDCARD', label: t('v2.bypass.opWildcard') },
        { value: 'EXACT', label: t('v2.bypass.opExact') },
        { value: 'REGEX', label: t('v2.bypass.opRegex') },
      ]
    case 'METHOD':
      return [
        { value: 'IN', label: t('v2.bypass.opIn') },
        { value: 'NOT_IN', label: t('v2.bypass.opNotIn') },
      ]
    case 'CLIENT_IP':
      return [
        { value: 'CIDR', label: t('v2.bypass.opCidr') },
        { value: 'EQ', label: t('v2.bypass.opEq') },
      ]
    default:
      return [
        { value: 'EQ', label: t('v2.bypass.opEq') },
        { value: 'NE', label: t('v2.bypass.opNe') },
        { value: 'CONTAINS', label: t('v2.bypass.opContains') },
        { value: 'PREFIX', label: t('v2.bypass.opPrefix') },
        { value: 'REGEX', label: t('v2.bypass.opRegex') },
        { value: 'EXISTS', label: t('v2.bypass.opExists') },
        { value: 'NOT_EXISTS', label: t('v2.bypass.opNotExists') },
      ]
  }
}

function defaultOperator(type: string): string {
  const list = operatorsFor(type)
  return list[0]?.value ?? 'EQ'
}

function needsKey(type: string): boolean {
  return type === 'HEADER' || type === 'QUERY' || type === 'COOKIE'
}

function isScriptType(type: string): boolean {
  return type === 'SPEL' || type === 'GROOVY'
}

function needsValue(cond: BypassConditionItem): boolean {
  if (isScriptType(cond.type)) return false
  return cond.operator !== 'EXISTS' && cond.operator !== 'NOT_EXISTS'
}

function valuePlaceholder(type: string, op?: string): string {
  if (type === 'URL') {
    if (op === 'EXT') return '.js,.css,.png,.ico'
    if (op === 'ANT') return '/api/public/**'
    if (op === 'REGEX') return '^/open/.*'
    return '/api/public/'
  }
  if (type === 'HOST') return '*.example.com'
  if (type === 'METHOD') return 'GET,POST,OPTIONS'
  if (type === 'CLIENT_IP') return '10.0.0.0/8,192.168.1.100'
  return t('v2.bypass.valuePlaceholder')
}

function cloneRules(): BypassRuleItem[] {
  return rules.value.map((r) => ({
    ...r,
    conditions: (r.conditions ?? []).map((c) => ({ ...c })),
  }))
}

function updateRules(next: BypassRuleItem[]) {
  testResult.value = null
  testError.value = ''
  emit('update:modelValue', next)
}

function buildTemplateRule(key: BypassTemplateKey): BypassRuleItem {
  switch (key) {
    case 'static':
      return {
        name: t('v2.bypass.tplStatic'),
        enabled: true,
        target: '*',
        logic: 'AND',
        conditions: [
          {
            type: 'URL',
            operator: 'EXT',
            value: '.js,.css,.png,.jpg,.jpeg,.gif,.svg,.ico,.woff,.woff2,.map',
          },
        ],
      }
    case 'health':
      return {
        name: t('v2.bypass.tplHealth'),
        enabled: true,
        target: '*',
        logic: 'OR',
        conditions: [
          { type: 'URL', operator: 'PREFIX', value: '/actuator/health' },
          { type: 'URL', operator: 'EXACT', value: '/healthz' },
        ],
      }
    case 'intranet':
      return {
        name: t('v2.bypass.tplIntranet'),
        enabled: true,
        target: '*',
        logic: 'AND',
        conditions: [
          {
            type: 'CLIENT_IP',
            operator: 'CIDR',
            value: '10.0.0.0/8,172.16.0.0/12,192.168.0.0/16,127.0.0.1/32',
          },
        ],
      }
    case 'internalHeader':
      return {
        name: t('v2.bypass.tplInternalHeader'),
        enabled: true,
        target: '*',
        logic: 'AND',
        conditions: [
          { type: 'HEADER', key: 'X-Internal-Token', operator: 'EXISTS' },
        ],
      }
  }
}

function addTemplate(key: BypassTemplateKey) {
  expanded.value = true
  const next = cloneRules()
  next.push(buildTemplateRule(key))
  updateRules(next)
}

async function runBypassTest() {
  const url = testUrl.value.trim()
  if (!url || testing.value) return
  testing.value = true
  testError.value = ''
  try {
    testResult.value = await testBypassRules({
      rules: rules.value,
      url,
      method: testMethod.value,
    })
  } catch (e: unknown) {
    testResult.value = null
    testError.value = e instanceof Error ? e.message : t('v2.bypass.testFailed')
  } finally {
    testing.value = false
  }
}

const testBypassed = computed(() =>
  Boolean(testResult.value?.matched ?? testResult.value?.bypassed),
)

const testMatchedRuleName = computed(
  () => testResult.value?.matched_rule ?? testResult.value?.matched_rule_name ?? '',
)

function ruleTestStatus(rIdx: number, rule: BypassRuleItem): 'hit' | 'miss' | null {
  const res = testResult.value
  if (!res) return null
  const list = res.results ?? res.rule_results ?? res.details
  if (Array.isArray(list) && list.length > 0) {
    const byIdx = list.find((item) => (item.index ?? item.rule_index) === rIdx) ?? list[rIdx]
    if (byIdx) return byIdx.matched ? 'hit' : 'miss'
    const byName = list.find((item) => (item.name ?? item.rule_name) === rule.name)
    if (byName) return byName.matched ? 'hit' : 'miss'
  }
  if (testBypassed.value) {
    if (res.matched_rule_index != null) return res.matched_rule_index === rIdx ? 'hit' : 'miss'
    if (testMatchedRuleName.value && testMatchedRuleName.value === rule.name) return 'hit'
  }
  return 'miss'
}

function addRule() {
  expanded.value = true
  const next = cloneRules()
  next.push({
    name: t('v2.bypass.defaultRuleName', { n: next.length + 1 }),
    enabled: true,
    target: '*',
    logic: 'AND',
    conditions: [{ type: 'URL', operator: 'PREFIX', value: '' }],
  })
  updateRules(next)
}

function removeRule(idx: number) {
  const next = cloneRules()
  next.splice(idx, 1)
  updateRules(next)
}

function patchRule(idx: number, patch: Partial<BypassRuleItem>) {
  const next = cloneRules()
  if (!next[idx]) return
  next[idx] = { ...next[idx], ...patch }
  updateRules(next)
}

function addCondition(ruleIdx: number) {
  const next = cloneRules()
  if (!next[ruleIdx]) return
  next[ruleIdx].conditions.push({ type: 'URL', operator: 'PREFIX', value: '' })
  updateRules(next)
}

function removeCondition(ruleIdx: number, condIdx: number) {
  const next = cloneRules()
  if (!next[ruleIdx]) return
  next[ruleIdx].conditions.splice(condIdx, 1)
  updateRules(next)
}

function onTypeChange(ruleIdx: number, condIdx: number, newType: BypassConditionItem['type']) {
  const next = cloneRules()
  const cond = next[ruleIdx]?.conditions[condIdx]
  if (!cond) return
  cond.type = newType
  if (isScriptType(newType)) {
    cond.operator = undefined
    cond.key = undefined
    cond.value = undefined
    cond.script = cond.script ?? ''
  } else {
    cond.operator = defaultOperator(newType)
    if (!needsKey(newType)) cond.key = undefined
    cond.script = undefined
    cond.value = cond.value ?? ''
  }
  updateRules(next)
}

function patchCondition(ruleIdx: number, condIdx: number, patch: Partial<BypassConditionItem>) {
  const next = cloneRules()
  const cond = next[ruleIdx]?.conditions[condIdx]
  if (!cond) return
  Object.assign(cond, patch)
  updateRules(next)
}

async function checkGroovy(ruleIdx: number, condIdx: number, script: string) {
  const key = `${ruleIdx}:${condIdx}`
  if (!script || !script.trim()) {
    groovyCheckMsg.value[key] = { ok: false, msg: t('v2.bypass.scriptEmpty') }
    return
  }
  groovyChecking.value[key] = true
  try {
    const res = await validateGroovy(script)
    const ok = Boolean((res as any)?.valid ?? (res as any)?.is_valid ?? true)
    const err = (res as any)?.error || (res as any)?.message || ''
    groovyCheckMsg.value[key] = {
      ok,
      msg: ok ? t('v2.bypass.groovyValid') : err || t('v2.bypass.groovyInvalid'),
    }
  } catch (e: unknown) {
    groovyCheckMsg.value[key] = {
      ok: false,
      msg: e instanceof Error ? e.message : t('v2.bypass.groovyInvalid'),
    }
  } finally {
    groovyChecking.value[key] = false
  }
}
</script>

<template>
  <div class="byp-wrap" data-testid="bypass-rules-editor">
    <button
      type="button"
      class="byp-toggle fc-button-ghost"
      :aria-expanded="expanded"
      data-testid="bypass-toggle"
      @click="expanded = !expanded"
    >
      <FcIcon :name="expanded ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
      <FcIcon name="ri-shield-check-line" :size="14" />
      <span class="byp-title">{{ t('v2.bypass.title') }}</span>
      <FcTag v-if="enabledCount > 0" size="sm" color="success" data-testid="bypass-enabled-tag">
        {{ t('v2.routeTopology.bypassCount', { n: enabledCount }) }}
      </FcTag>
      <span class="byp-sub">{{ t('v2.bypass.subtitle') }}</span>
    </button>

    <div v-if="expanded" class="byp-body">
      <div v-if="rules.length > 0" class="byp-test-bar" data-testid="bypass-test-bar">
        <div class="byp-test-controls">
          <FcSelect
            v-model="testMethod"
            size="small"
            class="byp-test-method"
            data-testid="bypass-test-method"
          >
            <el-option v-for="m in testMethodOptions" :key="m" :label="m" :value="m" />
          </FcSelect>
          <el-input
            v-model="testUrl"
            class="fc-input byp-test-url"
            size="small"
            :placeholder="t('v2.bypass.testUrlPlaceholder')"
            data-testid="bypass-test-url"
            @keyup.enter="runBypassTest"
          />
          <FcButton
            variant="secondary"
            size="sm"
            :loading="testing"
            :disabled="!testUrl.trim()"
            data-testid="bypass-test-run"
            @click="runBypassTest"
          >
            <FcIcon name="ri-play-line" :size="13" />
            <span>{{ t('v2.bypass.testRun') }}</span>
          </FcButton>
        </div>

        <div v-if="testResult || testError" class="byp-test-outcome" data-testid="bypass-test-result">
          <FcTag v-if="testError" size="sm" color="danger">
            {{ testError }}
          </FcTag>
          <FcTag v-else-if="testBypassed" size="sm" color="success">
            {{
              testMatchedRuleName
                ? t('v2.bypass.testBypassed', { rule: testMatchedRuleName })
                : t('v2.bypass.testBypassedNoName')
            }}
          </FcTag>
          <FcTag v-else size="sm" color="gray">
            {{ t('v2.bypass.testNotBypassed') }}
          </FcTag>
        </div>
      </div>

      <div
        v-for="(rule, rIdx) in rules"
        :key="rIdx"
        class="byp-rule"
        :class="{
          'is-test-hit': ruleTestStatus(rIdx, rule) === 'hit',
          'is-test-miss': ruleTestStatus(rIdx, rule) === 'miss',
        }"
        :data-testid="`bypass-rule-${rIdx}`"
      >
        <div class="byp-rule-hd">
          <FcTag
            v-if="ruleTestStatus(rIdx, rule) === 'hit'"
            size="sm"
            color="success"
            :data-testid="`bypass-rule-hit-${rIdx}`"
          >
            {{ t('v2.bypass.ruleHit') }}
          </FcTag>
          <FcTag
            v-else-if="ruleTestStatus(rIdx, rule) === 'miss'"
            size="sm"
            color="gray"
            :data-testid="`bypass-rule-miss-${rIdx}`"
          >
            {{ t('v2.bypass.ruleMiss') }}
          </FcTag>
          <el-input
            :model-value="rule.name"
            class="fc-input byp-rule-name"
            size="small"
            :placeholder="t('v2.bypass.ruleNamePlaceholder')"
            @update:model-value="(v: string) => patchRule(rIdx, { name: v })"
          />
          <el-input
            :model-value="rule.target ?? ''"
            class="fc-input byp-rule-target"
            size="small"
            :placeholder="t('v2.bypass.targetPlaceholder')"
            @update:model-value="(v: string) => patchRule(rIdx, { target: v })"
          />
          <FcSwitch
            :model-value="rule.enabled"
            size="small"
            @update:model-value="(v: any) => patchRule(rIdx, { enabled: Boolean(v) })"
          />
          <FcButton
            variant="text"
            size="sm"
            :aria-label="t('common.delete')"
            @click="removeRule(rIdx)"
          >
            <FcIcon name="ri-delete-bin-line" :size="14" />
          </FcButton>
        </div>

        <div class="byp-logic-row">
          <span class="byp-logic-lb">{{ t('v2.bypass.logicLabel') }}</span>
          <FcSegmented
            :model-value="rule.logic || 'AND'"
            :options="logicOptions"
            size="sm"
            @update:model-value="(v: any) => patchRule(rIdx, { logic: v === 'OR' ? 'OR' : 'AND' })"
          />
        </div>

        <div class="byp-conds">
          <div
            v-for="(cond, cIdx) in rule.conditions"
            :key="cIdx"
            class="byp-cond"
            :class="{ 'is-script': isScriptType(cond.type) }"
            :data-testid="`bypass-cond-${rIdx}-${cIdx}`"
          >
            <div class="byp-cond-main">
              <FcSelect
                :model-value="cond.type"
                size="small"
                class="byp-cond-type"
                @update:model-value="(v: any) => onTypeChange(rIdx, cIdx, v)"
              >
                <el-option v-for="o in typeOptions" :key="o.value" :label="o.label" :value="o.value" />
              </FcSelect>

              <template v-if="!isScriptType(cond.type)">
                <el-input
                  v-if="needsKey(cond.type)"
                  :model-value="cond.key ?? ''"
                  class="fc-input byp-cond-key"
                  size="small"
                  :placeholder="t('v2.bypass.keyPlaceholder')"
                  @update:model-value="(v: string) => patchCondition(rIdx, cIdx, { key: v })"
                />
                <FcSelect
                  :model-value="cond.operator || defaultOperator(cond.type)"
                  size="small"
                  class="byp-cond-op"
                  @update:model-value="(v: any) => patchCondition(rIdx, cIdx, { operator: String(v) })"
                >
                  <el-option v-for="o in operatorsFor(cond.type)" :key="o.value" :label="o.label" :value="o.value" />
                </FcSelect>
                <el-input
                  v-if="needsValue(cond)"
                  :model-value="cond.value ?? ''"
                  class="fc-input byp-cond-val"
                  size="small"
                  :placeholder="valuePlaceholder(cond.type, cond.operator)"
                  @update:model-value="(v: string) => patchCondition(rIdx, cIdx, { value: v })"
                />
              </template>

              <FcButton
                variant="text"
                size="sm"
                class="byp-cond-del"
                :aria-label="t('common.delete')"
                @click="removeCondition(rIdx, cIdx)"
              >
                <FcIcon name="ri-close-line" :size="14" />
              </FcButton>
            </div>

            <div v-if="isScriptType(cond.type)" class="byp-script-box">
              <el-input
                :model-value="cond.script ?? ''"
                class="fc-input byp-script-input"
                type="textarea"
                :rows="cond.type === 'GROOVY' ? 3 : 2"
                :placeholder="cond.type === 'GROOVY' ? t('v2.bypass.groovyPlaceholder') : t('v2.bypass.spelPlaceholder')"
                @update:model-value="(v: string) => patchCondition(rIdx, cIdx, { script: v })"
              />
              <div class="byp-script-bar">
                <span class="byp-script-hint">
                  {{ cond.type === 'GROOVY' ? t('v2.bypass.groovyVars') : t('v2.bypass.spelVars') }}
                </span>
                <FcButton
                  v-if="cond.type === 'GROOVY'"
                  variant="secondary"
                  size="sm"
                  :loading="Boolean(groovyChecking[`${rIdx}:${cIdx}`])"
                  @click="checkGroovy(rIdx, cIdx, cond.script ?? '')"
                >
                  {{ t('v2.bypass.validateGroovy') }}
                </FcButton>
              </div>
              <p
                v-if="groovyCheckMsg[`${rIdx}:${cIdx}`]"
                class="byp-check-msg"
                :class="groovyCheckMsg[`${rIdx}:${cIdx}`].ok ? 'is-ok' : 'is-err'"
              >
                {{ groovyCheckMsg[`${rIdx}:${cIdx}`].msg }}
              </p>
            </div>
          </div>
        </div>

        <div class="byp-rule-foot">
          <FcButton variant="text" size="sm" @click="addCondition(rIdx)">
            <FcIcon name="ri-add-line" :size="13" />
            <span>{{ t('v2.bypass.addCondition') }}</span>
          </FcButton>
        </div>
      </div>

      <div class="byp-actions">
        <FcButton variant="secondary" size="sm" data-testid="bypass-add-rule" @click="addRule">
          <FcIcon name="ri-add-line" :size="13" />
          <span>{{ t('v2.bypass.addRule') }}</span>
        </FcButton>

        <el-dropdown trigger="click" @command="(cmd: BypassTemplateKey) => addTemplate(cmd)">
          <FcButton variant="secondary" size="sm" data-testid="bypass-add-template">
            <FcIcon name="ri-magic-line" :size="13" />
            <span>{{ t('v2.bypass.addFromTemplate') }}</span>
            <FcIcon name="ri-arrow-down-s-line" :size="13" />
          </FcButton>
          <template #dropdown>
            <el-dropdown-menu>
              <el-dropdown-item
                v-for="tpl in templateOptions"
                :key="tpl.key"
                :command="tpl.key"
                :data-testid="`bypass-tpl-${tpl.key}`"
              >
                <FcIcon :name="tpl.icon" :size="13" />
                <span class="byp-tpl-lb">{{ tpl.label }}</span>
              </el-dropdown-item>
            </el-dropdown-menu>
          </template>
        </el-dropdown>
      </div>
    </div>
  </div>
</template>

<style scoped lang="scss">
.byp-wrap {
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md, 10px);
  background: var(--app-bg-muted);
  overflow: hidden;
}

.byp-toggle {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 9px 12px;
  border: none;
  background: transparent;
  color: var(--app-text-primary);
  font-size: 13px;
  font-weight: 600;
  cursor: pointer;
  text-align: left;
}

.byp-sub {
  margin-left: auto;
  font-size: 11.5px;
  font-weight: 400;
  color: var(--app-text-secondary);
}

.byp-body {
  padding: 0 12px 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.byp-rule {
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm, 8px);
  padding: 10px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.byp-rule-hd {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.byp-rule-name {
  flex: 1.2;
  min-width: 130px;
}

.byp-rule-target {
  flex: 1;
  min-width: 120px;
}

.byp-logic-row {
  display: flex;
  align-items: center;
  gap: 8px;
}

.byp-logic-lb {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.byp-conds {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.byp-cond {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 6px 8px;
  border-radius: var(--app-radius-sm, 6px);
  background: var(--app-bg-muted);
}

.byp-cond-main {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.byp-cond-type {
  width: 132px;
}

.byp-cond-key {
  width: 120px;
}

.byp-cond-op {
  width: 108px;
}

.byp-cond-val {
  flex: 1;
  min-width: 130px;
}

.byp-cond-del {
  margin-left: auto;
}

.byp-script-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.byp-script-input :deep(textarea) {
  font-family: var(--font-mono);
  font-size: 12px;
}

.byp-script-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  flex-wrap: wrap;
}

.byp-script-hint {
  font-size: 11px;
  color: var(--app-text-secondary);
  font-family: var(--font-mono);
}

.byp-check-msg {
  margin: 0;
  font-size: 11.5px;

  &.is-ok {
    color: var(--app-color-success);
  }

  &.is-err {
    color: var(--app-color-danger);
  }
}

.byp-rule-foot {
  display: flex;
  justify-content: flex-start;
}

.byp-actions {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.byp-tpl-lb {
  margin-left: 6px;
}

.byp-test-bar {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px;
  background: var(--app-bg-card);
  border: 1px dashed var(--app-border-light);
  border-radius: var(--app-radius-sm, 8px);
}

.byp-test-controls {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.byp-test-method {
  width: 96px;
}

.byp-test-url {
  flex: 1;
  min-width: 160px;
}

.byp-test-outcome {
  display: flex;
  align-items: center;
  gap: 6px;
}

.byp-rule.is-test-hit {
  border-color: color-mix(in srgb, var(--app-color-success) 55%, transparent);
  background: color-mix(in srgb, var(--app-color-success) 5%, var(--app-bg-card));
}

.byp-rule.is-test-miss {
  opacity: 0.85;
}
</style>
