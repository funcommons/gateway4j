<template>
  <FcSection data-testid="mon-error-logs">
    <template #header>
      <div class="mon-err-head">
        <div class="mon-err-title">
          <span class="mon-err-title-text">{{ t('v2.monitor.errorLogsTitle') }}</span>
          <span class="mon-err-count">{{ logs.length }}</span>
        </div>
        <div class="mon-err-controls">
          <FcSegmented v-model="level" :options="levelOpts" size="sm" data-testid="mon-err-level" />
          <FcSegmented v-model="app" :options="appOpts" size="sm" data-testid="mon-err-app" />
          <el-input
            v-model="keyword"
            class="fc-input mon-err-search"
            size="small"
            clearable
            :placeholder="t('v2.monitor.errorLogsSearch')"
            data-testid="mon-err-search"
            @keyup.enter="loadLogs"
            @clear="loadLogs"
          />
          <FcButton variant="secondary" size="sm" :loading="loading" data-testid="mon-err-refresh" @click="loadLogs">
            <FcIcon name="ri-refresh-line" :size="13" />
            {{ t('v2.monitor.errorLogsRefresh') }}
          </FcButton>
        </div>
      </div>
    </template>

    <div class="mon-err-body">
      <div v-if="logs.length === 0 && !loading" class="mon-empty" data-testid="mon-err-empty">
        {{ t('v2.monitor.errorLogsEmpty') }}
      </div>
      <div v-else class="mon-err-list">
        <div
          v-for="(item, idx) in logs"
          :key="`${item.ts}-${idx}`"
          class="mon-err-row"
          :class="{ 'is-open': expandedIdx === idx }"
        >
          <div class="mon-err-summary" @click="toggleExpand(idx)">
            <span class="mon-err-lv" :class="item.level === 'ERROR' ? 'is-err' : 'is-warn'">{{ item.level }}</span>
            <span class="mon-err-time">{{ fmtTime(item.ts, item.ts_iso || item['@timestamp']) }}</span>
            <span v-if="item.app" class="mon-err-app-tag">{{ shortApp(item.app) }}</span>
            <span class="mon-err-msg" :title="item.message">{{ item.message || item.logger }}</span>
            <FcButton
              v-if="hasTopologyTarget(item)"
              variant="text"
              size="sm"
              class="mon-err-locate-btn"
              :title="t('v2.diagnostics.locateInTopology')"
              :aria-label="t('v2.diagnostics.locateInTopology')"
              data-testid="mon-err-locate"
              @click.stop="locateInTopology(item)"
            >
              <FcIcon name="ri-node-tree" :size="13" />
              <span>{{ t('v2.diagnostics.locateInTopology') }}</span>
            </FcButton>
            <button
              v-if="item.trace_id"
              type="button"
              class="mon-err-trace-btn fc-button-ghost"
              :title="t('v2.monitor.errorLogsViewTrace')"
              @click.stop="openTrace(item.trace_id)"
            >
              {{ item.trace_id }}
            </button>
          </div>
          <div v-if="expandedIdx === idx" class="mon-err-detail">
            <div class="mon-err-meta">
              <span><b>Logger:</b> {{ item.logger || '—' }}</span>
              <span v-if="item.thread"><b>Thread:</b> {{ item.thread }}</span>
              <span v-if="item.host"><b>Host:</b> {{ item.host }}</span>
            </div>
            <pre v-if="item.exception" class="mon-err-stack">{{ item.exception }}</pre>
          </div>
        </div>
      </div>
    </div>

    <FcDialog
      :open="traceOpen"
      :title="t('v2.monitor.errorLogsTraceTitle', { traceId: activeTraceId })"
      width="760px"
      @update:open="(v: boolean) => { traceOpen = v }"
    >
      <div class="mon-trace-body">
        <div v-if="traceLoading" class="mon-empty">{{ t('common.loading') }}</div>
        <div v-else-if="traceLogs.length === 0" class="mon-empty">{{ t('v2.monitor.errorLogsTraceEmpty') }}</div>
        <div v-else class="mon-trace-list">
          <div v-for="(line, i) in traceLogs" :key="`${line.ts}-${i}`" class="mon-trace-line">
            <span class="mon-err-lv" :class="line.level === 'ERROR' ? 'is-err' : line.level === 'WARN' ? 'is-warn' : 'is-info'">
              {{ line.level }}
            </span>
            <span class="mon-err-time">{{ fmtTime(line.ts, line.ts_iso || line['@timestamp']) }}</span>
            <span v-if="line.app" class="mon-err-app-tag">{{ shortApp(line.app) }}</span>
            <span class="mon-trace-msg">{{ line.message }}</span>
            <pre v-if="line.exception" class="mon-err-stack">{{ line.exception }}</pre>
          </div>
        </div>
      </div>
    </FcDialog>
  </FcSection>
