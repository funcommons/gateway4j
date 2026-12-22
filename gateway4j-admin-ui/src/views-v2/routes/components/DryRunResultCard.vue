<script setup lang="ts">
defineOptions({ name: 'DryRunResultCard' })
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcTag } from '@/components/sdk'

export interface DryRunChainNode {
  id?: string
  route_id?: string
  name?: string
  route_name?: string
  route_type?: 'GATEWAY' | 'DISPATCH' | 'BACKEND' | string
  label?: string
  host?: string | null
  path?: string | null
  upstream_url?: string | null
  role?: 'GATEWAY' | 'DOMAIN' | 'RULE' | 'SERVICE' | string
  type?: string
}

export interface DryRunUrlTransform {
  original_url?: string
  original_path?: string
  rewritten_path?: string
  filters?: string[]
  applied_filters?: string[]
  final_upstream_url?: string | null
  final_url?: string
  upstream_url?: string
  target_url?: string
}

export interface DryRunPluginTraceItem {
  plugin_id?: string
  plugin_name: string
  scope?: string
  route_id?: string | null
  order?: number
  sort_order?: number
  decision: 'BYPASS' | 'EXECUTE' | 'SKIP' | string
  matched_bypass_rule?: string | null
  bypass_rule?: string | null
  matched_rule?: string | null
  reason?: string | null
}

export interface DryRunResult {
  matched: boolean
  route_id?: string | null
  route_name?: string | null
  reason?: string | null
  route?: {
    id: string
    route_name: string
    route_type?: string
    path?: string
    upstream_url?: string
  } | null
  dispatch?: {
    resolved_target?: {
      id: string
      route_name: string
      upstream_url?: string
    } | null
  } | null
  matched_chain?: DryRunChainNode[]
  url_transform?: DryRunUrlTransform | null
  plugin_trace?: DryRunPluginTraceItem[]
}

const props = withDefaults(
  defineProps<{
    result: DryRunResult | null
    loading?: boolean
  }>(),
  {
    loading: false,
  },
)

const emit = defineEmits<{
  selectRoute: [routeId: string]
  close: []
}>()

const { t } = useI18n()

interface NormalizedChainItem {
  id: string | null
  label: string
  isGateway: boolean
}

const chainItems = computed<NormalizedChainItem[]>(() => {
  const res = props.result
  if (!res) return []
  if (Array.isArray(res.matched_chain) && res.matched_chain.length > 0) {
    return res.matched_chain.map((node, idx) => {
      const rawId = node.id || node.route_id || null
      const isGw =
        node.route_type === 'GATEWAY' ||
        node.role === 'GATEWAY' ||
        rawId === 'gateway' ||
        (!rawId && idx === 0)
      return {
        id: isGw || rawId === 'candidate' ? null : rawId,
        label:
          isGw
            ? t('v2.dryRun.gatewayRoot')
            : node.label || node.route_name || node.name || node.path || node.host || '-',
        isGateway: isGw,
      }
    })
  }
  const fallback: NormalizedChainItem[] = []
  if (res.matched) {
    fallback.push({ id: null, label: t('v2.dryRun.gatewayRoot'), isGateway: true })
    if (res.route) {
      fallback.push({
        id: res.route.id,
        label: res.route.route_name || res.route.path || res.route.id,
        isGateway: false,
      })
    } else if (res.route_name) {
      fallback.push({
        id: res.route_id ?? null,
        label: res.route_name,
        isGateway: false,
      })
    }
    const resolved = res.dispatch?.resolved_target
    if (resolved) {
      fallback.push({
        id: resolved.id,
        label: resolved.route_name || resolved.id,
        isGateway: false,
      })
    }
  }
  return fallback
})

const isNoTarget = computed(() =>
  Boolean(
    props.result?.matched &&
      props.result?.route?.route_type === 'DISPATCH' &&
      !props.result?.dispatch?.resolved_target,
  ),
)

