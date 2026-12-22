<script setup lang="ts">
defineOptions({ name: 'V2DeveloperApiDocs' })
import { computed, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcEmpty, FcIcon, FcSection, FcSectionCard, FcSectionHeader, FcSidePanel, FcTag } from '@/components/sdk'
import { toast } from '@/components'
import { getToken } from '@/api/http'
import { renderGuideMarkdown } from '@/utils/pluginGuides'

interface OpenApiParam {
  name: string
  in: 'path' | 'query' | 'header' | 'cookie'
  required?: boolean
  description?: string
  example?: unknown
  schema?: Record<string, any>
}

interface SchemaFieldRow {
  path: string
  depth: number
  type: string
  required: boolean
  description: string
  example: string
  enumValues: string[]
}

interface ParsedResponse {
  code: string
  description: string
  fields: SchemaFieldRow[]
  sampleJson: string
}

interface EndpointItem {
  id: string
  method: string
  path: string
  tag: string
  summary: string
  description: string
  deprecated: boolean
  authType: 'bearer' | 'hmac' | 'none'
  parameters: OpenApiParam[]
  requestBodyDescription: string
  requestBodySchema: Record<string, any> | null
  requestBodyExample: string
  requestBodyRequired: boolean
  responses: Record<string, any>
}

interface TagMeta {
  name: string
  description?: string
}

const { t } = useI18n()

const loading = ref(true)
const loadError = ref('')
const specTitle = ref('Gateway4j Admin API')
const specVersion = ref('')
const specDescription = ref('')
const showOverview = ref(false)
const rawSpecJson = ref('')
const schemas = ref<Record<string, any>>({})
const tagOrder = ref<TagMeta[]>([])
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
const tryBizError = ref<{ code?: number | string; message?: string } | null>(null)

const specDescriptionHtml = computed(() => renderGuideMarkdown(specDescription.value))

const tryStatusLabel = computed(() => {
  if (tryStatus.value === null) return ''
  const base = t('v2.developer.httpStatus', { status: tryStatus.value })
  if (!tryBizError.value) return base
  const parts = [base]
  if (tryBizError.value.code !== undefined) parts.push(`业务码 ${tryBizError.value.code}`)
  if (tryBizError.value.message) parts.push(tryBizError.value.message)
  return parts.join(' · ')
})

const HTTP_METHODS = ['get', 'post', 'put', 'patch', 'delete']

function resolveRef(obj: any, depth = 0): any {
  if (!obj || typeof obj !== 'object' || depth > 8) return obj
  if (typeof obj.$ref === 'string' && obj.$ref.startsWith('#/components/schemas/')) {
    const name = obj.$ref.slice('#/components/schemas/'.length)
    const target = schemas.value[name] ?? {}
    // Merge sibling description/example if present
    return resolveRef({ ...target, ...(obj.description ? { description: obj.description } : {}), ...(obj.example !== undefined ? { example: obj.example } : {}) }, depth + 1)
  }
  if (Array.isArray(obj.allOf) && obj.allOf.length > 0) {
    const merged: Record<string, any> = { type: 'object', properties: {}, required: [] as string[] }
    for (const part of obj.allOf) {
      const r = resolveRef(part, depth + 1)
      if (r?.properties) Object.assign(merged.properties, r.properties)
      if (Array.isArray(r?.required)) merged.required.push(...r.required)
      if (r?.description && !merged.description) merged.description = r.description
    }
    return merged
  }
  return obj
}

function parseExampleValue(raw: unknown, schemaType?: string, schemaFormat?: string): unknown {
  if (raw === undefined || raw === null) return undefined
  if (typeof raw === 'string') {
    const trimmed = raw.trim()
    if (schemaType === 'string') {
      return raw
    }
    if (schemaType === 'integer' || schemaType === 'number') {
      // Preserve Snowflake / int64 / 16+ digit ID strings to avoid JS precision loss
      if (schemaFormat === 'int64' || /^-?\d{16,}$/.test(trimmed)) return raw
      const n = Number(trimmed)
      if (!Number.isNaN(n) && (schemaType === 'number' || Number.isSafeInteger(n))) return n
      return raw
    }
    if (schemaType === 'boolean') {
      if (trimmed === 'true') return true
      if (trimmed === 'false') return false
    }
    if ((trimmed.startsWith('{') && trimmed.endsWith('}')) || (trimmed.startsWith('[') && trimmed.endsWith(']'))) {
      try {
        return JSON.parse(trimmed)
      } catch {
        // Keep string example as-is (e.g. JSON string fields like config)
      }
    }
  }
  return raw
}

function buildSampleFromSchema(schema: any, depth = 0, seen = new Set<string>()): any {
  if (!schema || depth > 4) return {}
  if (typeof schema.$ref === 'string') {
    if (seen.has(schema.$ref)) return {}
    seen = new Set(seen)
    seen.add(schema.$ref)
  }
  const s = resolveRef(schema, depth)
  if (!s || typeof s !== 'object') return {}
  const tpe = Array.isArray(s.type) ? s.type.find((x: string) => x !== 'null') : s.type
  if (s.example !== undefined) return parseExampleValue(s.example, tpe, s.format)
  if (Array.isArray(s.examples) && s.examples.length > 0) return parseExampleValue(s.examples[0], tpe, s.format)
  if (s.default !== undefined) return s.default
  if (Array.isArray(s.enum) && s.enum.length > 0) return s.enum[0]
  if (tpe === 'string') {
    if (s.format === 'date-time') return '2026-12-18T10:30:00+08:00'
    if (s.format === 'uri') return 'http://user-service:8080'
    return 'string'
  }
  if (tpe === 'integer') return 0
  if (tpe === 'number') return 0
  if (tpe === 'boolean') return true
  if (tpe === 'array') return s.items ? [buildSampleFromSchema(s.items, depth + 1, seen)] : []
  if (tpe === 'object' || s.properties) {
    const out: Record<string, any> = {}
    for (const [k, v] of Object.entries(s.properties ?? {})) {
      out[k] = buildSampleFromSchema(v, depth + 1, seen)
    }
    return out
  }
  return {}
}

