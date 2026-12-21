<script setup lang="ts">
defineOptions({ name: 'V2PlacementConfigDialog' })
/**
 * 节点插件配置弹窗（共用组件）：
 * - 当插件类型有内置 JSON Schema 时，提供「表单 (JSON Schema Editor) / JSON (CodeMirror JSON Editor)」双模式切换
 * - 无 Schema 时直接使用 JSON Editor
 * - 实时校验 JSON 对象 + 生效配置只读展示
 */
import { computed, defineAsyncComponent, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon } from '@/components/sdk'
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'
import BypassRulesEditor, { type BypassRuleItem } from '@/components/BypassRulesEditor.vue'
import PluginGuideDrawer from '@/views-v2/plugins/components/PluginGuideDrawer.vue'
import { getBuiltinSchema } from '@/api/plugins'
import { parsePlacementConfig } from '@/utils/pluginPlacement'

const editorChunkReady = ref(false)
const fcCodeEditorModule = import('@/components-v2/editor/FcCodeEditor.vue')
const FcCodeEditor = defineAsyncComponent(async () => {
  const mod = await fcCodeEditorModule
  return mod.default
})
void fcCodeEditorModule
  .then(() => {
    editorChunkReady.value = true
  })
  .catch(() => {
    // 编辑器块加载失败时回退 FcInput textarea
  })

interface Props {
  open: boolean
  name: string
  /** 插件类型标识（如 rate-limit），用于拉取内置 JSON Schema */
  pluginTypeId?: string | null
  bindingConfig: string
  effectiveConfig: string
  saving: boolean
  saveError: string
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), {
  testidPrefix: 'chn',
  pluginTypeId: null
})

const emit = defineEmits<{
  'update:open': [boolean]
  save: [value: string]
}>()

const { t } = useI18n()

const tid = (suffix: string) => `${props.testidPrefix}-placecfg-${suffix}`

const text = ref('')
const saveErrorStale = ref(true)
const guideOpen = ref(false)

// ── JSON Schema 表单 / JSON 编辑器双模式 ────────────────────────────────
const editMode = ref<'form' | 'json'>('json')
const hasSchema = ref(false)
const formSeed = ref<Record<string, any>>({})
/** 与 PluginDynamicForm 同款的 schema 缺省填充值，用于过滤自动补齐的骨架键（修复 O6） */
const schemaDefaults = ref<Record<string, any>>({})
const schemaRequired = ref<string[]>([])
const schemaPropTitles = ref<Record<string, string>>({})
const requiredError = ref('')
const seedEpoch = ref(0)
let schemaEpoch = 0

function buildSchemaDefaults(propMap: Record<string, any>): Record<string, any> {
  const out: Record<string, any> = {}
  for (const k of Object.keys(propMap)) {
    const prop = propMap[k] || {}
    if (prop.default !== undefined) {
      out[k] = prop.default
    } else {
      switch (prop.type) {
        case 'integer':
        case 'number':
          out[k] = 0
          break
        case 'boolean':
          out[k] = false
          break
        case 'array':
          out[k] = []
          break
        case 'object':
          out[k] = '{}'
          break
        default:
          out[k] = ''
      }
    }
  }
  return out
}

function parseObjectSafe(raw: string): Record<string, any> | null {
  const res = parsePlacementConfig(raw)
  if (!res.ok) return null
  try {
    return JSON.parse(res.value) as Record<string, any>
  } catch {
    return null
  }
}

async function initSchemaMode() {
  const my = ++schemaEpoch
  hasSchema.value = false
  schemaDefaults.value = {}
  schemaRequired.value = []
  schemaPropTitles.value = {}
  requiredError.value = ''
  editMode.value = 'json'
  const pid = (props.pluginTypeId ?? '').trim()
  if (!pid) return
  try {
    const schema = await getBuiltinSchema(pid)
    if (my !== schemaEpoch || !props.open) return
    const propMap = schema?.config_schema?.properties
    if (propMap && typeof propMap === 'object' && Object.keys(propMap).length > 0) {
      hasSchema.value = true
      schemaDefaults.value = buildSchemaDefaults(propMap)
      schemaRequired.value = Array.isArray(schema?.config_schema?.required)
        ? schema.config_schema.required.filter((k: unknown): k is string => typeof k === 'string')
        : []
      const titles: Record<string, string> = {}
      for (const [k, v] of Object.entries(propMap)) {
        titles[k] = typeof (v as any)?.title === 'string' && (v as any).title ? (v as any).title : k
      }
      schemaPropTitles.value = titles
      const obj = parseObjectSafe(text.value)
      if (obj) {
        formSeed.value = obj
        seedEpoch.value += 1
        editMode.value = 'form'
      }
    }
  } catch {
    // 无 schema 或查询失败时回退纯 JSON 编辑器
  }
}

