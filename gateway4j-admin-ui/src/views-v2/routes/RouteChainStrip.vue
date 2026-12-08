<script lang="ts">
/**
 * S13-U2：RouteChainStrip —— 请求链路条（纯展示组件）。
 *
 * 从 Detail.vue 顶部「请求链路」条抽出（Detail 的 DOM 契约、样式类名、耗时占位与
 * responseP95 行为原样保留，纯抽取零行为变化）；S13-U2 起新建页路由卡内的
 * 「实时链路预览」也复用它（紧凑形态）。S13-U7 详情页按真实顺序显示 SCG 过滤器并让
 * 节点可点击 —— 节点数据归父层组装，本组件只加交互通道（U2 的 testid/DOM 契约不变）。
 *
 * props：
 *   nodes        节点数组（DOM 序 = 链路序，见 RouteChainNode）
 *   testidPrefix testid 前缀：根 `<p>-flow`、节点 `<p>-node-<key>`、耗时位 `<p>-dur-<key>`
 *                （Detail 传 dtl-chain → 与既有 dtl-chain-node / dtl-chain-dur 系列
 *                testid 逐字一致；新建页传 scg-chain-<ri>）
 *   showDur      耗时位渲染开关（缺省 true = Detail 原样；新建页紧凑条传 false）
 *   activeKey    S13-U7：当前选中节点键（undefined = 宿主未接选中态 → 节点不呈现
 *                可点形态；'' = 宿主接了选中态但当前无选中）。命中节点根加 is-active。
 *
 * emits：
 *   select(key)  S13-U7：节点被点击。组件不解释语义（纯展示），选中/详情行归父层；
 *                新建页等不监听的宿主零影响（点击即无操作）。
 *
 * 节点 tone 只是染色 class 的透传（is-client/is-match/is-plugin/is-forward/is-upstream/
 * is-response 沿用 Detail 语义），组件不解释语义；另内置 is-warning 警示档供
 * 「无匹配条件 / uri 不合法」等预警态使用（S13-U2 新建页）。
 *
 * 耗时位契约（Detail V4，不得回退）：分段耗时无数据源 → 渲染 '—' 占位，绝不造数；
 * node.dur 显式给值时用给值（如未来接入真实分段耗时）。
 */
export interface RouteChainNode {
  /** 节点唯一键（进 testid 与 v-for :key；如 client / match / plugin-<id> / filter-<行号>） */
  key: string
  /** chip 主文案 */
  label: string
  /** chip 内小胶囊副文案（如 Path pattern / 上游地址 / 过滤器参数）；空/缺省不渲染 */
  sub?: string
  /** remix icon 名；空/缺省不渲染 icon 位 */
  icon?: string
  /** chip 染色 class（透传） */
  tone?: string
  /** 耗时位文本；缺省 '—'（占位，绝不造数 —— Detail V4 契约） */
  dur?: string
  /** 节点附加信息（如响应节点 P95）；空/缺省不渲染 */
  extra?: string
  /** 节点下方小字逐条列表（谓词 / 响应方向过滤器）；空/缺省不渲染 */
  lines?: string[]
  /**
   * S17-U1 D-6：停用节点（灰显 + 「已停用，不执行」标注）。宿主只在数据源给出插件
   * status='DISABLED' 时置位（status 缺失/ENABLED 不置位 = 正常节点，旧后端零变化）。
   * 组件不解释语义：灰显档 is-disabled + 标注位渲染，文案/提示走 i18n（v2.detail 树）。
   */
  disabled?: boolean
  /** 停用标注位 testid（宿主给 `dtl-chain-disabled-{plugin_id}`）；disabled 时才渲染 */
  disabledTestid?: string
  /**
   * S24-U3（契约 §16.7）：被本路由覆盖的共享段位置节点——同样灰显（不排除），但标注
   * 位换成「被本路由覆盖」（overriddenTestid = `dtl-chain-overridden-{plugin_id}`），
   * 与停用态互斥使用；组件不解释语义，文案/提示走 i18n（v2.detail 树）。
   */
  overridden?: boolean
  /** 被覆盖标注位 testid（宿主给 `dtl-chain-overridden-{plugin_id}`）；overridden 时才渲染 */
  overriddenTestid?: string
}
</script>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcIcon } from '@/components'