function formatSchemaType(schema: any): string {
  const s = resolveRef(schema)
  if (!s || typeof s !== 'object') return 'any'
  const tpe = Array.isArray(s.type) ? s.type.filter((x: string) => x !== 'null').join(' | ') : s.type
  if (tpe === 'array' && s.items) return `${formatSchemaType(s.items)}[]`
  if (s.format) return `${tpe || 'string'} (${s.format})`
  if (s.additionalProperties && typeof s.additionalProperties === 'object') {
    return `map<string, ${formatSchemaType(s.additionalProperties)}>`
  }
  return tpe || (s.properties ? 'object' : 'any')
}

function flattenSchemaFields(
  schema: any,
  prefix = '',
  depth = 0,
  seen = new Set<string>(),
): SchemaFieldRow[] {
  if (!schema || depth > 4) return []
  if (typeof schema.$ref === 'string') {
    if (seen.has(schema.$ref)) return []
    seen = new Set(seen)
    seen.add(schema.$ref)
  }
  const s = resolveRef(schema, depth)
  if (!s || typeof s !== 'object') return []

  const tpe = Array.isArray(s.type) ? s.type.find((x: string) => x !== 'null') : s.type
  if (tpe === 'array' && s.items) {
    const itemResolved = resolveRef(s.items, depth + 1)
    if (itemResolved?.properties) {
      return flattenSchemaFields(s.items, prefix ? `${prefix}[]` : '[]', depth, seen)
    }
    return []
  }

  const props = s.properties
  if (!props || typeof props !== 'object') return []
  const reqSet = new Set<string>(Array.isArray(s.required) ? s.required : [])
  const rows: SchemaFieldRow[] = []

  for (const [key, rawProp] of Object.entries<any>(props)) {
    const prop = resolveRef(rawProp, depth + 1)
    const fieldPath = prefix ? `${prefix}.${key}` : key
    const exampleRaw = rawProp?.example ?? prop?.example ?? (Array.isArray(prop?.examples) ? prop.examples[0] : undefined)
    const exampleStr = exampleRaw !== undefined && exampleRaw !== null
      ? (typeof exampleRaw === 'string' ? exampleRaw : JSON.stringify(exampleRaw))
      : ''
    const enumValues = Array.isArray(prop?.enum) ? prop.enum.map(String) : []

    rows.push({
      path: fieldPath,
      depth,
      type: formatSchemaType(rawProp),
      required: reqSet.has(key),
      description: String(rawProp?.description || prop?.description || ''),
      example: exampleStr,
      enumValues,
    })

    const propType = Array.isArray(prop?.type) ? prop.type.find((x: string) => x !== 'null') : prop?.type
    if (prop?.properties && depth < 3) {
      rows.push(...flattenSchemaFields(rawProp, fieldPath, depth + 1, seen))
    } else if (propType === 'array' && prop?.items && depth < 3) {
      const itemResolved = resolveRef(prop.items, depth + 2)
      if (itemResolved?.properties) {
        rows.push(...flattenSchemaFields(prop.items, `${fieldPath}[]`, depth + 1, seen))
      }
    }
  }
  return rows
}

function extractMediaExample(mediaObj: any): string {
  if (!mediaObj || typeof mediaObj !== 'object') return ''
  if (mediaObj.examples && typeof mediaObj.examples === 'object') {
    const first = Object.values<any>(mediaObj.examples)[0]
    if (first && first.value !== undefined) {
      if (typeof first.value === 'string') {
        try {
          return JSON.stringify(JSON.parse(first.value), null, 2)
        } catch {
          return first.value
        }
      }
      return JSON.stringify(first.value, null, 2)
    }
  }
  if (mediaObj.example !== undefined) {
    return typeof mediaObj.example === 'string'
      ? mediaObj.example
      : JSON.stringify(mediaObj.example, null, 2)
  }
  if (mediaObj.schema) {
    const sample = buildSampleFromSchema(mediaObj.schema)
    if (sample !== undefined && (typeof sample !== 'object' || Object.keys(sample).length > 0 || Array.isArray(sample))) {
      return JSON.stringify(sample, null, 2)
    }
  }
  return ''
}

