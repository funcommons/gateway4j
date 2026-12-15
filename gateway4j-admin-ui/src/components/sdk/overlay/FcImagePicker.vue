<template>
  <FcPicker
    ref="pickerRef"
    :title="dialogTitle"
    :dialog-width="dialogWidth"
    :dialog-height="dialogHeight"
    :is-mobile="isMobile"
    :trigger-action="'none'"
    :disabled="disabled"
    :draggable="true"
    :resizable="true"
    :close-on-click-modal="false"
    append-to-body
    @context-menu="onContextMenu"
  >
    <!-- 触发器 -->
    <template #trigger>
      <input ref="fileInputEl" type="file" :accept="acceptAttr" :multiple="multiple" hidden @change="handleFileSelect" />

      <!-- Inline 槽位 -->
      <div
        v-if="mode === 'inline'"
        class="fc-image-picker__slot"
        :style="{ width: width + 'px', height: height + 'px' }"
        @mouseenter="isHovered = true"
        @mouseleave="isHovered = false"
      >
        <div
          v-if="modelValue"
          class="fc-image-picker__preview"
          :class="['shape-' + shape, { 'cover-mode': coverMenu }]"
          @click.stop="previewVisible = true"
          @dragover.prevent="isDragOver = true"
          @dragleave.prevent="isDragOver = false"
          @drop="handleDrop"
        >
          <img loading="lazy" :src="modelValue" class="fc-image-picker__img" draggable="false" :style="{ borderRadius: shape === 'circle' ? '50%' : 'var(--radius-md)' }" />
        </div>

        <div
          v-else
          class="fc-image-picker__empty"
          :class="['shape-' + shape, { 'drag-over': isDragOver }]"
          @click="triggerUpload"
          @dragover.prevent="isDragOver = true"
          @dragleave.prevent="isDragOver = false"
          @drop="handleDrop"
        >
          <div v-if="isUploading" class="fc-image-picker__loading">
            <i class="ri-loader-4-line spinning" />
            <span>{{ t('common.uploading') }}</span>
          </div>
          <template v-else>
            <i class="ri-add-line" />
            <span>{{ placeholder }}</span>
          </template>
        </div>

        <!-- 上工具栏 (右上角, hover 时显示): 仅删除 (预览改由点击图片触发) -->
        <div v-if="modelValue" class="fc-image-picker__top-bar">
          <el-tooltip :content="t('menu.delete')" placement="top" :show-after="300">
            <button class="bar-btn danger" @click.stop="clearImage">
              <i class="ri-delete-bin-line" />
            </button>
          </el-tooltip>
        </div>

        <!-- 下工具栏 (右下角, hover 时显示, 与右上删除对称): 仅无图时显示 -->
        <div v-if="!modelValue" class="fc-image-picker__cover-menu">
          <el-tooltip v-if="pasteEnabled" :content="t('menu.paste')" placement="top" :show-after="300">
            <button class="cover-btn" @click.stop="onPasteClick">
              <i class="ri-clipboard-line" />
            </button>
          </el-tooltip>
          <el-tooltip :content="t('menu.more')" placement="top" :show-after="300">
            <button class="cover-btn" @click.stop="openMorePanel">
              <i class="ri-more-fill" />
            </button>
          </el-tooltip>
        </div>
      </div>

      <!-- Popover 模式触发器 -->
      <div
        v-else
        class="fc-image-picker__popover-trigger"
        @click="onSlotClick"
        @mouseenter="isHovered = true"
        @mouseleave="isHovered = false"
      >
        <slot name="trigger">
          <el-button :icon="UploadIcon">{{ placeholder }}</el-button>
        </slot>
      </div>
    </template>

    <!-- popup panel: 内部 tabs (upload / url / recent) -->
    <template #panel>
      <div class="fc-image-picker__panel">
        <!-- Tab 栏 (el-tabs, 仅用其 nav 做 source 切换) -->
        <el-tabs v-model="activeSource" class="fc-image-picker__tabs">
          <el-tab-pane
            v-for="src in visibleSources"
            :key="src.value"
            :name="src.value"
          >
            <template #label>
              <span class="fc-image-picker__tab-label">
                <i :class="src.icon" />
                <span>{{ src.label }}</span>
              </span>
            </template>
          </el-tab-pane>
        </el-tabs>

        <!-- 内容区 -->
        <div class="fc-image-picker__content">
          <!-- 上传 tab: 暂存已上传图片, 多选后点确定生效 (不立即关窗) -->
          <div v-if="activeSource === 'upload'" class="fc-image-picker__upload-zone">
            <!-- 空状态: drop zone + 左下粘贴按钮 -->
            <div
              v-if="pendingUploads.length === 0"
              class="fc-image-picker__upload-empty"
              :class="{ 'drag-over': isDragOver }"
              @dragover.prevent="isDragOver = true"
              @dragleave.prevent="isDragOver = false"
              @drop.prevent="handleDrop"
            >
              <div class="fc-image-picker__upload-empty-body" @click="triggerUpload">
                <i class="ri-upload-cloud-2-line fc-image-picker__upload-icon" />
                <p>{{ t('upload.hint') }}</p>
                <p class="fc-image-picker__upload-subhint">{{ multiHint }}</p>
              </div>
              <div class="fc-image-picker__upload-empty-footer">
                <el-button
                  v-if="pasteEnabled"
                  :disabled="isUploading"
                  @click="onPasteClick"
                >
                  <i class="ri-clipboard-line" />
                  <span>{{ t('menu.paste') }}</span>
                </el-button>
              </div>
            </div>
            <!-- 有暂存: thumbnail grid + 粘贴按钮 (始终可见) -->
            <div v-else class="fc-image-picker__upload-pending">
              <div class="fc-image-picker__upload-grid">
                <div
                  v-for="url in pendingUploads"
                  :key="url"
                  class="fc-image-picker__upload-card"
                  :class="{ selected: isSelected(url) }"
                  @click="onPendingToggle(url)"
                >
                  <img :src="url" />
                  <div v-if="isSelected(url)" class="fc-image-picker__recent-check">
                    <i class="ri-check-line" />
                  </div>
                </div>
                <!-- 添加更多按钮 -->
                <div class="fc-image-picker__upload-add" @click="triggerUpload">
                  <i class="ri-add-line" />
                </div>
              </div>
              <div class="fc-image-picker__upload-footer">
                <el-button
                  v-if="pasteEnabled"
                  :disabled="isUploading"
                  @click="onPasteClick"
                >
                  <i class="ri-clipboard-line" />
                  <span>{{ t('menu.paste') }}</span>
                </el-button>
              </div>
            </div>
          </div>

          <!-- URL tab -->
          <div v-else-if="activeSource === 'url'" class="fc-image-picker__url-zone">
            <el-input
              v-model="urlInput"
              :placeholder="t('url.placeholder')"
              clearable
              @keyup.enter.exact="confirmUrl"
            />
            <el-button style="margin-top: 8px" :disabled="!urlInput.trim()" @click="confirmUrl">
              {{ t('common.confirm') }}
            </el-button>
          </div>

          <!-- 最近使用 tab -->
          <div v-else-if="activeSource === 'recent'" class="fc-image-picker__recent-zone">
            <div v-if="recentImages.length === 0" class="fc-image-picker__empty-hint">
              {{ t('recent.empty') }}
            </div>
            <div v-else class="fc-image-picker__recent-grid">
              <div
                v-for="(url, i) in recentImages"
                :key="i"
                class="fc-image-picker__recent-item"
                :class="{ selected: isSelected(url) }"
                @click="onRecentClick(url)"
              >
                <img loading="lazy" :src="url" :alt="`recent-${i}`" />
                <div v-if="isSelected(url)" class="fc-image-picker__recent-check">
                  <i class="ri-check-line" />
                </div>
                <button
                  class="fc-image-picker__recent-remove"
                  :title="t('recent.remove')"
                  @click.stop="removeRecent(url)"
                >
                  <i class="ri-close-line" />
                </button>
              </div>
            </div>
          </div>

          <!-- 外部来源 slot -->
          <div v-else class="fc-image-picker__custom-zone">
            <slot
              :name="`source-${activeSource}`"
              :select="onSlotSelect"
              :multiple="props.multiple"
              :toggle="onSlotToggle"
              :is-selected="isSelected"
              :selected-count="selectedList.length"
            />
          </div>
        </div>

        <!-- 底部 -->
        <div class="fc-image-picker__footer">
          <span v-if="multiple && selectedList.length > 0" class="fc-image-picker__footer-tip">
            {{ t('upload.selectedHint', { n: selectedList.length }) }}
          </span>
          <div class="fc-image-picker__footer-actions">
            <el-button v-if="multiple && selectedList.length > 0" text @click="clearSelection">
              {{ t('common.clear') }}
            </el-button>
            <el-button
              v-if="multiple"
              type="primary"
              :disabled="selectedList.length === 0"
              @click="confirmMulti"
            >
              {{ t('common.confirm') }}{{ selectedList.length > 0 ? ` (${selectedList.length})` : '' }}
            </el-button>
            <el-button text @click="closePanel">
              {{ t('common.close') }}
            </el-button>
          </div>
        </div>
      </div>
    </template>

    <!-- 右键菜单 (桌面) -->
    <template #context-menu="{ pos, close: closeCtx, open }">
      <FcContextMenu
        :visible="open"
        :pos="pos"
        :items="actionItems"
        @select="onContextSelect"
        @close="closeCtx"
      />
    </template>

    <!-- 手机 action sheet -->
    <template #action-sheet="{ close: closeSheet }">
      <div class="fc-image-picker__action-sheet">
        <button
          v-for="item in actionItems"
          :key="item.value"
          class="fc-image-picker__action-item"
          :class="{ danger: item.danger }"
          @click="onContextSelect(item.value); closeSheet()"
        >
          <i :class="item.icon" />
          <span>{{ item.label }}</span>
        </button>
        <button class="fc-image-picker__action-item cancel" @click="closeSheet">
          <span>{{ t('menu.cancel') }}</span>
        </button>
      </div>
    </template>
  </FcPicker>

  <!-- 预览: 全屏查看当前图 -->
  <el-image-viewer
    v-if="previewVisible && modelValue"
    :url-list="[modelValue]"
    @close="previewVisible = false"
  />
