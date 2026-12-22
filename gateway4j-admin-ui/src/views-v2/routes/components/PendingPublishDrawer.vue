<script setup lang="ts">
defineOptions({ name: 'PendingPublishDrawer' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { ElMessage } from 'element-plus'
import { FcButton, FcDrawer, FcEmpty, FcIcon, FcTag } from '@/components/sdk'
import { bulkPublishRoutes, type RouteNode } from '@/api/routes'
import { useFcConfirm } from '@/composables/useFcConfirm'

const props = defineProps<{
  modelValue: boolean
  routes: RouteNode[]
  canPublish: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  published: []
  selectRoute: [id: string]
}>()

const { t } = useI18n()
const { confirm } = useFcConfirm()

const selectedIds = ref<string[]>([])
const changeDescription = ref('')
const publishing = ref(false)

function flattenTree(nodes: RouteNode[]): RouteNode[] {
  const result: RouteNode[] = []
  const walk = (list: RouteNode[]) => {
    for (const node of list) {
      result.push(node)
      if (Array.isArray(node.children) && node.children.length > 0) {
        walk(node.children)
      }
    }
  }
  walk(Array.isArray(nodes) ? nodes : [])
  return result
}

const draftRoutes = computed<RouteNode[]>(() =>
  flattenTree(props.routes).filter((r) => r.status === 'DRAFT'),
)

const allSelected = computed(
  () => draftRoutes.value.length > 0 && selectedIds.value.length === draftRoutes.value.length,
)

const indeterminate = computed(
  () => selectedIds.value.length > 0 && selectedIds.value.length < draftRoutes.value.length,
)

function syncDefaultSelection() {
  selectedIds.value = []
}

watch(
  () => props.modelValue,
  (open) => {
    if (open) {
      syncDefaultSelection()
    }
  },
)

watch(
  draftRoutes,
  (list) => {
    const valid = new Set(list.map((r) => r.id))
    selectedIds.value = selectedIds.value.filter((id) => valid.has(id))
  },
)

function onToggleAll(checked: boolean) {
  selectedIds.value = checked ? draftRoutes.value.map((r) => r.id) : []
}

function isSelected(id: string): boolean {
  return selectedIds.value.includes(id)
}

function onToggleOne(id: string, checked: boolean) {
  if (checked) {
    if (!selectedIds.value.includes(id)) {
      selectedIds.value = [...selectedIds.value, id]
    }
  } else {
    selectedIds.value = selectedIds.value.filter((item) => item !== id)
  }
}

function routeSubtitle(route: RouteNode): string {
  const parts: string[] = []
  if (route.host) parts.push(route.host)
  if (route.path) parts.push(route.path)
  if (parts.length === 0 && route.upstream_url) parts.push(route.upstream_url)
  return parts.join(' · ')
}

function close() {
  emit('update:modelValue', false)
}

function onJump(id: string) {
  emit('selectRoute', id)
}

async function onBulkPublish() {
  if (!props.canPublish || selectedIds.value.length === 0 || publishing.value) return
  const selectedNames = draftRoutes.value
    .filter((r) => selectedIds.value.includes(r.id))
    .map((r) => r.route_name || r.path || r.id)
  const routeNamesText = selectedNames.join('、')
  const ok = await confirm({
    variant: 'danger',
    title: t('v2.pendingPublish.confirmTitle', { n: selectedIds.value.length }),
    content: t('v2.pendingPublish.confirmBody', { routes: routeNamesText }),
    confirmText: t('v2.pendingPublish.publishBtn', { n: selectedIds.value.length }),
    cancelText: t('common.cancel'),
    testid: 'pending-publish-confirm',
  })
  if (!ok) return

  publishing.value = true
  try {
    const desc = changeDescription.value.trim() || undefined
    const res = await bulkPublishRoutes(selectedIds.value, desc)
    const okCount = res?.succeeded?.length ?? 0
    const failCount = res?.failed?.length ?? 0
    if (failCount === 0) {
      ElMessage.success(t('v2.pendingPublish.publishSuccess', { n: okCount || selectedIds.value.length }))
      changeDescription.value = ''
      emit('published')
      close()
    } else {
      ElMessage.warning(t('v2.pendingPublish.publishPartial', { ok: okCount, fail: failCount }))
      if (okCount > 0) {
        emit('published')
      }
    }
  } catch (e: unknown) {
    ElMessage.error(e instanceof Error ? e.message : t('v2.pendingPublish.publishFailed'))
  } finally {
    publishing.value = false
  }
}
</script>

<template>
  <FcDrawer
    :open="modelValue"
    :title="t('v2.pendingPublish.title')"
    size="460px"
    data-testid="pending-publish-drawer"
    @update:open="(v: boolean) => emit('update:modelValue', v)"
  >
    <div class="ppd-body">
      <template v-if="draftRoutes.length > 0">
        <div class="ppd-toolbar">
          <el-checkbox
            :model-value="allSelected"
            :indeterminate="indeterminate"
            data-testid="pending-publish-select-all"
            @update:model-value="(v: any) => onToggleAll(Boolean(v))"
          >
            {{ t('v2.pendingPublish.selectAll') }}
          </el-checkbox>
          <span class="ppd-count">
            {{ t('v2.pendingPublish.selectedCount', { selected: selectedIds.length, total: draftRoutes.length }) }}
          </span>
        </div>

        <ul class="ppd-list">
          <li
            v-for="route in draftRoutes"
            :key="route.id"
            class="ppd-item"
            :class="{ 'is-selected': isSelected(route.id) }"
            :data-testid="`pending-publish-item-${route.id}`"
          >
            <el-checkbox
              :model-value="isSelected(route.id)"
              @update:model-value="(v: any) => onToggleOne(route.id, Boolean(v))"
            />
            <button
              type="button"
              class="ppd-item-main fc-button-ghost"
              @click="onJump(route.id)"
            >
              <div class="ppd-item-top">
                <FcTag size="sm" :color="route.route_type === 'DISPATCH' ? 'brand' : 'primary'">
                  {{ route.route_type }}
                </FcTag>
                <span class="ppd-name" :title="route.route_name">{{ route.route_name }}</span>
              </div>
              <span v-if="routeSubtitle(route)" class="ppd-sub" :title="routeSubtitle(route)">
                {{ routeSubtitle(route) }}
              </span>
            </button>
            <FcButton
              variant="text"
              size="sm"
              :aria-label="t('v2.pendingPublish.locate')"
              @click="onJump(route.id)"
            >
              <FcIcon name="ri-focus-3-line" :size="14" />
            </FcButton>
          </li>
        </ul>

        <div class="ppd-footer">
          <div class="ppd-desc-field">
            <label class="ppd-desc-lb" for="ppd-change-desc">
              {{ t('v2.pendingPublish.changeDescLabel') }}
            </label>
            <el-input
              id="ppd-change-desc"
              v-model="changeDescription"
              class="fc-input"
              size="small"
              maxlength="200"
              :placeholder="t('v2.pendingPublish.changeDescPlaceholder')"
              data-testid="pending-publish-desc"
            />
          </div>

          <div class="ppd-actions">
            <span v-if="selectedIds.length === 0" class="ppd-empty-hint" data-testid="pending-publish-empty-hint">
              {{ t('v2.pendingPublish.selectHint') }}
            </span>
            <FcButton variant="secondary" :disabled="publishing" @click="close">
              {{ t('common.cancel') }}
            </FcButton>
            <FcButton
              variant="primary"
              :loading="publishing"
              :disabled="!canPublish || selectedIds.length === 0"
              data-testid="pending-publish-submit"
              @click="onBulkPublish"
            >
              <FcIcon name="ri-rocket-line" :size="14" />
              <span>{{ t('v2.pendingPublish.publishBtn', { n: selectedIds.length }) }}</span>
            </FcButton>
          </div>
        </div>
      </template>

      <div v-else class="ppd-empty">
        <FcEmpty :description="t('v2.pendingPublish.empty')" />
      </div>
    </div>
  </FcDrawer>
</template>

<style scoped lang="scss">
.ppd-body {
  display: flex;
  flex-direction: column;
  height: 100%;
  gap: 12px;
}

.ppd-toolbar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding-bottom: 8px;
  border-bottom: 1px solid var(--app-border-extra-light);
}

.ppd-count {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.ppd-list {
  flex: 1;
  min-height: 0;
  overflow-y: auto;
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ppd-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 9px 10px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
  transition: border-color 0.15s ease;

  &.is-selected {
    border-color: color-mix(in srgb, var(--app-color-primary) 45%, transparent);
    background: color-mix(in srgb, var(--app-color-primary) 5%, var(--app-bg-card));
  }
}

.ppd-item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  gap: 3px;
  padding: 0;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}

.ppd-item-top {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.ppd-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ppd-sub {
  font-size: 11.5px;
  color: var(--app-text-secondary);
  font-family: var(--app-font-mono, var(--font-mono, ui-monospace, monospace));
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ppd-footer {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding-top: 10px;
  border-top: 1px solid var(--app-border-extra-light);
}

.ppd-desc-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.ppd-desc-lb {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.ppd-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

.ppd-empty-hint {
  margin-right: auto;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.ppd-empty {
  flex: 1;
  display: flex;
  align-items: center;
  justify-content: center;
}
</style>