</template>

<script setup lang="ts">
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { FcButton, FcDialog, FcIcon, FcSection, FcSegmented } from '@/components'
import { fetchRecentErrorLogs, fetchTraceLogs, type ErrorLogItem } from '@/api/v2'

type ErrorLogRow = ErrorLogItem & {
  uri?: string | null
  path?: string | null
  route_id?: string | number | null
  routeId?: string | number | null
  '@timestamp'?: string | null
}

const { t } = useI18n()
const router = useRouter()

const level = ref<'ERROR' | 'WARN'>('ERROR')
const app = ref<string>('')
const keyword = ref('')
const loading = ref(false)
const logs = ref<ErrorLogRow[]>([])
const expandedIdx = ref<number | null>(null)

const traceOpen = ref(false)
const activeTraceId = ref('')
const traceLoading = ref(false)
const traceLogs = ref<ErrorLogRow[]>([])

const levelOpts = computed(() => [
  { value: 'ERROR', label: t('v2.monitor.errorLogsLevelError') },
  { value: 'WARN', label: t('v2.monitor.errorLogsLevelWarn') }
])

const appOpts = computed(() => [
  { value: '', label: t('v2.monitor.errorLogsAppAll') },
  { value: 'gateway', label: 'gateway' },
  { value: 'admin', label: 'admin' }
])

async function loadLogs() {
  loading.value = true
  try {
    const res = await fetchRecentErrorLogs({
      level: level.value,
      app: app.value || undefined,
      keyword: keyword.value.trim() || undefined,
      limit: 50
    })
    logs.value = Array.isArray(res) ? res : []
    expandedIdx.value = null
  } catch {
    logs.value = []
  } finally {
    loading.value = false
  }
}

function toggleExpand(idx: number) {
  expandedIdx.value = expandedIdx.value === idx ? null : idx
}

function extractPathFromMessage(message?: string | null): string | undefined {
  if (!message) return undefined
  const kvMatch = message.match(/\b(?:uri|path)=([^\s,;)\]]+)/i)
  if (kvMatch?.[1]) return kvMatch[1]
  const httpMatch = message.match(/\b(?:GET|POST|PUT|DELETE|PATCH|HEAD|OPTIONS)\s+(\/[^\s,;)\]]+)/)
  return httpMatch?.[1]
}

function buildTopologyQuery(item: ErrorLogRow): Record<string, string> | null {
  const rawRouteId = item.route_id ?? item.routeId
  const select = rawRouteId != null && String(rawRouteId).trim() ? String(rawRouteId).trim() : undefined
  const rawUrl = item.uri || item.path || extractPathFromMessage(item.message)
  const simulateUrl = rawUrl && rawUrl.trim() ? rawUrl.trim() : undefined
  if (!select && !simulateUrl) return null
  const query: Record<string, string> = {}
  if (select) query.select = select
  if (simulateUrl) query.simulateUrl = simulateUrl
  return query
}

function hasTopologyTarget(item: ErrorLogRow): boolean {
  return buildTopologyQuery(item) !== null
}

function locateInTopology(item: ErrorLogRow): void {
  const query = buildTopologyQuery(item)
  if (!query) return
  void router.push({ path: '/v2/routes/topology', query })
}

async function openTrace(traceId: string) {
  activeTraceId.value = traceId
  traceOpen.value = true
  traceLoading.value = true
  traceLogs.value = []
  try {
    const res = await fetchTraceLogs(traceId)
    traceLogs.value = Array.isArray(res) ? res : []
  } catch {
    traceLogs.value = []
  } finally {
    traceLoading.value = false
  }
}