</template>

<script lang="ts">
export type { FcImagePickerProps, FcImagePickerServerConfig } from './FcImagePicker.types'
</script>

<script setup lang="ts">
/**
 * FcImagePicker — 通用图片选择器 (SDK).
 *
 * 零业务依赖:
 *  - 文件验证/转换/缩放在 SDK 内部完成
 *  - 上传逻辑由 upload prop 提供 (业务 wrapper 调 @/api/oss)
 *  - 最近图片通过 recentStorageKey 启用 (内部用 useRecentImages 走 localStorage)
 *  - i18n 通过 t prop 提供 (默认英文)
 *
 * 用法 (典型 - 业务 wrapper):
 *   <FcImagePicker
 *     v-model="url"
 *     :upload="uploadImage"  // 业务: 调 @/api/oss
 *     :t="t"                  // vue-i18n 的 t
 *     :recent-storage-key="'app:recent'"
 *   />
 */
import { ref, computed, h, onUnmounted, reactive } from 'vue'
import FcPicker from './FcPicker.vue'
import FcContextMenu, { type MenuItem } from './FcContextMenu.vue'
import { convertImage, downscaleToMaxEdge, useRecentProvider, createLocalStorageRecentProvider, useResponsive, useEventListener, type RecentProvider } from '../utils'
import { serverUpload } from './imagePickerServerUpload'
import { useImagePickerI18n } from './useImagePickerI18n'
import type { FcImagePickerProps } from './FcImagePicker.types'

