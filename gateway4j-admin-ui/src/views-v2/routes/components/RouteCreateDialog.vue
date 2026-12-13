<script setup lang="ts">
defineOptions({ name: 'RouteCreateDialog' })
/**
 * S28-U4b：「＋」→ 页内新建窗体（URL 不变不跳页；菜单选中「新建分发路由 / 新建路由」后由
 * Topology.vue 打开）。外观与交互惯例对齐 PlacementConfigDialog（FcDialog + FcInput/FcSelect，
 * 输入即校验、错误行内显示在字段下、testid 全带 rcd- 前缀）。
 *
 * ── props / emits 契约 ──
 * props: { open: boolean; kind: 'DISPATCH' | 'BACKEND';
 *          parent: { id; name; dispatch } | null（分发节点「＋」进来才有；网关 = 根路由 null）;
 *          parentAtMaxDepth?: boolean（父路由已处最大嵌套深度 → 黄色警示，不阻断） }
 * emits: update:open(boolean)；created({ id, attached }) —— 路由真正建成才有（完全成功或
 *        离开「已创建未挂载」态都发；attached=false = 建成但未挂上，父层照常刷新 + 选中）。
 *
 * 行为钉（RouteCreateDialog.test.ts）：BACKEND = 名称/路径/上游；DISPATCH = 名称/路径 + 首分支
 * （条件类型 PATH/HEADER/QUERY、算子缺省 CONTAINS、PATH 时键禁用、值必填、目标 = 现有
 * BACKEND×default 下拉，取数失败行内可重试、无候选给明确提示）；提交实参 createRoute
 * （DISPATCH 带 1 条首分支 priority=1、parent_route_id）；创建成功且带父 → 经 routeAttach.
 * attachRouteToParent 挂到父分发（读不到现有条件不挂）；挂载失败 → 「已创建未挂载」态
 * （原因 + 重试挂载 + 关闭，重试幂等、绝不重复创建，前缀用创建时冻结值）；创建失败窗不关
 * 可重试；提交中不可关不可重复提交；open 重开全量重置。
 */
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon, FcInput, FcSelect } from '@/components'
import { createRoute, listRoutes, type RouteNode } from '@/api/routes'
import { MAX_DISPATCH_DEPTH } from '@/views-v2/canvas/composables/useCanvasValidation'
import { deriveAttachPrefix, attachRouteToParent } from '../composables/routeAttach'

// 校验口径同向导（Wizard.vue 头注 / NAME_RE·PATH_RE·UPSTREAM_RE 同源字面量）
const NAME_RE = /^[a-zA-Z0-9_]{2,50}$/
const PATH_RE = /^\/[^\s]+$/
const UPSTREAM_RE = /^https?:\/\/\S+$/

interface Props {
  /** 弹窗开关（v-model:open） */
  open: boolean
  /** 建哪一种（菜单两项各自传入） */
  kind: 'DISPATCH' | 'BACKEND'
  /** 父分发（分发节点「＋」进来才有；null = 网关进来 = 根路由，不挂载） */
  parent: { id: string; name: string; dispatch: boolean } | null
  /** 父路由已处最大嵌套深度（页面按路由树算好传入）→ 黄色警示不阻断 */
  parentAtMaxDepth?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  parentAtMaxDepth: false
})

const emit = defineEmits<{
  'update:open': [boolean]
  /** 路由真正建成（完全成功或离开未挂载态）；父层据此关窗 / 提示 / 刷新 / 选中 */
  created: [route: { id: string; attached: boolean }]
}>()

const { t } = useI18n()

const msg = (e: unknown): string => (e instanceof Error && e.message ? e.message : String(e))

// ── 表单状态（open 翻 true 全量重置；上次会话的输入与失败态不泄漏）──────────────
const name = ref('')
const path = ref('')
const upstream = ref('')
type BranchCondType = 'PATH' | 'HEADER' | 'QUERY'
const branch = reactive<{
  condition_type: BranchCondType
  operator: 'EQ' | 'NE' | 'CONTAINS' | 'REGEX' | 'EXISTS' | 'GT' | 'LT'
  condition_key: string
  condition_value: string
  target_route_id: string
}>({
  condition_type: 'PATH',
  operator: 'CONTAINS',
  condition_key: '',
  condition_value: '',
  target_route_id: ''
})

