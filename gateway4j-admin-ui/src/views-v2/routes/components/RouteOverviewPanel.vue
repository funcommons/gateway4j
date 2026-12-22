<template>
  <!-- 路由/服务属性面板「概览」标签：内联基础信息编辑 + 遮蔽预警 + 生命周期操作 -->
  <div class="ov" data-testid="rt-overview" role="complementary" :aria-label="t('v2.routeOverview.title')">
    <div class="ov-head">
      <b class="ov-name" data-testid="rt-overview-name" :title="displayTitle">{{ displayTitle }}</b>
      <span data-testid="rt-overview-status"><FcStatusBadge v-bind="statusBadge" /></span>
      <FcTag data-testid="rt-overview-type" color="gray" size="sm">{{ typeLabel }}</FcTag>
    </div>

    <p v-if="!hideReadonlyBanner && canEdit && !editableLifecycle" class="ov-readonly-tip" role="status">
      <FcIcon name="ri-information-line" :size="13" />
      <span>{{ t('v2.routeOverview.publishedReadonly') }}</span>
    </p>

    <div class="ov-form">
      <div v-if="role === 'service'" class="ov-field">
        <label class="ov-label" for="ov-name">{{ t('v2.routeCreate.serviceNameLabel') }}</label>
        <el-input
          id="ov-name"
          v-model="draft.route_name"
          class="fc-input"
          size="small"
          :disabled="!canSaveEdit"
          data-testid="rt-overview-input-name"
        />
      </div>

      <div v-if="role === 'domain'" class="ov-field">
        <label class="ov-label" for="ov-host">{{ t('v2.routeOverview.fieldHost') }}</label>
        <el-input
          id="ov-host"
          v-model="draft.host"
          class="fc-input"
          size="small"
          :disabled="!canSaveEdit"
          :placeholder="t('v2.routeCreate.hostPlaceholder')"
          data-testid="rt-overview-host"
        />
      </div>

      <div v-if="role === 'rule'" class="ov-field">
        <label class="ov-label" for="ov-path">{{ t('v2.routeOverview.fieldPath') }}</label>
        <el-input
          id="ov-path"
          v-model="draft.path"
          class="fc-input"
          size="small"
          :disabled="!canSaveEdit"
          placeholder="/api/**"
          data-testid="rt-overview-path"
        />
      </div>

      <div v-if="role === 'service'" class="ov-field">
        <label class="ov-label" for="ov-upstream">{{ t('v2.routeOverview.fieldUpstream') }}</label>
        <div class="ov-upstream-row">
          <el-input
            id="ov-upstream"
            v-model="draft.upstream_url"
            class="fc-input"
            size="small"
            :disabled="!canSaveEdit"
            placeholder="http://"
            data-testid="rt-overview-upstream"
          />
          <FcButton
            v-if="draft.upstream_url.trim()"
            size="sm"
            variant="secondary"
            :loading="probing"
            data-testid="rt-overview-probe"
            @click="onProbeUpstream"
          >
            {{ probing ? t('v2.probe.probing') : t('v2.probe.btn') }}
          </FcButton>
        </div>
        <div v-if="probeResult" class="ov-probe-res" data-testid="rt-overview-probe-result">
          <FcTag size="sm" :color="probeResult.reachable ? 'success' : 'danger'">
            {{ probeResultText }}
          </FcTag>
        </div>
      </div>

      <div class="ov-row-2">
        <div class="ov-field">
          <label class="ov-label" for="ov-sort">{{ t('route.sort') }}</label>
          <el-input-number
            id="ov-sort"
            v-model="draft.sort_order"
            :min="0"
            :max="9999"
            size="small"
            controls-position="right"
            :disabled="!canSaveEdit"
            style="width: 100%"
          />
        </div>
        <div class="ov-field">
          <label class="ov-label" for="ov-tags">{{ t('v2.routeOverview.fieldTags') }}</label>
          <el-input
            id="ov-tags"
            v-model="draft.tags"
            class="fc-input"
            size="small"
            :disabled="!canSaveEdit"
            placeholder="prod,pay"
          />
        </div>
      </div>

      <div class="ov-field">
        <label class="ov-label" for="ov-remark">{{ t('route.remark') }}</label>
        <el-input
          id="ov-remark"
          v-model="draft.remark"
          class="fc-input"
          type="textarea"
          :rows="2"
          maxlength="200"
          :disabled="!canSaveEdit"
        />
      </div>

      <div v-if="canSaveEdit && dirty" class="ov-save-bar">
        <FcButton variant="secondary" size="sm" :disabled="saving" @click="resetDraft">
          {{ t('common.reset') }}
        </FcButton>
        <FcButton variant="primary" size="sm" :loading="saving" data-testid="rt-overview-save" @click="saveDraft">
          {{ t('common.save') }}
        </FcButton>
      </div>
    </div>

    <!-- 遮蔽预警 -->
    <div
      v-if="shadow"
      class="ov-shadow"
      :class="`is-${shadow.level}`"
      :data-level="shadow.level"
      data-testid="rt-shadow-warn"
      role="alert"
      :aria-label="t('v2.routeOverview.shadowTitle')"
    >
      <div class="ov-shadow-head">
        <FcIcon name="ri-error-warning-line" :size="13" />
        <b>{{ shadow.level === 'certain' ? t('v2.routeOverview.shadowCertain') : t('v2.routeOverview.shadowPossible') }}</b>
      </div>
      <ul class="ov-shadow-list">
        <li v-for="(msg, i) in shadow.messages" :key="i" :data-testid="`rt-shadow-msg-${i}`">{{ msg }}</li>
      </ul>
    </div>

    <!-- 生命周期操作区（发布 / 下线 / 复制 / 删除；存在未保存修改时互斥隐藏，先保存或重置） -->
    <div v-if="!(canSaveEdit && dirty)" class="ov-actions" data-testid="rt-overview-actions">
      <FcButton
        v-for="item in menuItems"
        :key="item.key"
        :variant="item.danger ? 'danger' : 'secondary'"
        size="sm"
        :class="{ 'ov-act-danger': item.danger }"
        :disabled="busy || saving"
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
import { computed, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcStatusBadge, FcTag, toast } from '@/components'
import { updateRoute, type RouteNode } from '@/api/routes'
import { probeUpstream, type MonitorUpstreamProbeResult } from '@/api/monitor'
import { canEditRoute } from '@/composables/useRouteActions'
import { buildRouteMenu } from './routeMenu'