function detectAuthType(op: any): 'bearer' | 'hmac' | 'none' {
  const sec = op?.security
  if (!Array.isArray(sec) || sec.length === 0) return 'none'
  for (const item of sec) {
    if (item && typeof item === 'object') {
      if ('bearerAuth' in item) return 'bearer'
      if ('hmacAuth' in item) return 'hmac'
    }
  }
  return 'none'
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
    specDescription.value = spec.info?.description || ''
    schemas.value = spec.components?.schemas ?? {}
    tagOrder.value = Array.isArray(spec.tags)
      ? spec.tags.map((item: any) => ({ name: String(item.name), description: item.description ? String(item.description) : '' }))
      : []

    const list: EndpointItem[] = []
    const paths = spec.paths ?? {}
    for (const [p, pathItem] of Object.entries<any>(paths)) {
      if (!pathItem || typeof pathItem !== 'object') continue
      for (const m of HTTP_METHODS) {
        const op = pathItem[m]
        if (!op) continue
        const tag = Array.isArray(op.tags) && op.tags.length > 0 ? String(op.tags[0]) : 'default'
        const reqMedia = op.requestBody?.content?.['application/json'] ?? null
        const reqSchema = reqMedia?.schema ?? null
        const reqExample = extractMediaExample(reqMedia)
        list.push({
          id: `${m.toUpperCase()} ${p}`,
          method: m.toUpperCase(),
          path: p,
          tag,
          summary: op.summary || op.operationId || `${m.toUpperCase()} ${p}`,
          description: op.description || '',
          deprecated: Boolean(op.deprecated),
          authType: detectAuthType(op),
          parameters: Array.isArray(op.parameters) ? op.parameters : [],
          requestBodyDescription: op.requestBody?.description || '',
          requestBodySchema: reqSchema,
          requestBodyExample: reqExample,
          requestBodyRequired: Boolean(op.requestBody?.required),
          responses: op.responses ?? {},
        })
      }
    }
    endpoints.value = list
    if (!selectedId.value && list.length > 0) {
      selectedId.value = list[0].id
    }
  } catch (e: unknown) {
    loadError.value = e instanceof Error ? e.message : String(e)
  } finally {
    loading.value = false
  }
}

const groupedEndpoints = computed(() => {
  const kw = search.value.trim().toLowerCase()
  const filtered = kw
    ? endpoints.value.filter(
        (ep) =>
          ep.path.toLowerCase().includes(kw) ||
          ep.method.toLowerCase().includes(kw) ||
          ep.summary.toLowerCase().includes(kw) ||
          ep.description.toLowerCase().includes(kw) ||
          ep.tag.toLowerCase().includes(kw),
      )
    : endpoints.value

  const map = new Map<string, EndpointItem[]>()
  for (const ep of filtered) {
    if (!map.has(ep.tag)) map.set(ep.tag, [])
    map.get(ep.tag)!.push(ep)
  }

  const orderIndex = new Map<string, number>()
  const descMap = new Map<string, string>()
  tagOrder.value.forEach((meta, idx) => {
    orderIndex.set(meta.name, idx)
    if (meta.description) descMap.set(meta.name, meta.description)
  })

  return Array.from(map.entries())
    .sort(([a], [b]) => {
      const ia = orderIndex.has(a) ? orderIndex.get(a)! : 999
      const ib = orderIndex.has(b) ? orderIndex.get(b)! : 999
      return ia !== ib ? ia - ib : a.localeCompare(b)
    })
    .map(([tag, items]) => ({ tag, description: descMap.get(tag) || '', items }))
})

const selected = computed<EndpointItem | null>(
  () => endpoints.value.find((ep) => ep.id === selectedId.value) ?? null,
)

const requestFields = computed<SchemaFieldRow[]>(() => {
  if (!selected.value?.requestBodySchema) return []
  return flattenSchemaFields(selected.value.requestBodySchema)
})

const parsedResponses = computed<ParsedResponse[]>(() => {
  if (!selected.value) return []
  return Object.entries<any>(selected.value.responses).map(([code, val]) => {
    const media = val?.content?.['application/json'] ?? val?.content?.['*/*'] ?? null
    const fields = media?.schema ? flattenSchemaFields(media.schema) : []
    const sampleJson = extractMediaExample(media)
    return {
      code,
      description: val?.description || 'OK',
      fields,
      sampleJson,
    }
  })
})

function resetBodySample() {
  const ep = selected.value
  if (!ep) return
  if (ep.requestBodyExample) {
    bodyDraft.value = ep.requestBodyExample
  } else if (ep.requestBodySchema) {
    bodyDraft.value = JSON.stringify(buildSampleFromSchema(ep.requestBodySchema), null, 2)
  } else {
    bodyDraft.value = ''
  }
}

function paramExample(p: OpenApiParam): string {
  const resolved = resolveRef(p.schema)
  const raw = p.example ?? p.schema?.example ?? resolved?.example
  if (raw === undefined || raw === null) return ''
  return typeof raw === 'string' ? raw : JSON.stringify(raw)
}

watch(selected, (ep) => {
  Object.keys(paramValues).forEach((k) => delete paramValues[k])
  tryStatus.value = null
  tryDurationMs.value = null
  tryResponse.value = ''
  tryError.value = ''
  tryBizError.value = null
  if (!ep) {
    bodyDraft.value = ''
    return
  }
  for (const p of ep.parameters) {
    const key = `${p.in}:${p.name}`
    const ex = paramExample(p)
    if (ex !== '') {
      paramValues[key] = ex
    } else {
      const resolved = resolveRef(p.schema)
      const defVal = p.schema?.default ?? resolved?.default
      if (defVal !== undefined && defVal !== null) {
        paramValues[key] = typeof defVal === 'string' ? defVal : String(defVal)
      }
    }
  }
  resetBodySample()
})

function buildRequestUrl(ep: EndpointItem): string {
  let url = ep.path
  const queryParts: string[] = []
  for (const p of ep.parameters) {
    const val = (paramValues[`${p.in}:${p.name}`] ?? '').trim()
    if (p.in === 'path') {
      url = url.replace(`{${p.name}}`, encodeURIComponent(val || p.name))
    } else if (p.in === 'query' && val) {
      queryParts.push(`${encodeURIComponent(p.name)}=${encodeURIComponent(val)}`)
    }
  }
  if (queryParts.length > 0) {
    url += (url.includes('?') ? '&' : '?') + queryParts.join('&')
  }
  return url
}

