<template>
  <div v-if="loading" class="loading">{{ t('route.schemaLoading') }}</div>
  <FcEmpty v-else-if="!schema?.config_schema?.properties || Object.keys(schema.config_schema.properties).length === 0" :title="t('route.noSchema')" />
  <div v-else>
    <div v-for="(value, key) in schema.config_schema.properties" :key="key">
      <el-form-item class="fc-form-item" :label="value.title || key" :required="isRequired(String(key))">
        <FcSelect
          v-if="value.type === 'string' && value.enum"
          v-model="model[key]"
          :options="value.enum.map((o: string) => ({ value: o, label: o }))"
        />
        <el-input v-else-if="(value.type || 'string') === 'string'" v-model="model[key]" class="fc-input" :placeholder="value.title" maxlength="500" />
        <el-input-number v-else-if="value.type === 'integer' || value.type === 'number'" v-model="model[key]" :min="value.minimum" :max="value.maximum" :step="value.type === 'number' ? 0.01 : 1" style="width: 100%" />
        <FcSwitch v-else-if="value.type === 'boolean'" v-model="model[key]" />
        <!-- 无 enum 的 array 字段：独立项标签数组输入（回车/按钮/失焦逐项添加，不按逗号拆） -->
        <div
          v-else-if="value.type === 'array' && !(value.items?.enum || []).length"
          class="pdf-arr"
          :data-testid="`pdf-arr-${String(key)}`"
        >
          <div v-if="toList(model[key]).length > 0" class="pdf-arr-tags">
            <span
              v-for="(item, idx) in toList(model[key])"
              :key="`${String(key)}-${idx}-${item}`"
              class="pdf-arr-tag"
            >
              <span class="pdf-arr-tag-text">{{ item }}</span>
              <button
                type="button"
                class="pdf-arr-tag-del fc-button-ghost"
                aria-label="remove"
                @click="removeArrayItem(String(key), idx)"
              >
                <FcIcon name="ri-close-line" :size="12" />
              </button>
            </span>
          </div>
          <div class="pdf-arr-input-row">
            <el-input
              v-model="arrayDraft[String(key)]"
              class="fc-input pdf-arr-input"
              :placeholder="`${value.title || String(key)}（回车添加）`"
              @keydown.enter.prevent="commitArrayDraft(String(key))"
              @keydown.backspace="onArrayBackspace(String(key))"
              @blur="commitArrayDraft(String(key))"
            />
            <button
              type="button"
              class="pdf-arr-add fc-button-ghost"
              aria-label="add"
              @mousedown.prevent
              @click="commitArrayDraft(String(key))"
            >
              <FcIcon name="ri-add-line" :size="14" />
            </button>
          </div>
        </div>
        <FcSelect
          v-else-if="value.type === 'array'"
          v-model="model[key]"
          filterable multiple
          :options="(value.items?.enum || []).map((v: string) => ({ value: v, label: v }))"
        />
        <el-input
          v-else-if="value.type === 'object'"
          v-model="model[key]"
          class="fc-input"
          type="textarea"
          :rows="3"
          placeholder='{"key":"value"}'
        />
        <el-input v-else v-model="model[key]" class="fc-input" maxlength="500" />
      </el-form-item>
    </div>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcEmpty, FcIcon, FcSelect, FcSwitch } from '@/components/sdk'
import { getBuiltinSchema } from '@/api/plugins'

const { t } = useI18n()

const props = defineProps<{
  pluginId: string
  modelValue?: Record<string, any>
}>()
const emit = defineEmits<{ (e: 'update:modelValue', v: any): void }>()

const model = ref<Record<string, any>>({ ...(props.modelValue ?? {}) })
const schema = ref<any>(null)
const loading = ref(false)