const statusTagColor = computed<'success' | 'warning'>(() =>
  props.result?.matched && !isNoTarget.value ? 'success' : 'warning',
)

const statusTagText = computed(() => {
  if (!props.result?.matched) return t('v2.dryRun.unmatched')
  if (isNoTarget.value) return t('v2.dryRun.matchedNoTarget')
  return t('v2.dryRun.matched')
})

const originalUrl = computed(() => {
  const ut = props.result?.url_transform
  return ut?.original_url || ut?.original_path || props.result?.route?.path || ''
})

const rewrittenPath = computed(() => {
  const ut = props.result?.url_transform
  const rw = (ut?.rewritten_path ?? '').trim()
  const orig = (ut?.original_path || ut?.original_url || '').trim()
  return rw && rw !== orig ? rw : ''
})

const appliedFilters = computed<string[]>(() => {
  const ut = props.result?.url_transform
  const list = ut?.applied_filters ?? ut?.filters
  return Array.isArray(list) ? list : []
})

const finalUrl = computed(() => {
  const ut = props.result?.url_transform
  return (
    ut?.final_upstream_url ||
    ut?.final_url ||
    ut?.target_url ||
    ut?.upstream_url ||
    props.result?.dispatch?.resolved_target?.upstream_url ||
    props.result?.route?.upstream_url ||
    ''
  )
})

const pluginTrace = computed<DryRunPluginTraceItem[]>(() => {
  const list = props.result?.plugin_trace
  return Array.isArray(list) ? list : []
})

function onNodeClick(item: NormalizedChainItem) {
  if (!item.id) return
  emit('selectRoute', item.id)
}

function decisionColor(decision: string): 'success' | 'primary' | 'gray' {
  const upper = String(decision || '').toUpperCase()
  if (upper === 'BYPASS') return 'success'
  if (upper === 'EXECUTE') return 'primary'
  return 'gray'
}

function decisionLabel(item: DryRunPluginTraceItem): string {
  const upper = String(item.decision || '').toUpperCase()
  if (upper === 'BYPASS') {
    const rule = item.matched_bypass_rule || item.bypass_rule || item.matched_rule
    return rule ? t('v2.dryRun.decisionBypassRule', { rule }) : t('v2.dryRun.decisionBypass')
  }
  if (upper === 'EXECUTE') return t('v2.dryRun.decisionExecute')
  return item.decision || t('v2.dryRun.decisionSkip')
}
</script>