watch(
  () => props.open,
  (v) => {
    if (!v) return
    text.value = props.bindingConfig ?? ''
    saveErrorStale.value = true
    void initSchemaMode()
  },
  { immediate: true }
)

watch(
  () => props.bindingConfig,
  (v) => {
    if (props.open) {
      text.value = v ?? ''
      if (editMode.value === 'form') {
        const obj = parseObjectSafe(text.value)
        if (obj) {
          formSeed.value = obj
          seedEpoch.value += 1
        }
      }
    }
  }
)

watch(text, () => {
  saveErrorStale.value = true
  requiredError.value = ''
})

watch(
  () => props.saveError,
  () => {
    saveErrorStale.value = false
  }
)

function switchToForm() {
  if (!hasSchema.value || editMode.value === 'form') return
  const obj = parseObjectSafe(text.value)
  if (!obj) return
  formSeed.value = obj
  seedEpoch.value += 1
  editMode.value = 'form'
}

function switchToJson() {
  if (editMode.value === 'json') return
  const obj = parseObjectSafe(text.value)
  if (obj) text.value = JSON.stringify(obj, null, 2)
  editMode.value = 'json'
}

function onFormModel(val: Record<string, any>) {
  if (!val || typeof val !== 'object') return
  // O6：只保留原先已显式配置的键，以及用户相对 schema 缺省骨架真实修改过的键；
  // 避免 PluginDynamicForm onMounted 自动补齐的全量零值/默认值骨架污染 binding_config。
  const seed = formSeed.value
  const defaults = schemaDefaults.value
  const filtered: Record<string, any> = {}
  for (const [k, v] of Object.entries(val)) {
    const inSeed = Object.prototype.hasOwnProperty.call(seed, k)
    const inSchema = Object.prototype.hasOwnProperty.call(defaults, k)
    if (inSeed || !inSchema || JSON.stringify(v) !== JSON.stringify(defaults[k])) {
      filtered[k] = v
    }
  }
  text.value = JSON.stringify(filtered, null, 2)
}

const bypassRulesModel = computed<BypassRuleItem[]>(() => {
  const obj = parseObjectSafe(text.value)
  if (!obj || !Array.isArray(obj.bypassRules)) return []
  return obj.bypassRules as BypassRuleItem[]
})

function onBypassRulesUpdate(nextRules: BypassRuleItem[]) {
  const obj = parseObjectSafe(text.value) ?? {}
  if (nextRules.length > 0) {
    obj.bypassRules = nextRules
  } else {
    delete obj.bypassRules
  }
  text.value = JSON.stringify(obj, null, 2)
  formSeed.value = { ...obj }
}

const invalidMsg = computed(() => (parsePlacementConfig(text.value).ok ? '' : t('v2.chain.placeCfgInvalid')))
const displayError = computed(() => invalidMsg.value || requiredError.value || (saveErrorStale.value ? '' : props.saveError))

function onCancel() {
  emit('update:open', false)
}

function validateRequired(rawJson: string): string {
  if (schemaRequired.value.length === 0) return ''
  let obj: Record<string, any>
  try {
    obj = JSON.parse(rawJson) as Record<string, any>
  } catch {
    return ''
  }
  // 留空 {} 表示全用定义配置，不拦截覆盖清空
  if (!obj || Object.keys(obj).length === 0) return ''
  // 与已有生效配置（定义配置）合并后再检必填项：仅覆盖 bypassRules 等非必填键时不误拦
  let merged: Record<string, any> = obj
  try {
    const eff = JSON.parse(props.effectiveConfig || '{}') as Record<string, any>
    if (eff && typeof eff === 'object') merged = { ...eff, ...obj }
  } catch { /* ignore */ }
  const missing = schemaRequired.value.filter((k) => {
    const v = merged[k]
    if (v === undefined || v === null) return true
    if (typeof v === 'string' && v.trim() === '') return true
    if (Array.isArray(v) && v.length === 0) return true
    return false
  })
  if (missing.length === 0) return ''
  const labels = missing.map((k) => `${k}${schemaPropTitles.value[k] ? `（${schemaPropTitles.value[k].split('（')[0]}）` : ''}`)
  return `请填写必填项：${labels.join('、')}`
}

function onSave() {
  const parsed = parsePlacementConfig(text.value)
  if (!parsed.ok) return
  const reqErr = validateRequired(parsed.value)
  if (reqErr) {
    requiredError.value = reqErr
    return
  }
  emit('save', parsed.value)
}
</script>