type BadgeTone = 'success' | 'processing' | 'error' | 'pending' | 'neutral'

interface Props {
  route: RouteNode
  host?: string
  nodeRole?: 'domain' | 'rule' | 'service'
  canEdit: boolean
  busy?: boolean
  hideReadonlyBanner?: boolean
}

const props = withDefaults(defineProps<Props>(), { busy: false, host: '', nodeRole: undefined, hideReadonlyBanner: false })

const emit = defineEmits<{
  action: [key: string]
  saved: []
}>()

const { t } = useI18n()

const isBackend = computed(() => props.route.route_type === 'BACKEND')
const role = computed<'domain' | 'rule' | 'service'>(() => {
  if (props.nodeRole) return props.nodeRole
  return isBackend.value ? 'service' : 'domain'
})
const editableLifecycle = computed(() => canEditRoute(props.route.status))
const canSaveEdit = computed(() => props.canEdit && editableLifecycle.value && !props.busy)

const hostFromRoute = computed(() => {
  const h = (props.host ?? '').trim() || (props.route.host ?? '').trim()
  if (h) return h
  for (const raw of props.route.predicates ?? []) {
    const s = String(raw ?? '').trim()
    if (s.startsWith('Host=')) {
      const val = s.slice('Host='.length).trim()
      if (val) return val
    }
  }
  return ''
})

const displayTitle = computed(() => {
  if (role.value === 'domain') return hostFromRoute.value || props.route.route_name
  if (role.value === 'rule') return (props.route.path ?? '').trim() || props.route.route_name
  return props.route.route_name
})

const draft = reactive({
  route_name: '',
  host: '',
  path: '',
  upstream_url: '',
  sort_order: 1,
  tags: '',
  remark: ''
})

const baseline = reactive({ ...draft })
const saving = ref(false)
const probing = ref(false)
const probeResult = ref<MonitorUpstreamProbeResult | null>(null)

const probeResultText = computed(() => {
  const r = probeResult.value
  if (!r) return ''
  const ms = Number(r.latency_ms ?? 0)
  const msVal = Number.isFinite(ms) ? Math.round(ms) : 0
  if (r.reachable) {
    if (r.status_code != null && Number(r.status_code) > 0) {
      return t('v2.probe.ok', { status: r.status_code, ms: msVal })
    }
    return t('v2.probe.okTcp', { ms: msVal })
  }
  return t('v2.probe.fail', { err: r.error || '-' })
})

async function onProbeUpstream(): Promise<void> {
  const url = draft.upstream_url.trim()
  if (!url || probing.value) return
  probing.value = true
  probeResult.value = null
  try {
    probeResult.value = await probeUpstream({ upstream_url: url, route_id: props.route.id })
  } catch (e: unknown) {
    probeResult.value = {
      reachable: false,
      error: e instanceof Error ? e.message : String(e)
    }
  } finally {
    probing.value = false
  }
}

watch(() => props.route.id, () => {
  probeResult.value = null
})

