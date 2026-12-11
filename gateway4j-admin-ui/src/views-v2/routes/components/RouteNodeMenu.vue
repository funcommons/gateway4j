<template>
  <!-- S27-F2a route node context menu (pure presentation; viewport-clamped, keyboard
       accessible; entries come from buildRouteMenu, execution lives in the wiring ticket) -->
  <Teleport to="body">
    <div v-if="open" class="rnm-backdrop" @click="emit('close')" @contextmenu.prevent="emit('close')">
      <div ref="menuRef" class="rnm-menu" role="menu" :style="menuStyle" @click.stop>
        <button
          v-for="item in visibleItems"
          :key="item.key"
          type="button"
          class="rnm-item"
          :class="{ danger: item.danger }"
          role="menuitem"
          tabindex="-1"
          :data-testid="`rt-menu-${item.key}`"
          @click="onSelect(item.key)"
        >
          <FcIcon :name="item.icon" :size="14" />
          <span>{{ t(item.labelKey) }}</span>
        </button>
      </div>
    </div>
  </Teleport>
</template>

<script setup lang="ts">
defineOptions({ name: 'RouteNodeMenu' })
/**
 * S27-F2a：路由节点右键菜单（纯展示）——条目由 routeMenu.buildRouteMenu 给出（显隐已与
 * 列表页逐项对齐），本组件只管浮层呈现与交互；操作执行归接线票（select(key) 原样回传）。
 *
 * 为什么不复用 FcContextMenu：其条目模型是「文本 label + icon class」，缺本票硬要求——
 * Esc 关闭（注释声称有、实现没有）/ 打开焦点落第一项 / 上下方向键移动 / role=menu·menuitem /
 * 每项 testid / 视口越界翻转；图标侧它吃 class 名而本仓惯例是 FcIcon name。按票面
 * 「不合用再自写」落地，视觉与令牌口径对齐 FcContextMenu（backdrop + fixed 浮层）。
 *
 * props: { open: boolean; x: number; y: number（视口坐标）; items: RouteMenuItem[] }
 * emits: select(key) / close（选中项双发 select + close，父据此收菜单——FcContextMenu 同款）
 * 行为（测试钉死）：只渲染 visible 条目（testid=rt-menu-<key>、role=menu·menuitem）；
 * 关闭 = 点外（backdrop）/ Esc（document 级）/ 选中；可访问性 = 打开焦点落第一项 +
 * ArrowDown/Up 环形移动 + Enter/Space 原生激活；定位 = open/x/y 变化时测量自身经
 * clampMenuPos 夹取（右/下越界翻贴边距；尺寸未测得不夹）。
 */
import { computed, nextTick, onBeforeUnmount, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcIcon } from '@/components'
import { clampMenuPos, type RouteMenuItem } from './routeMenu'

interface Props {
  /** 是否打开（父侧持有开合状态） */
  open: boolean
  /** 锚点视口坐标（右键事件 clientX/clientY） */
  x: number
  y: number
  /** 条目（buildRouteMenu 产物，含 visible 标志） */
  items: RouteMenuItem[]
}

const props = defineProps<Props>()

const emit = defineEmits<{
  /** 选中某项（key 原样回传） */
  select: [key: string]
  /** 关闭（点外 / Esc / 选中后） */
  close: []
}>()

const { t } = useI18n()

/** 只渲染 visible 条目 */
const visibleItems = computed(() => props.items.filter((i) => i.visible))

// ── 视口越界翻转：测量自身尺寸 → clampMenuPos ──────────────────────────────
const menuRef = ref<HTMLElement | null>(null)
const pos = ref({ x: props.x, y: props.y })

/** 重新定位：尺寸未测得（0）时 clampMenuPos 原样放行（不夹） */
function reposition() {
  const el = menuRef.value
  pos.value = clampMenuPos(
    props.x,
    props.y,
    window.innerWidth,
    window.innerHeight,
    el?.offsetWidth ?? 0,
    el?.offsetHeight ?? 0
  )
}

const menuStyle = computed(() => ({ left: `${pos.value.x}px`, top: `${pos.value.y}px` }))

// ── 焦点管理：打开落第一项；上下方向键在可见项间环形移动 ────────────────────
/** 可见项按钮集合（按 DOM 序） */
function itemButtons(): HTMLElement[] {
  return Array.from(menuRef.value?.querySelectorAll<HTMLButtonElement>('.rnm-item') ?? [])
}

function focusAt(index: number) {
  const buttons = itemButtons()
  if (!buttons.length) return
  const next = ((index % buttons.length) + buttons.length) % buttons.length
  buttons[next]?.focus()
}

/** document 级键盘处理：Esc 关闭；ArrowDown/ArrowUp 移动焦点（Enter/Space 走原生按钮激活） */
function onDocKeydown(e: KeyboardEvent) {
  if (!props.open) return
  if (e.key === 'Escape') {
    e.preventDefault()
    emit('close')
    return
  }
  if (e.key === 'ArrowDown' || e.key === 'ArrowUp') {
    e.preventDefault()
    const buttons = itemButtons()
    const cur = buttons.indexOf(document.activeElement as HTMLElement)
    const delta = e.key === 'ArrowDown' ? 1 : -1
    focusAt(cur < 0 ? 0 : cur + delta)
  }
}

/** 选中项：双发 select + close（父据此收菜单并分发动作） */
function onSelect(key: string) {
  emit('select', key)
  emit('close')
}

// open 翻 true → 先渲染再定位 + 焦点落第一项；x/y 变化（父不关直接换锚点）→ 重新夹取
watch(
  () => props.open,
  (open) => {
    void nextTick(() => {
      reposition()
      if (open) focusAt(0)
    })
  },
  { immediate: true }
)
watch(
  () => [props.x, props.y] as const,
  () => {
    void nextTick(reposition)
  }
)

onMounted(() => document.addEventListener('keydown', onDocKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onDocKeydown))
</script>

<style scoped lang="scss">
/* S27-F2a context menu: token-driven, visuals aligned with FcContextMenu */
.rnm-backdrop {
  position: fixed;
  inset: 0;
  z-index: 999;
}

.rnm-menu {
  position: fixed;
  z-index: 1000;
  min-width: 168px;
  max-width: 260px;
  padding: 4px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-lg);
  backdrop-filter: blur(8px);
}

.rnm-item {
  display: flex;
  align-items: center;
  gap: 8px;
  width: 100%;
  padding: 7px 10px;
  border: none;
  background: transparent;
  color: var(--app-text-primary);
  font-size: 13px;
  text-align: left;
  cursor: pointer;
  border-radius: var(--app-radius-sm);
  transition: background 0.1s;

  i,
  svg {
    flex: none;
    color: var(--app-text-tertiary);
  }

  &:focus,
  &:hover {
    background: var(--app-bg-page);
    outline: none;

    i,
    svg {
      color: var(--app-accent-text);
    }
  }

  &.danger {
    color: var(--app-color-danger);

    i,
    svg {
      color: var(--app-color-danger);
    }

    &:hover,
    &:focus {
      background: color-mix(in srgb, var(--app-color-danger) 8%, transparent);
    }
  }
}
</style>