defineOptions({ name: 'FcImagePicker' })

// 内联最小 logger (替代 @/utils/logger, 消除 SDK 外部依赖)
// 只用 warn/error 两个方法; 等价于 console 原生输出, 无 dev-only gating.
const logger = {
  warn: (...args: unknown[]) => console.warn(...args),
  error: (...args: unknown[]) => console.error(...args),
}

const props = withDefaults(defineProps<FcImagePickerProps>(), {
  mode: 'inline',
  shape: 'rect',
  width: 100,
  height: 100,
  placeholder: '',
  disabled: false,
  coverMenu: false,
  clickAction: 'upload',
  allowedTypes: () => ['image/jpeg', 'image/png', 'image/webp', 'image/gif'],
  maxSize: 10,
  showSources: () => ['upload', 'url', 'recent'],
  defaultTab: 'recent',
  sourceLabels: () => ({}),
  sourceIcons: () => ({}),
  pasteEnabled: true,
  multiple: false,
  convertFormat: 'webp',
  maxEdge: 4096,
  blobMode: false,
  urlMode: 'reference',
  sameOriginPath: () => [],
  dialogWidth: 840,
  dialogHeight: 720,
  dialogTitle: '',
  t: undefined,
  recentStorageKey: undefined,
  upload: undefined,
  server: undefined,
})