/** 输入即校验的 touch 跟踪：各自动过才各自报必填（pristine 空表单不铺满错误，只禁提交钮） */
const touched = reactive<Record<string, boolean>>({})
watch(name, () => (touched.name = true))
watch(path, () => (touched.path = true))
watch(upstream, () => (touched.upstream = true))
watch(
  () => [branch.condition_value, branch.condition_key, branch.target_route_id] as const,
  () => {
    touched.branchValue = true
    touched.branchKey = true
    touched.branchTarget = true
  }
)

const nameError = computed(() => (touched.name && !NAME_RE.test(name.value.trim()) ? t('v2.routeCreate.nameInvalid') : ''))
const pathError = computed(() => (touched.path && !PATH_RE.test(path.value.trim()) ? t('v2.routeCreate.pathInvalid') : ''))
const upstreamError = computed(() =>
  props.kind === 'BACKEND' && touched.upstream && !UPSTREAM_RE.test(upstream.value.trim()) ? t('v2.routeCreate.upstreamInvalid') : ''
)
const branchValueError = computed(() => {
  if (props.kind !== 'DISPATCH' || !touched.branchValue) return ''
  const v = branch.condition_value.trim()
  if (!v) return t('v2.routeCreate.branchValueInvalid')
  if (branch.condition_type === 'PATH' && !v.startsWith('/')) return t('v2.routeCreate.branchPathValueInvalid')
  return ''
})
const branchKeyError = computed(() =>
  props.kind === 'DISPATCH' && branch.condition_type !== 'PATH' && touched.branchKey && !branch.condition_key.trim()
    ? t('v2.routeCreate.branchKeyInvalid')
    : ''
)
const branchTargetError = computed(() =>
  props.kind === 'DISPATCH' && touched.branchTarget && !branch.target_route_id ? t('v2.routeCreate.branchTargetInvalid') : ''
)

/** 提交许可：全部字段过校验（必填空 = 不过）；未过校验提交钮不可用（票面 R3） */
const canSubmit = computed(() => {
  if (submitting.value || attachFailed.value) return false
  if (!NAME_RE.test(name.value.trim()) || !PATH_RE.test(path.value.trim())) return false
  if (props.kind === 'BACKEND') return UPSTREAM_RE.test(upstream.value.trim())
  const v = branch.condition_value.trim()
  if (!v || (branch.condition_type === 'PATH' && !v.startsWith('/'))) return false
  if (branch.condition_type !== 'PATH' && !branch.condition_key.trim()) return false
  return !!branch.target_route_id
})

// ── 目标路由候选（listRoutes 树拍平 → 仅 BACKEND × default；失败 ≠ 空态，行内可重试）──
const targets = ref<RouteNode[]>([])
const targetsLoading = ref(false)
const targetsFailed = ref(false)

function flattenRoutes(list: RouteNode[] | undefined, acc: RouteNode[] = []): RouteNode[] {
  for (const n of list ?? []) {
    acc.push(n)
    if (n.children?.length) flattenRoutes(n.children, acc)
  }
  return acc
}

async function loadTargets(): Promise<void> {
  targetsLoading.value = true
  try {
    const tree = await listRoutes()
    targets.value = flattenRoutes(tree).filter((r) => r.route_type === 'BACKEND' && (r.environment ?? 'default') === 'default')
    targetsFailed.value = false
  } catch {
    targets.value = []
    targetsFailed.value = true
  } finally {
    targetsLoading.value = false
  }
}

const branchTypeOptions = computed(() => (['PATH', 'HEADER', 'QUERY'] as BranchCondType[]).map((v) => ({ value: v, label: v })))
const OPERATOR_KEY: Record<string, string> = {
  EQ: 'operatorEq',
  NE: 'operatorNe',
  CONTAINS: 'operatorContains',
  REGEX: 'operatorRegex',
  EXISTS: 'operatorExists',
  GT: 'operatorGt',
  LT: 'operatorLt'
}
const branchOperatorOptions = computed(() =>
  ['EQ', 'NE', 'CONTAINS', 'REGEX', 'EXISTS', 'GT', 'LT'].map((op) => ({ value: op, label: t(`v2.edit.${OPERATOR_KEY[op]}`) }))
)
const targetOptions = computed(() => targets.value.map((r) => ({ value: r.id, label: `${r.route_name}（${r.path ?? ''}）` })))

