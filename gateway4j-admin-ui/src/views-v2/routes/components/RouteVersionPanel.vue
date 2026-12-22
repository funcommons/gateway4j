<script setup lang="ts">
defineOptions({ name: 'RouteVersionPanel' })
import { ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { FcButton, FcEmpty, FcIcon, FcTag } from '@/components/sdk'
import { listRouteVersions, rollbackRoute, type RouteVersionDto } from '@/api/routes'
import { useFcConfirm } from '@/composables/useFcConfirm'

const props = defineProps<{
  routeId: string
  canEdit: boolean
  reloadKey?: number
}>()

const emit = defineEmits<{
  rolledBack: []
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()

const expanded = ref(false)
const loading = ref(false)
const rollingVersion = ref<string | null>(null)
const versions = ref<RouteVersionDto[]>([])
const loadError = ref('')

function versionNumber(item: RouteVersionDto): string {
  return String(item.config_version ?? item.version ?? '')
}

function formatTime(raw?: number | string | null): string {
  if (raw == null || raw === '') return '-'
  const date = typeof raw === 'number' ? new Date(raw) : new Date(Number.isNaN(Number(raw)) ? raw : Number(raw))
  if (Number.isNaN(date.getTime())) return String(raw)
  const pad = (n: number) => String(n).padStart(2, '0')
  return `${date.getFullYear()}-${pad(date.getMonth() + 1)}-${pad(date.getDate())} ${pad(date.getHours())}:${pad(date.getMinutes())}`
}

function changeTypeColor(changeType: string): 'success' | 'warning' | 'brand' | 'gray' {
  const upper = String(changeType || '').toUpperCase()
  if (upper === 'PUBLISH') return 'success'
  if (upper === 'OFFLINE') return 'warning'
  if (upper === 'ROLLBACK') return 'brand'
  return 'gray'
}

async function loadVersions() {
  if (!props.routeId) {
    versions.value = []
    return
  }
  loading.value = true
  loadError.value = ''
  try {
    const list = await listRouteVersions(props.routeId)
    versions.value = Array.isArray(list) ? list : []
  } catch (e: unknown) {
    versions.value = []
    loadError.value = e instanceof Error ? e.message : t('v2.routeVersion.loadFailed')
  } finally {
    loading.value = false
  }
}

function toggleExpanded() {
  expanded.value = !expanded.value
  if (expanded.value) {
    void loadVersions()
  }
}

async function onRollback(item: RouteVersionDto) {
  const ver = versionNumber(item)
  if (!ver || rollingVersion.value) return
  const ok = await confirm({
    title: t('v2.routeVersion.rollbackConfirmTitle', { version: ver }),
    content: t('v2.routeVersion.rollbackConfirmBody', { version: ver }),
    variant: 'danger',
    confirmText: t('v2.routeVersion.rollbackAction'),
    cancelText: t('common.cancel'),
    testid: 'route-version-rollback-confirm',
  })
  if (!ok) return

  rollingVersion.value = ver
  try {
    await rollbackRoute(props.routeId, ver)
    ElMessage.success(t('v2.routeVersion.rollbackSuccess', { version: ver }))
    emit('rolledBack')
    await loadVersions()
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : t('v2.routeVersion.rollbackFailed'))
  } finally {
    rollingVersion.value = null
  }
}

watch(
  () => props.routeId,
  () => {
    versions.value = []
    loadError.value = ''
    if (expanded.value) {
      void loadVersions()
    }
  },
)

watch(
  () => props.reloadKey,
  () => {
    if (expanded.value) {
      void loadVersions()
    }
  },
)
</script>

<template>
  <section class="rvp-wrap" data-testid="route-version-panel">
    <button
      type="button"
      class="rvp-toggle fc-button-ghost"
      :aria-expanded="expanded"
      data-testid="route-version-toggle"
      @click="toggleExpanded"
    >
      <FcIcon :name="expanded ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
      <FcIcon name="ri-history-line" :size="14" />
      <span class="rvp-title">{{ t('v2.routeVersion.title') }}</span>
      <FcTag v-if="versions.length > 0" size="sm" color="gray">
        {{ versions.length }}
      </FcTag>
    </button>

    <div v-if="expanded" class="rvp-body">
      <div v-if="loading" class="rvp-status" data-testid="route-version-loading">
        <FcIcon name="ri-loader-4-line" :size="14" class="rvp-spin" />
        <span>{{ t('common.loading') }}</span>
      </div>

      <div v-else-if="loadError" class="rvp-error">
        <span>{{ loadError }}</span>
        <FcButton variant="text" size="sm" @click="loadVersions">
          {{ t('common.retry') }}
        </FcButton>
      </div>

      <FcEmpty v-else-if="versions.length === 0" :description="t('v2.routeVersion.empty')" />

      <ul v-else class="rvp-list">
        <li
          v-for="item in versions"
          :key="item.id ?? versionNumber(item)"
          class="rvp-item"
          :data-testid="`route-version-item-${versionNumber(item)}`"
        >
          <div class="rvp-item-top">
            <FcTag size="sm" color="primary">
              {{ t('v2.routeVersion.versionBadge', { version: versionNumber(item) }) }}
            </FcTag>
            <FcTag size="sm" :color="changeTypeColor(item.change_type)">
              {{ item.change_type }}
            </FcTag>
            <span class="rvp-time">{{ formatTime(item.created_at ?? item.published_at) }}</span>
          </div>

          <p class="rvp-desc">
            {{ item.change_description || t('v2.routeVersion.noDesc') }}
          </p>

          <div v-if="canEdit" class="rvp-item-foot">
            <FcButton
              variant="secondary"
              size="sm"
              :loading="rollingVersion === versionNumber(item)"
              :disabled="Boolean(rollingVersion) && rollingVersion !== versionNumber(item)"
              :data-testid="`route-version-rollback-${versionNumber(item)}`"
              @click="onRollback(item)"
            >
              <FcIcon name="ri-arrow-go-back-line" :size="13" />
              <span>{{ t('v2.routeVersion.rollbackAction') }}</span>
            </FcButton>
          </div>
        </li>
      </ul>
    </div>
  </section>
</template>

<style scoped lang="scss">
.rvp-wrap {
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
  overflow: hidden;
}

.rvp-toggle {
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

.rvp-title {
  color: var(--app-text-primary);
}

.rvp-body {
  padding: 0 12px 12px;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rvp-status,
.rvp-error {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-card);
}

.rvp-status {
  color: var(--app-text-secondary);
}

.rvp-error {
  justify-content: space-between;
  color: var(--app-color-danger);
}

.rvp-spin {
  animation: rvp-rotate 1s linear infinite;
}

@keyframes rvp-rotate {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

.rvp-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.rvp-item {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 9px 10px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
}

.rvp-item-top {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.rvp-time {
  margin-left: auto;
  font-size: 11.5px;
  color: var(--app-text-secondary);
  font-family: var(--app-font-mono, var(--font-mono, ui-monospace, monospace));
}

.rvp-desc {
  margin: 0;
  font-size: 12px;
  line-height: 1.45;
  color: var(--app-text-primary);
  word-break: break-word;
}

.rvp-item-foot {
  display: flex;
  justify-content: flex-end;
}
</style>
