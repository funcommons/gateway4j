<script setup lang="ts">
defineOptions({ name: 'V2NodePluginPanel' })
/**
 * 节点属性面板共用插件编辑组件：路由节点与网关节点统一复用。
 * - 支持拖拽排序（HTML5 Drag & Drop）
 * - 配置 / 移除 / 启用均采用紧凑功能图标
 * - 卡片下方小灰字展示当前插件的配置参数摘要
 */
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcSkeleton, FcSwitch, FcTag } from '@/components'

export interface NodePluginCard {
  bindingId: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  /** 底层定义行主键（启停接口入参） */
  targetId: string
  /** 插件类型标识（如 rate-limit，供 JSON Schema 表单查询） */
  pluginTypeId?: string | null
  bindingConfig: string
  effectiveConfig?: string
  stage: string | null
}

interface Props {
  title: string
  panelLabel: string
  items: NodePluginCard[]
  loading: boolean
  loadedOnce: boolean
  failed: boolean
  loadFailedText: string
  actionError: string
  emptyText: string
  addText: string
  removeTooltip: string
  canWrite: boolean
  testidPrefix: string
  /** 路由节点显示关闭钮，网关节点隐藏 */
  showClose?: boolean
  /** 面板顶部标题栏（嵌入可折叠分栏时传 false 避免重复标题） */
  showHeader?: boolean
  /** 极简无外框模式（嵌入可折叠分栏时去掉外层卡片阴影与内边距） */
  plain?: boolean
  /** 显示启用/停用开关（网关共享段与路由节点共用） */
  showSwitch?: boolean
  /** 移除按钮 testid 后缀（兼容 rpp-unbind-* / scp-remove-*） */
  removeTestidSuffix?: 'unbind' | 'remove'
}

const props = withDefaults(defineProps<Props>(), {
  showClose: false,
  showHeader: true,
  plain: false,
  showSwitch: false,
  removeTestidSuffix: 'remove'
})

const emit = defineEmits<{
  close: []
  retry: []
  add: []
  reorder: [nextBindingIds: string[]]
  config: [card: NodePluginCard]
  remove: [card: NodePluginCard]
  toggle: [card: NodePluginCard]
  enable: [card: NodePluginCard]
}>()

const { t } = useI18n()
const pfx = computed(() => props.testidPrefix || 'npp')

function bypassCountOf(card: NodePluginCard): number {
  const raw = card.effectiveConfig || card.bindingConfig
  if (!raw || !raw.includes('bypassRules')) return 0
  try {
    const parsed = JSON.parse(raw) as Record<string, any>
    if (!Array.isArray(parsed?.bypassRules)) return 0
    return parsed.bypassRules.filter(
      (r: any) => r && r.enabled !== false && Array.isArray(r.conditions) && r.conditions.length > 0
    ).length
  } catch {
    return 0
  }
}

// ── 拖拽排序 ─────────────────────────────────────────────────────────────
const dragIndex = ref<number | null>(null)
const dragOverIndex = ref<number | null>(null)

function onDragStart(index: number, e: DragEvent) {
  if (!props.canWrite) return
  dragIndex.value = index
  if (e.dataTransfer) {
    e.dataTransfer.effectAllowed = 'move'
    e.dataTransfer.setData('text/plain', props.items[index]?.bindingId ?? String(index))
  }
}

function onDragOver(index: number, e: DragEvent) {
  if (!props.canWrite || dragIndex.value == null) return
  e.preventDefault()
  if (e.dataTransfer) e.dataTransfer.dropEffect = 'move'
  dragOverIndex.value = index
}

function onDragLeave(index: number) {
  if (dragOverIndex.value === index) dragOverIndex.value = null
}

