<script setup lang="ts">defineOptions({ name: 'FcSidePanel' })
/**
 * FcSidePanel — 侧边面板的通用壳.
 *
 * 支持四向 (rtl / ltr / ttb / btt), 默认右侧.
 *
 * 桌面 (≥768px): 渲染为 FcSection 卡片, 默认 width=280, 内部 section body 滚动.
 * 手机 (<768px): 不占布局, 渲染对应角的 FAB; 点击 FAB 打开 el-drawer.
 *   抽屉宽度复用 width prop (而非独立 size); el-drawer 去 header; 内部 FcSection
 *   透明化 (border/shadow/radius/bg 全 neutralize), 让 el-drawer 当唯一外框.
 */
import { computed, onBeforeUnmount, ref, watch } from 'vue'
import FcSection from '../section/FcSection.vue'
import FcDrawer from '../overlay/FcDrawer.vue'
import { useResponsive } from '../utils'

export interface FcSidePanelProps {
  /** 桌面端宽度 / 抽屉宽度. 数字按 px, 字符串原样传给 CSS. 默认 280px. */
  width?: string | number
  /** 浮动按钮图标 class (remix-icon). 默认侧拉门图标. */
  fabIcon?: string
  /** 抽屉标题 (用于 FAB title 属性; el-drawer header 已去掉). */
  drawerTitle?: string
  /** 抽屉滑入方向. 默认 'rtl' (右侧). */
  drawerDirection?: 'rtl' | 'ltr' | 'ttb' | 'btt'
  /** 桌面端是否允许拖拽边栏调整宽度 (支持 rtl 左边拖 / ltr 右边拖，双击重置). 默认 false. */
  resizable?: boolean
  /** 拖拽最小宽度 (px). 默认 220. */
  minWidth?: number
  /** 拖拽最大宽度 (px). 默认 520. */
  maxWidth?: number
}

const props = withDefaults(defineProps<FcSidePanelProps>(), {
  width: 280,
  fabIcon: 'ri-side-bar-fill',
  drawerTitle: '',
  drawerDirection: 'rtl',
  resizable: false,
  minWidth: 220,
  maxWidth: 520,
})

const emit = defineEmits<{
  'update:width': [width: number]
}>()

const { isMobile } = useResponsive()
const drawerOpen = defineModel<boolean>('open', { default: false })

function parseNumericWidth(w: string | number): number {
  if (typeof w === 'number') return w
  const parsed = parseFloat(w)
  return Number.isFinite(parsed) ? parsed : 280
}

const initialPx = parseNumericWidth(props.width)
const innerWidthPx = ref<number>(initialPx)

watch(() => props.width, (w) => {
  innerWidthPx.value = parseNumericWidth(w)
})

const widthValue = computed(() => {
  if (props.resizable) return `${innerWidthPx.value}px`
  return typeof props.width === 'number' ? `${props.width}px` : props.width
})

const canResize = computed(() =>
  props.resizable && !isMobile.value && (props.drawerDirection === 'rtl' || props.drawerDirection === 'ltr'),
)

const isDragging = ref(false)
let dragStartX = 0
let dragStartWidth = 0

function onDragStart(e: MouseEvent) {
  if (!canResize.value) return
  e.preventDefault()
  isDragging.value = true
  dragStartX = e.clientX
  dragStartWidth = innerWidthPx.value
  document.body.style.cursor = 'col-resize'
  document.body.style.userSelect = 'none'
  window.addEventListener('mousemove', onDragMove)
  window.addEventListener('mouseup', onDragEnd)
}

function onDragMove(e: MouseEvent) {
  if (!isDragging.value) return
  const rawDelta = e.clientX - dragStartX
  const delta = props.drawerDirection === 'rtl' ? -rawDelta : rawDelta
  const next = Math.max(props.minWidth, Math.min(props.maxWidth, Math.round(dragStartWidth + delta)))
  innerWidthPx.value = next
  emit('update:width', next)
}

function onDragEnd() {
  isDragging.value = false
  document.body.style.cursor = ''
  document.body.style.userSelect = ''
  window.removeEventListener('mousemove', onDragMove)
  window.removeEventListener('mouseup', onDragEnd)
}

function onResetWidth() {
  innerWidthPx.value = initialPx
  emit('update:width', initialPx)
}

onBeforeUnmount(() => {
  window.removeEventListener('mousemove', onDragMove)
  window.removeEventListener('mouseup', onDragEnd)
})
</script>

<template>
  <!-- 桌面: 固定宽度侧边卡片, 内部滚动, 可选拖拽调宽 -->
  <FcSection
    v-if="!isMobile"
    class="fc-side-panel"
    :class="{ 'is-resizable': canResize, 'is-dragging': isDragging }"
    :style="{ width: widthValue }"
  >
    <div
      v-if="canResize"
      class="fc-side-panel__resize"
      :class="`edge-${drawerDirection === 'rtl' ? 'left' : 'right'}`"
      title="Drag to resize / double-click to reset"
      @mousedown="onDragStart"
      @dblclick="onResetWidth"
    />
    <slot />
  </FcSection>

  <!-- 手机: 浮动按钮 + 抽屉 -->
  <template v-else>
    <button
      class="fc-side-panel-fab"
      :title="drawerTitle"
      @click="drawerOpen = true"
    >
      <i :class="fabIcon" />
    </button>
    <FcDrawer
      v-model:open="drawerOpen"
      :with-header="false"
      :direction="drawerDirection"
      :size="widthValue"
      padding="none"
      drawer-class="fc-side-panel-drawer"
    >
      <FcSection class="fc-side-panel-drawer-body">
        <!-- 对应角自定义关闭按钮 (el-drawer header 已去) -->
        <button
          class="fc-side-panel-close"
          :title="drawerTitle"
          @click="drawerOpen = false"
        >
          <i class="ri-close-line" />
        </button>
        <slot />
      </FcSection>
    </FcDrawer>
  </template>
</template>

<style scoped lang="scss" src="./FcSidePanel.styles.scss"></style>

<style>
.fc-side-panel-drawer .el-drawer__body {
  padding: 0;
}
/* 抽屉圆角: 只去掉贴屏幕边那一侧的圆角, 保留面向内容那一侧.
   direction=rtl: 右贴边 → 去掉右上/右下; 左上/左下保留.
   direction=ltr: 左贴边 → 去掉左上/左下; 右上/右下保留.
   direction=ttb: 上贴边 → 去掉左上/右上; 左下/右下保留.
   direction=btt: 下贴边 → 去掉左下/右下; 左上/右上保留. */
.fc-side-panel-drawer.el-drawer {
  border-radius: 8px !important;
}
.fc-side-panel-drawer.rtl {
  border-top-right-radius: 0 !important;
  border-bottom-right-radius: 0 !important;
}
.fc-side-panel-drawer.ltr {
  border-top-left-radius: 0 !important;
  border-bottom-left-radius: 0 !important;
}
.fc-side-panel-drawer.ttb {
  border-top-left-radius: 0 !important;
  border-top-right-radius: 0 !important;
}
.fc-side-panel-drawer.btt {
  border-bottom-left-radius: 0 !important;
  border-bottom-right-radius: 0 !important;
}
</style>
