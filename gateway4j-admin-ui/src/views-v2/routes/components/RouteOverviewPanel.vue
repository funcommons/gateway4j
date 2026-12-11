<template>
  <!-- S27-F2a route overview panel (route topology side panel; pure presentation —
       info is config-only, actions are emitted not executed; metrics/health deliberately absent) -->
  <div class="ov" data-testid="rt-overview" role="complementary" :aria-label="t('v2.routeOverview.title')">
    <div class="ov-head">
      <b class="ov-name" data-testid="rt-overview-name" :title="route.route_name">{{ route.route_name }}</b>
      <span data-testid="rt-overview-status"><FcStatusBadge v-bind="statusBadge" /></span>
      <FcTag data-testid="rt-overview-type" color="gray" size="sm">{{ typeLabel }}</FcTag>
    </div>

    <dl class="ov-fields">
      <div class="ov-field">
        <dt class="ov-label">{{ t('v2.routeOverview.fieldPath') }}</dt>
        <dd class="ov-value">
          <FcTag data-testid="rt-overview-path" color="gray" size="sm" class="ov-mono">{{ route.path || '—' }}</FcTag>
        </dd>
      </div>
      <!-- dispatch routes have no upstream target: the row is omitted, never fabricated -->
      <div v-if="isBackend" class="ov-field">
        <dt class="ov-label">{{ t('v2.routeOverview.fieldUpstream') }}</dt>
        <dd class="ov-value">
          <span data-testid="rt-overview-upstream" class="ov-mono">{{ upstreamHostText }}</span>
        </dd>
      </div>
    </dl>

    <!-- traffic path chips (same shape as the list page flowChips; no metrics, config only) -->
    <div class="ov-flow" data-testid="rt-overview-flow">
      <template v-for="(chip, i) in flowChips" :key="i">
        <span v-if="i > 0" class="ov-arrow" aria-hidden="true"><FcIcon name="ri-arrow-right-s-line" :size="12" /></span>
        <FcTag :color="chip.color" :class="chip.cls" size="sm" data-testid="rt-overview-flow-chip">{{ chip.text }}</FcTag>
      </template>
    </div>

    <!-- predicate/filter definition chips (same shape as the list page defChips: name via
         definitionName, Path excluded, 3 visible + "+N", title = full definition) -->
    <div v-if="defChips.length" class="ov-defs">
      <span
        v-for="(c, i) in defChips"
        :key="`${c.testid}-${i}`"
        class="ov-def-chip"
        :class="{ 'is-more': c.more }"
        :data-testid="c.testid"
        :title="c.title"
      >{{ c.label }}</span>
    </div>

    <!-- shadowing warnings: certain (red) / possible (amber), backend messages verbatim -->
    <div v-if="shadow" class="ov-shadow" :class="`is-${shadow.level}`" :data-level="shadow.level" data-testid="rt-shadow-warn" role="alert" :aria-label="t('v2.routeOverview.shadowTitle')">
      <div class="ov-shadow-head">
        <FcIcon name="ri-error-warning-line" :size="13" />
        <b>{{ shadow.level === 'certain' ? t('v2.routeOverview.shadowCertain') : t('v2.routeOverview.shadowPossible') }}</b>
      </div>
      <ul class="ov-shadow-list">
        <li v-for="(msg, i) in shadow.messages" :key="i" :data-testid="`rt-shadow-msg-${i}`">{{ msg }}</li>
      </ul>
      <button type="button" class="ov-shadow-go" data-testid="rt-shadow-go" @click="emit('action', 'detail')">
        {{ t('v2.routeOverview.shadowGoDetail') }}
      </button>
    </div>

    <!-- action area: entries + visibility come from buildRouteMenu (list-page parity);
         clicking only emits, the page layer executes (confirm/toast/navigation) -->
    <div class="ov-actions" data-testid="rt-overview-actions">
      <FcButton
        v-for="item in menuItems"
        :key="item.key"
        :variant="item.danger ? 'danger' : 'secondary'"
        size="sm"
        :class="{ 'ov-act-danger': item.danger }"
        :disabled="busy"
        :data-testid="`rt-act-${item.key}`"
        @click="onAction(item.key)"
      >
        <FcIcon :name="item.icon" :size="13" />
        <span>{{ t(item.labelKey) }}</span>
      </FcButton>
    </div>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'RouteOverviewPanel' })