function isRequired(key: string): boolean {
  const req = schema.value?.config_schema?.required
  return Array.isArray(req) && req.includes(key)
}
/**
 * S13-U3 返工（2026-11-27）：v-model 回环修复（探针实测复现）。
 * 旧 `syncingFromProp` 守卫是【同步置位】——props 观察器里置 true / 复制 / 置 false 一气呵成，
 * 而 `watch(model)` 是【异步 pre-flush】，跑的时候守卫早已翻回 false → 父组件把我们 emit 出去
 * 的对象原样回灌（v-model 语义：`cfgModel = $event`），观察器照样 `{ ...v }` 拷出【新】对象 →
 * deep watch 再 emit → 父再换引用 → …… 直到 Vue「Maximum recursive updates exceeded」熔断
 * （schema 有 properties 且行 config 缺省 key 时，Chain 配置弹窗、任何 v-model 用法都会触发）。
 * 双闸修法（保留「父真正换了内容仍同步进 model」的语义）：
 *  a) props 观察器 `v === model.value` 直接 return —— 父回灌的就是我们自己 emit 出去的本尊；
 *  b) 内容快照 `syncedJson` 双向维护（props 同步入 / emit 出时都更新）—— 父以 `{ ...v }` 拷贝
 *     回灌、或重新赋同内容对象时不重拷不重发；内容不同（外部真实变更）照常同步。
 * 守卫字面量 `if (!syncingFromProp)` 保留（PluginDynamicForm.vmodel-loop.test.ts 源码契约）。
 */
let syncedJson = JSON.stringify(model.value)
let syncingFromProp = false

watch(() => props.modelValue, (v) => {
  if (v && typeof v === 'object') {
    const incoming = JSON.stringify(v)
    if (v === model.value || incoming === syncedJson) return
    syncingFromProp = true
    model.value = { ...v }
    syncedJson = incoming
    syncingFromProp = false
  }
}, { deep: true })

watch(model, (v) => {
  if (!syncingFromProp) {
    const outgoing = JSON.stringify(v)
    if (outgoing === syncedJson) return
    syncedJson = outgoing
    emit('update:modelValue', v)
  }
}, { deep: true })

const arrayDraft = ref<Record<string, string>>({})

function toList(v: unknown): string[] {
  return Array.isArray(v)
    ? v.map((x) => String(x ?? '').trim()).filter((s) => s !== '')
    : []
}

function commitArrayDraft(key: string) {
  const raw = (arrayDraft.value[key] ?? '').trim()
  if (!raw) return
  const current = toList(model.value[key])
  if (!current.includes(raw)) {
    model.value[key] = [...current, raw]
  }
  arrayDraft.value[key] = ''
}

function removeArrayItem(key: string, idx: number) {
  const current = toList(model.value[key])
  current.splice(idx, 1)
  model.value[key] = current
}

function onArrayBackspace(key: string) {
  if ((arrayDraft.value[key] ?? '') !== '') return
  const current = toList(model.value[key])
  if (current.length > 0) {
    model.value[key] = current.slice(0, -1)
  }
}

onMounted(async () => {
  if (!props.pluginId) return
  loading.value = true
  try {
    schema.value = await getBuiltinSchema(props.pluginId)
    const propsSchema = schema.value?.config_schema?.properties || {}
    for (const k of Object.keys(propsSchema)) {
      if (model.value[k] === undefined) {
        const prop = propsSchema[k]
        if (prop.default !== undefined) {
          model.value[k] = prop.default
        } else {
          switch (prop.type) {
            case 'integer': model.value[k] = 0; break
            case 'number': model.value[k] = 0; break
            case 'boolean': model.value[k] = false; break
            case 'array': model.value[k] = []; break
            case 'object': model.value[k] = '{}'; break
            default: model.value[k] = ''
          }
        }
      }
    }
  } catch {
    schema.value = null
  } finally {
    loading.value = false
  }
})
</script>
<style scoped lang="scss">
.loading { padding: 16px; color: var(--app-text-secondary); }

.pdf-arr {
  width: 100%;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.pdf-arr-tags {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
}

.pdf-arr-tag {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  max-width: 100%;
  padding: 2px 6px 2px 8px;
  font-size: 12px;
  line-height: 1.5;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  color: var(--app-text);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: 6px;
}

.pdf-arr-tag-text {
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.pdf-arr-tag-del {
  flex: none;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  padding: 0;
  font-size: 13px;
  line-height: 1;
  color: var(--app-text-secondary);
  background: transparent;
  border: none;
  border-radius: 4px;
  cursor: pointer;

  &:hover {
    color: var(--app-color-danger);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  }
}

.pdf-arr-input-row {
  display: flex;
  align-items: center;
  gap: 6px;
  width: 100%;
}

.pdf-arr-input {
  flex: 1;
  min-width: 0;
}

.pdf-arr-add {
  flex: none;
  width: 30px;
  height: 30px;
  font-size: 16px;
  line-height: 1;
  color: var(--app-text);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  cursor: pointer;

  &:hover {
    border-color: var(--app-color-primary);
    color: var(--app-color-primary);
  }
}
</style>
