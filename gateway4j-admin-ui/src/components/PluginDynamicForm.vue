<template>
  <div v-if="loading" class="loading">{{ t('route.schemaLoading') }}</div>
  <FcEmpty v-else-if="!schema?.config_schema?.properties || Object.keys(schema.config_schema.properties).length === 0" :title="t('route.noSchema')" />
  <div v-else>
    <div v-for="(value, key) in schema.config_schema.properties" :key="key">
      <el-form-item class="fc-form-item" :label="value.title || key">
        <FcSelect
          v-if="value.type === 'string' && value.enum"
          v-model="model[key]"
          :options="value.enum.map((o: string) => ({ value: o, label: o }))"
        />
        <el-input v-else-if="(value.type || 'string') === 'string'" v-model="model[key]" class="fc-input" :placeholder="value.title" maxlength="500" />
        <el-input-number v-else-if="value.type === 'integer' || value.type === 'number'" v-model="model[key]" :min="value.minimum" :max="value.maximum" :step="value.type === 'number' ? 0.01 : 1" style="width: 100%" />
        <FcSwitch v-else-if="value.type === 'boolean'" v-model="model[key]" />
        <!-- 无 enum 的 array 字段：逗号分隔文本录入（可键入可整段粘贴，中英文逗号皆收） -->
        <el-input
          v-else-if="value.type === 'array' && !(value.items?.enum || []).length"
          class="fc-input"
          :model-value="csvText(model[key])"
          placeholder="1.1.1.1,2.2.2.2"
          @update:model-value="model[key] = csvToList($event)"
        />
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
import { FcEmpty, FcSelect, FcSwitch } from '@/components/sdk'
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

/** 无 enum 的 array 字段（items.type:string，安全插件 IP 白/黑名单形态）：逗号分隔文本 ⇄
 *  string[]。FcSelect multiple + 空 options 打不进字也不能建项，表单模式对该字段形同不可用；
 *  逗号分隔可键入可整段粘贴（中英文逗号皆收）。有 enum 的数组字段仍走多选下拉，行为不变。 */
function csvText(v: unknown): string {
  return Array.isArray(v)
    ? v.map((x) => String(x ?? '').trim()).filter((s) => s !== '').join(',')
    : ''
}

function csvToList(v: unknown): string[] {
  return String(v ?? '')
    .split(/[,，]/)
    .map((s) => s.trim())
    .filter((s) => s !== '')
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
<style scoped>
.loading { padding: 16px; color: var(--app-text-secondary); }
</style>
