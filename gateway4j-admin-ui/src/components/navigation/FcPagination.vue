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
import { computed, nextTick, onMounted, useAttrs } from 'vue'
import { useResponsive } from '../utils/useResponsive'
import { ElConfigProvider } from 'element-plus'
import zhCn from 'element-plus/es/locale/lang/zh-cn'

const paginationLocale = {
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
 * 挂载后补 aria-label；文档级查询 + 已有 label 跳过，幂等且不扰他处分页器。
 * 文案与本组件既有 zhCn 硬编码 locale（跳至/共 N 条）同一约定。 */
function labelSizesSelect() {
  document.querySelectorAll('.el-pagination__sizes .el-select__input').forEach((el) => {
    if (!el.getAttribute('aria-label')) el.setAttribute('aria-label', '每页条数')
  })
}
onMounted(() => nextTick(labelSizesSelect))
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