const { t } = useI18n()

const props = withDefaults(
  defineProps<{
    nodes: RouteChainNode[]
    testidPrefix: string
    showDur?: boolean
    /** S13-U7：选中节点键；undefined = 未接选中态（不可点形态），'' = 已接且当前无选中 */
    activeKey?: string
  }>(),
  { showDur: true, activeKey: undefined }
)

const emit = defineEmits<{ select: [key: string] }>()

/** 宿主接了选中态（传了 activeKey prop，含 ''）→ 节点呈现可点形态（role/tabindex/指针） */
const interactive = computed(() => props.activeKey !== undefined)

function onSelect(key: string) {
  if (interactive.value) emit('select', key)
}
</script>

<template>
  <div class="dtl-chain-flow" :data-testid="`${testidPrefix}-flow`">
    <template v-for="(node, i) in nodes" :key="node.key">
      <span v-if="i > 0" class="dtl-chain-arrow" aria-hidden="true"><FcIcon name="ri-arrow-right-s-line" :size="13" /></span>
      <div
        class="dtl-chain-node"
        :class="{ 'is-active': activeKey === node.key, 'is-clickable': interactive }"
        :data-testid="`${testidPrefix}-node-${node.key}`"
        :role="interactive ? 'button' : undefined"
        :tabindex="interactive ? 0 : undefined"
        @click="onSelect(node.key)"
        @keydown.enter.prevent="onSelect(node.key)"
        @keydown.space.prevent="onSelect(node.key)"
      >
        <span class="dtl-chain-chip" :class="[node.tone, { 'is-disabled': node.disabled || node.overridden }]">
          <FcIcon v-if="node.icon" :name="node.icon" :size="13" />
          <span class="dtl-chain-label">{{ node.label }}</span>
          <span v-if="node.sub" class="dtl-chain-sub dtl-mono">{{ node.sub }}</span>
          <!-- S17-U1 D-6: disabled-plugin tag; title carries the "how to enable" hint -->
          <span
            v-if="node.disabled"
            class="dtl-chain-disabled"
            :data-testid="node.disabledTestid"
            :title="t('v2.detail.chainDisabledTip')"
          >{{ t('v2.detail.chainDisabledTag') }}</span>
          <!-- S24-U3: overridden shared-segment position (grayed, kept on the strip);
               title carries the "route-segment wins" explanation -->
          <span
            v-else-if="node.overridden"
            class="dtl-chain-disabled"
            :data-testid="node.overriddenTestid"
            :title="t('v2.detail.chainOverriddenTip')"
          >{{ t('v2.detail.chainOverriddenTag') }}</span>
        </span>
        <span v-if="node.lines?.length" class="dtl-chain-lines">
          <span v-for="(line, li) in node.lines" :key="li" class="dtl-chain-line dtl-mono" :title="line">{{ line }}</span>
        </span>
        <span v-if="showDur" class="dtl-chain-meta">
          <!-- 分段耗时无数据源时占位 '—'，绝不造数（Detail V4 契约） -->
          <span class="dtl-chain-dur dtl-mono" :data-testid="`${testidPrefix}-dur-${node.key}`">{{ node.dur ?? '—' }}</span>
          <span v-if="node.extra" class="dtl-chain-extra">{{ node.extra }}</span>
        </span>
      </div>
    </template>
  </div>
</template>

<style scoped>
/* 自 Detail.vue 抽出（原样保留）；--dtl-violet 在 Detail 页根有别名定义，
   页外复用回落到 --app-secondary（同为紫色系，随品牌/主题翻转） */
