<script setup lang="ts">
/**
 * S13-U2 建组件，S13-U4 重写内部实现 —— 「类型化定义串行」（谓词区 / 过滤器区共用）。
 *
 * 对外接口不变（v-model:rows + 五件套 testid 前缀 + 文案 props，见下方契约）；
 * 行内从「裸文本输入」升级为「[序号][类型 ▾][参数输入…][定义串][↑][↓][×]」：
 * - **定义串是唯一真相源**（rows[i]）：改参数控件 → 重写定义串（`Name=v1, v2`，空的可选
 *   尾参省略；无参工厂 → 仅名字）；改定义串 → 重新解析同步控件。
 * - 解析不了的形态（名字不在目录 / 实参个数超出目录参数位 / 无参工厂带了 =）→ 该行退化为
 *   「原始串模式」：只显示定义串输入 + 说明行（scg-<kind>-rawtip-<ri>-<i>），不丢用户文本；
 *   校验状态照常显示（UNSUPPORTED 名只能经原始串进入，必须能看到黄点与替代指引）。
 * - 类型下拉只列 `目录 ∩ capabilities.supported`；capabilities 未到 / degraded → 下拉
 *   退回目录全量（目录是纯前端数据）。
 * - 即时校验状态由父层（useScgValidate）传入 results/pending/off，行内只做展示与
 *   「改为建议名」替换——校验只是提示，不阻止任何编辑/提交。
 * - S13-U4 起本组件直接消费 v2.scg.u4* 固定文案（rawtip / fix / 类型占位等）——此为对
 *   U2「组件不做 i18n」头注的有意收紧：U2 的既有文案 props 原样保留，U4 新文案是
 *   固定句子（不随父层措辞变化），走 i18n 双语（铁律 6）。
 *
 * ══ 接口契约（U2 固化 + U4 追加，均不破坏）══
 * v-model:rows: string[] —— 行数组（与父层共享引用；行序 = 提交序/执行序）
 * kind: 'pred' | 'filter'                —— 新增 testid 的 kind 段（U4）
 * catalog: readonly ScgCatalogEntry[]   —— 类型目录（U4；本组件不发请求取目录）
 * routeIndex?: number                    —— 路由卡序号（新 testid 的 {ri} 段；缺省 0，
 *                                           与父层 inputTestidPrefix 里内嵌的序号同源）
 * capabilities?: ScgCapabilities | null  —— 能力清单（U4；缺省/降级 → 下拉全量 + off）
 * validateMap?: Map<'<kind>:<definition>', ScgValidateResult>  —— 校验结果（U4）
 * validatePending?: Set<'<kind>:<definition>'>                 —— 在途定义串（U4）
 * validateOff?: boolean                  —— 校验通道不可用（U4；composable 出错等）
 * testid 前缀五件套（U2 契约逐字保留；定义串输入仍是 `${p}-${i}`）：
 *   inputTestidPrefix / rowTestidPrefix / upTestidPrefix / downTestidPrefix / removeTestidPrefix
 * addTestid / title / addLabel / placeholder / ariaLabel / removeTitle / moveUpTitle / moveDownTitle
 * sectionHint / hint（语义同 U2）
 * U4 新增 testid（{ri} = routeIndex，{i} = 行号）：
 *   scg-<kind>-type-{ri}-{i}       类型下拉（native select）
 *   scg-<kind>-arg-{ri}-{i}-{key}  参数控件（input/select/多选按钮组容器）
 *   scg-<kind>-status-{ri}-{i}     状态点（data-status ∈ ok|invalid|unknown|unsupported|pending|off）
 *   scg-<kind>-msg-{ri}-{i}        校验消息（message + 可用替代指引）
 *   scg-<kind>-fix-{ri}-{i}        「改为建议名」按钮（有 suggestion 才渲染）
 *   scg-<kind>-rawtip-{ri}-{i}     原始串模式说明行
 * 行操作归属（U2 裁决不变）：增删上下移与文本编辑都就地改共享行数组。
 */
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon } from '@/components/sdk'
import type { ScgCapabilities, ScgValidateResult } from '@/api/routes'
import {
  buildDefinition,
  catalogEntry,
  parseTypedDefinition,
  type ScgArgSpec,
  type ScgCatalogEntry
} from './scgCatalog'
import { definitionName } from './scgModel'

