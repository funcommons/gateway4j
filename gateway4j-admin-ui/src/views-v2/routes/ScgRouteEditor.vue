<script setup lang="ts">
/**
 * S13-U2：ScgRouteEditor —— 单路由编辑器（一条 SCG RouteDefinition 的全部字段编辑）。
 *
 * 从 ScgRoutesForm.vue 抽出（卡片 DOM 契约逐字保留：scg-route-<ri> 根、scg-name-<ri>/
 * scg-uri-<ri>/scg-order-<ri>/scg-metadata-<ri>/scg-rm-route-<ri>、谓词/过滤器行全
 * testid 见 ScgDefinitionRows）。ScgRoutesForm 只保留批次信息 / 路由列表编排 / YAML
 * 双视图 / 提交与结果提示；S13-U4 将在本组件内替换类型化的谓词/过滤器行（换
 * ScgDefinitionRows 内部实现），编辑场景（RouteEditForm）届时也复用本组件。
 *
 * ══ 接口契约（票面裁决的「最不易出错」方案）══
 * v-model        ScgRouteModel（父层 model.routes[ri] 的同一 reactive 对象）。
 *                字段编辑（name/uri/order/metadata）与行编辑（谓词/过滤器，经
 *                ScgDefinitionRows）一律就地改共享对象：路由列表的增删与整体替换
 *                （YAML 回填）由父层 splice 完成，就地改对象可避免每次击键重建对象、
 *                以及事件往返的索引漂移；defineModel 的 update 通道保留给未来
 *                不可变替换用法（当前无需）。
 * index: number  卡片序号（页内所有 scg-*-<ri> testid 与展示序号的数据源）。
 * @remove        删除本路由（列表级结构操作必须归父层：删空回落一条空路由）。
 *
 * ══ 实时链路预览（S13-U2 票面第 3 条）══
 * 卡内底部放一条紧凑链路条（RouteChainStrip，testid 前缀 scg-chain-<ri>），随输入
 * 即时反映真实执行顺序：客户端 › 匹配 › SCG 过滤器（请求方向，行序=执行序）›
 * 转发 › 上游 › 响应（响应方向过滤器挂在「响应」节点上）。新建页没有插件信息 →
 * 不画插件节点，旁注「过滤器先于插件执行（请求方向）」如实表达。预警档（is-warning）：
 * 无 Path= 且无任何谓词（引擎对无 path 且无谓词的路由不注册，已核实）；
 * uri 不合法（空 / 非 ^https?://\S+$，与提交校验同口径）。
 * 节点标签复用 v2.detail.chain* key（与详情页链路条同一文案源）。
 *
 * ══ S13-U4 追加：类型化行与即时校验 ══
 * - 谓词/过滤器行换 ScgDefinitionRows 类型化实现：catalog（前端静态目录）+ capabilities
 *   （父层取一次，props 下发）+ useScgValidate（本卡一个实例，两区共用结果表）。
 * - 校验通道不可用（capabilities 未到/加载失败/降级，或校验请求失败）→ 卡内一行说明
 *   「即时校验不可用：<原因>」（scg-validate-off），行状态点 off；>100 条待校验 →
 *   scg-validate-limit 一行提示。校验只是提示，不阻止编辑/提交。
 *
 * ══ S13-U5 追加：遮蔽提示（scg-shadow-<ri>，链路条下方）══
 * - 该卡有合法 Path=（matchPathPattern 非空、以 / 开头、无逗号多模式、无空白）→
 *   防抖 600ms 调 scg-shadow-check（入 {path, route_type:'BACKEND', order, environment}，
 *   environment 取批次信息区（props 下发，空回落 default））；告警逐条
 *   scg-shadow-<ri>-<k>（data-level certain=红 / possible=琥珀，显示后端 message 原文 +
 *   对方路由名/路径）；无告警不渲染任何提示；接口失败 → 一行灰色可点说明
 *   scg-shadow-off-<ri>（失败 ≠ 无告警）；无合法 Path → 不发请求不渲染；
 *   按 (path, order, environment) 签名缓存，签名不变不重发（useScgShadow）。
 * - 只提示不阻止提交（引擎准入与仲裁语义零改动，口径原则 ④）。
 *
 * ══ S13-U6 追加：卡头「试一试」（scg-try-<ri>，删除钮 scg-rm-route-<ri> 左侧）══
 * 只跳转不发请求：由卡模型就地构造候选草稿 candidate（route_name / route_type:'BACKEND' /
 * path = 首个 Path= 的 pattern / predicates = 定义串去掉 Path=（Path 落候选 path 字段）/
 * filters / order / upstream_url = uri），query.path 用候选 path 把 ** 换成 x 作示例请求
 * 路径，push /v2/debug?mode=sim&path=…&candidate=…（encodeURIComponent 由 vue-router query
 * 序列化完成）。没填 Path= → 按钮禁用 + title「先填 Path=」。调试台侧解析失败显式报错
 * （dbg-candidate-error），本按钮只保证给出合法 JSON。
 */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcIcon, FcInput } from '@/components'