function onDrop(targetIndex: number, e: DragEvent) {
  e.preventDefault()
  const from = dragIndex.value
  dragIndex.value = null
  dragOverIndex.value = null
  if (!props.canWrite || from == null || from === targetIndex) return
  if (from < 0 || from >= props.items.length || targetIndex < 0 || targetIndex >= props.items.length) return
  const ids = props.items.map((c) => c.bindingId)
  const [moved] = ids.splice(from, 1)
  ids.splice(targetIndex, 0, moved)
  emit('reorder', ids)
}

function onDragEnd() {
  dragIndex.value = null
  dragOverIndex.value = null
}
</script>

<template>
  <div
    class="npp"
    :class="{ 'is-plain': plain }"
    :data-testid="`${pfx}-panel`"
    role="complementary"
    :aria-label="panelLabel"
    @keydown.esc="showClose && emit('close')"
  >
    <div v-if="showHeader" class="npp-head">
      <b class="npp-title" :data-testid="`${pfx}-route-name`" :title="title">{{ title }}</b>
      <span v-if="loadedOnce" class="npp-count" :data-testid="`${pfx}-count`">{{ items.length }}</span>
      <button
        v-if="showClose"
        type="button"
        class="npp-icon-btn"
        :data-testid="`${pfx}-close`"
        :aria-label="t('v2.routePanel.close')"
        :title="t('v2.routePanel.close')"
        @click="emit('close')"
      >
        <FcIcon name="ri-close-line" :size="14" />
      </button>
    </div>

    <div v-if="failed" class="hint-banner is-error" :data-testid="`${pfx}-error`" role="alert">
      <FcIcon name="ri-error-warning-line" :size="14" />
      <span>{{ loadFailedText }}</span>
      <FcButton variant="secondary" size="sm" :data-testid="`${pfx}-retry`" @click="emit('retry')">
        <FcIcon name="ri-refresh-line" :size="13" />
        <span>{{ t('v2.chain.retry') }}</span>
      </FcButton>
    </div>

    <FcSkeleton v-if="loading && !loadedOnce" variant="text" :rows="4" />

    <div v-if="loadedOnce" class="npp-body" :data-testid="`${pfx}-route-segment`">
      <div v-if="actionError" class="hint-banner is-error" :data-testid="`${pfx}-action-error`" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ actionError }}</span>
      </div>

      <p v-if="items.length === 0" class="npp-empty" :data-testid="`${pfx}-route-empty`" role="status">{{ emptyText }}</p>

      <article
        v-for="(card, i) in items"
        :key="card.bindingId"
        class="npp-card"
        :class="{
          'is-disabled': card.status === 'DISABLED',
          'is-draggable': canWrite,
          'is-dragging': dragIndex === i,
          'is-drag-over': dragOverIndex === i && dragIndex !== i
        }"
        :draggable="canWrite"
        :data-state="card.status === 'DISABLED' ? 'disabled' : 'enabled'"
        :data-testid="`${pfx}-card-${card.bindingId}`"
        @dragstart="onDragStart(i, $event)"
        @dragover="onDragOver(i, $event)"
        @dragleave="onDragLeave(i)"
        @drop="onDrop(i, $event)"
        @dragend="onDragEnd"
      >
        <div class="npp-card-top">
          <span v-if="canWrite" class="npp-drag-handle" :data-testid="`${pfx}-drag-${card.bindingId}`" :title="t('v2.chain.dragToSort')">
            <FcIcon name="ri-draggable" :size="13" />
          </span>
          <b class="npp-card-name" :title="card.name">{{ card.name }}</b>
          <FcTag v-if="card.stage" color="gray" size="sm" :data-testid="`${pfx}-stage-${card.bindingId}`">{{ card.stage }}</FcTag>
          <FcTag v-if="bypassCountOf(card) > 0" color="success" size="sm" :data-testid="`${pfx}-bypass-${card.bindingId}`">
            {{ t('v2.routeTopology.bypassCount', { n: bypassCountOf(card) }) }}
          </FcTag>

          <div v-if="canWrite" class="npp-card-actions">
            <span
              v-if="showSwitch"
              class="npp-switch"
              :data-testid="`${pfx}-switch-${card.targetId}`"
              @click.stop="emit('toggle', card)"
            >
              <FcSwitch
                :model-value="card.status !== 'DISABLED'"
                size="small"
                :aria-label="t('v2.chain.switchAria', { name: card.name })"
              />
            </span>
            <button
              v-else-if="card.status === 'DISABLED'"
              type="button"
              class="npp-icon-btn"
              :data-testid="`${pfx}-enable-${card.bindingId}`"
              :title="t('common.enable')"
              :aria-label="t('common.enable')"
              @click.stop="emit('enable', card)"
            >
              <FcIcon name="ri-play-circle-line" :size="14" />
            </button>
            <button
              type="button"
              class="npp-icon-btn"
              :data-testid="`${pfx}-placecfg-${card.bindingId}`"
              :title="t('v2.chain.placeCfg')"
              :aria-label="t('v2.chain.placeCfg')"
              @click.stop="emit('config', card)"
            >
              <FcIcon name="ri-settings-3-line" :size="14" />
            </button>
            <button
              type="button"
              class="npp-icon-btn is-danger"
              :data-testid="`${pfx}-${removeTestidSuffix}-${card.bindingId}`"
              :title="removeTooltip"
              :aria-label="removeTooltip"
              @click.stop="emit('remove', card)"
            >
              <FcIcon name="ri-delete-bin-line" :size="14" />
            </button>
          </div>
        </div>
      </article>

      <button v-if="canWrite" type="button" class="npp-add" :data-testid="`${pfx}-add`" @click="emit('add')">
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ addText }}</span>
      </button>
    </div>
  </div>
