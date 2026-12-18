<script setup lang="ts">
defineOptions({ name: 'V2DeveloperApiDocs' })
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { FcButton, FcIcon } from '@/components/sdk'
import { toast } from '@/components'
import { getToken } from '@/api/http'

interface OpenApiParam {
  name: string
  in: 'path' | 'query' | 'header' | 'cookie'
  required?: boolean
  description?: string
  schema?: Record<string, any>
}

interface EndpointItem {
  id: string
  method: string
  path: string
  tag: string
  summary: string
  description: string
  parameters: OpenApiParam[]
  requestBodySchema: Record<string, any> | null
  requestBodyRequired: boolean
  responses: Record<string, any>
}

const loading = ref(true)
const loadError = ref('')
const specTitle = ref('Gateway4j Admin API')
const specVersion = ref('')
const rawSpecJson = ref('')
const schemas = ref<Record<string, any>>({})
const endpoints = ref<EndpointItem[]>([])

const search = ref('')
const collapsedTags = reactive<Record<string, boolean>>({})
const selectedId = ref('')

// Try-it-out state
const paramValues = reactive<Record<string, string>>({})
const bodyDraft = ref('')
const sending = ref(false)
const tryStatus = ref<number | null>(null)
const tryDurationMs = ref<number | null>(null)
const tryResponse = ref('')
const tryError = ref('')

const HTTP_METHODS = ['get', 'post', 'put', 'patch', 'delete']

function resolveRef(obj: any, depth = 0): any {
  if (!obj || typeof obj !== 'object' || depth > 6) return obj
  if (typeof obj.$ref === 'string' && obj.$ref.startsWith('#/components/schemas/')) {
    const name = obj.$ref.slice('#/components/schemas/'.length)
    return resolveRef(schemas.value[name] ?? {}, depth + 1)
  }
  return obj
}

function buildSampleFromSchema(schema: any, depth = 0): any {
  if (!schema || depth > 4) return {}
  const s = resolveRef(schema, depth)
  if (!s || typeof s !== 'object') return {}
  if (s.example !== undefined) return s.example
  if (s.default !== undefined) return s.default
  if (Array.isArray(s.enum) && s.enum.length > 0) return s.enum[0]
  const t = Array.isArray(s.type) ? s.type.find((x: string) => x !== 'null') : s.type
  if (t === 'string') return ''
  if (t === 'integer' || t === 'number') return 0
  if (t === 'boolean') return false
  if (t === 'array') return s.items ? [buildSampleFromSchema(s.items, depth + 1)] : []
  if (t === 'object' || s.properties) {
    const out: Record<string, any> = {}
    for (const [k, v] of Object.entries(s.properties ?? {})) {
      out[k] = buildSampleFromSchema(v, depth + 1)
    }
    return out
  }
  return {}
}

function formatSchemaType(schema: any): string {
  const s = resolveRef(schema)
  if (!s || typeof s !== 'object') return 'any'
  const t = Array.isArray(s.type) ? s.type.filter((x: string) => x !== 'null').join(' | ') : s.type
  if (t === 'array' && s.items) return `${formatSchemaType(s.items)}[]`
  if (s.format) return `${t || 'string'} (${s.format})`
  return t || (s.properties ? 'object' : 'any')
}