const { t } = useI18n()

const rows = defineModel<string[]>('rows', { required: true })

const props = withDefaults(
  defineProps<{
    /* ── U2 既有契约 ── */
    inputTestidPrefix: string
    rowTestidPrefix: string
    upTestidPrefix: string
    downTestidPrefix: string
    removeTestidPrefix: string
    addTestid: string
    title: string
    addLabel: string
    placeholder: string
    ariaLabel: string
    removeTitle: string
    moveUpTitle: string
    moveDownTitle: string
    sectionHint?: string
    hint?: string
    /* ── U4 追加 ── */
    kind: 'pred' | 'filter'
    catalog: readonly ScgCatalogEntry[]
    routeIndex?: number
    capabilities?: ScgCapabilities | null
    validateMap?: ReadonlyMap<string, ScgValidateResult>
    validatePending?: ReadonlySet<string>
    validateOff?: boolean
  }>(),
  { routeIndex: 0, capabilities: null, validateMap: undefined, validatePending: undefined, validateOff: false }
)

/* ── 行视图（rows[i] → 类型化 / 原始串 / 空行 三态）────────────────────────── */

interface RowView {
  /** true = 原始串模式（无类型下拉/参数位，只有定义串输入 + rawtip） */
  raw: boolean
  /** 空行（新加行）：有类型下拉（未选态），无参数位、无状态行 */
  empty: boolean
  entry: ScgCatalogEntry | null
  /** typed 时与 entry.args 等长；缺位 ''；multi 位为逗号连接 */
  values: string[]
  /** 行内说明（Path 用 capabilities.note 优先，其余 = 目录 doc） */
  doc: string
}

const rowViews = computed<RowView[]>(() =>
  rows.value.map((definition) => {
    const raw = String(definition ?? '')
    if (raw.trim() === '') {
      return { raw: false, empty: true, entry: null, values: [], doc: '' }
    }
    const entry = catalogEntry(props.kind, definitionName(raw))
    if (!entry) return { raw: true, empty: false, entry: null, values: [], doc: '' }
    const parsed = parseTypedDefinition(entry, raw)
    if (!parsed.typed) return { raw: true, empty: false, entry: null, values: [], doc: '' }
    return {
      raw: false,
      empty: false,
      entry,
      values: parsed.values,
      doc: capEntry(entry.name)?.note ?? entry.doc
    }
  })
)

/** capabilities 里同名条目（取 note / 判 supported） */
function capEntry(name: string): { supported: boolean; note?: string } | undefined {
  const list = props.kind === 'pred' ? props.capabilities?.predicates : props.capabilities?.filters
  return list?.find((c) => c.name === name)
}

const capsHealthy = computed(() => !!props.capabilities && !props.capabilities.degraded)

/** 下拉选项：capabilities 健康时 = 目录 ∩ supported；未到/降级 = 目录全量（纯前端数据兜底） */
const typeOptions = computed<readonly ScgCatalogEntry[]>(() => {
  if (!capsHealthy.value) return props.catalog
  return props.catalog.filter((e) => capEntry(e.name)?.supported === true)
})

/* ── 校验状态（只读展示；不阻止编辑/提交）────────────────────────────────── */

const STATUSES = ['ok', 'invalid', 'unknown', 'unsupported', 'pending', 'off'] as const
type RowStatus = (typeof STATUSES)[number]

interface RowStatusView {
  status: RowStatus
  message: string
  suggestion: string
  alternative: string
  fixable: boolean
}

const STATUS_TITLE_KEY: Record<RowStatus, string> = {
  ok: 'v2.scg.u4StatusOk',
  invalid: 'v2.scg.u4StatusInvalid',
  unknown: 'v2.scg.u4StatusUnknown',
  unsupported: 'v2.scg.u4StatusUnsupported',
  pending: 'v2.scg.u4StatusPending',
  off: 'v2.scg.u4StatusOff'
}

