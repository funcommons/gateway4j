<script setup lang="ts">
defineOptions({ name: 'RouteCreateDialog' })
/**
 * 四层模型节点创建弹窗：
 * - DOMAIN（域名）：域名 Host（默认 *，支持通配），无独立名称属性
 * - RULE（路径/条件）：匹配路径（必填），无独立名称属性
 * - SERVICE（服务）：上游地址（必填）+ 名称（可选，默认上游地址）
 */
import { computed, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon } from '@/components/sdk'
import { createRoute } from '@/api/routes'
import { deriveAttachPrefix, attachRouteToParent } from '../composables/routeAttach'

const MAX_DISPATCH_DEPTH = 5
const PATH_RE = /^\/[^\s]+$/
const UPSTREAM_RE = /^https?:\/\/\S+$/
const HOST_RE = /^(\*|(\*\.)?[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?(?:\.[A-Za-z0-9](?:[A-Za-z0-9-]{0,61}[A-Za-z0-9])?)*(?::\d{1,5})?)$/

interface Props {
  open: boolean
  kind: 'DISPATCH' | 'BACKEND'
  /** 四层模型节点角色：DOMAIN（域名）/ RULE（路径/条件）/ SERVICE（服务）；缺省按 kind + parent 推导 */
  nodeRole?: 'DOMAIN' | 'RULE' | 'SERVICE'
  parent: { id: string; name: string; dispatch: boolean } | null
  parentAtMaxDepth?: boolean
}

const props = withDefaults(defineProps<Props>(), {
  nodeRole: undefined,
  parentAtMaxDepth: false
})

const emit = defineEmits<{
  'update:open': [boolean]
  created: [route: { id: string; attached: boolean }]
}>()

const { t } = useI18n()
const msg = (e: unknown): string => (e instanceof Error && e.message ? e.message : String(e))

const effectiveRole = computed<'DOMAIN' | 'RULE' | 'SERVICE'>(() => {
  if (props.nodeRole) return props.nodeRole
  if (props.kind === 'BACKEND') return 'SERVICE'
  return props.parent ? 'RULE' : 'DOMAIN'
})

// ── 表单状态 ─────────────────────────────────────────────────────────────
const name = ref('')
const host = ref('*')
const path = ref('')
const upstream = ref('')
const remark = ref('')

const touched = reactive<Record<string, boolean>>({})
watch(name, () => (touched.name = true))
watch(host, () => (touched.host = true))
watch(path, () => (touched.path = true))
watch(upstream, () => (touched.upstream = true))

const hostError = computed(() => {
  if (effectiveRole.value !== 'DOMAIN' || !touched.host) return ''
  const v = host.value.trim()
  if (!v) return t('v2.routeCreate.hostInvalid')
  return HOST_RE.test(v) ? '' : t('v2.routeCreate.hostInvalid')
})
const nameError = computed(() => {
  if (effectiveRole.value !== 'SERVICE') return ''
  const v = name.value.trim()
  return v.length > 255 ? t('v2.routeCreate.nameInvalid') : ''
})
const pathError = computed(() => {
  if (effectiveRole.value !== 'RULE' || !touched.path) return ''
  const v = path.value.trim()
  if (!v) return t('v2.routeCreate.pathRequired')
  return PATH_RE.test(v) ? '' : t('v2.routeCreate.pathInvalid')
})
const upstreamError = computed(() =>
  effectiveRole.value === 'SERVICE' && touched.upstream && !UPSTREAM_RE.test(upstream.value.trim())
    ? t('v2.routeCreate.upstreamInvalid')
    : ''
)

const canSubmit = computed(() => {
  if (submitting.value || attachFailed.value) return false
  if (effectiveRole.value === 'SERVICE') {
    return name.value.trim().length <= 255 && UPSTREAM_RE.test(upstream.value.trim())
  }
  if (effectiveRole.value === 'DOMAIN') return HOST_RE.test(host.value.trim())
  return PATH_RE.test(path.value.trim())
})

const attachPrefix = computed(() => (effectiveRole.value === 'RULE' ? deriveAttachPrefix(path.value) : '/'))
const attachPlanText = computed(() =>
  props.parent?.dispatch ? t('v2.routeCreate.attachPlan', { name: props.parent.name, cond: attachPrefix.value || '—' }) : ''
)
const title = computed(() => {
  if (effectiveRole.value === 'SERVICE') return t('v2.routeToolbar.createService')
  if (effectiveRole.value === 'DOMAIN') return t('v2.routeToolbar.createDomain')
  return props.parent ? t('v2.routeToolbar.createSubRoute') : t('v2.routeToolbar.createRule')
})

// ── 提交 / 挂载失败态 ─────────────────────────────────────────────────────
const submitting = ref(false)
const createError = ref('')
const attachFailed = ref<{ id: string; prefix: string; reason: string } | null>(null)
const attaching = ref(false)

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
    const role = effectiveRole.value
    const h = host.value.trim()
    const rawPath = path.value.trim()
    const resolvedName =
      role === 'SERVICE'
        ? name.value.trim() || upstream.value.trim()
        : role === 'DOMAIN'
          ? h || '*'
          : rawPath
    const payload: Parameters<typeof createRoute>[0] = {
      route_name: resolvedName,
      route_type: role === 'SERVICE' ? 'BACKEND' : 'DISPATCH',
      metadata: { node_role: role },
      ...(role === 'DOMAIN' ? { path: '/**', host: h || '*' } : role === 'RULE' ? { path: rawPath } : {})
    }
    if (props.parent) payload.parent_route_id = props.parent.id
    if (role === 'SERVICE') payload.upstream_url = upstream.value.trim()
    const trimmedRemark = remark.value.trim()
    if (trimmedRemark) payload.remark = trimmedRemark

    const created = await createRoute(payload)
    const newId = created?.id ? String(created.id) : ''
    if (props.parent?.dispatch) {
      const prefix = role === 'RULE' ? deriveAttachPrefix(rawPath) : '/'
      if (!newId) {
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

function onDocKeydown(e: KeyboardEvent): void {
  if (!props.open || e.key !== 'Escape') return
  e.preventDefault()
  if (!canClose.value) return
  onDialogToggle(false)
}
onMounted(() => document.addEventListener('keydown', onDocKeydown))
onBeforeUnmount(() => document.removeEventListener('keydown', onDocKeydown))

watch(
  () => props.open,
  (v) => {
    if (!v) return
    name.value = ''
    host.value = effectiveRole.value === 'DOMAIN' ? '*' : ''
    path.value = ''
    upstream.value = ''
    remark.value = ''
    for (const k of Object.keys(touched)) touched[k] = false
    createError.value = ''
    attachFailed.value = null
  },
  { immediate: true }
)

defineExpose({ name, host, path, upstream, remark, attachFailed })
</script>

<template>
  <FcDialog :open="open" :title="title" width="480px" :close-on-press-escape="false" :show-close="canClose" @update:open="onDialogToggle">
    <div v-if="attachFailed" class="rcd-body" data-testid="rcd-not-attached">
      <p class="rcd-notattach-h">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <b>{{ t('v2.routeCreate.notAttachedTitle') }}</b>
      </p>
      <p class="rcd-notattach-reason" data-testid="rcd-not-attach-reason" role="alert">{{ t('v2.routeCreate.notAttachedReason', { reason: attachFailed.reason }) }}</p>
      <p class="rcd-hint">{{ t('v2.routeCreate.notAttachedHint') }}</p>
    </div>
    <div v-else class="rcd-body" data-testid="rcd-dialog">
      <template v-if="effectiveRole === 'DOMAIN'">
        <label class="rcd-label" for="rcd-host">{{ t('v2.routeCreate.hostLabel') }}</label>
        <el-input id="rcd-host" v-model="host" class="fc-input" data-testid="rcd-host" :placeholder="t('v2.routeCreate.hostPlaceholder')" />
        <p v-if="hostError" class="fc-input__error rcd-field-error" data-testid="rcd-host-error" role="alert">{{ hostError }}</p>
      </template>

      <template v-else-if="effectiveRole === 'RULE'">
        <label class="rcd-label" for="rcd-path">{{ t('v2.routeCreate.pathLabel') }}</label>
        <el-input id="rcd-path" v-model="path" class="fc-input" data-testid="rcd-path" placeholder="/api/order/**" @blur="touched.path = true" />
        <p v-if="pathError" class="fc-input__error rcd-field-error" data-testid="rcd-path-error" role="alert">{{ pathError }}</p>
      </template>

      <template v-else>
        <label class="rcd-label" for="rcd-upstream">{{ t('v2.routeCreate.upstreamLabel') }}</label>
        <el-input id="rcd-upstream" v-model="upstream" class="fc-input" data-testid="rcd-upstream" placeholder="http://" />
        <p v-if="upstreamError" class="fc-input__error rcd-field-error" role="alert">{{ upstreamError }}</p>

        <label class="rcd-label" for="rcd-name">{{ t('v2.routeCreate.serviceNameLabel') }}</label>
        <el-input id="rcd-name" v-model="name" class="fc-input" data-testid="rcd-name" :placeholder="t('v2.routeCreate.serviceNameOptionalPlaceholder')" />
        <p v-if="nameError" class="fc-input__error rcd-field-error" role="alert">{{ nameError }}</p>
      </template>

      <label class="rcd-label" for="rcd-remark">{{ t('route.remark') }}</label>
      <el-input
        id="rcd-remark"
        v-model="remark"
        class="fc-input"
        data-testid="rcd-remark"
        maxlength="200"
        placeholder="可选，填写后将在拓扑节点上显示"
      />

      <template v-if="attachPlanText">
        <p class="rcd-hint" data-testid="rcd-attach-plan" role="note">{{ attachPlanText }}</p>
        <p v-if="parentAtMaxDepth" class="rcd-depth-warn" data-testid="rcd-depth-warn" role="alert">{{ t('v2.routeCreate.depthWarn', { max: MAX_DISPATCH_DEPTH }) }}</p>
      </template>
      <p v-if="createError" class="rcd-create-error" data-testid="rcd-create-error" role="alert">{{ createError }}</p>
    </div>
    <template #footer>
      <template v-if="attachFailed">
        <FcButton variant="secondary" data-testid="rcd-not-attach-close" @click="onDialogToggle(false)">{{ t('v2.routeCreate.close') }}</FcButton>
        <FcButton v-if="attachFailed.id" variant="primary" :loading="attaching" data-testid="rcd-not-attach-retry" @click="retryAttach">{{ t('v2.routeCreate.retryAttach') }}</FcButton>
      </template>
      <template v-else>
        <FcButton variant="secondary" :disabled="submitting" data-testid="rcd-cancel" @click="onDialogToggle(false)">{{ t('common.cancel') }}</FcButton>
        <FcButton variant="primary" :loading="submitting" :disabled="!canSubmit" data-testid="rcd-submit" @click="submit">{{ t('v2.routeCreate.submit') }}</FcButton>
      </template>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
.rcd-body {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rcd-label {
  margin-top: 2px;
  font-size: 12px;
  color: var(--app-text-secondary);
}
.rcd-hint {
  margin: 4px 0 0;
  padding: 8px 10px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}
.rcd-depth-warn {
  margin: 0;
  padding: 8px 10px;
  font-size: 11.5px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 35%, transparent);
  border-radius: var(--app-radius-md);
}
.rcd-field-error {
  margin: 0;
  font-size: 11.5px;
  color: var(--app-color-danger);
}
.rcd-create-error {
  margin: 4px 0 0;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  border-radius: var(--app-radius-md);
}
.rcd-notattach-h {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  font-size: 13px;
  color: var(--app-color-warning-text);
}
.rcd-notattach-reason {
  margin: 0;
  font-size: 12px;
  color: var(--app-text);
}
</style>