/**
 * S27-F2a：路由拓扑右栏「概览」标签（纯展示）——信息与操作对齐列表页行内 + 展开行的
 * 【纯配置】部分（不做指标 / 健康）；操作只 emit 不执行（确认 / toast / 导航归接线票）。
 * props: { route: RouteNode; canEdit: boolean; busy?: boolean }；emits: action(key)——
 * key = buildRouteMenu 条目 key，「去详情看」也走 action('detail') 单出口。
 * 同构点（事实源 List.vue，测试钉死）：statusBadge / flowChips / defChips / shadowLevel /
 * upstreamHost 同款口径；busy 期操作区全钮禁用 + onAction 程序化兜底。
 * testid：rt-overview / rt-overview-name|status|type|path|upstream / rt-overview-flow
 * （chip=rt-overview-flow-chip）/ rt-pred-<id>|-more-<id> / rt-filter-<id>|-more-<id> /
 * rt-shadow-warn（data-level）/ rt-shadow-msg-<i> / rt-shadow-go / rt-overview-actions /
 * rt-act-<key>
 */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcStatusBadge, FcTag } from '@/components'
import { definitionName } from '@/views-v2/routes/scgModel'
import type { RouteNode } from '@/api/routes'
import { buildRouteMenu } from './routeMenu'

/** 语义色档（List.vue L479 同款本文件局部类型，@/components 不导出） */
type BadgeTone = 'success' | 'processing' | 'error' | 'pending' | 'neutral'

interface Props {
  /** 选中的路由节点（拓扑图选中态由宿主传入） */
  route: RouteNode
  /** 权限合成结果（usePermission().canEdit('route')；本层不内检） */
  canEdit: boolean
  /** 操作在途（如删除提交中）：操作区全钮禁用 */
  busy?: boolean
}

const props = withDefaults(defineProps<Props>(), { busy: false })

const emit = defineEmits<{
  /** 操作转发（key 原样回传；执行归页面层） */
  action: [key: string]
}>()

const { t } = useI18n()

const isBackend = computed(() => props.route.route_type === 'BACKEND')

// ── 类型与状态 ────────────────────────────────────────────────────────────
const typeLabel = computed(() =>
  isBackend.value ? t('v2.routeOverview.typeBackend') : t('v2.routeOverview.typeDispatch')
)

/** 生命周期徽标（List.vue statusBadge 同口径；只显示生命周期，不掺健康） */
const statusBadge = computed<{ label: string; tone: BadgeTone }>(() => {
  switch (props.route.status) {
    case 'PUBLISHED':
      return { label: t('v2.routes.statusPublished'), tone: 'success' }
    case 'CHANGING':
      return { label: t('v2.routes.statusChanging'), tone: 'processing' }
    case 'OFFLINE':
      return { label: t('v2.routes.statusOffline'), tone: 'neutral' }
    default:
      return { label: t('v2.routes.statusDraft'), tone: 'neutral' }
  }
})

/** upstream_url → host（List.vue upstreamHost 同款；空/非法回退原文或 —） */
const upstreamHostText = computed<string>(() => {
  const url = props.route.upstream_url
  if (!url) return '—'
  try {
    return new URL(url).host
  } catch {
    return url
  }
})

// ── 链路 chips（List.vue flowChips 同构，纯配置不含指标）────────────────────
interface FlowChip {
  text: string
  color: 'primary' | 'gray' | 'success' | 'brand'
  /** violet 系走局部类（列表页 rt-chip-violet 同语义） */
  cls?: string
}

const flowChips = computed<FlowChip[]>(() => {
  if (props.route.route_type === 'DISPATCH') {
    return [
      { text: t('v2.routes.flowMatch'), color: 'primary' },
      { text: t('v2.routes.decisionTree'), color: 'brand' },
      { text: t('v2.routes.branchCount', { n: props.route.children?.length ?? 0 }), color: 'gray' }
    ]
  }
  return [
    { text: t('v2.routes.flowMatch'), color: 'primary' },
    { text: t('v2.routes.pluginCount', { n: props.route.plugins?.length ?? 0 }), color: 'primary', cls: 'ov-chip-violet' },
    { text: upstreamHostText.value, color: 'success' }
  ]
})

// ── 谓词/过滤器 chips（List.vue defChips 同构）────────────────────────────
/** 单类可见上限：超过折「+N」（List.vue DEF_VISIBLE 同值） */
const DEF_VISIBLE = 3

interface DefChip {
  testid: string
  label: string
  title: string
  more?: boolean
}