const emit = defineEmits<{
  'update:modelValue': [url: string | null]
  select: [url: string]
  multi: [urls: string[]]
  uploading: [isUploading: boolean]
  error: [message: string]
}>()

const pickerRef = ref<InstanceType<typeof FcPicker> | null>(null)
const fileInputEl = ref<HTMLInputElement | null>(null)
const isUploading = ref(false)
const isDragOver = ref(false)
const isHovered = ref(false)
const previewVisible = ref(false)
const urlInput = ref('')
const activeSource = ref(props.defaultTab)
const ctxPos = ref({ x: 0, y: 0 })

const { t, labelOf, iconOf } = useImagePickerI18n(props)

const UploadIcon = { render: () => h('i', { class: 'ri-upload-2-line' }) }
const { isMobile } = useResponsive()

// ========== Recent images (业务可注入 backend) ==========
// 优先级: recentProvider prop > recentStorageKey (localStorage) > 默认 localStorage key
const recentProvider = computed<RecentProvider<string>>(
  () => props.recentProvider
    ?? createLocalStorageRecentProvider<string>(props.recentStorageKey ?? 'fc-image-picker:recent'),
)
const { items: recentImages, add: addToRecent, remove: removeFromRecent, clear: clearRecentImages, getAll: getRecentImages } = useRecentProvider<string>(recentProvider.value, 12)

// ========== Upload pipeline: props.upload > serverUpload(server) > blobMode ==========
/**
 * 最终 upload 函数:
 *  1. props.upload (业务自定义) — 优先
 *  2. serverUpload (server 配置驱动)
 *  3. null (blobMode 兜底, 由 processToUrl 处理)
 */
const effectiveUpload = computed<((file: File) => Promise<string>) | null>(() => {
  if (props.upload) return props.upload
  if (props.server) return (f: File) => serverUpload(f, props.server!)
  return null
})

const acceptAttr = computed(() => props.accept || props.allowedTypes.join(','))
const typeLabels = computed(() => props.allowedTypes.map(t => (t.split('/')[1] || 'img').toUpperCase()).join(' / '))
const multiHint = computed(() => t('upload.dropHint') + ` (${typeLabels.value}, ≤${props.maxSize}MB)`)

// ========== Sources & action items ==========
const visibleSources = computed(() => {
  const srcs: Array<{ value: string; icon: string; label: string }> = []
  for (const s of props.showSources) {
    if (s === 'upload' || s === 'url') {
      srcs.push({ value: s, icon: iconOf(s), label: labelOf(s) })
    } else if (s === 'recent' && props.recentStorageKey) {
      srcs.push({ value: s, icon: iconOf(s), label: labelOf(s) })
    } else if (s !== 'recent') {
      srcs.push({ value: s, icon: iconOf(s), label: labelOf(s) })
    }
  }
  return srcs
})