/** 状态行文案：message 与「可用：替代」在 script 侧拼装（模板不写裸标点） */
function statusText(s: RowStatusView): string {
  const available = s.alternative !== '' ? t('v2.scg.u4Available', { alternative: s.alternative }) : ''
  if (s.message === '') return available
  return available === '' ? s.message : `${s.message}；${available}`
}

/**
 * 结果键的 kind 段：props.kind 是 testid 用的 'pred'|'filter'，而 useScgValidate 写入的
 * 键沿用后端 scg-validate 的 kind 值 'predicate'|'filter' —— 查表前必须换名
 * （V 实播打回的真缺陷：谓词行恒 pending，过滤器是碰巧同名才对上）。
 */
const resultKind = computed<'predicate' | 'filter'>(() => (props.kind === 'pred' ? 'predicate' : 'filter'))

const rowStatuses = computed<RowStatusView[]>(() =>
  rows.value.map((definition) => {
    const blank: RowStatusView = { status: 'pending', message: '', suggestion: '', alternative: '', fixable: false }
    const def = String(definition ?? '').trim()
    if (def === '') return blank
    if (props.validateOff || !capsHealthy.value) return { ...blank, status: 'off' }
    const r = props.validateMap?.get(`${resultKind.value}:${def}`)
    if (r) {
      const lower = String(r.status ?? '').toLowerCase() as RowStatus
      const status: RowStatus = STATUSES.includes(lower) ? lower : 'pending'
      const suggestion = String(r.suggestion ?? '')
      return {
        status,
        message: String(r.message ?? ''),
        suggestion,
        alternative: String(r.alternative ?? ''),
        // 有建议名才给「改为建议名」；UNSUPPORTED 的 alternative 是插件指引文案，不是名字
        fixable: suggestion !== '' && (status === 'invalid' || status === 'unknown')
      }
    }
    // 无结果（在途 / 防抖中）→ pending（灰）
    return blank
  })
)

/* ── 编辑动作（就地写共享数组；定义串是唯一真相源）────────────────────────── */

function addRow() {
  rows.value.push('')
}
function removeRow(index: number) {
  rows.value.splice(index, 1)
}
function moveRow(index: number, delta: number) {
  const list = rows.value
  const next = index + delta
  if (next < 0 || next >= list.length) return
  const [row] = list.splice(index, 1)
  list.splice(next, 0, row)
}

/**
 * 选类型：按【参数键】保留可迁移的参数位（键相同且类型相容才带走），其余清空，
 * 定义串立即重写。不做按位置保留——Host.patterns → Method.methods 会把主机名塞进
 * HTTP 方法位（V 实播打回的交互错：`Method=api.example.com,GET,POST`）。
 */
function onTypeChange(index: number, name: string) {
  const entry = catalogEntry(props.kind, name)
  if (!entry) return
  const prev = rowViews.value[index]
  const prevEntry = prev.entry
  const merged = prevEntry
    ? entry.args.map((arg) => {
        const at = prevEntry.args.findIndex((p) => canCarryOver(p, arg))
        return at >= 0 ? prev.values[at] ?? '' : ''
      })
    : entry.args.map(() => '')
  rows.value[index] = buildDefinition(entry, merged)
}

/** 换类型可否带走该位的值：参数键相同且控件类型/多选形态相容（如 name→name、value→value） */
function canCarryOver(from: ScgArgSpec, to: ScgArgSpec): boolean {
  return (
    from.key === to.key &&
    (from.type ?? 'text') === (to.type ?? 'text') &&
    !!from.multi === !!to.multi
  )
}

/** 改参数位：重写定义串（build 会省略空的可选尾参） */
function onArgInput(index: number, argIndex: number, value: string) {
  const view = rowViews.value[index]
  const entry = view.entry
  if (!entry) return
  const values = entry.args.map((_, i) => (i === argIndex ? value : view.values[i] ?? ''))
  rows.value[index] = buildDefinition(entry, values)
}