function buildCurlCommand(ep: EndpointItem): string {
  const fullUrl = `${window.location.origin}${buildRequestUrl(ep)}`
  const lines = [`curl -X ${ep.method} '${fullUrl}'`]
  if (ep.authType === 'bearer') {
    lines.push(`  -H 'Authorization: Bearer <ACCESS_TOKEN>'`)
  } else if (ep.authType === 'hmac') {
    lines.push(`  -H 'X-Access-Key: <APP_KEY>'`, `  -H 'X-Timestamp: <EPOCH_MS>'`, `  -H 'X-Nonce: <UUID>'`, `  -H 'X-Signature: <HMAC_SHA256>'`)
  }
  for (const p of ep.parameters) {
    if (p.in === 'header') {
      const val = (paramValues[`header:${p.name}`] ?? '').trim()
      if (val) lines.push(`  -H '${p.name}: ${val}'`)
    }
  }
  if (ep.method !== 'GET' && ep.method !== 'DELETE' && bodyDraft.value.trim()) {
    lines.push(`  -H 'Content-Type: application/json'`)
    const escaped = bodyDraft.value.trim().replace(/'/g, "'\\''")
    lines.push(`  -d '${escaped}'`)
  }
  return lines.join(' \\\n')
}

async function sendTryRequest() {
  const ep = selected.value
  if (!ep) return
  const missingParams = ep.parameters
    .filter((p) => (p.required || p.in === 'path') && !(paramValues[`${p.in}:${p.name}`] ?? '').trim())
    .map((p) => p.name)
  if (missingParams.length > 0) {
    const msg = `请先填写必填参数：${missingParams.join('、')}`
    tryStatus.value = null
    tryDurationMs.value = null
    tryResponse.value = ''
    tryBizError.value = null
    tryError.value = msg
    toast.error(msg)
    return
  }
  sending.value = true
  tryStatus.value = null
  tryDurationMs.value = null
  tryResponse.value = ''
  tryError.value = ''
  tryBizError.value = null
  const started = performance.now()
  try {
    const headers: Record<string, string> = { Accept: 'application/json' }
    const token = getToken()
    if (token) headers.Authorization = `Bearer ${token}`
    for (const p of ep.parameters) {
      if (p.in === 'header') {
        const val = (paramValues[`header:${p.name}`] ?? '').trim()
        if (val) headers[p.name] = val
      }
    }
    const init: RequestInit = { method: ep.method, headers }
    if (ep.method !== 'GET' && ep.method !== 'DELETE' && bodyDraft.value.trim()) {
      headers['Content-Type'] = 'application/json'
      init.body = bodyDraft.value
    }
    const res = await fetch(buildRequestUrl(ep), init)
    tryStatus.value = res.status
    tryDurationMs.value = Math.round(performance.now() - started)
    const text = await res.text()
    try {
      const parsed = JSON.parse(text)
      tryResponse.value = JSON.stringify(parsed, null, 2)
      if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
        const hasFailFlag = parsed.success === false
        const hasErrCode = typeof parsed.code === 'number' && parsed.code !== 0
        if (hasFailFlag || hasErrCode) {
          tryBizError.value = {
            code: parsed.code,
            message: typeof parsed.message === 'string' ? parsed.message : undefined
          }
        }
      }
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

async function copyText(text: string, successMsg: string) {
  await navigator.clipboard.writeText(text)
  toast.success(successMsg)
}

async function copySpecUrl() {
  const url = `${window.location.origin}/v1/api-docs`
  await copyText(url, t('v2.developer.openApiUrlCopied'))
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

function authBadgeLabel(auth: 'bearer' | 'hmac' | 'none'): string {
  if (auth === 'bearer') return t('v2.developer.authBearer')
  if (auth === 'hmac') return t('v2.developer.authHmac')
  return t('v2.developer.authNone')
}

function authBadgeColor(auth: 'bearer' | 'hmac' | 'none'): 'primary' | 'warning' | 'gray' {
  if (auth === 'bearer') return 'primary'
  if (auth === 'hmac') return 'warning'
  return 'gray'
}

onMounted(() => {
  void loadSpec()
})
</script>

<template>
  <div class="api-page" data-testid="developer-api-docs">
    <FcSectionHeader
      :title="specTitle"
      :subtitle="t('v2.developer.endpointCount', { n: endpoints.length })"
    >
      <template #actions>
        <div class="api-hd-actions">
          <FcTag v-if="specVersion" size="sm" color="gray">{{ specVersion }}</FcTag>
          <FcButton
            v-if="specDescription"
            size="sm"
            variant="secondary"
            @click="showOverview = !showOverview"
          >
            <FcIcon :name="showOverview ? 'ri-arrow-up-s-line' : 'ri-information-line'" :size="13" />
            {{ t('v2.developer.overviewToggle') }}
          </FcButton>
          <FcButton size="sm" variant="secondary" @click="copySpecUrl">
            <FcIcon name="ri-link" :size="13" />
            {{ t('v2.developer.copyOpenApiUrl') }}
          </FcButton>
          <FcButton size="sm" variant="secondary" :disabled="!rawSpecJson" @click="downloadSpec">
            <FcIcon name="ri-download-2-line" :size="13" />
            {{ t('v2.developer.downloadOpenApi') }}
          </FcButton>
          <FcButton size="sm" variant="secondary" :loading="loading" @click="loadSpec">
            <FcIcon name="ri-refresh-line" :size="13" />
            {{ t('v2.developer.refresh') }}
          </FcButton>
        </div>
      </template>
    </FcSectionHeader>

    <FcSectionCard v-if="showOverview && specDescription" padding="md" shadow="sm">
      <!-- eslint-disable-next-line vue/no-v-html -->
      <article class="api-overview-md" v-html="specDescriptionHtml" />
    </FcSectionCard>

    <div v-if="loadError" class="api-err" role="alert">
      {{ t('v2.developer.loadFailed', { err: loadError }) }}
    </div>

    <div v-else class="api-body">
      <FcSidePanel width="340" drawer-direction="ltr" :drawer-title="specTitle" class="api-sidebar-panel">
        <div class="api-sidebar">
          <el-input
            v-model="search"
            class="fc-input"
            size="small"
            clearable
            :placeholder="t('v2.developer.searchPlaceholder')"
            data-testid="api-docs-search"
          />
          <div class="api-groups">
            <div v-for="g in groupedEndpoints" :key="g.tag" class="api-group">
              <button
                type="button"
                class="api-group-hd fc-button-ghost"
                :title="g.description || g.tag"
                @click="toggleTag(g.tag)"
              >
                <FcIcon :name="collapsedTags[g.tag] ? 'ri-arrow-right-s-line' : 'ri-arrow-down-s-line'" :size="14" />
                <span class="api-group-name">{{ g.tag }}</span>
                <span class="api-group-cnt">{{ g.items.length }}</span>
              </button>
              <div v-if="!collapsedTags[g.tag]" class="api-group-list">
                <button
                  v-for="ep in g.items"
                  :key="ep.id"
                  type="button"
                  class="api-ep fc-button-ghost"
                  :class="{ 'is-active': selectedId === ep.id, 'is-deprecated': ep.deprecated }"
                  @click="selectedId = ep.id"
                >
                  <div class="api-ep-top">
                    <span class="api-method" :class="`is-${ep.method.toLowerCase()}`">{{ ep.method }}</span>
                    <span class="api-ep-path" :title="ep.path">{{ ep.path }}</span>
                  </div>
                  <span class="api-ep-summary" :title="ep.summary">{{ ep.summary }}</span>
                </button>
              </div>
            </div>
            <FcEmpty v-if="!loading && groupedEndpoints.length === 0" type="no-result" :title="t('v2.developer.noMatch')" />
          </div>
        </div>
      </FcSidePanel>

      <FcSection v-if="selected" padding="md" class="api-detail">
        <!-- Header -->
        <div class="api-detail-top">
          <div class="api-detail-hd">
            <span class="api-method is-lg" :class="`is-${selected.method.toLowerCase()}`">{{ selected.method }}</span>
            <code class="api-detail-path">{{ selected.path }}</code>
            <FcButton
              size="sm"
              variant="text"
              :title="t('v2.developer.copyPath')"
              @click="copyText(selected.path, t('v2.developer.pathCopied'))"
            >
              <FcIcon name="ri-file-copy-line" :size="13" />
            </FcButton>
          </div>
          <div class="api-detail-tags">
            <FcTag size="sm" color="gray">{{ selected.tag }}</FcTag>
            <FcTag size="sm" :color="authBadgeColor(selected.authType)">{{ authBadgeLabel(selected.authType) }}</FcTag>
            <FcTag v-if="selected.deprecated" size="sm" color="danger">{{ t('v2.developer.deprecated') }}</FcTag>
          </div>
        </div>

        <!-- Feature Description -->
        <div class="api-desc-card">
          <div class="api-detail-summary">{{ selected.summary }}</div>
          <p v-if="selected.description" class="api-detail-desc">{{ selected.description }}</p>
        </div>

        <!-- Parameters -->
        <div v-if="selected.parameters.length > 0" class="api-section">
          <h2 class="api-sec-title">{{ t('v2.developer.parameters') }}</h2>
          <div class="api-table-wrap">
            <table class="api-table">
              <thead>
                <tr>
                  <th>{{ t('v2.developer.paramName') }}</th>
                  <th>{{ t('v2.developer.paramIn') }}</th>
                  <th>{{ t('v2.developer.paramType') }}</th>
                  <th>{{ t('v2.developer.paramDesc') }}</th>
                  <th class="api-col-try">{{ t('v2.developer.paramTryValue') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="p in selected.parameters" :key="`${p.in}:${p.name}`">
                  <td class="api-col-nowrap">
                    <code>{{ p.name }}</code>
                    <span v-if="p.required" class="api-req">{{ '*' }}</span>
                  </td>
                  <td class="api-col-nowrap"><span class="api-in">{{ p.in }}</span></td>
                  <td class="api-col-nowrap"><code>{{ formatSchemaType(p.schema) }}</code></td>
                  <td class="api-desc-cell">
                    <div v-if="p.description">{{ p.description }}</div>
                    <div class="api-meta-line">
                      <span v-if="p.schema?.default !== undefined" class="api-meta-chip">
                        {{ t('v2.developer.defaultVal', { val: String(p.schema.default) }) }}
                      </span>
                      <span v-if="paramExample(p)" class="api-meta-chip">
                        {{ t('v2.developer.exampleVal', { val: paramExample(p) }) }}
                      </span>
                      <span v-if="Array.isArray(p.schema?.enum) && p.schema.enum.length > 0" class="api-meta-chip">
                        {{ t('v2.developer.enumVal', { val: p.schema.enum.join(' / ') }) }}
                      </span>
                    </div>
                  </td>
                  <td>
                    <el-input
                      v-model="paramValues[`${p.in}:${p.name}`]"
                      class="fc-input"
                      size="small"
                      :placeholder="paramExample(p) || p.description || p.name"
                    />
                  </td>
                </tr>
              </tbody>
            </table>
          </div>
        </div>

        <!-- Request Body -->
        <div v-if="selected.requestBodySchema || (selected.method !== 'GET' && selected.method !== 'DELETE')" class="api-section">
          <div class="api-sec-hd">
            <h2 class="api-sec-title">
              {{ t('v2.developer.requestBody') }}
              <span v-if="selected.requestBodyRequired" class="api-req">{{ '*' }}</span>
            </h2>
            <div class="api-sec-actions">
              <FcButton size="sm" variant="text" @click="resetBodySample">
                <FcIcon name="ri-restart-line" :size="13" />
                {{ t('v2.developer.resetSample') }}
              </FcButton>
              <FcButton
                v-if="bodyDraft.trim()"
                size="sm"
                variant="text"
                @click="copyText(bodyDraft, t('v2.developer.jsonCopied'))"
              >
                <FcIcon name="ri-file-copy-line" :size="13" />
                {{ t('v2.developer.copyJson') }}
              </FcButton>
            </div>
          </div>

          <p v-if="selected.requestBodyDescription" class="api-sub-desc">{{ selected.requestBodyDescription }}</p>

          <div v-if="requestFields.length > 0" class="api-table-wrap">
            <table class="api-table api-schema-table">
              <thead>
                <tr>
                  <th>{{ t('v2.developer.fieldName') }}</th>
                  <th>{{ t('v2.developer.fieldType') }}</th>
                  <th>{{ t('v2.developer.fieldRequired') }}</th>
                  <th>{{ t('v2.developer.fieldDesc') }}</th>
                  <th>{{ t('v2.developer.fieldExample') }}</th>
                </tr>
              </thead>
              <tbody>
                <tr v-for="f in requestFields" :key="f.path">
                  <td class="api-col-nowrap">
                    <code :style="{ paddingLeft: `${f.depth * 10}px` }">{{ f.path }}</code>
                  </td>
                  <td class="api-col-nowrap"><code>{{ f.type }}</code></td>
                  <td class="api-col-nowrap">
                    <FcTag size="sm" :color="f.required ? 'danger' : 'gray'">
                      {{ f.required ? t('v2.developer.required') : t('v2.developer.optional') }}
                    </FcTag>
                  </td>
                  <td class="api-desc-cell">{{ f.description || '—' }}</td>
                  <td class="api-example-cell">
                    <code v-if="f.example">{{ f.example }}</code>
                    <span v-if="f.enumValues.length > 0" class="api-meta-chip">
                      {{ f.enumValues.join(' / ') }}
                    </span>
                    <span v-if="!f.example && f.enumValues.length === 0">—</span>
                  </td>
                </tr>
              </tbody>
            </table>
          </div>

          <div class="api-sub-label">{{ t('v2.developer.requestSample') }}</div>
          <el-input
            v-model="bodyDraft"
            class="fc-input api-json-input"
            type="textarea"
            :rows="7"
            placeholder="{ }"
          />
        </div>

        <!-- Try It Out & cURL -->
        <div class="api-try-bar">
          <FcButton variant="primary" size="sm" :loading="sending" data-testid="api-docs-send" @click="sendTryRequest">
            <FcIcon name="ri-play-line" :size="13" />
            {{ t('v2.developer.tryItOut') }}
          </FcButton>
          <FcButton
            variant="secondary"
            size="sm"
            @click="copyText(buildCurlCommand(selected), t('v2.developer.curlCopied'))"
          >
            <FcIcon name="ri-terminal-box-line" :size="13" />
            {{ t('v2.developer.copyCurl') }}
          </FcButton>
          <code class="api-try-url">{{ selected.method }} {{ buildRequestUrl(selected) }}</code>
        </div>

        <!-- Live Try Response -->
        <div v-if="tryStatus !== null || tryError" class="api-section">
          <div class="api-res-hd">
            <h2 class="api-sec-title">{{ t('v2.developer.tryResponse') }}</h2>
            <span
              v-if="tryStatus !== null"
              class="api-status"
              :class="tryStatus >= 200 && tryStatus < 300 && !tryBizError ? 'is-ok' : 'is-err'"
            >
              {{ tryStatusLabel }}
            </span>
            <FcTag v-if="tryDurationMs !== null" size="sm" color="gray">
              {{ t('v2.developer.durationMs', { ms: tryDurationMs }) }}
            </FcTag>
          </div>
          <p v-if="tryError" class="api-err">{{ tryError }}</p>
          <pre v-else class="api-pre">{{ tryResponse || '(empty body)' }}</pre>
        </div>

        <!-- Responses & Examples -->
        <div class="api-section">
          <h2 class="api-sec-title">{{ t('v2.developer.responses') }}</h2>
          <div class="api-res-list">
            <div v-for="r in parsedResponses" :key="r.code" class="api-res-card">
              <div class="api-res-card-hd">
                <FcTag size="sm" :color="r.code.startsWith('2') ? 'success' : 'gray'">{{ r.code }}</FcTag>
                <span class="api-res-card-desc">{{ r.description }}</span>
                <FcButton
                  v-if="r.sampleJson"
                  size="sm"
                  variant="text"
                  @click="copyText(r.sampleJson, t('v2.developer.jsonCopied'))"
                >
                  <FcIcon name="ri-file-copy-line" :size="13" />
                  {{ t('v2.developer.copyJson') }}
                </FcButton>
              </div>

              <div v-if="r.fields.length > 0" class="api-res-block">
                <div class="api-sub-label">{{ t('v2.developer.responseFields') }}</div>
                <div class="api-table-wrap">
                  <table class="api-table api-schema-table">
                    <thead>
                      <tr>
                        <th>{{ t('v2.developer.fieldName') }}</th>
                        <th>{{ t('v2.developer.fieldType') }}</th>
                        <th>{{ t('v2.developer.fieldDesc') }}</th>
                        <th>{{ t('v2.developer.fieldExample') }}</th>
                      </tr>
                    </thead>
                    <tbody>
                      <tr v-for="f in r.fields" :key="f.path">
                        <td class="api-col-nowrap">
                          <code :style="{ paddingLeft: `${f.depth * 10}px` }">{{ f.path }}</code>
                        </td>
                        <td class="api-col-nowrap"><code>{{ f.type }}</code></td>
                        <td class="api-desc-cell">{{ f.description || '—' }}</td>
                        <td class="api-example-cell">
                          <code v-if="f.example">{{ f.example }}</code>
                          <span v-else-if="f.enumValues.length > 0" class="api-meta-chip">{{ f.enumValues.join(' / ') }}</span>
                          <span v-else>—</span>
                        </td>
                      </tr>
                    </tbody>
                  </table>
                </div>
              </div>

              <div v-if="r.sampleJson" class="api-res-block">
                <div class="api-sub-label">{{ t('v2.developer.responseSample') }}</div>
                <pre class="api-pre">{{ r.sampleJson }}</pre>
              </div>
              <p v-else-if="r.fields.length === 0 && r.code.startsWith('2')" class="api-sub-desc">
                {{ t('v2.developer.noFieldSchema') }}
              </p>
            </div>
          </div>
        </div>
      </FcSection>

      <FcSection v-else padding="md" class="api-detail api-detail-empty">
        <FcEmpty :title="loading ? t('v2.developer.loadingSpec') : t('v2.developer.selectEndpoint')" />
      </FcSection>
    </div>
  </div>
</template>

<style scoped lang="scss">
.api-page {
  display: flex;
  flex-direction: column;
  gap: var(--app-block-mb, 16px);
  height: calc(100vh - var(--app-header-height, 56px) - 32px);
  min-height: 540px;
}

.api-overview-md {
  font-size: 13px;
  line-height: 1.65;
  color: var(--app-text-secondary);
  word-break: break-word;

  :deep(h1),
  :deep(h2),
  :deep(h3) {
    color: var(--app-text-primary);
    font-weight: 600;
  }

  :deep(h1) {
    margin: 0 0 10px;
    font-size: 16px;
  }

  :deep(h2) {
    margin: 14px 0 6px;
    font-size: 14px;
    padding-bottom: 4px;
    border-bottom: 1px solid var(--app-border-extra-light);
  }

  :deep(h3) {
    margin: 10px 0 4px;
    font-size: 13px;
  }

  :deep(p) {
    margin: 6px 0;
  }

  :deep(ul),
  :deep(ol) {
    margin: 6px 0;
    padding-left: 20px;
  }

  :deep(li) {
    margin: 2px 0;
  }

  :deep(pre) {
    margin: 8px 0;
    padding: 10px 12px;
    overflow-x: auto;
    border-radius: var(--app-radius-sm);
    background: var(--app-bg-muted);
    border: 1px solid var(--app-border-extra-light);
    font-size: 12px;
    line-height: 1.55;
    font-family: var(--app-font-mono, ui-monospace, monospace);
  }

  :deep(code) {
    font-family: var(--app-font-mono, ui-monospace, monospace);
    font-size: 12px;
    padding: 1px 5px;
    border-radius: 4px;
    background: var(--app-bg-muted);
    color: var(--app-text-primary);
  }

  :deep(pre code) {
    padding: 0;
    background: transparent;
  }

  :deep(table) {
    width: 100%;
    border-collapse: collapse;
    margin: 8px 0;
    font-size: 12.5px;
  }

  :deep(th),
  :deep(td) {
    padding: 6px 10px;
    border: 1px solid var(--app-border-extra-light);
    text-align: left;
  }

  :deep(th) {
    background: var(--app-bg-muted);
    color: var(--app-text-primary);
    font-weight: 600;
  }

  :deep(blockquote) {
    margin: 8px 0;
    padding: 6px 12px;
    border-left: 3px solid var(--app-primary);
    background: var(--app-bg-muted);
    border-radius: 0 var(--app-radius-sm) var(--app-radius-sm) 0;
  }
}

.api-body {
  flex: 1;
  min-height: 0;
  display: flex;
  gap: var(--app-block-mb, 16px);
}

.api-sidebar-panel {
  min-height: 0;
  height: 100%;
}

.api-sidebar {
  display: flex;
  flex-direction: column;
  gap: 10px;
  height: 100%;
  min-height: 0;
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
  gap: 3px;
  padding-left: 6px;
}

.api-ep {
  width: 100%;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 7px 9px;
  border: 1px solid transparent;
  background: transparent;
  border-radius: var(--app-radius-sm);
  cursor: pointer;
  text-align: left;
  color: var(--app-text-secondary);
  transition: background 0.15s ease, border-color 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
    color: var(--app-text-primary);
  }

  &.is-active {
    background: color-mix(in srgb, var(--app-primary) 10%, transparent);
    border-color: var(--app-primary);
    color: var(--app-text-primary);
  }

  &.is-deprecated {
    opacity: 0.65;
    text-decoration: line-through;
  }
}

.api-ep-top {
  width: 100%;
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
}

.api-ep-path {
  font-family: var(--font-mono);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.api-ep-summary {
  width: 100%;
  padding-left: 52px;
  font-size: 11.5px;
  color: var(--app-text-secondary);
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.api-method {
  flex-shrink: 0;
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 46px;
  padding: 1px 5px;
  border-radius: 4px;
  font-size: 10.5px;
  font-weight: 700;
  font-family: var(--font-mono);

  &.is-lg {
    min-width: 56px;
    padding: 3px 8px;
    font-size: 12px;
  }

  &.is-get {
    background: color-mix(in srgb, var(--app-color-success) 15%, transparent);
    color: var(--app-color-success);
  }

  &.is-post {
    background: color-mix(in srgb, var(--app-primary) 15%, transparent);
    color: var(--app-primary);
  }

  &.is-put,
  &.is-patch {
    background: color-mix(in srgb, var(--app-color-warning) 18%, transparent);
    color: var(--app-color-warning);
  }

  &.is-delete {
    background: color-mix(in srgb, var(--app-color-danger) 15%, transparent);
    color: var(--app-color-danger);
  }
}

.api-detail {
  flex: 1;
  min-width: 0;
  min-height: 0;
  overflow-y: auto;
  display: flex;
  flex-direction: column;
  gap: 16px;
}

.api-detail-empty {
  align-items: center;
  justify-content: center;
}

.api-detail-top {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.api-detail-hd {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

.api-detail-tags {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}

.api-detail-path {
  font-family: var(--font-mono);
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.api-desc-card {
  padding: 12px 14px;
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-sm);
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.api-detail-summary {
  font-size: 14.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.api-detail-desc {
  margin: 0;
  font-size: 13px;
  color: var(--app-text-secondary);
  line-height: 1.65;
  white-space: pre-wrap;
}

.api-section {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.api-sec-hd {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
}

.api-sec-actions {
  display: flex;
  align-items: center;
  gap: 4px;
}

.api-sec-title {
  margin: 0;
  font-size: 13.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.api-sub-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-secondary);
  margin-top: 4px;
}

.api-sub-desc {
  margin: 0;
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.api-req {
  color: var(--app-color-danger);
  margin-left: 3px;
}

.api-hd-actions {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
}

.api-table-wrap {
  width: 100%;
  overflow-x: auto;
}

.api-table {
  width: 100%;
  border-collapse: collapse;
  font-size: 12.5px;

  th,
  td {
    padding: 8px 10px;
    border-bottom: 1px solid var(--app-border-extra-light);
    text-align: left;
    vertical-align: top;
  }

  th {
    color: var(--app-text-secondary);
    font-weight: 600;
    background: var(--app-bg-muted);
    white-space: nowrap;
  }

  th:first-child {
    border-top-left-radius: var(--app-radius-sm, 8px);
  }

  th:last-child {
    border-top-right-radius: var(--app-radius-sm, 8px);
  }

  td.api-col-nowrap {
    white-space: nowrap;
  }

  code {
    font-family: var(--font-mono);
    font-size: 12px;
    white-space: nowrap;
  }
}

.api-example-cell code {
  white-space: pre-wrap;
  word-break: break-word;
}

.api-col-try {
  width: 190px;
}

.api-desc-cell {
  color: var(--app-text-secondary);
  line-height: 1.5;
}

.api-example-cell {
  color: var(--app-text-secondary);
  max-width: 220px;
  word-break: break-all;
}

.api-meta-line {
  display: flex;
  flex-wrap: wrap;
  gap: 4px;
  margin-top: 3px;
}

.api-meta-chip {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--app-bg-muted);
  color: var(--app-text-secondary);
  font-size: 11px;
  font-family: var(--font-mono);
}

.api-in {
  display: inline-block;
  padding: 1px 6px;
  border-radius: 4px;
  background: var(--app-bg-muted);
  font-size: 11px;
  color: var(--app-text-secondary);
}

.api-json-input :deep(textarea) {
  font-family: var(--font-mono);
  font-size: 12.5px;
  line-height: 1.55;
}

.api-try-bar {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
  padding-top: 4px;
}

.api-try-url {
  font-family: var(--font-mono);
  font-size: 12px;
  color: var(--app-text-secondary);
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

  &.is-ok {
    background: color-mix(in srgb, var(--app-color-success) 15%, transparent);
    color: var(--app-color-success);
  }

  &.is-err {
    background: color-mix(in srgb, var(--app-color-danger) 15%, transparent);
    color: var(--app-color-danger);
  }
}

.api-pre {
  margin: 0;
  padding: 12px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
  font-family: var(--font-mono);
  font-size: 12px;
  line-height: 1.55;
  overflow: auto;
  max-height: 360px;
  color: var(--app-text-primary);
}

.api-res-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.api-res-card {
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
  padding: 12px;
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.api-res-card-hd {
  display: flex;
  align-items: center;
  gap: 8px;
}

.api-res-card-desc {
  flex: 1;
  font-size: 13px;
  color: var(--app-text-primary);
}

.api-res-block {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.api-err {
  margin: 0;
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
  color: var(--app-color-danger);
  font-size: 13px;
}

@media (max-width: 960px) {
  .api-body {
    grid-template-columns: 1fr;
  }
}
</style>