import type { ScgCapabilities } from '@/api/routes'
import RouteChainStrip, { type RouteChainNode } from './RouteChainStrip.vue'
import ScgDefinitionRows from './ScgDefinitionRows.vue'
import { useScgValidate } from './useScgValidate'
import { useScgShadow, type ScgShadowInput } from './useScgShadow'
import { SCG_FILTER_CATALOG, SCG_PREDICATE_CATALOG } from './scgCatalog'
import {
  PATH_PREDICATE_PREFIX,
  SCG_URI_RE,
  definitionArgs,
  definitionName,
  hasMatchCondition,
  matchPathPattern,
  partitionFiltersByDirection,
  sanitizeDefinitions,
  type ScgRouteModel
} from './scgModel'

const { t } = useI18n()
const router = useRouter()

const route = defineModel<ScgRouteModel>({ required: true })

const props = withDefaults(
  defineProps<{
    /** 卡片序号（页内 scg-*-<ri> testid 与展示序号） */
    index: number
    /** S13-U4：能力清单（父层取一次下发；null = 未到/加载失败） */
    capabilities?: ScgCapabilities | null
    /** S13-U4：能力清单加载失败原因（非空 → 即时校验不可用） */
    capabilitiesError?: string
    /** S13-U5：批次环境（遮蔽检查入参；空回落 default） */
    environment?: string
  }>(),
  { capabilities: null, capabilitiesError: '', environment: '' }
)

defineEmits<{ remove: [] }>()

/* ── S13-U4：即时校验（本卡谓词+过滤器定义串，防抖增量请求）────────────────── */
const validate = useScgValidate(() => ({
  predicates: route.value.predicates ?? [],
  filters: route.value.filters ?? []
}))

/** 校验通道不可用原因（空串 = 可用） */
const validateOffReason = computed<string>(() => {
  if (validate.error.value) return validate.error.value
  if (props.capabilitiesError) return props.capabilitiesError
  if (!props.capabilities) return t('v2.scg.u4CapLoading')
  if (props.capabilities.degraded) return t('v2.scg.u4CapDegraded')
  return ''
})

/* ── S13-U5：遮蔽检查（合法 Path → 防抖调 scg-shadow-check；签名缓存不重发）────── */
const shadowInput = computed<ScgShadowInput | null>(() => {
  const pattern = matchPathPattern(route.value.predicates).trim()
  if (pattern === '' || !pattern.startsWith('/') || pattern.includes(',') || /\s/.test(pattern)) {
    return null
  }
  return {
    path: pattern,
    order: Number.isInteger(route.value.order) ? route.value.order : 0,
    environment: String(props.environment ?? '').trim() || 'default'
  }
})
const { warnings: shadowWarnings, error: shadowError, retry: retryShadow } = useScgShadow(
  () => shadowInput.value
)

/** 对方路由名/路径摘要（显示在后端 message 旁；都在才用 · 分隔，都没有则不渲染） */
function shadowMeta(w: { route_name?: string; path?: string | null }): string {
  return [w.route_name, w.path].filter((part) => part != null && String(part) !== '').join(' · ')
}

/* ── order 输入（文本编辑态 → 整数；非法输入存 NaN 交给校验报 orderInvalid）─── */
function orderText(order: number): string {
  return Number.isInteger(order) ? String(order) : ''
}
function setOrder(value: unknown) {
  const raw = String(value ?? '').trim()
  if (raw === '') {
    route.value.order = 0
    return
  }
  route.value.order = /^-?\d+$/.test(raw) ? Number(raw) : Number.NaN
}

/* ── S13-U6：卡头「试一试」（只跳转不发请求；候选草稿由卡模型就地构造）──────── */
/** 候选 path 是否可试（首个 Path= 的 pattern 非空才有意义） */
const tryDisabled = computed(() => matchPathPattern(route.value.predicates).trim() === '')
/** 示例请求路径 = 候选 path 把 ** 换成 x（可发的字面请求，不是 pattern 本身） */
const tryPath = computed(() => matchPathPattern(route.value.predicates).replace(/\*\*/g, 'x'))