// ── 挂载计划（R4）：P 随路径实时变化；深度警示由页面按路由树算好传入 ────────────
const attachPrefix = computed(() => deriveAttachPrefix(path.value))
const attachPlanText = computed(() =>
  props.parent?.dispatch ? t('v2.routeCreate.attachPlan', { name: props.parent.name, cond: attachPrefix.value || '—' }) : ''
)
const title = computed(() => (props.kind === 'DISPATCH' ? t('v2.routeToolbar.createDispatch') : t('v2.routes.create')))

// ── 提交 / 挂载失败态（R6）─────────────────────────────────────────────────
const submitting = ref(false)
const createError = ref('')
/** 非空 = 创建已成功但挂载失败：prefix 用创建时冻结值（重试不取表单现值）；id 空 = 响应缺
 *  id（无从重试，重试钮禁用） */
const attachFailed = ref<{ id: string; prefix: string; reason: string } | null>(null)
const attaching = ref(false)

/** 提交中（含重试挂载在途）不可关：Esc 通道（close-on-press-escape）与右上角 X（show-close）一起关 */
const canClose = computed(() => !submitting.value && !attaching.value)

function finishCreate(id: string, attached: boolean): void {
  emit('created', { id, attached })
  emit('update:open', false)
}

async function submit(): Promise<void> {
  if (!canSubmit.value) return
  createError.value = ''
  submitting.value = true
  try {
    const payload: Parameters<typeof createRoute>[0] = {
      route_name: name.value.trim(),
      route_type: props.kind,
      path: path.value.trim()
    }
    if (props.parent) payload.parent_route_id = props.parent.id
    // DISPATCH 不带 upstream_url，带 1 条首分支（priority 恒 1；PATH 时 key=value 同值，照向导）
    if (props.kind === 'BACKEND') {
      payload.upstream_url = upstream.value.trim()
    } else {
      payload.conditions = [
        {
          condition_type: branch.condition_type,
          operator: branch.operator,
          condition_key: branch.condition_type === 'PATH' ? branch.condition_value.trim() : branch.condition_key.trim(),
          condition_value: branch.condition_value.trim(),
          target_route_id: branch.target_route_id,
          priority: 1
        }
      ]
    }
    const created = await createRoute(payload)
    const newId = created?.id ? String(created.id) : ''
    if (props.parent?.dispatch) {
      const prefix = deriveAttachPrefix(path.value)
      if (!newId) {
        // 响应缺 id：路由已建成但无法挂载（明确告警，不许静默）；重试钮禁用，只能关闭走刷新出口
        attachFailed.value = { id: '', prefix, reason: t('v2.routeCreate.noIdWarn') }
        return
      }
      try {
        await attachRouteToParent(props.parent.id, newId, prefix, { readFailedMessage: t('v2.routeCreate.attachReadFailed') })
      } catch (e) {
        attachFailed.value = { id: newId, prefix, reason: msg(e) }
        return
      }
    }
    finishCreate(newId, true)
  } catch (e) {
    createError.value = msg(e)
  } finally {
    submitting.value = false
  }
}

/** 重试挂载：幂等闸在 attachRouteToParent（已有指向新路由的条件 = 已挂上不再 POST）；
 *  前缀用失败态冻结值（不取表单现值）。此态绝不重发 createRoute。 */
async function retryAttach(): Promise<void> {
  const failed = attachFailed.value
  if (!failed || attaching.value || !failed.id || !props.parent) return
  attaching.value = true
  try {
    await attachRouteToParent(props.parent.id, failed.id, failed.prefix, { readFailedMessage: t('v2.routeCreate.attachReadFailed') })
    attachFailed.value = null
    finishCreate(failed.id, true)
  } catch (e) {
    attachFailed.value = { ...failed, reason: msg(e) }
  } finally {
    attaching.value = false
  }
}

/** FcDialog 的 update:open（X / Esc / footer 钮共用）：未挂载态任何关闭 = 放弃挂载，
 *  照常 emit created(attached:false) 让父层刷新 + 选中（此时它是孤立根节点） */
