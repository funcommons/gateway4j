<template>
  <Teleport to="body">
    <div v-if="visible" class="fc-menu-backdrop" @click="emit('close')" @contextmenu.prevent="emit('close')">
      <div
        ref="menuRef"
        class="fc-menu"
        role="menu"
        :style="{ left: clampedPos.x + 'px', top: clampedPos.y + 'px' }"
        @click.stop
      >
        <button
          v-for="(item, idx) in items"
          :key="item.value"
          type="button"
          role="menuitem"
          class="fc-menu-item"
          :class="{ danger: item.danger, disabled: item.disabled, 'is-focused': activeIndex === idx }"
          :disabled="item.disabled"
          @mouseenter="activeIndex = item.disabled ? -1 : idx"
          @click="onSelect(item)"
        >
          <i v-if="item.icon" :class="item.icon" />
          <span>{{ item.label }}</span>
        </button>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
import { nextTick, onBeforeUnmount, ref, watch } from 'vue'

defineOptions({ name: 'FcContextMenu' })

export interface MenuItem {
  /** 唯一值, select 事件回传 */
  value: string
  /** 显示文本 (调用方负责 i18n) */
  label: string
  /** RemixIcon / Element Icon 等 class 名 */
  icon?: string
  /** 危险项 (删除等) 红色高亮 */
  danger?: boolean
  /** 禁用态 */
  disabled?: boolean
}

export interface FcContextMenuProps {
  visible: boolean
  pos: { x: number; y: number }
  items: MenuItem[]
}

const props = defineProps<FcContextMenuProps>()

const emit = defineEmits<{
  /** 选中某项 */
  select: [value: string]
  /** 关闭 (点 backdrop / 选中后自动 / Esc) */
  close: []
}>()

const menuRef = ref<HTMLElement | null>(null)
const clampedPos = ref({ x: props.pos.x, y: props.pos.y })
const activeIndex = ref(-1)

function updateClampedPos() {
  const margin = 8
  const rawX = props.pos.x
  const rawY = props.pos.y
  const el = menuRef.value
  if (!el || typeof window === 'undefined') {
    clampedPos.value = { x: rawX, y: rawY }
    return
  }
  const rect = el.getBoundingClientRect()
  const maxX = Math.max(margin, window.innerWidth - rect.width - margin)
  const maxY = Math.max(margin, window.innerHeight - rect.height - margin)
  clampedPos.value = {
    x: Math.min(Math.max(margin, rawX), maxX),
    y: Math.min(Math.max(margin, rawY), maxY),
  }
}

function moveActive(step: 1 | -1) {
  const len = props.items.length
  if (!len) return
  let next = activeIndex.value
  for (let i = 0; i < len; i++) {
    next = (next + step + len) % len
    if (!props.items[next]?.disabled) {
      activeIndex.value = next
      return
    }
  }
}

function onKeydown(e: KeyboardEvent) {
  if (!props.visible) return
  if (e.key === 'Escape') {
    e.preventDefault()
    emit('close')
  } else if (e.key === 'ArrowDown') {
    e.preventDefault()
    moveActive(1)
  } else if (e.key === 'ArrowUp') {
    e.preventDefault()
    moveActive(-1)
  } else if (e.key === 'Enter' && activeIndex.value >= 0) {
    e.preventDefault()
    const target = props.items[activeIndex.value]
    if (target) onSelect(target)
  }
}

watch(
  () => [props.visible, props.pos.x, props.pos.y] as const,
  async ([vis]) => {
    clampedPos.value = { x: props.pos.x, y: props.pos.y }
    if (vis) {
      activeIndex.value = props.items.findIndex(i => !i.disabled)
      document.addEventListener('keydown', onKeydown)
      await nextTick()
      updateClampedPos()
    } else {
      activeIndex.value = -1
      document.removeEventListener('keydown', onKeydown)
    }
  },
  { immediate: true },
)

onBeforeUnmount(() => {
  document.removeEventListener('keydown', onKeydown)
})

function onSelect(item: MenuItem) {
  if (item.disabled) return
  emit('select', item.value)
  emit('close')
}
</script>

<style scoped lang="scss">
.fc-menu-backdrop {
  position: fixed;
  inset: 0;
  z-index: 999;
}

.fc-menu {
  position: fixed;
  z-index: 1000;
  min-width: 160px;
  padding: 4px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-separator);
  border-radius: var(--radius-md);
  box-shadow: var(--app-shadow-lg, 0 8px 32px rgba(0, 0, 0, 0.15));
  backdrop-filter: blur(8px);
}

.fc-menu-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 8px 12px;
  border: none;
  background: transparent;
  color: var(--app-text-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  border-radius: var(--radius-sm);
  transition: background 0.1s;

  i {
    font-size: 16px;
    color: var(--app-text-tertiary);
  }

  &:hover:not(:disabled),
  &.is-focused:not(:disabled) {
    background: var(--app-bg-page);
    i {
      color: var(--app-primary);
    }
  }

  &.disabled,
  &:disabled {
    opacity: 0.5;
    cursor: not-allowed;
  }

  &.danger {
    color: var(--app-color-danger, #ff3b30);
    i {
      color: var(--app-color-danger, #ff3b30);
    }
    &:hover:not(:disabled) {
      background: color-mix(in srgb, var(--app-color-danger, #ff3b30) 8%, transparent);
    }
  }
}
</style>