<template>
  <section class="dr-card" data-testid="dry-run-result-card" :aria-label="t('v2.dryRun.title')">
    <header class="dr-head">
      <div class="dr-head-left">
        <FcIcon name="ri-route-line" :size="15" />
        <span class="dr-title">{{ t('v2.dryRun.title') }}</span>
        <FcTag
          v-if="!loading && result"
          size="sm"
          :color="statusTagColor"
          data-testid="dry-run-status-tag"
        >
          {{ statusTagText }}
        </FcTag>
      </div>
      <FcButton
        variant="text"
        size="sm"
        :aria-label="t('common.close')"
        data-testid="dry-run-close"
        @click="emit('close')"
      >
        <FcIcon name="ri-close-line" :size="15" />
      </FcButton>
    </header>

    <div v-if="loading" class="dr-loading" data-testid="dry-run-loading">
      <FcIcon name="ri-loader-4-line" :size="15" class="dr-spin" />
      <span>{{ t('v2.dryRun.loading') }}</span>
    </div>

    <div v-else-if="!result" class="dr-empty">
      <span>{{ t('v2.dryRun.empty') }}</span>
    </div>

    <div v-else-if="!result.matched" class="dr-unmatched" data-testid="dry-run-unmatched">
      <FcIcon name="ri-error-warning-line" :size="15" />
      <span>{{ result.reason || t('v2.dryRun.unmatchedReason') }}</span>
    </div>

    <div v-else class="dr-sections">
      <div v-if="isNoTarget" class="dr-no-target-warn" data-testid="dry-run-no-target-warn" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ t('v2.dryRun.noTargetWarning') }}</span>
      </div>

      <!-- ① Route Match Chain -->
      <div class="dr-sec" data-testid="dry-run-chain">
        <div class="dr-sec-hd">
          <span class="dr-step">{{ 1 }}</span>
          <span class="dr-sec-title">{{ t('v2.dryRun.sectionChain') }}</span>
        </div>
        <nav class="dr-chain" :aria-label="t('v2.dryRun.sectionChain')">
          <template v-for="(item, idx) in chainItems" :key="`${item.id ?? item.label}-${idx}`">
            <FcIcon v-if="idx > 0" name="ri-arrow-right-s-line" :size="14" class="dr-arrow" />
            <button
              v-if="item.id"
              type="button"
              class="dr-crumb is-clickable fc-button-ghost"
              :data-testid="`dry-run-chain-node-${item.id}`"
              @click="onNodeClick(item)"
            >
              <FcIcon name="ri-node-tree" :size="12" />
              <span>{{ item.label }}</span>
            </button>
            <span v-else class="dr-crumb is-root">
              <FcIcon v-if="item.isGateway" name="ri-server-line" :size="12" />
              <span>{{ item.label }}</span>
            </span>
          </template>
        </nav>
      </div>

      <!-- ② URL Transform Preview -->
      <div class="dr-sec" data-testid="dry-run-url">
        <div class="dr-sec-hd">
          <span class="dr-step">{{ 2 }}</span>
          <span class="dr-sec-title">{{ t('v2.dryRun.sectionUrl') }}</span>
        </div>
        <div class="dr-url-box">
          <div class="dr-url-row">
            <span class="dr-url-lb">{{ t('v2.dryRun.originalUrl') }}</span>
            <code class="dr-mono">{{ originalUrl || '-' }}</code>
          </div>
          <div v-if="rewrittenPath" class="dr-url-row" data-testid="dry-run-rewritten-path">
            <span class="dr-url-lb">{{ t('v2.dryRun.rewrittenPath') }}</span>
            <code class="dr-mono">{{ rewrittenPath }}</code>
          </div>
          <div class="dr-url-row">
            <span class="dr-url-lb">{{ t('v2.dryRun.appliedFilters') }}</span>
            <div v-if="appliedFilters.length > 0" class="dr-filter-list">
              <FcTag v-for="(f, fIdx) in appliedFilters" :key="fIdx" size="sm" color="gray">
                <span class="dr-mono">{{ f }}</span>
              </FcTag>
            </div>
            <span v-else class="dr-muted">{{ t('v2.dryRun.noFilters') }}</span>
          </div>
          <div class="dr-url-row">
            <span class="dr-url-lb">{{ t('v2.dryRun.finalUrl') }}</span>
            <code v-if="finalUrl" class="dr-mono is-target">{{ finalUrl }}</code>
            <span v-else class="dr-muted">{{ isNoTarget ? t('v2.dryRun.noBackendResolved') : '-' }}</span>
          </div>
        </div>
      </div>

      <!-- ③ Plugin Chain Dry-Run -->
      <div class="dr-sec" data-testid="dry-run-plugins">
        <div class="dr-sec-hd">
          <span class="dr-step">{{ 3 }}</span>
          <span class="dr-sec-title">{{ t('v2.dryRun.sectionPlugins') }}</span>
          <FcTag v-if="pluginTrace.length > 0" size="sm" color="gray">
            {{ pluginTrace.length }}
          </FcTag>
        </div>
        <ol v-if="pluginTrace.length > 0" class="dr-plugin-list">
          <li
            v-for="(item, pIdx) in pluginTrace"
            :key="`${item.plugin_id ?? item.plugin_name}-${pIdx}`"
            class="dr-plugin-item"
            :data-testid="`dry-run-plugin-${pIdx}`"
          >
            <span class="dr-plugin-idx">{{ pIdx + 1 }}</span>
            <span class="dr-plugin-name">{{ item.plugin_name }}</span>
            <FcTag v-if="item.scope" size="sm" color="gray">
              {{ item.scope }}
            </FcTag>
            <FcTag
              class="dr-plugin-decision"
              size="sm"
              :color="decisionColor(item.decision)"
            >
              {{ decisionLabel(item) }}
            </FcTag>
          </li>
        </ol>
        <p v-else class="dr-muted dr-no-plugins">
          {{ t('v2.dryRun.noPlugins') }}
        </p>
      </div>
    </div>
  </section>