<template>
  <FcDialog :open="open" :title="t('v2.chain.placeCfgTitle', { name })" width="640px" @update:open="onCancel">
    <div v-if="open" class="cfg-body" :data-testid="tid('dialog')">
      <div class="placecfg-bar">
        <p class="placecfg-hint" role="note">{{ t('v2.chain.placeCfgHint') }}</p>
        <button
          type="button"
          class="placecfg-guide-link fc-button-ghost"
          :data-testid="tid('guide')"
          @click="guideOpen = true"
        >
          <FcIcon name="ri-book-open-line" :size="13" />
          {{ t('v2.plugins.configGuide') }}
        </button>
        <div v-if="hasSchema" class="placecfg-modes" role="group">
          <button
            type="button"
            class="placecfg-mode-btn fc-button-ghost"
            :class="{ 'is-on': editMode === 'form' }"
            :aria-pressed="editMode === 'form'"
            :data-testid="tid('mode-form')"
            @click="switchToForm"
          >{{ t('v2.plugins.configModeForm') }}</button>
          <button
            type="button"
            class="placecfg-mode-btn fc-button-ghost"
            :class="{ 'is-on': editMode === 'json' }"
            :aria-pressed="editMode === 'json'"
            :data-testid="tid('mode-json')"
            @click="switchToJson"
          >{{ t('v2.plugins.configModeJson') }}</button>
        </div>
      </div>

      <!-- JSON Schema Form Editor -->
      <div
        v-if="editMode === 'form' && hasSchema && pluginTypeId"
        :key="`pcfg-${pluginTypeId}:${seedEpoch}`"
        class="placecfg-form"
        :data-testid="tid('form')"
      >
        <PluginDynamicForm :plugin-id="pluginTypeId" :model-value="formSeed" @update:model-value="onFormModel" />
      </div>

      <!-- JSON Code Editor (with textarea fallback) -->
      <template v-else>
        <label class="placecfg-label" :for="tid('input')">{{ t('v2.chain.placeCfgInput') }}</label>
        <FcCodeEditor
          v-if="editorChunkReady"
          :id="tid('input')"
          v-model="text"
          :data-testid="tid('input')"
          :rows="6"
          :aria-label="t('v2.chain.placeCfgInput')"
        />
        <el-input
          v-else
          v-model="text"
          class="fc-input"
          :id="tid('input')"
          :data-testid="tid('input')"
          type="textarea"
          :rows="6"
          :placeholder="t('v2.chain.placeCfgHint')"
        />
      </template>

      <p v-if="displayError" class="hint-banner is-error cfg-error" :data-testid="tid('error')" role="alert">{{ displayError }}</p>

      <!-- 全插件通用：动态放行 / 跳过条件 -->
      <BypassRulesEditor :model-value="bypassRulesModel" @update:model-value="onBypassRulesUpdate" />

      <div class="placecfg-effective">
        <b class="placecfg-effective-h">{{ t('v2.chain.placeCfgEffective') }}</b>
        <pre class="placecfg-effective-pre" :data-testid="tid('effective')">{{ effectiveConfig }}</pre>
      </div>
    </div>
    <template #footer>
      <FcButton variant="secondary" :data-testid="tid('cancel')" @click="onCancel">{{ t('common.cancel') }}</FcButton>
      <FcButton variant="primary" :loading="saving" :data-testid="tid('save')" @click="onSave">{{ t('common.save') }}</FcButton>
    </template>
  </FcDialog>
  <PluginGuideDrawer v-model:open="guideOpen" :plugin-type-id="pluginTypeId" />
</template>

<style scoped lang="scss">
.cfg-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cfg-error {
  margin: 0;
}

.hint-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-size: 12px;
  border-radius: var(--app-radius-md);

  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

.placecfg-bar {
  display: flex;
  align-items: center;
  gap: 10px;
}

.placecfg-hint {
  flex: 1;
  min-width: 0;
  margin: 0;
  padding: 7px 10px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}

.placecfg-guide-link {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px 8px;
  font-size: 12px;
  font-weight: 500;
  color: var(--app-color-primary);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--app-radius-md);
  cursor: pointer;

  &:hover {
    background: color-mix(in srgb, var(--app-color-primary) 10%, transparent);
  }
}

.placecfg-modes {
  flex: none;
  display: inline-flex;
  align-items: center;
  padding: 2px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}

.placecfg-mode-btn {
  padding: 4px 10px;
  font-size: 11.5px;
  font-weight: 500;
  color: var(--app-text-secondary);
  background: transparent;
  border: none;
  border-radius: var(--app-radius-sm);
  cursor: pointer;

  &.is-on {
    color: var(--app-text);
    background: var(--app-bg-card);
    box-shadow: var(--app-shadow-sm);
  }
}

.placecfg-form {
  padding: 10px 12px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  max-height: 300px;
  overflow-y: auto;
}

.placecfg-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.placecfg-effective {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.placecfg-effective-h {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.placecfg-effective-pre {
  margin: 0;
  padding: 8px 10px;
  max-height: 160px;
  overflow: auto;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
  white-space: pre-wrap;
  word-break: break-all;
}
</style>