const actionItems = computed<MenuItem[]>(() => {
  const items: MenuItem[] = []
  if (props.modelValue) items.push({ value: '_preview', icon: 'ri-eye-line', label: t('menu.preview') })
  if (props.pasteEnabled) items.push({ value: '_paste', icon: 'ri-clipboard-line', label: t('menu.paste') })
  for (const s of props.showSources) {
    items.push({ value: s, icon: iconOf(s), label: labelOf(s) })
  }
  if (props.modelValue) items.push({ value: '_delete', icon: 'ri-delete-bin-line', label: t('menu.delete'), danger: true })
  return items
})

// ========== Multi-select state ==========
const selectedSet = reactive<Set<string>>(new Set())
const selectedList = computed(() => Array.from(selectedSet))
// 上传 tab 暂存 (本对话框会话期内上传的 URL, 关窗 / 确认后清空)
const pendingUploads = ref<string[]>([])
function isSelected(url: string) { return selectedSet.has(url) }
function onRecentClick(url: string) {
  if (!props.multiple) {
    handleSelect(url)
    return
  }
  if (selectedSet.has(url)) selectedSet.delete(url)
  else selectedSet.add(url)
}
function removeRecent(url: string) {
  // 多选模式下同时清掉选中态, 避免 ghost 选中
  selectedSet.delete(url)
  void removeFromRecent(url)
}
function clearSelection() { selectedSet.clear() }

/** 打开 dialog (重置上次选择 + 清空 upload tab 暂存) — 内部统一入口 */
function openPickerDialog() {
  clearSelection()
  pendingUploads.value = []
  pickerRef.value?.openDialog()
}
function confirmMulti() {
  if (selectedList.value.length === 0) return
  emit('multi', selectedList.value)
  pickerRef.value?.closeDialog()
  clearSelection()
}

// ========== Trigger / panel actions ==========
function onSlotClick() {
  if (props.disabled) return
  if (isMobile.value) {
    pickerRef.value?.openActionSheet()
    return
  }
  if (props.clickAction === 'menu') {
    activeSource.value = props.defaultTab
    openPickerDialog()
    return
  }
  triggerUpload()
}
function onContextMenu(pos: { x: number; y: number }) {
  ctxPos.value = pos
}
function openMorePanel() {
  if (props.disabled) return
  activeSource.value = props.defaultTab
  openPickerDialog()
}
function closePanel() { pickerRef.value?.closeDialog() }
function onContextSelect(value: string) {
  if (value === '_preview') previewVisible.value = true
  else if (value === '_paste') onPasteClick()
  else if (value === '_delete') clearImage()
  else openSourceTab(value)
}
function onSlotSelect(url: string) { handleSelect(url) }
/** slot 多选 toggle: 多选模式 toggle selectedSet; 单选模式直接 select */
function onSlotToggle(url: string) {
  if (!props.multiple) {
    handleSelect(url)
    return
  }
  if (selectedSet.has(url)) selectedSet.delete(url)
  else selectedSet.add(url)
}
function openSourceTab(source: string) {
  activeSource.value = source
  if (source === 'upload') triggerUpload()
  else openPickerDialog()
}
function clearImage() { emit('update:modelValue', null) }

// ========== File selection / upload pipeline ==========
function triggerUpload() { fileInputEl.value?.click() }

async function handleFileSelect(e: Event) {
  const input = e.target as HTMLInputElement
  const files = Array.from(input.files || [])
  await processFiles(files)
  input.value = ''
}

async function processFiles(files: File[]) {
  if (files.length === 0) return
  // 判定场景: 多图模式 + dialog 开 + 当前在 upload tab → 暂存 pendingUploads (用户后续点"确定"才 emit)
  //          否则 (单图模式 / 直接点 picker 槽位 / 拖入未开 dialog 等) → 直接 emit, 槽位立刻拿图
  const shouldQueue = props.multiple && (pickerRef.value?.isDialogOpen?.() ?? false) && activeSource.value === 'upload'
  // 多文件: 全部上传完 → queue 或 emit multi
  if (files.length > 1) {
    isUploading.value = true
    emit('uploading', true)
    try {
      const collected: string[] = []
      for (const f of files) {
        try {
          const url = await processToUrl(f)
          if (url) {
            if (shouldQueue) queuePendingUpload(url)
            else collected.push(url)
          }
        } catch (err) {
          logger.warn('[FcImagePicker] one file failed:', err)
        }
      }
      if (!shouldQueue && collected.length > 0) {
        emit('multi', collected)
      }
    } finally {
      isUploading.value = false
      emit('uploading', false)
    }
    return
  }
  // 单文件
  await uploadFile(files[0]!)
}

