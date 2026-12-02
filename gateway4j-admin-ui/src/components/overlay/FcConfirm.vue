<script setup lang="ts">
defineOptions({ name: 'FcConfirm' })
/**
 * FcConfirm — 统一确认弹窗 (SDK).
 *
 * 解决: ElMessageBox.confirm 文案/按钮顺序/危险操作红色按钮每次写法都不一致.
 *
 * 用法 A (声明式, 推荐):
 *   <FcConfirm
 *     v-model:open="open"
 *     title="删除作品"
 *     content="删除后无法恢复, 是否继续?"
 *     variant="danger"
 *     :confirm-text="t('common.delete')"
 *     @confirm="onConfirm"
 *   />
 *
 * 用法 B (命令式, 通过 useFcConfirm):
 *   const { confirm } = useFcConfirm()
 *   if (await confirm({ title: '删除', variant: 'danger' })) { ... }
 *
 * 内置:
 *  - variant: default | danger | primary  (danger 自动用 danger 色 + danger icon)
 *  - i18n fallback: confirmText / cancelText 不传时走 t('common.confirm') / t('common.cancel')
 *  - 自动锁 body 滚动 (FcDialog 内置)
 *  - 默认居中, 点击遮罩不关闭 (避免误触), ESC 关闭触发 cancel
 */
import { computed, watch, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import FcDialog from './FcDialog.vue'

type ConfirmVariant = 'default' | 'danger' | 'primary'

export interface FcConfirmProps {
  /** v-model:open */
  open?: boolean
  /** 标题. 不传走 t('common.tip'). */
  title?: string
  /** 正文. 走 #default slot 时此 prop 被忽略. */
  content?: string
  /** 视觉变体. danger 用红色 + 警告 icon. */
  variant?: ConfirmVariant
  /** 确认按钮文案. 不传走 t('common.confirm'). */
  confirmText?: string
  /** 取消按钮文案. 不传走 t('common.cancel'). */
  cancelText?: string
  /** 是否在确认时 loading (异步操作期间禁用按钮 + 显示 loading). */
  loading?: boolean
  /** 是否禁用确认按钮. */
  disabled?: boolean
  /** 弹窗宽度 (number=px). 默认 420. */
  width?: string | number
  /** 点击遮罩是否关闭. 默认 false (确认场景防误触). */
  closeOnClickModal?: boolean
  /** S17-U2 D-8：内容根 data-testid（编程式 useFcConfirm({ testid }) 透传；缺省不渲染该属性） */
  testid?: string
}

const props = withDefaults(defineProps<FcConfirmProps>(), {
  open: false,
  title: '',
  content: '',
  variant: 'default',
  confirmText: '',
  cancelText: '',
  loading: false,
  disabled: false,
  width: 420,
  closeOnClickModal: false,
})

const emit = defineEmits<{
  'update:open': [boolean]
  confirm: []
  cancel: []
}>()

const { t } = useI18n()

const innerOpen = ref(props.open)
watch(() => props.open, v => { innerOpen.value = v })

/** trigger 插槽模式：点击触发元素打开确认弹窗（gateway4j 保留能力：
 *  ldx2 快照版仅支持 v-model:open 驱动，丢了 trigger 插槽）。 */
function openDialog() {
  if (props.loading) return
  innerOpen.value = true
  emit('update:open', true)
}

/**
 * 结果只发一次：确认/取消先发，update:open(false) 后发。
 *
 * ⚠️ emit 顺序是契约（勿改）：useFcConfirm 的 onUpdate:open 处理器在
 * `!val && !settled` 时会 settle(false) —— 若 update:open 先于 confirm 到达，
 * 命令式 confirm() 会一律返回 false（用户点确认也被判为取消）。
 */
let resultEmitted = false

function close(result: 'confirm' | 'cancel') {
  if (props.loading) return
  if (resultEmitted) return
  resultEmitted = true
  if (result === 'confirm') emit('confirm')
  else emit('cancel')
  innerOpen.value = false
  emit('update:open', false)
}

const resolvedTitle = computed(() => props.title || t('common.tip'))
const resolvedConfirm = computed(() => props.confirmText || t('common.confirm'))
const resolvedCancel = computed(() => props.cancelText || t('common.cancel'))

const confirmButtonType = computed<'primary' | 'danger'>(() =>
  props.variant === 'danger' ? 'danger' : 'primary'
)
</script>

<template>
  <span class="fc-confirm-trigger" @click.stop="openDialog">
    <slot name="trigger">
      <slot />
    </slot>
  </span>
  <FcDialog
    v-model:open="innerOpen"
    :title="resolvedTitle"
    :width="width"
    :close-on-click-modal="closeOnClickModal"
    :close-on-press-escape="!loading"
    dialog-class="fc-confirm-dialog"
    body-class="fc-confirm-body"
    :with-header="true"
    :show-close="!loading"
  >
    <div class="fc-confirm__content" :class="`variant-${variant}`" :data-testid="testid || undefined">
      <div v-if="$slots.icon || variant === 'danger'" class="fc-confirm__icon">
        <slot name="icon">
          <svg v-if="variant === 'danger'" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2" aria-hidden="true">
            <path d="M12 9v4m0 4h.01M10.29 3.86 1.82 18a2 2 0 0 0 1.71 3h16.94a2 2 0 0 0 1.71-3L13.71 3.86a2 2 0 0 0-3.42 0Z" stroke-linecap="round" stroke-linejoin="round"/>
          </svg>
        </slot>
      </div>
      <div class="fc-confirm__body">
        <slot>{{ content }}</slot>
      </div>
    </div>

    <template #footer>
      <el-button :disabled="loading" @click="close('cancel')">{{ resolvedCancel }}</el-button>
      <el-button
        :type="confirmButtonType"
        :loading="loading"
        :disabled="disabled"
        @click="close('confirm')"
      >
        {{ resolvedConfirm }}
      </el-button>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
.fc-confirm__content {
  display: flex;
  gap: 12px;
  align-items: flex-start;
  padding: 4px 0;
}

.fc-confirm__icon {
  flex-shrink: 0;
  width: 22px;
  height: 22px;
  margin-top: 1px;

  svg,
  :deep(svg) {
    width: 100%;
    height: 100%;
    display: block;
  }

  .variant-danger & {
    color: var(--app-color-danger);
  }
}

.fc-confirm__body {
  flex: 1;
  font-size: var(--app-font-size-base, 14px);
  color: var(--app-text);
  line-height: 1.6;
  word-break: break-word;
}

.fc-confirm-trigger {
  display: inline-flex;
}
</style>