/** Method 多选位：逗号连接的枚举值（点击切换） */
function multiValues(raw: string): string[] {
  return String(raw ?? '')
    .split(',')
    .map((v) => v.trim())
    .filter((v) => v !== '')
}
function isMultiActive(raw: string, option: string): boolean {
  return multiValues(raw).includes(option)
}
function onMultiToggle(index: number, argIndex: number, option: string) {
  const view = rowViews.value[index]
  const entry = view.entry
  if (!entry) return
  const current = multiValues(view.values[argIndex] ?? '')
  const next = current.includes(option) ? current.filter((v) => v !== option) : [...current, option]
  onArgInput(index, argIndex, next.join(','))
}

/** 「改为建议名」：只替换定义串的名字段（参数原样保留） */
function onFix(index: number, suggestion: string) {
  const raw = String(rows.value[index] ?? '')
  const at = raw.indexOf('=')
  rows.value[index] = at < 0 ? suggestion : `${suggestion}${raw.slice(at)}`
}

/* ── 模板小工具 ──────────────────────────────────────────────────────────── */

function argTid(i: number, arg: ScgArgSpec): string {
  return `scg-${props.kind}-arg-${props.routeIndex}-${i}-${arg.key}`
}
/** 普通输入位（text/number/path/regex/header） */
function isTextArg(arg: ScgArgSpec): boolean {
  return !(arg.type === 'boolean' || arg.type === 'enum' || arg.type === 'method')
}
function isBoolArg(arg: ScgArgSpec): boolean {
  return arg.type === 'boolean'
}
function isEnumArg(arg: ScgArgSpec): boolean {
  return arg.type === 'enum' && !!arg.enum?.length
}
/** Method 多选（GATHER_LIST：一位吸收全部枚举实参） */
function isMultiEnumArg(arg: ScgArgSpec): boolean {
  return arg.type === 'method' && arg.multi === true
}
</script>