function openTry() {
  const pattern = matchPathPattern(route.value.predicates).trim()
  if (pattern === '') return
  const candidate = {
    route_name: String(route.value.name ?? '').trim() || 'candidate',
    route_type: 'BACKEND',
    path: pattern,
    predicates: sanitizeDefinitions(route.value.predicates).filter((d) => !d.startsWith(PATH_PREDICATE_PREFIX)),
    filters: sanitizeDefinitions(route.value.filters),
    order: Number.isInteger(route.value.order) ? route.value.order : 0,
    upstream_url: String(route.value.uri ?? '').trim()
  }
  void router.push({
    path: '/v2/debug',
    query: { mode: 'sim', path: tryPath.value, candidate: JSON.stringify(candidate) }
  })
}

/* ── 实时链路预览节点（随输入即时重算；DOM 序 = 真实执行顺序）───────────────── */
const chainNodes = computed<RouteChainNode[]>(() => {
  const r = route.value
  const predicates = sanitizeDefinitions(r.predicates)
  const pathPattern = matchPathPattern(r.predicates)
  const matched = hasMatchCondition(r.predicates)
  // Path 以小胶囊呈现在 sub（与详情页链路条同形态），其余谓词逐条小字
  const restPredicates: string[] = []
  let pathSeen = false
  for (const definition of predicates) {
    if (!pathSeen && pathPattern !== '' && definition.startsWith('Path=')) {
      pathSeen = true
      continue
    }
    restPredicates.push(definition)
  }

  const uri = String(r.uri ?? '').trim()
  const uriOk = SCG_URI_RE.test(uri)
  const { request, response } = partitionFiltersByDirection(r.filters)

  const list: RouteChainNode[] = [
    { key: 'client', label: t('v2.detail.chainClient'), icon: 'ri-global-line', tone: 'is-client' },
    {
      key: 'match',
      label: t('v2.detail.chainMatch'),
      icon: 'ri-filter-3-line',
      tone: matched ? 'is-match' : 'is-warning',
      sub: pathPattern !== '' ? pathPattern : undefined,
      lines: matched ? restPredicates : [t('v2.scg.chainNoMatch')]
    }
  ]
  // 请求方向过滤器逐个成节点（key = filter-<行号>，行序 = 执行序；U7 详情页同法）
  for (const { index, definition } of request) {
    list.push({
      key: `filter-${index}`,
      label: definitionName(definition),
      sub: definitionArgs(definition) !== '' ? definitionArgs(definition) : undefined,
      icon: 'ri-equalizer-line',
      tone: 'is-filter'
    })
  }
  list.push({ key: 'forward', label: t('v2.detail.chainForward'), icon: 'ri-arrow-right-up-line', tone: 'is-forward' })
  list.push({
    key: 'upstream',
    label: t('v2.detail.chainUpstream'),
    icon: 'ri-server-line',
    tone: uriOk ? 'is-upstream' : 'is-warning',
    sub: uri !== '' ? uri : undefined,
    lines: uriOk ? undefined : [t('v2.scg.chainUriInvalid')]
  })
  list.push({
    key: 'response',
    label: t('v2.detail.chainResponse'),
    icon: 'ri-check-line',
    tone: 'is-response',
    lines: response.length > 0 ? response : undefined
  })
  return list
})

const chainTestidPrefix = computed(() => `scg-chain-${props.index}`)
</script>