.dtl-chain-flow { display: flex; flex-wrap: wrap; align-items: stretch; gap: 8px 4px; }
.dtl-chain-node { display: flex; flex-direction: column; align-items: center; gap: 4px; }
/* S13-U7：宿主接选中态时节点可点（指针 + 键盘焦点环）；未接的宿主（新建页）零变化 */
.dtl-chain-node.is-clickable { cursor: pointer; border-radius: var(--app-radius-md); }
.dtl-chain-node.is-active .dtl-chain-chip {
  outline: 2px solid var(--app-primary);
  outline-offset: 1px;
}
.dtl-chain-arrow {
  display: inline-flex; align-items: center; align-self: center;
  color: var(--app-text-quaternary);
}
.dtl-chain-chip {
  display: inline-flex; align-items: center; gap: 6px; padding: 4px 10px; font-size: 12px;
  color: var(--app-text); background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-full);
  white-space: nowrap;
  &.is-match {
    color: color-mix(in srgb, var(--app-primary) 60%, var(--app-text));
    background: color-mix(in srgb, var(--app-primary) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-primary) 30%, transparent);
  }
  &.is-plugin {
    color: color-mix(in srgb, var(--dtl-violet, var(--app-secondary)) 60%, var(--app-text));
    background: color-mix(in srgb, var(--dtl-violet, var(--app-secondary)) 12%, transparent);
    border-color: color-mix(in srgb, var(--dtl-violet, var(--app-secondary)) 30%, transparent);
  }
  &.is-filter {
    color: color-mix(in srgb, var(--app-secondary, var(--app-primary)) 60%, var(--app-text));
    background: color-mix(in srgb, var(--app-secondary, var(--app-primary)) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-secondary, var(--app-primary)) 30%, transparent);
  }
  &.is-upstream,
  &.is-response {
    color: color-mix(in srgb, var(--app-color-success) 60%, var(--app-text));
    background: color-mix(in srgb, var(--app-color-success) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-success) 30%, transparent);
  }
  /* S13-U2 警示档：无匹配条件 / uri 不合法（新建页实时预览） */
  &.is-warning {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
  /* S17-U1 D-6 停用档：绑定在但不执行 → 灰显（置于各 tone 之后，同权重后到先赢） */
  &.is-disabled,
  &.is-disabled.is-plugin,
  &.is-disabled.is-match,
  &.is-disabled.is-filter,
  &.is-disabled.is-upstream,
  &.is-disabled.is-response,
  &.is-disabled.is-client,
  &.is-disabled.is-forward {
    color: var(--app-text-tertiary);
    background: var(--app-bg-muted);
    border: 1px dashed var(--app-separator);
  }
}
.dtl-chain-sub {
  padding: 1px 8px; font-size: 11px; color: var(--app-text-secondary);
  background: var(--app-bg-card); border-radius: var(--app-radius-full);
}
/* S17-U1 D-6：停用标注位（灰底节点上用虚线胶囊承载「已停用，不执行」，title = 启用指引） */
.dtl-chain-disabled {
  padding: 1px 8px; font-size: 10.5px; white-space: nowrap;
  color: var(--app-color-warning-text-on-tint);
  background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
  border: 1px dashed color-mix(in srgb, var(--app-color-warning) 45%, transparent);
  border-radius: var(--app-radius-full);
}
.dtl-chain-lines { display: flex; flex-direction: column; align-items: center; gap: 2px; }
.dtl-chain-line {
  max-width: 200px; padding: 0 6px; font-size: 10.5px; color: var(--app-text-secondary);
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis;
}
.dtl-chain-meta { display: flex; align-items: center; gap: 8px; font-size: 10.5px; }

/* 分段耗时无数据源：占位符（contract：绝不造数） */
.dtl-chain-dur { color: var(--app-text-tertiary); font-variant-numeric: tabular-nums; }
.dtl-chain-extra { color: color-mix(in srgb, var(--app-color-success) 60%, var(--app-text)); font-variant-numeric: tabular-nums; }

/* 页外复用（新建页）补 .dtl-mono 等价字重：Detail 的 .dtl-mono 是页内 scoped 类，
   组件内自带等宽字形保证形态一致 */
.dtl-mono { font-family: var(--app-font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace); }
</style>