/** SDK 内部处理: 验证 + 转换 + 缩放 → 然后调用 props.upload 拿 URL */
async function processToUrl(file: File): Promise<string | null> {
  if (!props.allowedTypes.includes(file.type)) {
    emit('error', `Invalid format: ${file.type}`)
    return null
  }
  const sizeMB = file.size / 1024 / 1024
  if (sizeMB > props.maxSize) {
    emit('error', `File too large: ${sizeMB.toFixed(1)}MB (max ${props.maxSize}MB)`)
    return null
  }
  let blob: Blob = file
  let name = file.name
  const target = props.convertFormat
  if (target) {
    const targetMime = target === 'webp' ? 'image/webp' : target === 'png' ? 'image/png' : 'image/jpeg'
    if (file.type !== targetMime) {
      blob = await convertImage(file, targetMime)
      const ext = target === 'jpg' ? 'jpg' : target
      name = file.name.replace(/\.[^.]+$/, '') + '.' + ext
    }
  }
  const edge = props.maxEdge
  if (edge && edge > 0) {
    const scaled = await downscaleToMaxEdge(blob, edge)
    if (scaled !== blob) blob = scaled
  }
  if (props.blobMode && !effectiveUpload.value) {
    const u = URL.createObjectURL(blob)
    trackBlobUrl(u)
    return u
  }
  const uploadFn = effectiveUpload.value
  if (!uploadFn) {
    throw new Error('FcImagePicker: no upload method (configure `server` or `upload`, or set blobMode=true)')
  }
  const uploadTarget = new File([blob], name, { type: blob.type || file.type })
  return await uploadFn(uploadTarget)
}

async function uploadFile(file: File) {
  isUploading.value = true
  emit('uploading', true)
  try {
    const url = await processToUrl(file)
    if (url) {
      // 多图模式 + dialog 开 + upload tab → 暂存 (用户点"确定"才 emit)
      // 单图模式 / dialog 没开 → 直接 handleSelect: emit('update:modelValue') + 关 dialog (如果开着) + 加 recent
      const shouldQueue = props.multiple && (pickerRef.value?.isDialogOpen?.() ?? false) && activeSource.value === 'upload'
      if (shouldQueue) {
        queuePendingUpload(url)
      } else {
        handleSelect(url)
      }
    }
  } catch (err) {
    emit('error', err instanceof Error ? err.message : 'Upload failed')
    logger.error('[FcImagePicker] upload failed:', err)
  } finally {
    isUploading.value = false
    emit('uploading', false)
  }
}

/** 把已上传 URL 暂存到当前对话框会话; 自动进选中态 */
function queuePendingUpload(url: string) {
  // 去重: 已有同 URL → 选中态维护一下就 return, 不重复 push
  if (pendingUploads.value.includes(url)) {
    selectedSet.add(url)
    return
  }
  pendingUploads.value.push(url)
  selectedSet.add(url)
  void addToRecent(url)
}

/** 切换暂存图选中 (upload tab 专用, 不直接发 emit) */
function onPendingToggle(url: string) {
  if (selectedSet.has(url)) selectedSet.delete(url)
  else selectedSet.add(url)
}

// ========== Blob URL lifecycle ==========
const blobUrlPool = new Set<string>()
function trackBlobUrl(url: string) {
  const prev = props.modelValue
  if (prev && prev.startsWith('blob:') && blobUrlPool.has(prev)) {
    URL.revokeObjectURL(prev)
    blobUrlPool.delete(prev)
  }
  blobUrlPool.add(url)
}