<template>
  <div class="scg-route" :data-testid="`scg-route-${index}`">
    <div class="scg-route-head">
      <span class="scg-route-no">{{ index + 1 }}</span>
      <div class="scg-field is-grow">
        <label class="scg-label" :for="`scg-name-${index}`">{{ t('v2.scg.fieldName') }}</label>
        <FcInput :id="`scg-name-${index}`" v-model="route.name" :data-testid="`scg-name-${index}`" />
      </div>
      <div class="scg-field is-order">
        <label class="scg-label" :for="`scg-order-${index}`">{{ t('v2.scg.fieldOrder') }}</label>
        <FcInput
          :id="`scg-order-${index}`"
          :model-value="orderText(route.order)"
          :data-testid="`scg-order-${index}`"
          :title="t('v2.scg.orderHint')"
          @update:model-value="setOrder($event)"
        />
      </div>
      <!-- S13-U6：试一试（只预测跳调试台；未填 Path= 禁用并提示） -->
      <button
        type="button"
        class="scg-icon-btn"
        :data-testid="`scg-try-${index}`"
        :disabled="tryDisabled"
        :title="tryDisabled ? t('v2.scg.tryNeedPath') : t('v2.scg.tryTip')"
        @click="openTry"
      >
        <FcIcon name="ri-flask-line" :size="14" />
      </button>
      <button
        type="button"
        class="scg-icon-btn"
        :data-testid="`scg-rm-route-${index}`"
        :title="t('v2.scg.removeRoute')"
        @click="$emit('remove')"
      >
        <FcIcon name="ri-delete-bin-6-line" :size="14" />
      </button>
    </div>

    <div class="scg-field">
      <label class="scg-label" :for="`scg-uri-${index}`">{{ t('v2.scg.fieldUri') }}</label>
      <FcInput
        :id="`scg-uri-${index}`"
        v-model="route.uri"
        :placeholder="t('v2.scg.uriPlaceholder')"
        :data-testid="`scg-uri-${index}`"
      />
    </div>

    <!-- 即时校验可用性说明（失败要显式：capabilities 未到/失败/降级或校验请求失败）；
         可点：手动强制重发未缓存定义串（瞬时失败自动重试耗尽后的逃生口） -->
    <p
      v-if="validateOffReason"
      class="scg-validate-off"
      data-testid="scg-validate-off"
      role="button"
      :title="t('v2.scg.u4ValidateRetry')"
      :aria-label="`${t('v2.scg.u4ValidateOff', { reason: validateOffReason })} — ${t('v2.scg.u4ValidateRetry')}`"
      @click="validate.retry"
    >
      {{ t('v2.scg.u4ValidateOff', { reason: validateOffReason }) }}
    </p>
    <!-- 待校验定义串 >100（后端 10100 上限）→ 整卡一行提示；提交链路不受影响 -->
    <p v-if="validate.limitExceeded.value" class="scg-validate-off" data-testid="scg-validate-limit">
      {{ t('v2.scg.u4ValidateLimit') }}
    </p>

    <!-- predicates 行编辑（行序 = 提交序；标题旁说明 = 票面第 4 条；S13-U4 类型化行） -->
    <ScgDefinitionRows
      v-model:rows="route.predicates"
      kind="pred"
      :catalog="SCG_PREDICATE_CATALOG"
      :route-index="index"
      :capabilities="capabilities"
      :validate-map="validate.results.value"
      :validate-pending="validate.pending.value"
      :validate-off="!!validateOffReason"
      :input-testid-prefix="`scg-pred-${index}`"
      :row-testid-prefix="`scg-pred-row-${index}`"
      :up-testid-prefix="`scg-pred-up-${index}`"
      :down-testid-prefix="`scg-pred-down-${index}`"
      :remove-testid-prefix="`scg-rm-pred-${index}`"
      :add-testid="`scg-add-pred-${index}`"
      :title="t('v2.scg.fieldPredicates')"
      :section-hint="t('v2.scg.predicatesHint')"
      :add-label="t('v2.scg.addPredicate')"
      :placeholder="t('v2.scg.fieldPredicates')"
      :ariaLabel="t('v2.scg.fieldPredicates')"
      :remove-title="t('v2.scg.removePredicate')"
      :move-up-title="t('v2.scg.moveUp')"
      :move-down-title="t('v2.scg.moveDown')"
      :hint="t('v2.scg.predOrderHint')"
    />

    <!-- filters 行编辑（行序 = 执行序；标题旁说明 = 票面第 4 条；S13-U4 类型化行） -->
    <ScgDefinitionRows
      v-model:rows="route.filters"
      kind="filter"
      :catalog="SCG_FILTER_CATALOG"
      :route-index="index"
      :capabilities="capabilities"
      :validate-map="validate.results.value"
      :validate-pending="validate.pending.value"
      :validate-off="!!validateOffReason"
      :input-testid-prefix="`scg-filter-${index}`"
      :row-testid-prefix="`scg-filter-row-${index}`"
      :up-testid-prefix="`scg-filter-up-${index}`"
      :down-testid-prefix="`scg-filter-down-${index}`"
      :remove-testid-prefix="`scg-rm-filter-${index}`"
      :add-testid="`scg-add-filter-${index}`"
      :title="t('v2.scg.fieldFilters')"
      :section-hint="t('v2.scg.filtersHint')"
      :add-label="t('v2.scg.addFilter')"
      :placeholder="t('v2.scg.fieldFilters')"
      :ariaLabel="t('v2.scg.fieldFilters')"
      :remove-title="t('v2.scg.removeFilter')"
      :move-up-title="t('v2.scg.moveUp')"
      :move-down-title="t('v2.scg.moveDown')"
    />

    <!-- metadata（JSON 对象文本） -->
    <div class="scg-field">
      <label class="scg-label" :for="`scg-metadata-${index}`">{{ t('v2.scg.fieldMetadata') }}</label>
      <FcInput
        :id="`scg-metadata-${index}`"
        v-model="route.metadata"
        type="textarea"
        :rows="2"
        :placeholder="t('v2.scg.metadataPlaceholder')"
        :data-testid="`scg-metadata-${index}`"
      />
    </div>

    <!-- 实时链路预览（紧凑条；无插件节点，旁注如实表达执行顺序） -->
    <div class="scg-chain-box">
      <RouteChainStrip :nodes="chainNodes" :testid-prefix="chainTestidPrefix" :show-dur="false" />
      <p class="scg-hint scg-chain-note">{{ t('v2.scg.chainFilterNote') }}</p>
    </div>

    <!-- S13-U5：遮蔽提示（只提示不阻止提交；无告警不渲染；失败出一行可点说明） -->
    <div v-if="shadowWarnings.length > 0" class="scg-shadow" :data-testid="`scg-shadow-${index}`">
      <p
        v-for="(w, k) in shadowWarnings"
        :key="k"
        class="scg-shadow-item"
        :class="w.level === 'certain' ? 'is-certain' : 'is-possible'"
        :data-testid="`scg-shadow-${index}-${k}`"
        :data-level="w.level === 'certain' ? 'certain' : 'possible'"
      >
        <span class="scg-shadow-tag">{{ w.level === 'certain' ? t('v2.scg.u5ShadowCertain') : t('v2.scg.u5ShadowPossible') }}</span>
        <span class="scg-shadow-text">{{ w.message }}</span>
        <span v-if="shadowMeta(w) !== ''" class="scg-shadow-meta">{{ shadowMeta(w) }}</span>
      </p>
    </div>
    <p
      v-else-if="shadowError"
      class="scg-shadow-off"
      role="button"
      :data-testid="`scg-shadow-off-${index}`"
      :title="t('v2.scg.u5ShadowOff')"
      @click="retryShadow"
    >
      {{ t('v2.scg.u5ShadowOff') }}
    </p>
  </div>