function pushDefChips(out: DefChip[], defs: string[], tid: string, moreTid: string) {
  for (const d of defs.slice(0, DEF_VISIBLE)) out.push({ testid: tid, label: definitionName(d), title: d })
  if (defs.length > DEF_VISIBLE) {
    out.push({
      testid: moreTid,
      label: `+${defs.length - DEF_VISIBLE}`,
      title: defs.slice(DEF_VISIBLE).join('\n'),
      more: true
    })
  }
}

/** 谓词 + 过滤器（Path 已在路径行不重复；旧后端缺键 undefined 按无处理） */
const defChips = computed<DefChip[]>(() => {
  const out: DefChip[] = []
  const preds = (props.route.predicates ?? []).filter((d) => definitionName(d) !== 'Path')
  pushDefChips(out, preds, `rt-pred-${props.route.id}`, `rt-pred-more-${props.route.id}`)
  pushDefChips(out, props.route.filters ?? [], `rt-filter-${props.route.id}`, `rt-filter-more-${props.route.id}`)
  return out
})

// ── 遮蔽预警（List.vue shadowLevel 同款级别单出口）─────────────────────────
const shadow = computed<{ level: 'certain' | 'possible'; messages: string[] } | null>(() => {
  const ws = props.route.shadow_warnings ?? []
  if (!ws.length) return null
  return {
    level: ws.some((w) => w?.level === 'certain') ? 'certain' : 'possible',
    messages: ws.map((w) => w?.message ?? '')
  }
})

// ── 操作区（buildRouteMenu 的 visible 子集；点击只 emit）────────────────────
const menuItems = computed(() => buildRouteMenu(props.route, { canEdit: props.canEdit }).filter((i) => i.visible))

/** busy 期程序化兜底（jsdom / 键盘激活仍会派发 click，disabled 拦不全） */
function onAction(key: string) {
  if (props.busy) return
  emit('action', key)
}
</script>

<style scoped lang="scss">
/* S27-F2a overview panel: compact right-column layout, token-driven */
.ov {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-width: 0;
  /* 分发类型语义紫：全局第四色相档 --app-secondary 的页内别名（Topology --ov-violet 同名，
     面板自持一份以便脱离拓扑页单独复用） */
  --ov-violet: var(--app-secondary);
}

.ov-head,
.ov-field,
.ov-flow,
.ov-defs,
.ov-actions,
.ov-shadow-head {
  display: flex;
  align-items: center;
}

.ov-head,
.ov-actions {
  flex-wrap: wrap;
  gap: 8px;
}

.ov-name {
  font-size: 14px;
  color: var(--app-text-primary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.ov-fields {
  margin: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.ov-field {
  gap: 8px;
  min-width: 0;
}

.ov-label {
  flex: none;
  width: 56px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.ov-value {
  margin: 0;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
}

.ov-mono {
  font-family: var(--app-font-mono, monospace);
}

.ov-flow,
.ov-defs {
  flex-wrap: wrap;
  gap: 4px;
}

.ov-arrow {
  display: inline-flex;
  color: var(--app-text-tertiary);
}

.ov-chip-violet {
  --tag-color: var(--ov-violet);
  --tag-ink: color-mix(in srgb, var(--ov-violet) 60%, var(--app-text));
}

.ov-def-chip {
  max-width: 200px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  padding: 1px 6px;
  font-size: 11px;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-page);
  border: 1px solid var(--app-separator);
  color: var(--app-text-secondary);

  &.is-more {
    color: var(--app-text-tertiary);
  }
}

.ov-shadow {
  padding: 8px 10px;
  border-radius: var(--app-radius-md);
  border: 1px solid transparent;

  &.is-certain {
    background: color-mix(in srgb, var(--app-color-danger) 8%, transparent);
    border-color: color-mix(in srgb, var(--app-color-danger) 32%, transparent);
    color: var(--app-color-danger);
  }

  &.is-possible {
    background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-warning) 36%, transparent);
    color: var(--app-color-warning);
  }
}

.ov-shadow-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
}

.ov-shadow-list {
  margin: 6px 0;
  padding-left: 18px;
  display: flex;
  flex-direction: column;
  gap: 2px;

  li {
    font-size: 12px;
    line-height: 1.5;
    color: var(--app-text-secondary);
    word-break: break-all;
  }
}

.ov-shadow-go {
  border: none;
  background: transparent;
  padding: 0;
  font-size: 12px;
  color: var(--app-accent-text);
  cursor: pointer;

  &:hover {
    text-decoration: underline;
  }
}

.ov-actions {
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--app-separator);
}
</style>