// ========== URL tab ==========
function confirmUrl() {
  const raw = urlInput.value.trim()
  if (!raw) return
  const finalUrl = raw.startsWith('http') ? raw : 'https://' + raw
  const isSameOrigin = matchesSameOrigin(finalUrl, props.sameOriginPath)
  const mode = isSameOrigin ? 'reference' : props.urlMode
  // URL mode 走 download 时, 业务需要自己 fetch + 上传, SDK 不直接处理
  if (mode === 'download') {
    emit('error', 'URL download mode requires custom handling')
    return
  }
  emit('select', finalUrl)
  urlInput.value = ''
  // 直接走 handleSelect 走正常 update:modelValue + 关 dialog + 加 recent;
  // 留 emit('select') 是为了兼容曾经绑定过 @select 的旧调用方 (现在已无消费者, 留作保险).
  handleSelect(finalUrl)
}

function matchesSameOrigin(url: string, patterns: readonly string[]): boolean {
  if (!patterns || patterns.length === 0) return false
  return patterns.some(p => {
    if (!p) return false
    const re = new RegExp('^' + p.replace(/[.+?^${}()|[\]\\]/g, '\\$&').replace(/\*/g, '.*') + '$')
    return re.test(url)
  })
}

// ========== Paste handling ==========
function handleGlobalPaste(e: ClipboardEvent) {
  if (!props.pasteEnabled || props.disabled || isUploading.value) return
  const tag = document.activeElement?.tagName
  if (tag === 'INPUT' || tag === 'TEXTAREA') return
  // 鼠标放在 slot 上 OR dialog 开且在 upload tab, 都接收粘贴
  const dialogOpen = pickerRef.value?.isDialogOpen?.() ?? false
  const inUploadTab = dialogOpen && activeSource.value === 'upload'
  if (!isHovered.value && !inUploadTab) return
  const items = e.clipboardData?.items
  if (!items) return
  for (const item of items) {
    if (item.type.startsWith('image/')) {
      e.preventDefault()
      const file = item.getAsFile()
      if (file) uploadFile(file)
      return
    }
  }
}

async function onPasteClick() {
  if (!props.pasteEnabled || props.disabled || isUploading.value) return
  if (navigator.clipboard?.read) {
    try {
      const items = await navigator.clipboard.read()
      for (const item of items) {
        for (const type of item.types) {
          if (type.startsWith('image/')) {
            const blob = await item.getType(type)
            const file = new File([blob], `pasted.${type.split('/')[1] || 'png'}`, { type })
            uploadFile(file)
            return
          }
        }
      }
      emit('error', 'Clipboard has no image')
    } catch (err) {
      logger.warn('[FcImagePicker] clipboard.read failed:', err)
      emit('error', 'Clipboard access denied')
    }
    return
  }
  emit('error', 'Clipboard API not supported')
}

// ========== Drag-drop ==========
function handleDrop(e: DragEvent) {
  isDragOver.value = false
  const files = e.dataTransfer?.files
  if (!files || files.length === 0) return
  e.preventDefault()
  const imgs = Array.from(files).filter(f => f.type.startsWith('image/'))
  if (imgs.length === 0) return
  if (props.multiple && imgs.length > 1) processFiles(imgs)
  else uploadFile(imgs[0]!)
}

// ========== Selection handlers ==========
function handleSelect(url: string) {
  if (url.startsWith('blob:')) trackBlobUrl(url)
  else void addToRecent(url)
  emit('update:modelValue', url)
  pickerRef.value?.closeDialog()
}

useEventListener(document, 'paste', handleGlobalPaste)

onUnmounted(() => {
  blobUrlPool.forEach(u => URL.revokeObjectURL(u))
  blobUrlPool.clear()
})

defineExpose({
  uploadFile,
  triggerUpload,
  onPasteClick,
  openPanel: () => pickerRef.value?.openDialog(),
  closePanel: () => pickerRef.value?.closeDialog(),
  clearImage,
  isBlobImage: () => !!props.modelValue && props.modelValue.startsWith('blob:'),
  getRecentImages,
  clearRecentImages,
  setTab: (tab: string) => { activeSource.value = tab },
})
</script>

<style src="./FcImagePicker.scss" scoped lang="scss"></style>