<template>
  <div class="scg-rows">
    <div class="scg-rows-head">
      <span class="scg-label">{{ title }}</span>
      <span v-if="sectionHint" class="scg-sec-hint">{{ sectionHint }}</span>
      <FcButton variant="secondary" size="sm" :data-testid="addTestid" @click="addRow">
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ addLabel }}</span>
      </FcButton>
    </div>
    <p v-if="hint && rows.length > 0" class="scg-hint">{{ hint }}</p>
    <div
      v-for="(row, ri) in rows"
      :key="ri"
      class="scg-row"
      :data-testid="`${rowTestidPrefix}-${ri}`"
    >
      <div class="scg-row-main">
        <span class="scg-row-no">{{ ri + 1 }}</span>

        <!-- 类型下拉：typed 行（选中名）与空行（未选态）渲染；原始串行不渲染 -->
        <select
          v-if="!rowViews[ri].raw"
          class="scg-type-select"
          :data-testid="`scg-${kind}-type-${routeIndex}-${ri}`"
          :aria-label="`${title} — ${t('v2.scg.u4TypeAria')}`"
          :value="rowViews[ri].entry?.name ?? ''"
          @change="onTypeChange(ri, ($event.target as HTMLSelectElement).value)"
        >
          <option v-if="rowViews[ri].empty" value="">{{ t('v2.scg.u4PickType') }}</option>
          <option v-for="opt in typeOptions" :key="opt.name" :value="opt.name">
            {{ t('v2.scg.u4TypeOption', { name: opt.name, label: opt.label }) }}
          </option>
        </select>

        <!-- 参数位（typed 行；定义串是唯一真相源，控件只是它的投影） -->
        <template v-if="rowViews[ri].entry">
          <template v-for="(arg, ai) in rowViews[ri].entry!.args" :key="arg.key">
            <el-input
              v-if="isTextArg(arg)"
              class="fc-input scg-arg-input"
              :model-value="rowViews[ri].values[ai] ?? ''"
              :placeholder="arg.label"
              :title="`${arg.label}（${arg.key}）`"
              :data-testid="argTid(ri, arg)"
              @update:model-value="onArgInput(ri, ai, String($event ?? ''))"
            />
            <select
              v-else-if="isBoolArg(arg) || isEnumArg(arg)"
              class="scg-arg-select"
              :data-testid="argTid(ri, arg)"
              :title="`${arg.label}（${arg.key}）`"
              :aria-label="arg.label"
              :value="rowViews[ri].values[ai] ?? ''"
              @change="onArgInput(ri, ai, ($event.target as HTMLSelectElement).value)"
            >
              <option value="">{{ isBoolArg(arg) ? t('v2.scg.u4BoolDefault') : arg.placeholder }}</option>
              <template v-if="isBoolArg(arg)">
                <option value="true">{{ t('v2.scg.u4BoolTrue') }}</option>
                <option value="false">{{ t('v2.scg.u4BoolFalse') }}</option>
              </template>
              <template v-else>
                <option v-for="opt in arg.enum" :key="opt" :value="opt">{{ opt }}</option>
              </template>
            </select>
            <div
              v-else-if="isMultiEnumArg(arg)"
              class="scg-multi"
              :data-testid="argTid(ri, arg)"
              role="group"
              :aria-label="arg.label"
            >
              <button
                v-for="opt in arg.enum"
                :key="opt"
                type="button"
                class="scg-multi-btn"
                :data-value="opt"
                :class="{ 'is-on': isMultiActive(rowViews[ri].values[ai] ?? '', opt) }"
                :aria-pressed="isMultiActive(rowViews[ri].values[ai] ?? '', opt) ? 'true' : 'false'"
                @click="onMultiToggle(ri, ai, opt)"
              >
                {{ opt }}
              </button>
            </div>
          </template>
        </template>

        <!-- 定义串输入（既有 testid，恒在、可写；唯一真相源） -->
        <el-input
          v-model="rows[ri]"
          class="fc-input scg-def-input"
          :placeholder="placeholder"
          :aria-label="ariaLabel"
          :data-testid="`${inputTestidPrefix}-${ri}`"
        />
      </div>

      <!-- 原始串模式说明（该行无法按类型编辑，不丢用户文本） -->
      <p v-if="rowViews[ri].raw" class="scg-row-tip" :data-testid="`scg-${kind}-rawtip-${routeIndex}-${ri}`">
        {{ t('v2.scg.u4RawTip') }}
      </p>

      <!-- 行内说明（typed 行：目录 doc；Path 用 capabilities.note 优先） -->
      <p v-else-if="rowViews[ri].doc" class="scg-row-doc">{{ rowViews[ri].doc }}</p>

      <!-- 校验状态行（空行不渲染） -->
      <div v-if="String(row).trim() !== ''" class="scg-row-status">
        <span
          class="scg-status-dot"
          :data-testid="`scg-${kind}-status-${routeIndex}-${ri}`"
          :data-status="rowStatuses[ri].status"
          :title="t(STATUS_TITLE_KEY[rowStatuses[ri].status])"
        />
        <span
          v-if="rowStatuses[ri].message || rowStatuses[ri].alternative"
          class="scg-status-msg"
          :data-testid="`scg-${kind}-msg-${routeIndex}-${ri}`"
        >
          {{ statusText(rowStatuses[ri]) }}
        </span>
        <button
          v-if="rowStatuses[ri].fixable"
          type="button"
          class="scg-fix-btn"
          :data-testid="`scg-${kind}-fix-${routeIndex}-${ri}`"
          @click="onFix(ri, rowStatuses[ri].suggestion)"
        >
          {{ t('v2.scg.u4FixTo', { name: rowStatuses[ri].suggestion }) }}
        </button>
      </div>

      <div class="scg-row-ops">
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${upTestidPrefix}-${ri}`"
          :disabled="ri === 0"
          :title="moveUpTitle"
          @click="moveRow(ri, -1)"
        >
          <FcIcon name="ri-arrow-up-line" :size="14" />
        </button>
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${downTestidPrefix}-${ri}`"
          :disabled="ri === rows.length - 1"
          :title="moveDownTitle"
          @click="moveRow(ri, 1)"
        >
          <FcIcon name="ri-arrow-down-line" :size="14" />
        </button>
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${removeTestidPrefix}-${ri}`"
          :title="removeTitle"
          @click="removeRow(ri)"
        >
          <FcIcon name="ri-close-line" :size="14" />
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 自 S13-U2 抽出（间距原样）；U4 行内加类型下拉/参数位/状态行 */
.scg-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.scg-rows-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
}

.scg-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.scg-sec-hint {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}


.scg-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 8px;
  padding: 4px 0;
  border-bottom: 1px solid var(--app-border-light);
}

.scg-row-main {
  display: flex;
  flex: 1;
  flex-wrap: wrap;
  align-items: center;
  gap: 4px 6px;
  min-width: 0;
}

.scg-row-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  font-size: 11px;
  color: var(--app-text-tertiary);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-chip);
}

.scg-type-select {
  max-width: 200px;
  padding: 4px 6px;
  font-size: 12px;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-sm);
}

.scg-arg-input {
  flex: 0 1 160px;
  min-width: 96px;
}

.scg-arg-select {
  max-width: 170px;
  padding: 4px 6px;
  font-size: 12px;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-sm);
}

.scg-multi {
  display: inline-flex;
  flex-wrap: wrap;
  gap: 4px;
}

.scg-multi-btn {
  padding: 3px 8px;
  font-size: 11px;
  color: var(--app-text-secondary);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-chip);
  cursor: pointer;
}

.scg-multi-btn.is-on {
  color: var(--app-text);
  font-weight: 600;
  border-color: var(--app-primary);
  background: color-mix(in srgb, var(--app-primary) 10%, transparent);
}

/* 定义串：唯一真相源，等宽小字恒显 */
.scg-def-input {
  flex: 1;
  min-width: 160px;
  font-family: var(--app-font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 12px;
}

.scg-row-tip {
  flex-basis: 100%;
  margin: 0;
  font-size: 11px;
  color: var(--app-color-warning-text, var(--app-text-tertiary));
}

.scg-row-doc {
  flex-basis: 100%;
  margin: 0;
  font-size: 11px;
  color: var(--app-text-tertiary);
}

.scg-row-status {
  display: flex;
  flex-basis: 100%;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.scg-status-dot {
  display: inline-flex;
  width: 8px;
  height: 8px;
  flex-shrink: 0;
  border-radius: 50%;
  background: var(--app-text-tertiary);
}

.scg-status-dot[data-status='ok'] {
  background: var(--app-color-success, #22a06b);
}

.scg-status-dot[data-status='invalid'] {
  background: var(--app-color-danger, #d64545);
}

.scg-status-dot[data-status='unknown'],
.scg-status-dot[data-status='unsupported'] {
  background: var(--app-color-warning, #d6a429);
}

.scg-status-dot[data-status='pending'] {
  background: var(--app-text-tertiary);
  opacity: 0.5;
}

.scg-status-dot[data-status='off'] {
  background: transparent;
  border: 1px solid var(--app-text-tertiary);
  opacity: 0.5;
}

.scg-status-msg {
  font-size: 11px;
  color: var(--app-text-tertiary);
  overflow-wrap: anywhere;
}

.scg-fix-btn {
  padding: 2px 8px;
  font-size: 11px;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-chip);
  cursor: pointer;
  white-space: nowrap;
}

.scg-fix-btn:hover {
  border-color: var(--app-primary);
}

.scg-row-ops {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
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
  /* S21-F5：opacity 0.4 会把 14px 图标连带压到实算 ~1.73:1（WCAG 1.4.11 图形 3:1 不达标）
     → 去 opacity；首/末行禁用语义由「muted 填充 + 边框降档 extra-light」承担
     （PropertyPanel v2-prop-number:disabled 同款语言）。图标保持 tertiary：
     对 muted 4.69（light）/ ~6（dark），超 3:1 图形档，且与启用态（透明底 +
     border-light 描边）肉眼可分。 */
  background: var(--app-bg-muted);
  border-color: var(--app-border-extra-light);
  cursor: not-allowed;
}

.scg-hint {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}
</style>