function syncFromProps(): void {
  const next = {
    route_name: props.route.route_name ?? '',
    host: hostFromRoute.value,
    path: props.route.path ?? '',
    upstream_url: props.route.upstream_url ?? '',
    sort_order: typeof props.route.sort_order === 'number' ? props.route.sort_order : 1,
    tags: props.route.tags ?? '',
    remark: props.route.remark ?? ''
  }
  Object.assign(draft, next)
  Object.assign(baseline, next)
}

watch(() => [props.route, props.host], syncFromProps, { immediate: true, deep: true })

const dirty = computed(
  () =>
    draft.route_name !== baseline.route_name ||
    draft.host !== baseline.host ||
    draft.path !== baseline.path ||
    draft.upstream_url !== baseline.upstream_url ||
    draft.sort_order !== baseline.sort_order ||
    draft.tags !== baseline.tags ||
    draft.remark !== baseline.remark
)

function resetDraft(): void {
  Object.assign(draft, baseline)
}

async function saveDraft(): Promise<void> {
  if (!canSaveEdit.value || !dirty.value || saving.value) return
  saving.value = true
  try {
    const patch: Record<string, unknown> = {}
    if (role.value === 'service' && draft.route_name.trim() !== baseline.route_name) {
      patch.route_name = draft.route_name.trim()
    }
    if (role.value === 'domain' && draft.host.trim() !== baseline.host) {
      const h = draft.host.trim()
      patch.host = h
      patch.route_name = h || '*'
      draft.route_name = h || '*'
    }
    if (role.value === 'rule' && draft.path.trim() !== baseline.path && draft.path.trim()) {
      const p = draft.path.trim()
      patch.path = p
      patch.route_name = p
      draft.route_name = p
    }
    if (isBackend.value && draft.upstream_url.trim() !== baseline.upstream_url) {
      patch.upstream_url = draft.upstream_url.trim()
    }
    if (draft.sort_order !== baseline.sort_order) patch.sort_order = draft.sort_order
    if (draft.tags.trim() !== baseline.tags) patch.tags = draft.tags.trim()
    if (draft.remark.trim() !== baseline.remark) patch.remark = draft.remark.trim()

    await updateRoute(props.route.id, patch)
    Object.assign(baseline, { ...draft })
    toast.success(t('common.success'))
    emit('saved')
  } catch (e: any) {
    toast.error(e?.message || t('common.saveFailed'))
  } finally {
    saving.value = false
  }
}

const typeLabel = computed(() => {
  if (role.value === 'service') return t('v2.routeOverview.typeBackend')
  if (role.value === 'domain') return t('v2.routeOverview.typeDomain')
  return t('v2.routeOverview.typeRule')
})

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

const shadow = computed<{ level: 'certain' | 'possible'; messages: string[] } | null>(() => {
  const ws = props.route.shadow_warnings ?? []
  if (!ws.length) return null
  return {
    level: ws.some((w) => w?.level === 'certain') ? 'certain' : 'possible',
    messages: ws.map((w) => w?.message ?? '')
  }
})

const menuItems = computed(() =>
  buildRouteMenu(props.route, { canEdit: props.canEdit }).filter((i) => i.visible && i.key !== 'edit')
)

function onAction(key: string) {
  if (props.busy || saving.value) return
  emit('action', key)
}
</script>

<style scoped lang="scss">
.ov {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}
.ov-head {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
  min-width: 0;
}
.ov-name {
  flex: 0 1 auto;
  min-width: 0;
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ov-readonly-tip {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 6px 9px;
  font-size: 11.5px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-warning) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.ov-form {
  display: flex;
  flex-direction: column;
  gap: 9px;
}
.ov-field {
  display: flex;
  flex-direction: column;
  gap: 3px;
  min-width: 0;
}
.ov-row-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 8px;
}
.ov-label {
  font-size: 11.5px;
  color: var(--app-text-secondary);
}
.ov-upstream-row {
  display: flex;
  align-items: center;
  gap: 6px;

  :deep(.el-input) {
    flex: 1;
    min-width: 0;
  }
}
.ov-probe-res {
  margin-top: 3px;
}
.ov-save-bar {
  display: flex;
  justify-content: flex-end;
  gap: 6px;
  padding-top: 2px;
}
.ov-shadow {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
  border: 1px solid transparent;

  &.is-certain {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
    border-color: color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
  &.is-possible {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border-color: color-mix(in srgb, var(--app-color-warning) 35%, transparent);
  }
}
.ov-shadow-head {
  display: flex;
  align-items: center;
  gap: 5px;
  font-size: 12px;
}
.ov-shadow-list {
  margin: 0;
  padding-left: 16px;
  font-size: 11.5px;
  line-height: 1.45;
  color: var(--app-text);
}
.ov-actions {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding-top: 6px;
  border-top: 1px solid var(--app-border-extra-light);
}
</style>