async function loadSpec() {
  loading.value = true
  loadError.value = ''
  try {
    const res = await fetch('/v1/api-docs')
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    const spec = (await res.json()) as Record<string, any>
    rawSpecJson.value = JSON.stringify(spec, null, 2)
    specTitle.value = spec.info?.title || 'Gateway4j Admin API'
    specVersion.value = spec.info?.version || spec.openapi || ''
    schemas.value = spec.components?.schemas ?? {}

    const list: EndpointItem[] = []
    const paths = spec.paths ?? {}
    for (const [p, pathItem] of Object.entries<any>(paths)) {
      if (!pathItem || typeof pathItem !== 'object') continue
      for (const m of HTTP_METHODS) {
        const op = pathItem[m]
        if (!op) continue
        const tag = Array.isArray(op.tags) && op.tags.length > 0 ? String(op.tags[0]) : 'default'
        const reqSchema = op.requestBody?.content?.['application/json']?.schema ?? null
        list.push({
          id: `${m.toUpperCase()} ${p}`,
          method: m.toUpperCase(),
          path: p,
          tag,
          summary: op.summary || op.operationId || p,
          description: op.description || '',
          parameters: Array.isArray(op.parameters) ? op.parameters : [],
          requestBodySchema: reqSchema,
          requestBodyRequired: Boolean(op.requestBody?.required),
          responses: op.responses ?? {}
        })
      }
    }
    list.sort((a, b) => a.tag.localeCompare(b.tag) || a.path.localeCompare(b.path) || a.method.localeCompare(b.method))
    endpoints.value = list
    if (list.length > 0 && !selectedId.value) {
      selectedId.value = list[0].id
    }
  } catch (e: unknown) {
    loadError.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

const filteredEndpoints = computed(() => {
  const q = search.value.trim().toLowerCase()
  if (!q) return endpoints.value
  return endpoints.value.filter(
    (ep) =>
      ep.path.toLowerCase().includes(q) ||
      ep.method.toLowerCase().includes(q) ||
      ep.summary.toLowerCase().includes(q) ||
      ep.tag.toLowerCase().includes(q)
  )
})

const groupedEndpoints = computed(() => {
  const map = new Map<string, EndpointItem[]>()
  for (const ep of filteredEndpoints.value) {
    const arr = map.get(ep.tag)
    if (arr) arr.push(ep)
    else map.set(ep.tag, [ep])
  }
  return Array.from(map.entries()).map(([tag, items]) => ({ tag, items }))
})

const selected = computed(() => endpoints.value.find((e) => e.id === selectedId.value) ?? null)

watch(selected, (ep) => {
  for (const k of Object.keys(paramValues)) delete paramValues[k]
  tryStatus.value = null
  tryDurationMs.value = null
  tryResponse.value = ''
  tryError.value = ''
  if (!ep) {
    bodyDraft.value = ''
    return
  }
  for (const p of ep.parameters) {
    const def = p.schema?.default
    paramValues[`${p.in}:${p.name}`] = def !== undefined ? String(def) : ''
  }
  if (ep.requestBodySchema) {
    bodyDraft.value = JSON.stringify(buildSampleFromSchema(ep.requestBodySchema), null, 2)
  } else {
    bodyDraft.value = ''
  }
})

function buildRequestUrl(ep: EndpointItem): string {
  let url = ep.path
  const queryParts: string[] = []
  for (const p of ep.parameters) {
    const val = (paramValues[`${p.in}:${p.name}`] ?? '').trim()
    if (p.in === 'path') {
      url = url.replace(`{${p.name}}`, encodeURIComponent(val || `{${p.name}}`))
    } else if (p.in === 'query' && val !== '') {
      queryParts.push(`${encodeURIComponent(p.name)}=${encodeURIComponent(val)}`)
    }
  }
  return queryParts.length > 0 ? `${url}?${queryParts.join('&')}` : url
}

async function sendTryRequest() {
  const ep = selected.value
  if (!ep || sending.value) return
  sending.value = true
  tryStatus.value = null
  tryDurationMs.value = null
  tryResponse.value = ''
  tryError.value = ''
  const started = performance.now()
  try {
    const headers: Record<string, string> = {}
    const token = getToken()
    if (token) headers.Authorization = `Bearer ${token}`
    for (const p of ep.parameters) {
      if (p.in === 'header') {
        const v = (paramValues[`header:${p.name}`] ?? '').trim()
        if (v) headers[p.name] = v
      }
    }
    const init: RequestInit = { method: ep.method, headers }
    if (ep.method !== 'GET' && ep.method !== 'HEAD' && bodyDraft.value.trim()) {
      headers['Content-Type'] = 'application/json'
      init.body = bodyDraft.value
    }
    const res = await fetch(buildRequestUrl(ep), init)
    tryStatus.value = res.status
    tryDurationMs.value = Math.round(performance.now() - started)
    const text = await res.text()
    try {
      tryResponse.value = JSON.stringify(JSON.parse(text), null, 2)
    } catch {
      tryResponse.value = text
    }
  } catch (e: unknown) {
    tryDurationMs.value = Math.round(performance.now() - started)
    tryError.value = e instanceof Error ? e.message : String(e)
  } finally {
    sending.value = false
  }
}

async function copySpecUrl() {
  const url = `${window.location.origin}/v1/api-docs`
  await navigator.clipboard.writeText(url)
  toast.success('已复制 OpenAPI 地址')
}

function downloadSpec() {
  if (!rawSpecJson.value) return
  const blob = new Blob([rawSpecJson.value], { type: 'application/json;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'gateway4j-openapi.json'
  a.click()
  URL.revokeObjectURL(url)
}

function toggleTag(tag: string) {
  collapsedTags[tag] = !collapsedTags[tag]
}

onMounted(() => {
  void loadSpec()
})
</script>

<template>
  <div class="api-page" data-testid="developer-api-docs">
    <header class="api-head">
      <div class="api-head-left">
        <h1 class="api-title">{{ specTitle }}</h1>
        <span v-if="specVersion" class="api-chip">{{ specVersion }}</span>
        <span class="api-chip">{{ endpoints.length }} 个接口</span>
      </div>
      <div class="api-head-acts">
        <FcButton size="sm" variant="secondary" @click="copySpecUrl">
          <FcIcon name="ri-link" :size="13" />
          复制 OpenAPI URL
        </FcButton>
        <FcButton size="sm" variant="secondary" :disabled="!rawSpecJson" @click="downloadSpec">
          <FcIcon name="ri-download-2-line" :size="13" />
          下载 openapi.json
        </FcButton>
        <FcButton size="sm" variant="secondary" :loading="loading" @click="loadSpec">
          <FcIcon name="ri-refresh-line" :size="13" />
          刷新
        </FcButton>
      </div>
    </header>

    <div v-if="loadError" class="api-err" role="alert">
      加载 `/v1/api-docs` 失败：{{ loadError }}
    </div>

    <div v-else class="api-body">
      <aside class="api-sidebar">
        <el-input
          v-model="search"
          class="fc-input"
          size="small"
          clearable
          placeholder="搜索路径、方法或摘要…"
          data-testid="api-docs-search"
        />
        <div class="api-groups">
          <div v-for="g in groupedEndpoints" :key="g.tag" class="api-group">
            <button type="button" class="api-group-hd" @click="toggleTag(g.tag)">
              <FcIcon :name="collapsedTags[g.tag] ? 'ri-arrow-right-s-line' : 'ri-arrow-down-s-line'" :size="14" />
              <span class="api-group-name">{{ g.tag }}</span>
              <span class="api-group-cnt">{{ g.items.length }}</span>
            </button>
            <div v-if="!collapsedTags[g.tag]" class="api-group-list">
              <button
                v-for="ep in g.items"
                :key="ep.id"
                type="button"
                class="api-ep"
                :class="{ 'is-active': selectedId === ep.id }"
                @click="selectedId = ep.id"
              >
                <span class="api-method" :class="`is-${ep.method.toLowerCase()}`">{{ ep.method }}</span>
                <span class="api-ep-path" :title="ep.path">{{ ep.path }}</span>
              </button>
            </div>
          </div>
          <p v-if="!loading && groupedEndpoints.length === 0" class="api-empty">无匹配接口</p>
        </div>
      </aside>

      <section v-if="selected" class="api-detail">
        <div class="api-detail-hd">
          <span class="api-method is-lg" :class="`is-${selected.method.toLowerCase()}`">{{ selected.method }}</span>
          <code class="api-detail-path">{{ selected.path }}</code>
          <span class="api-chip">{{ selected.tag }}</span>
        </div>
        <p class="api-detail-summary">{{ selected.summary }}</p>
        <p v-if="selected.description" class="api-detail-desc">{{ selected.description }}</p>

        <div v-if="selected.parameters.length > 0" class="api-section">
          <h2 class="api-sec-title">请求参数</h2>
          <table class="api-table">
            <thead>
              <tr>
                <th>名称</th>
                <th>位置</th>
                <th>类型</th>
                <th>调试值</th>
              </tr>
            </thead>
            <tbody>
              <tr v-for="p in selected.parameters" :key="`${p.in}:${p.name}`">
                <td>
                  <code>{{ p.name }}</code>
                  <span v-if="p.required" class="api-req">*</span>
                </td>
                <td><span class="api-in">{{ p.in }}</span></td>
                <td><code>{{ formatSchemaType(p.schema) }}</code></td>
                <td>
                  <el-input
                    v-model="paramValues[`${p.in}:${p.name}`]"
                    class="fc-input"
                    size="small"
                    :placeholder="p.description || p.name"
                  />
                </td>
              </tr>
            </tbody>
          </table>
        </div>

        <div v-if="selected.requestBodySchema || (selected.method !== 'GET' && selected.method !== 'DELETE')" class="api-section">
          <h2 class="api-sec-title">
            请求体（application/json）
            <span v-if="selected.requestBodyRequired" class="api-req">*</span>
          </h2>
          <el-input
            v-model="bodyDraft"
            class="fc-input api-json-input"
            type="textarea"
            :rows="7"
            placeholder="{ }"
          />
        </div>

        <div class="api-try-bar">
          <FcButton variant="primary" size="sm" :loading="sending" data-testid="api-docs-send" @click="sendTryRequest">
            <FcIcon name="ri-play-line" :size="13" />
            在线调试（自动带当前登录 Token）
          </FcButton>
          <code class="api-try-url">{{ selected.method }} {{ buildRequestUrl(selected) }}</code>
        </div>

        <div v-if="tryStatus !== null || tryError" class="api-section">
          <div class="api-res-hd">
            <h2 class="api-sec-title">调试响应</h2>
            <span
              v-if="tryStatus !== null"
              class="api-status"
              :class="tryStatus >= 200 && tryStatus < 300 ? 'is-ok' : 'is-err'"
            >
              HTTP {{ tryStatus }}
            </span>
            <span v-if="tryDurationMs !== null" class="api-chip">{{ tryDurationMs }} ms</span>
          </div>
          <p v-if="tryError" class="api-err">{{ tryError }}</p>
          <pre v-else class="api-pre">{{ tryResponse || '(empty body)' }}</pre>
        </div>

        <div class="api-section">
          <h2 class="api-sec-title">响应定义</h2>
          <div class="api-res-list">
            <div v-for="(val, code) in selected.responses" :key="code" class="api-res-row">
              <span class="api-chip">{{ code }}</span>
              <span>{{ val?.description || 'OK' }}</span>
            </div>
          </div>
        </div>
      </section>

      <section v-else class="api-detail api-detail-empty">
        {{ loading ? '正在加载 OpenAPI 文档…' : '请在左侧选择接口' }}
      </section>
    </div>
  </div>
</template>

<style scoped lang="scss">
.api-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  height: calc(100vh - 84px);
  min-height: 520px;
}

.api-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.api-head-left {
  display: flex;
  align-items: center;
  gap: 8px;
}

.api-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.api-head-acts {
  display: flex;
  align-items: center;
  gap: 8px;
}

.api-chip {
  padding: 2px 8px;
  font-size: 11.5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: 999px;
}

.api-body {
  flex: 1;
  min-height: 0;
  display: grid;
  grid-template-columns: 320px 1fr;
  gap: 12px;
}

.api-sidebar,
.api-detail {
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  min-height: 0;
}

.api-sidebar {
  display: flex;
  flex-direction: column;
  gap: 10px;
  padding: 12px;
}

.api-groups {
  flex: 1;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.api-group-hd {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 4px;
  padding: 5px 6px;
  border: none;
  background: transparent;
  color: var(--app-text-primary);
  font-size: 12.5px;
  font-weight: 600;
  cursor: pointer;
  border-radius: var(--app-radius-sm);

  &:hover {
    background: var(--app-bg-muted);
  }
}

.api-group-name {
  flex: 1;
  text-align: left;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.api-group-cnt {
  font-size: 11px;
  color: var(--app-text-secondary);
}

.api-group-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  padding-left: 6px;
}

.api-ep {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 7px;
  padding: 6px 8px;
  border: none;
  background: transparent;
  border-radius: var(--app-radius-sm);
  cursor: pointer;
  text-align: left;
  color: var(--app-text-secondary);

  &:hover {
    background: var(--app-bg-muted);
    color: var(--app-text-primary);
  }

  &.is-active {
    background: color-mix(in srgb, var(--app-primary) 12%, transparent);
    color: var(--app-text-primary);
  }
}

.api-ep-path {
  font-size: 12px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.api-method {
  flex: none;
  min-width: 46px;
  text-align: center;
  padding: 1px 5px;
  font-size: 10.5px;
  font-weight: 700;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  border-radius: 4px;

  &.is-lg {
    padding: 3px 8px;
    font-size: 12px;
  }

  &.is-get {
    color: #059669;
    background: color-mix(in srgb, #10b981 14%, transparent);
  }
  &.is-post {
    color: #2563eb;
    background: color-mix(in srgb, #3b82f6 14%, transparent);
  }
  &.is-put,
  &.is-patch {
    color: #d97706;
    background: color-mix(in srgb, #f59e0b 14%, transparent);
  }
  &.is-delete {
    color: #dc2626;
    background: color-mix(in srgb, #ef4444 14%, transparent);
  }
}

.api-detail {
  padding: 18px 20px;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.api-detail-empty {
  align-items: center;
  justify-content: center;
  color: var(--app-text-secondary);
  font-size: 13px;
}

.api-detail-hd {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.api-detail-path {
  font-size: 14px;
  font-weight: 600;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-text-primary);
}

.api-detail-summary {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.api-detail-desc {
  margin: -6px 0 0;
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.api-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.api-sec-title {
  margin: 0;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text-secondary);
}

.api-req {
  color: var(--app-color-danger);
  margin-left: 2px;
}

.api-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;

  th,
  td {
    padding: 6px 8px;
    border-bottom: 1px solid var(--app-border-extra-light);
    text-align: left;
  }

  th {
    font-weight: 600;
    color: var(--app-text-secondary);
    background: var(--app-bg-muted);
  }
}

.api-in {
  font-size: 11px;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--app-bg-muted);
  color: var(--app-text-secondary);
}

.api-json-input :deep(textarea) {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 12px;
}

.api-try-bar {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 10px;
}

.api-try-url {
  font-size: 12px;
  color: var(--app-text-secondary);
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  word-break: break-all;
}

.api-res-hd {
  display: flex;
  align-items: center;
  gap: 8px;
}

.api-status {
  padding: 2px 8px;
  border-radius: 999px;
  font-size: 11.5px;
  font-weight: 600;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;

  &.is-ok {
    color: #059669;
    background: color-mix(in srgb, #10b981 14%, transparent);
  }
  &.is-err {
    color: #dc2626;
    background: color-mix(in srgb, #ef4444 14%, transparent);
  }
}

.api-pre {
  margin: 0;
  padding: 12px;
  max-height: 360px;
  overflow: auto;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  font-size: 12px;
  line-height: 1.5;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-text-primary);
}

.api-res-list {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.api-res-row {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.api-err {
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  font-size: 12.5px;
  color: var(--app-color-danger);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
}

.api-empty {
  text-align: center;
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

@media (max-width: 900px) {
  .api-body {
    grid-template-columns: 1fr;
  }
}
</style>