function onDialogToggle(v: boolean): void {
  if (v) {
    emit('update:open', true)
    return
  }
  if (!canClose.value) return
  const failed = attachFailed.value
  if (failed) {
    attachFailed.value = null
    finishCreate(failed.id, false)
    return
  }
  emit('update:open', false)
}

/** S28-U4b：Esc 关窗走自持的 document 级监听（RouteNodeMenu 同款先例）——EP 的
 *  closeOnPressEscape 在 jsdom 合成事件下不响应，且「提交中不可关」要连 Esc 一起守，
 *  统一走 canClose 单一闸门。提交中 preventDefault 兜底，防页面级 Esc 语义漏出。 */
function onDocKeydown(e: KeyboardEvent): void {
  if (!props.open || e.key !== 'Escape') return
  e.preventDefault()
  if (!canClose.value) return
  onDialogToggle(false)
}
onMounted(() => document.addEventListener('keydown', onDocKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onDocKeydown))

// open 翻 true：全量重置 + DISPATCH 预载目标候选
watch(
  () => props.open,
  (v) => {
    if (!v) return
    name.value = ''
    path.value = ''
    upstream.value = ''
    branch.condition_type = 'PATH'
    branch.operator = 'CONTAINS'
    branch.condition_key = ''
    branch.condition_value = ''
    branch.target_route_id = ''
    for (const k of Object.keys(touched)) touched[k] = false
    createError.value = ''
    attachFailed.value = null
    targets.value = []
    targetsFailed.value = false
    if (props.kind === 'DISPATCH') void loadTargets()
  },
  { immediate: true }
)

// vm 通道（jsdom 无法驱动 FcSelect 交互面，Wizard/RouteEditForm 先例）：测试经 wrapper.vm 驱动
defineExpose({ name, path, upstream, branch, targets, targetsFailed, targetsLoading, loadTargets, attachFailed })
</script>