</template>

<style scoped lang="scss">
.npp {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
  padding: 12px 14px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);

  &.is-plain {
    padding: 0;
    background: transparent;
    border: none;
    border-radius: 0;
    box-shadow: none;
  }
}
.npp :deep(:focus-visible) {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.npp-head {
  display: flex;
  align-items: center;
  gap: 6px;
}
.npp-title {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}
.npp-count {
  flex: none;
  padding: 1px 7px;
  font-size: 11px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  font-variant-numeric: tabular-nums;
}

.hint-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-md);

  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

.npp-body {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.npp-empty {
  margin: 0;
  padding: 14px 10px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
  background: var(--app-bg-muted);
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
}

.npp-card {
  padding: 7px 9px;
  background: var(--app-bg-card);
  border: none;
  border-radius: var(--app-radius-md);
  transition: background-color 0.15s ease, opacity 0.15s ease, box-shadow 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
  }
  &.is-draggable {
    cursor: grab;
  }
  &.is-dragging {
    opacity: 0.45;
    cursor: grabbing;
  }
  &.is-drag-over {
    box-shadow: 0 -2px 0 0 var(--app-primary);
  }
  &.is-disabled {
    background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
    .npp-card-name {
      color: var(--app-text-secondary);
    }
  }
}

.npp-card-top {
  display: flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
}
.npp-drag-handle {
  flex: none;
  display: inline-flex;
  align-items: center;
  color: var(--app-text-quaternary);
  cursor: grab;
}
.npp-card-name {
  flex: 1;
  min-width: 3em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}
.npp-card-actions {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 2px;
  margin-left: auto;
}
.npp-switch {
  flex: none;
  display: inline-flex;
  align-items: center;
  margin-right: 2px;
  cursor: pointer;
}
.npp-icon-btn {
  flex: none;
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
  transition: background-color 0.15s ease, color 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
    color: var(--app-text);
  }
  &.is-danger:hover {
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    color: var(--app-color-danger);
  }
}

.npp-add {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 7px;
  width: 100%;
  font-size: 12px;
  color: var(--app-text-tertiary);
  background: transparent;
  text-align: center;
  cursor: pointer;
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);

  &:hover {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}
</style>
