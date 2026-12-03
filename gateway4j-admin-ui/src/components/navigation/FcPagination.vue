<script setup lang="ts">
defineOptions({ name: 'FcPagination', inheritAttrs: false })
/**
 * FcPagination — el-pagination 薄封装 (SDK).
 *
 * 替代业务侧 <el-pagination class="custom-page"> + :deep 覆写.
 * 统一布局 (prev/pager/next + jumper + total), 字号, 颜色.
 *
 * 用法:
 *   <FcPagination
 *     v-model:current-page="page"
 *     v-model:page-size="size"
 *     :total="total"
 *     @change="onPage"
 *   />
 */
import { computed, nextTick, onMounted, useAttrs, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useResponsive } from '../utils/useResponsive'
import { ElConfigProvider } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import en from 'element-plus/es/locale/lang/en'

/* S21-F5：EP locale 跟随 vue-i18n（zh-cn / en 双份），不再硬编码 zhCn ——
 * UI 切 en 时分页器曾残留「跳至 / 共 N 条 / 条/页」。zh 侧「跳至 / 共 {total} 条」
 * 覆写逐字保留（S21-F3 前约定）；en 用 EP 原生 en 包（Total {total} / Go to）。 */
const zhPaginationLocale = {
  ...zhCn,
  el: {
    ...zhCn.el,
    pagination: {
      ...zhCn.el.pagination,
      goto: '跳至',
      total: '共 {total} 条',
    },
  },
}

const { t, locale } = useI18n()

const paginationLocale = computed(() =>
  String(locale.value).toLowerCase().startsWith('zh') ? zhPaginationLocale : en
)

export interface FcPaginationProps {
  /** 当前页 (1-based). */
  currentPage?: number
  /** 每页条数. */
  pageSize?: number
  /** 总条数. */
  total?: number
  /** 可选每页条数. 默认 [10, 20, 50, 100]. */
  pageSizes?: number[]
  /** 是否显示 jumper. 默认 true. */
  showJumper?: boolean
  /** 是否显示 total 文案. 默认 true. */
  showTotal?: boolean
  /** 是否显示 size selector. 默认 true. */
  showSize?: boolean
  /** 是否带背景. 默认 false (扁平). */
  background?: boolean
  /** 布局顺序. */
  layout?: string
  /** 禁用. */
  disabled?: boolean
  /** 小尺寸. */
  small?: boolean
}

const props = withDefaults(defineProps<FcPaginationProps>(), {
  pageSizes: () => [10, 20, 50, 100],
  showJumper: true,
  showTotal: true,
  showSize: true,
  background: false,
  layout: undefined,
  disabled: false,
  small: false,
})

const emit = defineEmits<{
  'update:currentPage': [page: number]
  'update:pageSize': [size: number]
  change: [page: number, size: number]
}>()

const attrs = useAttrs()

const { isMobile } = useResponsive()

/**
 * 窄屏去掉 sizes / jumper —— 375px 宽放不下这两块，跳页框还会被卡片边切掉。
 * 其余保持桌面布局。
 */
const fullLayout = computed(() => {
  if (props.layout) return props.layout
  return [
    props.showTotal && 'total',
    !isMobile.value && props.showSize && 'sizes',
    'prev',
    'pager',
    'next',
    !isMobile.value && props.showJumper && 'jumper',
  ].filter(Boolean).join(', ')
})

function onCurrentPage(p: number) {
  emit('update:currentPage', p)
  emit('change', p, props.pageSize ?? 10)
}

function onPageSize(s: number) {
  emit('update:pageSize', s)
  emit('change', props.currentPage ?? 1, s)
}

/* S21-F3 axe（label critical）：EP 的每页条数选择器内嵌 el-select 的 combobox input
 * 无 accessible name（业务 label 关联不到 EP 内部 input）。EP 也未暴露透传口 →
 * 挂载后补 aria-label。S21-F5：文案改走 i18n key（common.paginationPageSize，
 * zh「每页条数」逐字不变 / en「Items per page」）并随 locale 运行时切换重打；
 * 查询域收窄到 .fc-pagination（本组件专属根类），不扰他处分页器；
 * 值相同即跳过，幂等。 */
function labelSizesSelect() {
  const next = t('common.paginationPageSize')
  document.querySelectorAll('.fc-pagination .el-pagination__sizes .el-select__input').forEach((el) => {
    if (el.getAttribute('aria-label') !== next) el.setAttribute('aria-label', next)
  })
}
onMounted(() => nextTick(labelSizesSelect))
watch(locale, () => void nextTick(labelSizesSelect))
/* 窄屏 ↔ 桌面翻转会新建/移除 sizes select，一并对齐 */
watch(fullLayout, () => void nextTick(labelSizesSelect))
</script>

<template>
  <el-config-provider :locale="paginationLocale">
    <el-pagination
      v-bind="attrs"
      :current-page="currentPage"
      :page-size="pageSize"
      :total="total"
      :page-sizes="pageSizes"
      :layout="fullLayout"
      :background="background"
      :disabled="disabled"
      :small="small"
      class="fc-pagination"
      @update:current-page="onCurrentPage"
      @update:page-size="onPageSize"
    />
  </el-config-provider>
</template>

<style scoped lang="scss">
.fc-pagination {
  :deep(.el-pagination__total) {
    font-size: 13px;
    color: var(--app-text-secondary);
    margin-right: 8px;
  }

  :deep(.el-pagination__sizes .el-input__wrapper),
  :deep(.el-pagination__jump .el-input__wrapper) {
    box-shadow: 0 0 0 1px var(--app-separator) inset;
    border-radius: var(--app-radius-sm, 4px);
  }

  :deep(.el-pager li) {
    font-size: 13px;
    color: var(--app-text-secondary);
    border-radius: var(--app-radius-sm, 4px);
    margin: 0 2px;
  }

  :deep(.el-pager li.is-active) {
    color: var(--app-on-primary);
    background: var(--app-primary-fill);
  }

  :deep(.btn-prev),
  :deep(.btn-next) {
    color: var(--app-text-secondary);
    border-radius: var(--app-radius-sm, 4px);
  }
}
</style>