<template>
  <!-- S28-U4b: in-page create dialog (R2) — FcDialog gives role=dialog / title / draggable.
       Esc is owned by the component's document-level handler (single canClose gate, see
       onDocKeydown — EP's closeOnPressEscape stays off); the top-right X (show-close) is the
       other channel; both are disabled while submitting. -->
  <FcDialog :open="open" :title="title" width="520px" :close-on-press-escape="false" :show-close="canClose" @update:open="onDialogToggle">
    <!-- 已创建未挂载态（R6）：原因 + 重试挂载 + 关闭；绝不重复创建 -->
    <div v-if="attachFailed" class="rcd-body" data-testid="rcd-not-attached">
      <p class="rcd-notattach-h">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <b>{{ t('v2.routeCreate.notAttachedTitle') }}</b>
      </p>
      <p class="rcd-notattach-reason" data-testid="rcd-not-attach-reason" role="alert">{{ t('v2.routeCreate.notAttachedReason', { reason: attachFailed.reason }) }}</p>
      <p class="rcd-hint">{{ t('v2.routeCreate.notAttachedHint') }}</p>
    </div>
    <!-- 表单态（R3）：输入即校验，错误行内显示在对应字段下 -->
    <div v-else class="rcd-body" data-testid="rcd-dialog">
      <label class="rcd-label" for="rcd-name">{{ t('v2.routeCreate.nameLabel') }}</label>
      <FcInput id="rcd-name" v-model="name" data-testid="rcd-name" :error="nameError" />
      <label class="rcd-label" for="rcd-path">{{ t('v2.routeCreate.pathLabel') }}</label>
      <FcInput id="rcd-path" v-model="path" data-testid="rcd-path" :error="pathError" placeholder="/api/order/**" />
      <template v-if="kind === 'BACKEND'">
        <label class="rcd-label" for="rcd-upstream">{{ t('v2.routeCreate.upstreamLabel') }}</label>
        <FcInput id="rcd-upstream" v-model="upstream" data-testid="rcd-upstream" :error="upstreamError" placeholder="http://" />
      </template>
      <template v-else>
        <b class="rcd-section">{{ t('v2.routeCreate.branchSection') }}</b>
        <div class="rcd-branch-grid">
          <label class="rcd-label">{{ t('v2.routeCreate.branchTypeLabel') }}</label>
          <label class="rcd-label">{{ t('v2.routeCreate.operatorLabel') }}</label>
          <FcSelect v-model="branch.condition_type" :options="branchTypeOptions" data-testid="rcd-branch-type" />
          <FcSelect v-model="branch.operator" :options="branchOperatorOptions" data-testid="rcd-branch-operator" />
        </div>
        <label class="rcd-label" for="rcd-branch-key">{{ t('v2.routeCreate.keyLabel') }}</label>
        <FcInput id="rcd-branch-key" v-model="branch.condition_key" data-testid="rcd-branch-key" :error="branchKeyError" :disabled="branch.condition_type === 'PATH'" placeholder="X-Tenant" />
        <label class="rcd-label" for="rcd-branch-value">{{ t('v2.routeCreate.valueLabel') }}</label>
        <FcInput id="rcd-branch-value" v-model="branch.condition_value" data-testid="rcd-branch-value" :error="branchValueError" placeholder="/api/order/**" />
        <label class="rcd-label">{{ t('v2.routeCreate.targetLabel') }}</label>
        <FcSelect v-model="branch.target_route_id" :options="targetOptions" :loading="targetsLoading" :placeholder="t('v2.routeCreate.targetLabel')" data-testid="rcd-branch-target" />
        <p v-if="targetsFailed" class="rcd-field-error" data-testid="rcd-target-error" role="alert">
          {{ t('v2.routeCreate.targetLoadFailed') }}
          <FcButton variant="text" size="sm" data-testid="rcd-target-retry" @click="loadTargets">{{ t('v2.routeCreate.retryLoad') }}</FcButton>
        </p>
        <p v-else-if="!targetsLoading && targets.length === 0" class="rcd-field-error" data-testid="rcd-target-empty" role="note">{{ t('v2.routeCreate.targetEmpty') }}</p>
        <p v-if="branchTargetError" class="rcd-field-error" role="alert">{{ branchTargetError }}</p>
      </template>
      <!-- 挂载计划（R4）：P 随路径实时变化；父路由已处最大深度 → 黄色警示不阻断 -->
      <template v-if="attachPlanText">
        <p class="rcd-hint" data-testid="rcd-attach-plan" role="note">{{ attachPlanText }}</p>
        <p v-if="parentAtMaxDepth" class="rcd-depth-warn" data-testid="rcd-depth-warn" role="alert">{{ t('v2.routeCreate.depthWarn', { max: MAX_DISPATCH_DEPTH }) }}</p>
      </template>
      <p v-if="createError" class="rcd-create-error" data-testid="rcd-create-error" role="alert">{{ createError }}</p>
    </div>
    <template #footer>
      <template v-if="attachFailed">
        <FcButton variant="secondary" data-testid="rcd-not-attach-close" @click="onDialogToggle(false)">{{ t('v2.routeCreate.close') }}</FcButton>
        <FcButton variant="primary" :loading="attaching" :disabled="!attachFailed.id" data-testid="rcd-retry-attach" @click="retryAttach">
          {{ t('v2.routeCreate.retryAttach') }}
        </FcButton>
      </template>
      <template v-else>
        <FcButton variant="secondary" data-testid="rcd-cancel" @click="onDialogToggle(false)">{{ t('common.cancel') }}</FcButton>
        <FcButton variant="primary" :disabled="!canSubmit" :loading="submitting" data-testid="rcd-submit" @click="submit">{{ t('v2.routeCreate.submit') }}</FcButton>
      </template>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
/* S28-U4b：窗体内排版（全走主题 token；布局类按 SDK 边界允许手写） */
.rcd-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rcd-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}
.rcd-section {
  margin-top: 6px;
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}
.rcd-branch-grid {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 4px 10px;
}
.rcd-hint {
  margin: 4px 0 0;
  padding: 8px 10px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}
.rcd-field-error {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
}
.rcd-depth-warn {
  margin: 4px 0 0;
  padding: 8px 10px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 35%, transparent);
  border-radius: var(--app-radius-md);
}
.rcd-create-error {
  margin: 4px 0 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  border-radius: var(--app-radius-md);
}
.rcd-notattach-h {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  color: var(--app-color-warning-text);
}
.rcd-notattach-reason {
  margin: 0;
  font-size: 12.5px;
  line-height: 1.6;
  color: var(--app-text);
  word-break: break-all;
}
</style>