</template>

<style scoped lang="scss">
.dr-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px 14px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-md);
  color: var(--app-text-primary);
}

.dr-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.dr-head-left {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.dr-title {
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.dr-loading,
.dr-empty,
.dr-unmatched {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 8px 10px;
  font-size: 12.5px;
  border-radius: var(--app-radius-sm);
}

.dr-loading,
.dr-empty {
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
}

.dr-unmatched {
  color: var(--app-color-warning);
  background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
}

.dr-no-target-warn {
  display: flex;
  align-items: flex-start;
  gap: 6px;
  padding: 8px 10px;
  font-size: 12px;
  line-height: 1.45;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 35%, transparent);
  border-radius: var(--app-radius-sm);
}

.dr-spin {
  animation: dr-rotate 1s linear infinite;
}

@keyframes dr-rotate {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}

.dr-sections {
  display: flex;
  flex-direction: column;
  gap: 10px;
  max-height: min(55vh, 420px);
  overflow-y: auto;
  padding-right: 2px;
}

.dr-sec {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding-top: 8px;
  border-top: 1px solid var(--app-border-extra-light);
}

.dr-sec-hd {
  display: flex;
  align-items: center;
  gap: 6px;
}

.dr-step {
  width: 18px;
  height: 18px;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: 999px;
  font-size: 11px;
  font-weight: 600;
  color: var(--app-color-primary);
  background: color-mix(in srgb, var(--app-color-primary) 12%, transparent);
}

.dr-sec-title {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.dr-chain {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.dr-arrow {
  color: var(--app-text-secondary);
}

.dr-crumb {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 9px;
  font-size: 12px;
  border-radius: 999px;
  border: 1px solid var(--app-border-light);
  background: var(--app-bg-muted);
  color: var(--app-text-primary);

  &.is-clickable {
    cursor: pointer;
    transition: border-color 0.15s ease, background-color 0.15s ease;

    &:hover {
      border-color: var(--app-color-primary);
      background: color-mix(in srgb, var(--app-color-primary) 8%, var(--app-bg-card));
      color: var(--app-color-primary);
    }
  }

  &.is-root {
    color: var(--app-text-secondary);
  }
}

.dr-url-box {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 8px 10px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-sm);
}

.dr-url-row {
  display: flex;
  align-items: baseline;
  gap: 8px;
  flex-wrap: wrap;
}

.dr-url-lb {
  flex: 0 0 auto;
  min-width: 72px;
  font-size: 11.5px;
  color: var(--app-text-secondary);
}

.dr-mono {
  font-family: var(--app-font-mono, var(--font-mono, ui-monospace, monospace));
  font-size: 12px;
  color: var(--app-text-primary);
  word-break: break-all;

  &.is-target {
    color: var(--app-color-primary);
    font-weight: 600;
  }
}

.dr-filter-list {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
}

.dr-muted {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.dr-plugin-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.dr-plugin-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 9px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-sm);
  font-size: 12.5px;
}

.dr-plugin-idx {
  width: 18px;
  height: 18px;
  flex: 0 0 auto;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  font-size: 11px;
  color: var(--app-text-secondary);
}

.dr-plugin-name {
  font-weight: 500;
  color: var(--app-text-primary);
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.dr-plugin-decision {
  margin-left: auto;
  flex: 0 0 auto;
}

.dr-no-plugins {
  margin: 0;
  padding: 6px 9px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-sm);
}
</style>