function shortApp(name: string): string {
  return name.replace(/^gateway4j-/, '')
}

function fmtTime(ts: number | string | null | undefined, iso?: string | null): string {
  let d: Date | null = null
  const numTs = typeof ts === 'string' && /^\d+$/.test(ts.trim())
    ? Number(ts.trim())
    : typeof ts === 'number'
      ? ts
      : NaN
  if (Number.isFinite(numTs) && numTs > 0) {
    d = new Date(numTs)
  } else if (iso && String(iso).trim()) {
    d = new Date(String(iso).trim())
  }
  if (!d || Number.isNaN(d.getTime())) return '—'
  const p = (n: number) => String(n).padStart(2, '0')
  return `${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}:${p(d.getSeconds())}`
}

watch([level, app], () => {
  void loadLogs()
})

onMounted(() => {
  void loadLogs()
})
</script>

<style scoped lang="scss">
.mon-err-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  padding-bottom: 10px;
}

.mon-err-title {
  display: inline-flex;
  align-items: center;
  gap: 8px;
}

.mon-err-title-text {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.mon-err-count {
  font-size: 11px;
  font-weight: 600;
  padding: 1px 7px;
  border-radius: 999px;
  background: var(--app-bg-muted);
  color: var(--app-text-secondary);
}

.mon-err-controls {
  display: inline-flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.mon-err-search {
  width: 180px;
}

.mon-err-body {
  padding-top: 10px;
}

.mon-err-list {
  display: flex;
  flex-direction: column;
  max-height: 360px;
  overflow-y: auto;
}

.mon-err-row {
  border-bottom: 1px solid var(--app-border-extra-light);

  &:last-child {
    border-bottom: none;
  }
}

.mon-err-summary {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  font-size: 12px;
  cursor: pointer;

  &:hover {
    background: var(--app-bg-muted);
  }
}

.mon-err-lv {
  flex: none;
  font-size: 10.5px;
  font-weight: 700;
  padding: 1px 6px;
  border-radius: 4px;

  &.is-err {
    color: var(--app-color-danger);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  }

  &.is-warn {
    color: var(--app-color-warning);
    background: color-mix(in srgb, var(--app-color-warning) 14%, transparent);
  }

  &.is-info {
    color: var(--app-text-secondary);
    background: var(--app-bg-muted);
  }
}

.mon-err-time {
  flex: none;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  font-size: 11px;
  color: var(--app-text-secondary);
}

.mon-err-app-tag {
  flex: none;
  font-size: 10.5px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--app-bg-muted);
  color: var(--app-text-secondary);
}

.mon-err-msg {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  color: var(--app-text);
}

.mon-err-locate-btn {
  flex: none;
  padding: 2px 6px;
  font-size: 11px;
  gap: 4px;
}

.mon-err-trace-btn {
  flex: none;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  font-size: 11px;
  padding: 2px 6px;
  border: 1px solid var(--app-border-extra-light);
  border-radius: 4px;
  background: transparent;
  color: var(--app-primary);
  cursor: pointer;

  &:hover {
    background: color-mix(in srgb, var(--app-primary) 10%, transparent);
  }
}

.mon-err-detail {
  padding: 8px 12px 10px;
  background: var(--app-bg-muted);
  border-top: 1px dashed var(--app-border-extra-light);
}

.mon-err-meta {
  display: flex;
  flex-wrap: wrap;
  gap: 12px;
  font-size: 11px;
  color: var(--app-text-secondary);
  margin-bottom: 6px;
}

.mon-err-stack {
  margin: 0;
  padding: 8px 10px;
  max-height: 220px;
  overflow: auto;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: 6px;
  white-space: pre-wrap;
  word-break: break-all;
}

.mon-trace-body {
  max-height: 60vh;
  overflow-y: auto;
}

.mon-trace-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.mon-trace-line {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 6px;
  padding: 6px 8px;
  border-radius: 6px;
  background: var(--app-bg-muted);
  font-size: 12px;
}

.mon-trace-msg {
  flex: 1;
  min-width: 200px;
  word-break: break-word;
  color: var(--app-text);
}
</style>