</template>

<style scoped>
/* 自 ScgRoutesForm.vue 抽出（原样保留） */
.scg-route {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-md);
}

.scg-route-head {
  display: flex;
  align-items: flex-end;
  gap: 8px;
}

.scg-route-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 20px;
  height: 20px;
  font-size: 11px;
  color: var(--app-text-tertiary);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-chip);
}

.scg-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.scg-field.is-grow,
.is-grow {
  flex: 1;
  min-width: 0;
}

.scg-field.is-order {
  max-width: 120px;
}

.scg-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

/* S13-U4：即时校验可用性 / >100 提示（卡内一行说明，失败要显式）；说明可点=手动重试 */
.scg-validate-off {
  margin: 0;
  font-size: 12px;
  color: var(--app-color-warning-text, var(--app-text-tertiary));
  cursor: pointer;
}

.scg-validate-off:hover {
  text-decoration: underline;
}

.scg-hint {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.scg-chain-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  min-width: 0;
}

.scg-chain-note {
  font-size: 11px;
}

/* S13-U5：遮蔽提示（certain 红 / possible 琥珀；只提示不阻止提交） */
.scg-shadow {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.scg-shadow-item {
  display: flex;
  align-items: baseline;
  flex-wrap: wrap;
  gap: 6px;
  margin: 0;
  padding: 6px 8px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
}

.scg-shadow-item.is-certain {
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
}

.scg-shadow-item.is-possible {
  color: var(--app-color-warning-text-on-tint, var(--app-color-warning-text));
  background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
}

.scg-shadow-tag {
  flex: none;
  font-weight: 600;
  white-space: nowrap;
}

.scg-shadow-text {
  min-width: 0;
}

.scg-shadow-meta {
  font-size: 11px;
  color: var(--app-text-tertiary);
}

.scg-shadow-off {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
  cursor: pointer;
}

.scg-shadow-off:hover {
  text-decoration: underline;
}

.scg-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  color: var(--app-text-tertiary);
  background: transparent;
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-sm);
  cursor: pointer;
}

.scg-icon-btn:hover:not(:disabled) {
  color: var(--app-color-danger-text-on-tint);
  border-color: var(--app-color-danger);
}

.scg-icon-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}
</style>
