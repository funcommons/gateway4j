<template>
  <FcDialog
    :open="open"
    :title="t('v2.routeTransfer.importTitle')"
    width="560px"
    :show-close="!importing"
    @update:open="onToggle"
  >
    <div class="rid-body" data-testid="rid-dialog">
      <div class="rid-top-row">
        <input
          ref="fileInputRef"
          type="file"
          accept=".json,application/json"
          class="rid-file-hidden"
          @change="onFileSelected"
        />
        <FcButton variant="secondary" size="sm" :disabled="importing" data-testid="rid-pick-file" @click="triggerFile">
          <FcIcon name="ri-upload-2-line" :size="13" />
          <span>{{ fileName || t('v2.routeTransfer.chooseFile') }}</span>
        </FcButton>

        <div class="rid-strategy">
          <span class="rid-label">{{ t('v2.routeTransfer.strategyLabel') }}</span>
          <FcSelect v-model="strategy" :options="strategyOptions" :disabled="importing" style="width: 150px" />
        </div>
      </div>

      <div class="rid-field">
        <label class="rid-label">{{ t('v2.routeTransfer.jsonLabel') }}</label>
        <el-input
          v-model="jsonText"
          class="fc-input rid-textarea"
          type="textarea"
          :rows="10"
          :disabled="importing"
          :placeholder="t('v2.routeTransfer.jsonPlaceholder')"
          data-testid="rid-json"
        />
      </div>

      <p v-if="errorMsg" class="rid-error" role="alert" data-testid="rid-error">{{ errorMsg }}</p>
    </div>

    <template #footer>
      <FcButton variant="secondary" :disabled="importing" @click="onToggle(false)">
        {{ t('common.cancel') }}
      </FcButton>
      <FcButton
        variant="primary"
        :loading="importing"
        :disabled="!jsonText.trim()"
        data-testid="rid-submit"
        @click="onImport"
      >
        {{ t('common.import') }}
      </FcButton>
    </template>
  </FcDialog>
</template>

<script setup lang="ts">
defineOptions({ name: 'RouteImportDialog' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcSelect, toast } from '@/components'
import { importRoutes, validateImport, type RoutePackage } from '@/api/routes'

const props = defineProps<{
  open: boolean
}>()

const emit = defineEmits<{
  'update:open': [boolean]
  imported: []
}>()

const { t } = useI18n()

const fileInputRef = ref<HTMLInputElement | null>(null)
const fileName = ref('')
const jsonText = ref('')
const strategy = ref<'SKIP' | 'OVERWRITE' | 'ERROR'>('SKIP')
const importing = ref(false)
const errorMsg = ref('')

const strategyOptions = computed(() => [
  { value: 'SKIP', label: t('v2.routeTransfer.strategySkip') },
  { value: 'OVERWRITE', label: t('v2.routeTransfer.strategyOverwrite') },
  { value: 'ERROR', label: t('v2.routeTransfer.strategyError') }
])

watch(
  () => props.open,
  (v) => {
    if (!v) return
    fileName.value = ''
    jsonText.value = ''
    strategy.value = 'SKIP'
    errorMsg.value = ''
  }
)

function onToggle(v: boolean): void {
  if (!v && importing.value) return
  emit('update:open', v)
}

function triggerFile(): void {
  fileInputRef.value?.click()
}

function onFileSelected(e: Event): void {
  const input = e.target as HTMLInputElement
  const file = input.files?.[0]
  if (!file) return
  fileName.value = file.name
  errorMsg.value = ''
  const reader = new FileReader()
  reader.onload = () => {
    jsonText.value = String(reader.result ?? '')
  }
  reader.onerror = () => {
    errorMsg.value = t('v2.routeTransfer.readFailed')
  }
  reader.readAsText(file)
  input.value = ''
}

async function onImport(): Promise<void> {
  if (!jsonText.value.trim() || importing.value) return
  errorMsg.value = ''
  let pkg: RoutePackage
  try {
    pkg = JSON.parse(jsonText.value) as RoutePackage
  } catch {
    errorMsg.value = t('v2.routeTransfer.invalidJson')
    return
  }

  importing.value = true
  try {
    const report = await validateImport(pkg)
    if (report) {
      const reasons: string[] = []
      if (strategy.value === 'ERROR' && report.conflicts?.length) {
        reasons.push(`名称冲突：${report.conflicts.join('、')}`)
      }
      if (report.is_valid === false) {
        if (report.published_conflicts?.length) reasons.push(`已发布冲突: ${report.published_conflicts.join(', ')}`)
        if (report.missing_plugins?.length) reasons.push(`缺失插件: ${report.missing_plugins.join(', ')}`)
        if (report.missing_targets?.length) reasons.push(`缺失目标: ${report.missing_targets.join(', ')}`)
        if (report.cycle_warnings?.length) reasons.push(`环路检测: ${report.cycle_warnings.join(', ')}`)
        if (reasons.length === 0 && report.reason) reasons.push(report.reason)
      }
      if (reasons.length > 0) {
        errorMsg.value = reasons.join('；')
        return
      }
    }
    const res = await importRoutes(pkg, strategy.value)
    if (res?.errors?.length) {
      const detail = res.errors
        .map((err) => (err.route_name ? `${err.route_name}: ${err.message}` : err.message))
        .filter(Boolean)
        .join('；')
      errorMsg.value = detail || t('common.importFailed')
      toast.error(errorMsg.value)
      return
    }
    const created = res?.created ?? 0
    const updated = res?.updated ?? 0
    const skipped = res?.skipped ?? 0
    if (created + updated + skipped === 0) {
      errorMsg.value = '包内没有可导入的路由'
      return
    }
    toast.success(t('v2.routeTransfer.importSuccess', { created, updated, skipped }))
    emit('imported')
    emit('update:open', false)
  } catch (e: any) {
    errorMsg.value = e?.message || t('common.importFailed')
  } finally {
    importing.value = false
  }
}
</script>

<style scoped lang="scss">
.rid-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
}
.rid-top-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}
.rid-file-hidden {
  display: none;
}
.rid-strategy {
  display: inline-flex;
  align-items: center;
  gap: 6px;
}
.rid-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}
.rid-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.rid-textarea :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;
  font-size: 12px;
}
.rid-error {
  margin: 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border-radius: var(--app-radius-md);
}
</style>
