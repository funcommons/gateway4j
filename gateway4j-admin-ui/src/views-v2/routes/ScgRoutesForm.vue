<script setup lang="ts">
/**
 * S12-7c：v2 路由创建【单页】——纯 SCG 路由列表编辑器（替代旧 K8s Ingress 表单）。
 *
 * 用户裁决（2026-11-23）：「路由创建要 100% Spring Cloud Gateway 对齐」「不要向导」
 * 「要 spring gateway 1:1 对应填写」「表单主体=纯 SCG 路由列表编辑器」「YAML 输出
 * SCG RouteDefinition YAML（可粘回 SCG 配置用）」。
 *
 * 页面结构（自上而下）：
 *   全局批次区：environment（缺省 default）/ remark / tags —— 应用于本批全部路由；
 *   路由列表区（多条，每条 = 一条 SCG RouteDefinition）：
 *     单卡 = ScgRouteEditor（S13-U2 抽出的可复用单路由编辑器：name/uri/排序/
 *     谓词行/过滤器行/metadata 与行增删上下移 + 实时链路预览；行编辑在
 *     ScgDefinitionRows，S13-U4 换类型化实现）
 *   底部：创建 / 取消
 *
 * 双视图：表单 ⇄ YAML（SCG RouteDefinition YAML，双向同步）。
 *   - 切到 YAML：当前路由列表（含未保存改动）序列化为 spring.cloud.gateway.routes[]，
 *     形态与 SCG application.yml 完全一致，可整段粘回 SCG 配置直接用；
 *   - 切回表单：解析 YAML → 回填路由列表；全局三字段不属 SCG 文档、保持表单原值；
 *     解析失败给【行号】错误提示并停留 YAML 视图（不崩不切回）。
 *
 * 提交：POST /v1/routes/batch（S12-7b，@/api/routes#createRoutesBatch）。
 *   - 成功：路由创建为 DRAFT，需发布后才生效 —— 页面出引导条（含「前往路由列表发布」），
 *     不自动跳转（发布是下一步动作，引导用户自己走完链路）；
 *   - 失败：后端 message 原样展示（10100 结构校验文案 / 10609 重名 / 10605 落库失败），可重试。
 *   前端轻校验与后端同口径（scgModel.ts#validateScgModel）：name ^[a-zA-Z0-9_]{2,50}$、
 *   uri ^https?://\S+$、每条路由至多一个 Path= 谓词且 Path=/a,/b 多 pattern 即拒。
 *
 * S13-U5 追加（新建页增强五件）：
 *   A 遮蔽提示在卡内（ScgRouteEditor + useScgShadow，environment 经 props 下发）；
 *   B 「从模板新建」下拉（scgTemplates.ts 五模板，点选追加预填卡并滚动到位）；
 *   C 「导入 SCG YAML」弹窗（追加/替换两模式；解析复用 loadScgYaml；替换先二次确认；
 *      失败带行号不关弹窗不清文本）；
 *   D 「创建并发布」第二提交按钮（同校验同 createRoutesBatch，成功后逐条 publishRoute，
 *      change_description=批次备注 || '创建并发布'；部分失败如实展示、不回滚草稿、可单条重试）；
 *   E 成功结果卡（总览 + 逐行 状态胶囊/详情链接/重试发布；保留 scg-goto-list 与 DRAFT 引导）。
 *
 * S13-U10 追加：页头说明区加「分发路由」链接（scg-go-wizard）→ /v2/routes/wizard。
 *   背景：本页提交走 POST /v1/routes/batch（无 parent_route_id），建不了分发父子关系；
 *   要建分发路由的用户从这条链接去旧向导（DISPATCH 父路由建好后再在决策树挂子路由）。
 *
 * S27-P4 追加：?from=<返回路径>（只认 /v2/ 开头站内相对路径，非法与 . / .. 穿越段忽略）创建成功回
 *   `<from>?select=<首条新路由 id>`（select 拼在 #fragment 前，hash 保留；
 *   「创建并发布」全部成功同样回；有发布失败行留本页结果卡）。
 *   本页【不支持】?parent（batch 接口无 parent_route_id，参数被忽略）——建分发子路由走向导
 *   /v2/routes/wizard?parent=<routeId>（同票 Wizard 侧）。接线契约详见
 *   __tests__/ScgRoutesForm.from-query.test.ts 头注。
 *
 * 依赖分层（避免重依赖进主 bundle，与旧 IngressForm 同法）：
 *   - 纯模型层 ./scgModel（载荷构造 / 校验 / YAML 文档映射）静态 import —— 零重依赖；
 *   - YAML 序列化层 ./scgYaml（js-yaml）动态 import → js-yaml 只进懒加载 chunk；
 *   - YAML 编辑器 @/components-v2/editor/FcYamlEditor.vue 动态 import（CodeMirror 6 同理）；
 *   - publishRoute 经动态 import('@/api/routes')：既有冻结测试只 mock createRoutesBatch，
 *     缺失导出访问即抛 → 不能静态引（U4 同法；生产环境导出恒在，无行为差异）。
 */
import { computed, defineAsyncComponent, nextTick, onMounted, reactive, ref, type Component } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { FcButton, FcIcon, FcInput, FcSectionCard, toast } from '@/components'
import { createRoutesBatch } from '@/api/routes'
import type { ScgCapabilities } from '@/api/routes'
import { usePermission } from '@/composables/usePermission'
import { useFcConfirm } from '@/composables/useFcConfirm'
import ScgRouteEditor from './ScgRouteEditor.vue'
import { SCG_TEMPLATES, type ScgRouteTemplate } from './scgTemplates'
import {
  buildBatchPayload,
  emptyScgModel,
  emptyScgRoute,
  validateScgModel,
  type ScgModel,
  type ScgRouteModel,
  type ScgValidationError
} from './scgModel'

const { t } = useI18n()
const router = useRouter()
const route = useRoute()
const { canEdit } = usePermission()
const { confirm: fcConfirm } = useFcConfirm()

/* ── S27-P4：?from=<返回路径> 创建成功回来源页 ─────────────────────────────────
 * 只接受站内 /v2/ 开头相对路径，其它值忽略（走原行为：停留本页出成功结果卡）。
 * 本页不支持 ?parent：提交走 POST /v1/routes/batch，该接口无 parent_route_id
 * （RouteBulkController.BatchRouteRequest 契约，建不了分发父子关系）→ 参数被忽略，
 * 建分发子路由请走 /v2/routes/wizard（Wizard 同票支持 parent）。 */
const fromParam = typeof route.query.from === 'string' ? route.query.from.trim() : ''

/** S27-FV-e：来源页白名单（'' = 无 / 非法 → 走原行为）。/v2/ 开头站内相对路径之外一律忽略；
 *  带 . / .. 路径段的穿越写法同样忽略（push 会原样落成未匹配路由，按票面拒收）。 */
function sanitizeFrom(raw: string): string {
  if (!raw.startsWith('/v2/')) return ''
  const pathPart = raw.split(/[?#]/, 1)[0]
  return pathPart.split('/').some((seg) => seg === '.' || seg === '..') ? '' : raw
}
const fromTarget = sanitizeFrom(fromParam)

/** S27-FV-e：来源页 URL 拼 select=<新路由 id>：拼进 query（须在 #fragment 之前，否则被整段
 *  吞进 hash，来源页 query 收不到）；from 已带 query 用 & 连接；hash 原样保留；无 id 原样返回。 */
function appendSelect(from: string, id?: string): string {
  if (!id) return from
  const hashAt = from.indexOf('#')
  const base = hashAt === -1 ? from : from.slice(0, hashAt)
  const hash = hashAt === -1 ? '' : from.slice(hashAt)
  const sep = base.includes('?') ? '&' : '?'
  return `${base}${sep}select=${encodeURIComponent(id)}${hash}`
}

/* ── S13-U4：SCG 能力清单（父层取一次下发；类型化行的下拉与即时校验数据面）──── */
const capabilities = ref<ScgCapabilities | null>(null)
const capabilitiesError = ref('')
onMounted(async () => {
  try {
    // 动态 import：既有冻结测试只 mock createRoutesBatch，本接口在旧 mock 下不存在
    // → 访问即抛 → 走 catch 入 capabilitiesError（与「加载失败」同一显式降级路径）
    const mod = await import('@/api/routes')
    capabilities.value = await mod.getScgCapabilities()
  } catch (e) {
    capabilitiesError.value = e instanceof Error ? e.message : String(e)
  }
})

/* ── 懒加载边界（js-yaml / CodeMirror 都不进主 bundle）──────────────────────── */
const scgYamlModule = import('./scgYaml')
const yamlEditorModule = import('@/components-v2/editor/FcYamlEditor.vue')
const yamlChunkReady = ref(false)
void yamlEditorModule.then(() => {
  yamlChunkReady.value = true
}).catch(() => {
  /* chunk 失败：停留过渡期 textarea（降级语义同 FcYamlEditor 内部 fallback） */
})
const FcYamlEditor = defineAsyncComponent(async () => {
  const mod: { default: Component } = await yamlEditorModule
  return mod.default
})

/* ── 状态 ────────────────────────────────────────────────────────────────── */
const model = reactive<ScgModel>(emptyScgModel())
const view = ref<'form' | 'yaml'>('form')
const yamlText = ref('')
const yamlErrorLine = ref<number | null>(null)
const errors = ref<ScgValidationError[]>([])
const submitError = ref('')
const submitting = ref(false)
const success = ref(false)

/** 当前路由列表快照（含未保存改动；YAML 序列化输入） */
function currentRoutes(): ScgRouteModel[] {
  return model.routes.map((r) => ({
    name: r.name,
    uri: r.uri,
    predicates: [...r.predicates],
    filters: [...r.filters],
    order: r.order,
    metadata: r.metadata
  }))
}

/** 校验错误 → 文案列表（模板渲染用） */
const errorTexts = computed(() =>
  errors.value.map((e) => t(`v2.scg.${e.key}`, e.params ?? {}))
)

/* ── 路由列表编排（单卡字段编辑归 ScgRouteEditor；列表级增删归本页）──────────── */
function addRoute() {
  model.routes.push(emptyScgRoute())
}
function removeRoute(index: number) {
  model.routes.splice(index, 1)
  if (model.routes.length === 0) model.routes.push(emptyScgRoute())
}

/* ── YAML 视图 ───────────────────────────────────────────────────────────── */
/** 表单 → YAML（未保存的改动一并序列化进去；SCG RouteDefinition 形态） */
async function switchToYaml() {
  const mod = await scgYamlModule
  yamlText.value = mod.dumpScgYaml(currentRoutes())
  yamlErrorLine.value = null
  view.value = 'yaml'
}

/** YAML → 表单（解析失败给行号并停留 YAML 视图；全局三字段保持表单原值） */
async function switchToForm() {
  const mod = await scgYamlModule
  const res = mod.loadScgYaml(yamlText.value)
  if (!res.ok) {
    yamlErrorLine.value = res.line
    return
  }
  yamlErrorLine.value = null
  const routes = res.routes.length > 0 ? res.routes : [mod.fallbackRoute()]
  model.routes.splice(0, model.routes.length, ...routes)
  view.value = 'form'
}

/* ── S13-U5-B：模板下拉（点选追加预填卡并滚动到位）────────────────────────── */
const tplOpen = ref(false)

function applyTemplate(tpl: ScgRouteTemplate) {
  model.routes.push(tpl.build())
  tplOpen.value = false
  const ri = model.routes.length - 1
  // 滚动到新卡（jsdom / 老浏览器无 scrollIntoView → 可选调用静默跳过）
  void nextTick(() => {
    document
      .querySelector(`[data-testid="scg-route-${ri}"]`)
      ?.scrollIntoView?.({ block: 'center', behavior: 'smooth' })
  })
}

/* ── S13-U5-C：导入 SCG YAML（追加/替换两模式；解析复用 loadScgYaml）───────── */
const importOpen = ref(false)
const importMode = ref<'append' | 'replace'>('append')
const importText = ref('')
const importError = ref('')
const importing = ref(false)

function openImport() {
  importMode.value = 'append'
  importText.value = ''
  importError.value = ''
  importOpen.value = true
}

function closeImport() {
  importOpen.value = false
}

async function confirmImport() {
  if (importing.value) return
  importing.value = true
  try {
    const mod = await scgYamlModule
    const res = mod.loadScgYaml(importText.value)
    if (!res.ok) {
      // 解析失败：带行号行内报错，不关弹窗、不清用户文本
      importError.value = t('v2.scg.yamlInvalid', { line: res.line })
      return
    }
    if (res.routes.length === 0) {
      importError.value = t('v2.scg.u5ImportEmpty')
      return
    }
    // 替换模式且当前列表非空 → 二次确认（文案说清会丢弃当前 N 张卡）
    if (importMode.value === 'replace' && model.routes.length > 0) {
      const okToReplace = await fcConfirm({
        title: t('v2.scg.u5ImportTitle'),
        content: t('v2.scg.u5ImportReplaceConfirm', { n: model.routes.length }),
        variant: 'danger'
      })
      if (!okToReplace) return
    }
    if (importMode.value === 'replace') {
      model.routes.splice(0, model.routes.length, ...res.routes)
    } else {
      model.routes.push(...res.routes)
    }
    importError.value = ''
    importOpen.value = false
    yamlErrorLine.value = null
    view.value = 'form'
    toast.success(t('v2.scg.u5ImportSuccess', { n: res.routes.length }))
  } finally {
    importing.value = false
  }
}

/* ── S13-U5-D/E：提交（创建 / 创建并发布）与成功结果卡 ─────────────────────── */
/** 成功卡单行：route_id 空 = 后端未回传 id（不可发布/不可跳详情，如实显示 DRAFT） */
interface ScgSuccessRoute {
  route_id: string
  route_name: string
  path?: string | null
  status: 'draft' | 'published' | 'failed'
  /** 发布失败的后端 message（如实展示） */
  message: string
}

const successRoutes = ref<ScgSuccessRoute[]>([])
const retryingIndex = ref(-1)
const publishedCount = computed(() => successRoutes.value.filter((r) => r.status === 'published').length)
const hasPublishFailed = computed(() => successRoutes.value.some((r) => r.status === 'failed'))

function statusText(status: ScgSuccessRoute['status']): string {
  if (status === 'published') return 'PUBLISHED'
  if (status === 'failed') return t('v2.scg.u5PublishFailed')
  return 'DRAFT'
}

async function publishOne(routeId: string): Promise<void> {
  const description = String(model.remark ?? '').trim() || t('v2.scg.u5SubmitPublish')
  // 动态 import：冻结测试的 @/api/routes mock 缺 publishRoute 导出（访问即抛），
  // 且发布失败必须逐条显式呈现（不回滚已创建草稿）
  const mod = await import('@/api/routes')
  await mod.publishRoute(routeId, description)
}

/**
 * 提交（票面 D 条）：publish=false 走既有「创建路由」链路；publish=true 成功后对
 * created[] 逐条 publishRoute 并逐条记录结果（单条失败不影响其余条目）。
 */
async function submit(publish: boolean) {
  if (submitting.value) return
  errors.value = validateScgModel(model)
  submitError.value = ''
  success.value = false
  successRoutes.value = []
  if (errors.value.length > 0) return
  submitting.value = true
  try {
    const result = await createRoutesBatch(buildBatchPayload(model))
    const list: ScgSuccessRoute[] = (result?.created ?? []).map((c) => ({
      route_id: String(c.route_id ?? ''),
      route_name: String(c.route_name ?? ''),
      path: c.path ?? null,
      status: 'draft',
      message: ''
    }))
    if (publish) {
      for (const item of list) {
        if (item.route_id === '') continue
        try {
          await publishOne(item.route_id)
          item.status = 'published'
          item.message = ''
        } catch (e) {
          item.status = 'failed'
          item.message = e instanceof Error ? e.message : String(e)
        }
      }
    }
    successRoutes.value = list
    success.value = true
    // toast 随结果走（如实性：与结果卡口径一致，不自相矛盾）：
    // 全部发布成功 → 「已创建 N 条路由并发布」；部分失败 → 失败计数 + 指向结果卡；
    // 纯创建 / 无可发布条目 → 维持既有 DRAFT 引导文案（发布是显式第二动作，见头注）
    const failedCount = list.filter((r) => r.status === 'failed').length
    if (publish && failedCount > 0) {
      toast.success(t('v2.scg.u5ToastPublishFailed', { n: list.length, m: failedCount }))
    } else if (publish && list.length > 0) {
      toast.success(t('v2.scg.u5ToastPublished', { n: list.length }))
    } else {
      toast.success(t('v2.scg.createSuccess'))
    }
    // S27-P4：带合法 ?from → 创建成功回来源页并 select 首条新路由（id 来源 =
    // created[].route_id，多条取第一条）；「创建并发布」有失败行时留在本页结果卡
    // （可单条重试，失败如实展示不吞掉）；created 无可回传 id → 回 from 不带 select。
    if (fromTarget && !(publish && failedCount > 0)) {
      const firstId = list.find((r) => r.route_id !== '')?.route_id
      await router.push(appendSelect(fromTarget, firstId || undefined))
    }
  } catch (e) {
    submitError.value = e instanceof Error ? e.message : String(e)
  } finally {
    submitting.value = false
  }
}

/** 失败行「重试发布」：只重发该条（成功翻转状态，失败更新 message） */
async function retryPublish(index: number) {
  const item = successRoutes.value[index]
  if (!item || item.route_id === '' || retryingIndex.value !== -1) return
  retryingIndex.value = index
  try {
    await publishOne(item.route_id)
    item.status = 'published'
    item.message = ''
  } catch (e) {
    item.status = 'failed'
    item.message = e instanceof Error ? e.message : String(e)
  } finally {
    retryingIndex.value = -1
  }
}

function gotoList() {
  void router.push('/v2/routes')
}

/** S13-U10：页头「分发路由」链接 → 旧向导（建 DISPATCH 分发父路由；本页建不了父子关系） */
function goWizard() {
  void router.push('/v2/routes/wizard')
}

function gotoDetail(routeId: string) {
  void router.push(`/v2/routes/${routeId}/detail`)
}

function cancel() {
  void router.push('/v2/routes')
}

/**
 * 视图切换器按钮的无障碍名（沿用 S12-6 可发现性语义）：
 * WCAG 2.5.3（Label in Name）要求 aria-label 包含可见文案 —— 故拼成
 * 「可见文案 — 动作提示」。
 */
const viewFormLabel = computed(() => `${t('v2.scg.viewForm')} — ${t('v2.scg.switchToForm')}`)
const viewYamlLabel = computed(() => `${t('v2.scg.viewYaml')} — ${t('v2.scg.switchToYaml')}`)
</script>

<template>
  <div class="scg-page" data-testid="scg-root">
    <!-- 无权限：整页 forbidden，不渲染表单 -->
    <div v-if="!canEdit('route')" class="scg-forbidden" data-testid="scg-forbidden">
      <FcIcon name="ri-lock-line" :size="28" />
      <p class="scg-forbidden-text">{{ t('v2.scg.forbidden') }}</p>
    </div>

    <template v-else>
      <header class="scg-head">
        <div class="scg-head-main">
          <h1 class="scg-title">{{ t('v2.scg.title') }}</h1>
          <p class="scg-hint" data-testid="scg-yaml-hint">{{ t('v2.scg.yamlHint') }}</p>
          <!-- S13-U10：分发路由的可发现入口（本页 batch 接口无 parent_route_id，建不了
               分发父子关系 → 需要向导的用户从这里去 /v2/routes/wizard） -->
          <p class="scg-hint">
            <button type="button" class="scg-go-wizard" data-testid="scg-go-wizard" @click="goWizard">
              {{ t('v2.routes.goWizard') }}
            </button>
          </p>
        </div>
        <div class="scg-head-side">
          <!-- S13-U5-C：导入 SCG YAML 入口（视图切换旁） -->
          <FcButton variant="secondary" size="sm" data-testid="scg-import-yaml" @click="openImport">
            <FcIcon name="ri-upload-2-line" :size="13" />
            <span>{{ t('v2.scg.u5ImportYaml') }}</span>
          </FcButton>
          <div class="scg-views" role="group" :aria-label="t('v2.scg.viewToggle')">
            <span class="scg-views-label">{{ t('v2.scg.viewLabel') }}</span>
          <button
            type="button"
            class="scg-view-btn"
            data-testid="scg-view-form"
            :aria-pressed="view === 'form' ? 'true' : 'false'"
            :aria-label="viewFormLabel"
            :title="t('v2.scg.switchToForm')"
            :class="{ 'is-on': view === 'form' }"
            @click="switchToForm"
          >
            <FcIcon name="ri-file-list-3-line" :size="14" />
            <span>{{ t('v2.scg.viewForm') }}</span>
          </button>
          <button
            type="button"
            class="scg-view-btn"
            data-testid="scg-view-yaml"
            :aria-pressed="view === 'yaml' ? 'true' : 'false'"
            :aria-label="viewYamlLabel"
            :title="t('v2.scg.switchToYaml')"
            :class="{ 'is-on': view === 'yaml' }"
            @click="switchToYaml"
          >
            <FcIcon name="ri-code-line" :size="14" />
            <span>{{ t('v2.scg.viewYaml') }}</span>
          </button>
          </div>
        </div>
      </header>

      <!-- 表单视图 -->
      <div v-if="view === 'form'" class="scg-body" data-testid="scg-form-view">
        <!-- 全局批次区（应用于本批全部路由） -->
        <FcSectionCard padding="sm" shadow="sm" class="scg-card">
          <h2 class="scg-section-title">{{ t('v2.scg.sectionGlobal') }}</h2>
          <div class="scg-grid">
            <div class="scg-field">
              <label class="scg-label" for="scg-environment">{{ t('v2.scg.fieldEnvironment') }}</label>
              <FcInput id="scg-environment" v-model="model.environment" data-testid="scg-environment" />
            </div>
            <div class="scg-field">
              <label class="scg-label" for="scg-tags">{{ t('v2.scg.fieldTags') }}</label>
              <FcInput id="scg-tags" v-model="model.tags" data-testid="scg-tags" />
            </div>
            <div class="scg-field is-wide">
              <label class="scg-label" for="scg-remark">{{ t('v2.scg.fieldRemark') }}</label>
              <FcInput id="scg-remark" v-model="model.remark" type="textarea" :rows="2" data-testid="scg-remark" />
            </div>
          </div>
        </FcSectionCard>

        <!-- 路由列表区（主体：SCG 路由列表编辑器） -->
        <FcSectionCard padding="sm" shadow="sm" class="scg-card">
          <div class="scg-section-head">
            <h2 class="scg-section-title">{{ t('v2.scg.sectionRoutes') }}</h2>
            <div class="scg-section-actions">
              <!-- S13-U5-B：从模板新建（点选追加预填卡） -->
              <div class="scg-tpl">
                <FcButton
                  variant="secondary"
                  size="sm"
                  data-testid="scg-tpl-btn"
                  :aria-expanded="tplOpen ? 'true' : 'false'"
                  :aria-label="t('v2.scg.u5TplBtn')"
                  @click="tplOpen = !tplOpen"
                >
                  <FcIcon name="ri-gallery-line" :size="13" />
                  <span>{{ t('v2.scg.u5TplBtn') }}</span>
                </FcButton>
                <div
                  v-if="tplOpen"
                  class="scg-tpl-menu"
                  role="menu"
                  :aria-label="t('v2.scg.u5TplMenuLabel')"
                  data-testid="scg-tpl-menu"
                >
                  <button
                    v-for="tpl in SCG_TEMPLATES"
                    :key="tpl.key"
                    type="button"
                    role="menuitem"
                    class="scg-tpl-item"
                    :data-testid="`scg-tpl-${tpl.key}`"
                    @click="applyTemplate(tpl)"
                  >
                    <span class="scg-tpl-name">{{ t(tpl.labelKey) }}</span>
                    <span class="scg-tpl-doc">{{ t(tpl.docKey) }}</span>
                  </button>
                </div>
              </div>
              <FcButton variant="secondary" size="sm" data-testid="scg-add-route" @click="addRoute">
                <FcIcon name="ri-add-line" :size="13" />
                <span>{{ t('v2.scg.addRoute') }}</span>
              </FcButton>
            </div>
          </div>

          <!-- 单路由编辑器（S13-U2 抽出：一条卡 = 一个 ScgRouteEditor，
               卡内字段/行编辑就地改共享模型；列表级增删经 remove 归本页；
               S13-U5 environment 下发卡内遮蔽检查） -->
          <ScgRouteEditor
            v-for="(route, ri) in model.routes"
            :key="ri"
            v-model="model.routes[ri]"
            :index="ri"
            :capabilities="capabilities"
            :capabilities-error="capabilitiesError"
            :environment="model.environment"
            @remove="removeRoute(ri)"
          />
        </FcSectionCard>
      </div>

      <!-- YAML 视图 -->
      <div v-else class="scg-body" data-testid="scg-yaml-view">
        <div class="scg-yaml-box" data-testid="scg-yaml">
          <FcYamlEditor v-if="yamlChunkReady" v-model="yamlText" :rows="18" />
          <textarea v-else class="scg-yaml-textarea" v-model="yamlText" spellcheck="false" />
        </div>
        <p v-if="yamlErrorLine !== null" class="scg-hint is-error" data-testid="scg-yaml-error" role="alert">
          {{ t('v2.scg.yamlInvalid', { line: yamlErrorLine }) }}
        </p>
      </div>

      <!-- 校验错误条 -->
      <div v-if="errorTexts.length > 0" class="scg-banner is-error" data-testid="scg-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <ul class="scg-err-list">
          <li v-for="(e, ei) in errorTexts" :key="ei" class="scg-err-item" :data-testid="`scg-err-${ei}`">{{ e }}</li>
        </ul>
      </div>

      <!-- 提交失败错误条（可重试；后端 message 原样展示） -->
      <div v-if="submitError" class="scg-banner is-error" data-testid="scg-submit-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ t('v2.scg.createFailed') }} {{ submitError }}</span>
      </div>

      <!-- 成功结果卡（S13-U5-E）：总览 + 逐行状态/详情链接/失败重试；保留 DRAFT 引导与去列表 -->
      <div v-if="success" class="scg-banner is-success" data-testid="scg-success" role="status">
        <FcIcon name="ri-checkbox-circle-line" :size="14" />
        <div class="scg-success-main is-grow">
          <p class="scg-success-summary">
            {{ t('v2.scg.u5SuccessSummary', { n: successRoutes.length, m: publishedCount }) }}
          </p>
          <ul class="scg-success-list">
            <li
              v-for="(r, i) in successRoutes"
              :key="i"
              class="scg-success-route"
              :data-testid="`scg-success-route-${i}`"
            >
              <span class="scg-success-name">{{ r.route_name !== '' ? r.route_name : `#${i + 1}` }}</span>
              <span v-if="r.route_id !== ''" class="scg-success-id">{{ r.route_id }}</span>
              <span
                class="scg-success-pill"
                :class="`is-${r.status}`"
                :data-testid="`scg-success-route-${i}-status`"
              >{{ statusText(r.status) }}</span>
              <a
                v-if="r.route_id !== ''"
                class="scg-success-link"
                :href="`/v2/routes/${r.route_id}/detail`"
                :data-testid="`scg-success-route-${i}-link`"
                @click.prevent="gotoDetail(r.route_id)"
              >{{ t('v2.scg.u5ViewDetail') }}</a>
              <button
                v-if="r.status === 'failed'"
                type="button"
                class="scg-success-retry"
                :disabled="retryingIndex !== -1"
                :data-testid="`scg-success-route-${i}-retry`"
                @click="retryPublish(i)"
              >{{ t('v2.scg.u5RetryPublish') }}</button>
              <span v-if="r.status === 'failed' && r.message" class="scg-success-err">{{ r.message }}</span>
            </li>
          </ul>
          <p v-if="successRoutes.some((r) => r.status !== 'published')" class="scg-success-guide">
            {{ t('v2.scg.draftGuide') }}
          </p>
        </div>
        <FcButton variant="secondary" size="sm" data-testid="scg-goto-list" @click="gotoList">
          <span>{{ hasPublishFailed ? t('v2.scg.u5GotoListFailed') : t('v2.scg.gotoList') }}</span>
        </FcButton>
      </div>

      <!-- 底部操作条（S13-U5-D：新增「创建并发布」） -->
      <div class="scg-actions">
        <FcButton variant="secondary" data-testid="scg-cancel" @click="cancel">
          <span>{{ t('v2.scg.cancel') }}</span>
        </FcButton>
        <FcButton variant="secondary" :disabled="submitting" data-testid="scg-submit" @click="submit(false)">
          <FcIcon name="ri-save-3-line" :size="14" />
          <span>{{ t('v2.scg.create') }}</span>
        </FcButton>
        <FcButton variant="primary" :disabled="submitting" data-testid="scg-submit-publish" @click="submit(true)">
          <FcIcon name="ri-send-plane-2-line" :size="14" />
          <span>{{ t('v2.scg.u5SubmitPublish') }}</span>
        </FcButton>
      </div>

      <!-- S13-U5-C：导入 SCG YAML 弹窗（追加/替换两模式；失败不关弹窗不清文本） -->
      <div
        v-if="importOpen"
        class="scg-modal-mask"
        data-testid="scg-import-yaml-dialog"
        role="dialog"
        aria-modal="true"
        :aria-label="t('v2.scg.u5ImportTitle')"
      >
        <div class="scg-modal">
          <h3 class="scg-modal-title">{{ t('v2.scg.u5ImportTitle') }}</h3>
          <div class="scg-field">
            <span class="scg-label">{{ t('v2.scg.u5ImportMode') }}</span>
            <div class="scg-modes">
              <label class="scg-radio">
                <input
                  v-model="importMode"
                  type="radio"
                  value="append"
                  name="scg-import-yaml-mode"
                  data-testid="scg-import-yaml-mode-append"
                />
                <span>{{ t('v2.scg.u5ImportModeAppend') }}</span>
              </label>
              <label class="scg-radio">
                <input
                  v-model="importMode"
                  type="radio"
                  value="replace"
                  name="scg-import-yaml-mode"
                  data-testid="scg-import-yaml-mode-replace"
                />
                <span>{{ t('v2.scg.u5ImportModeReplace') }}</span>
              </label>
            </div>
          </div>
          <div class="scg-field">
            <span class="scg-label">{{ t('v2.scg.u5ImportYaml') }}</span>
            <div class="scg-import-editor" data-testid="scg-import-yaml-textarea">
              <FcYamlEditor v-if="yamlChunkReady" v-model="importText" :rows="10" />
              <textarea
                v-else
                v-model="importText"
                class="scg-yaml-textarea"
                :aria-label="t('v2.scg.u5ImportYaml')"
                spellcheck="false"
              />
            </div>
          </div>
          <p v-if="importError" class="scg-hint is-error" data-testid="scg-import-yaml-error" role="alert">
            {{ importError }}
          </p>
          <div class="scg-modal-actions">
            <FcButton variant="secondary" data-testid="scg-import-yaml-cancel" @click="closeImport">
              <span>{{ t('v2.scg.u5ImportCancel') }}</span>
            </FcButton>
            <FcButton variant="primary" :disabled="importing" data-testid="scg-import-yaml-confirm" @click="confirmImport">
              <span>{{ t('v2.scg.u5ImportConfirm') }}</span>
            </FcButton>
          </div>
        </div>
      </div>
    </template>
  </div>
</template>

<style scoped>
.scg-page {
  display: flex;
  flex-direction: column;
  gap: 14px;
  padding: 16px;
  min-width: 0;
}

.scg-forbidden {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 48px 0;
  color: var(--app-text-tertiary);
}

.scg-forbidden-text {
  margin: 0;
  font-size: 13px;
}

.scg-head {
  display: flex;
  align-items: flex-start;
  justify-content: space-between;
  gap: 12px;
  flex-wrap: wrap;
}

.scg-head-main {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 0;
}

.scg-title {
  margin: 0;
  font-size: 16px;
  font-weight: 600;
  color: var(--app-text);
}

/* 视图切换器（沿用 S12-6 显著性语义） */
.scg-views {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 4px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
}

.scg-views-label {
  padding: 0 6px 0 4px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  white-space: nowrap;
}

.scg-view-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 14px;
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text-secondary);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--app-radius-button);
  cursor: pointer;
}

.scg-view-btn:hover {
  color: var(--app-text);
}

.scg-view-btn:focus-visible {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.scg-view-btn.is-on {
  color: var(--app-text);
  font-weight: 600;
  background: var(--app-bg-card);
  border-color: var(--app-border);
  box-shadow: 0 1px 2px color-mix(in srgb, var(--app-shadow) 12%, transparent);
}

.scg-body {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
}

.scg-card {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.scg-section-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.scg-section-title {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}

.scg-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(220px, 1fr));
  gap: 10px;
}

.scg-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}

.scg-field.is-wide {
  grid-column: 1 / -1;
}

.scg-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.scg-hint {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

/* S13-U10：页头「分发路由」链接（行内链接形态，与 scg-success-link 同风格） */
.scg-go-wizard {
  padding: 0;
  font-size: 12px;
  /* S21-F3 axe（color-contrast serious）：12px 链接字用 --app-primary（#1677ff）对白只有
     3.68:1 → 换正文档强调色 --app-accent-text（primary 压暗一档，白底 6.7:1） */
  color: var(--app-accent-text);
  background: transparent;
  border: none;
  cursor: pointer;
}

.scg-go-wizard:hover {
  text-decoration: underline;
}

.scg-go-wizard:focus-visible {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
  border-radius: var(--app-radius-sm);
}

.scg-hint.is-error {
  color: var(--app-color-danger-text-on-tint);
}

.scg-yaml-box {
  min-width: 0;
}

.scg-yaml-textarea {
  width: 100%;
  padding: 10px;
  font-family: var(--app-font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 13px;
  line-height: 1.5;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-md);
  resize: vertical;
}

.scg-banner {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  padding: 8px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
}

.scg-banner.is-error {
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
}

.scg-banner.is-success {
  color: var(--app-color-success-text-on-tint, var(--app-text-secondary));
  background: color-mix(in srgb, var(--app-color-success, var(--app-primary)) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-success, var(--app-primary)) 30%, transparent);
}

.scg-banner.is-success .is-grow {
  /* 通用 .is-grow { flex:1 } 规则随 S13-U2 抽卡移入 ScgRouteEditor 后，
     引导条这条 span 在本页仍需撑开（把「去列表」按钮推到最右） */
  flex: 1;
  min-width: 0;
  align-self: center;
}

.scg-err-list {
  margin: 0;
  padding-left: 16px;
}

.scg-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

/* ── S13-U5：头部导入入口 + 视图切换（横排） ─────────────────────────────── */
.scg-head-side {
  display: flex;
  align-items: center;
  gap: 8px;
  flex-wrap: wrap;
}

/* ── S13-U5-B：模板下拉 ─────────────────────────────────────────────────── */
.scg-section-actions {
  display: flex;
  align-items: center;
  gap: 8px;
}

.scg-tpl {
  position: relative;
  min-width: 0;
}

.scg-tpl-menu {
  position: absolute;
  top: calc(100% + 6px);
  right: 0;
  z-index: 30;
  display: flex;
  flex-direction: column;
  gap: 2px;
  width: 320px;
  max-width: 80vw;
  padding: 6px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
  box-shadow: 0 8px 24px color-mix(in srgb, var(--app-shadow) 24%, transparent);
}

.scg-tpl-item {
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 2px;
  padding: 7px 9px;
  font-size: 12px;
  text-align: left;
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--app-radius-sm);
  cursor: pointer;
}

.scg-tpl-item:hover {
  background: var(--app-bg-muted);
  border-color: var(--app-border-light);
}

.scg-tpl-name {
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
}

.scg-tpl-doc {
  color: var(--app-text-tertiary);
}

/* ── S13-U5-C：导入 SCG YAML 弹窗 ───────────────────────────────────────── */
.scg-modal-mask {
  position: fixed;
  inset: 0;
  z-index: 60;
  display: flex;
  align-items: flex-start;
  justify-content: center;
  padding: 10vh 16px 16px;
  background: color-mix(in srgb, black 44%, transparent);
}

.scg-modal {
  display: flex;
  flex-direction: column;
  gap: 12px;
  width: 640px;
  max-width: 100%;
  max-height: 76vh;
  padding: 16px;
  overflow: auto;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-lg, var(--app-radius-md));
  box-shadow: 0 16px 48px color-mix(in srgb, var(--app-shadow) 32%, transparent);
}

.scg-modal-title {
  margin: 0;
  font-size: 15px;
  font-weight: 600;
  color: var(--app-text);
}

.scg-modes {
  display: flex;
  align-items: center;
  gap: 16px;
  flex-wrap: wrap;
}

.scg-radio {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  font-size: 13px;
  color: var(--app-text);
  cursor: pointer;
}

.scg-radio input {
  accent-color: var(--app-primary);
}

.scg-import-editor {
  min-width: 0;
}

.scg-modal-actions {
  display: flex;
  align-items: center;
  justify-content: flex-end;
  gap: 8px;
}

/* ── S13-U5-E：成功结果卡 ───────────────────────────────────────────────── */
.scg-success-main {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.scg-success-summary {
  margin: 0;
  font-size: 13px;
  font-weight: 600;
}

.scg-success-list {
  margin: 0;
  padding: 0;
  list-style: none;
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.scg-success-route {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  min-width: 0;
}

.scg-success-name {
  font-weight: 600;
}

.scg-success-id {
  font-family: var(--app-font-mono, ui-monospace, SFMono-Regular, Menlo, Consolas, monospace);
  font-size: 11px;
  color: var(--app-text-tertiary);
}

.scg-success-pill {
  display: inline-flex;
  align-items: center;
  padding: 1px 8px;
  font-size: 11px;
  font-weight: 600;
  border-radius: var(--app-radius-chip);
  border: 1px solid transparent;
}

.scg-success-pill.is-draft {
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-color: var(--app-border-light);
}

.scg-success-pill.is-published {
  color: color-mix(in srgb, var(--app-color-success) 60%, var(--app-text));
  background: color-mix(in srgb, var(--app-color-success) 10%, transparent);
  border-color: color-mix(in srgb, var(--app-color-success) 30%, transparent);
}

.scg-success-pill.is-failed {
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
  border-color: color-mix(in srgb, var(--app-color-danger) 30%, transparent);
}

.scg-success-link {
  font-size: 12px;
  color: var(--app-primary);
  text-decoration: none;
}

.scg-success-link:hover {
  text-decoration: underline;
}

.scg-success-retry {
  padding: 2px 8px;
  font-size: 12px;
  color: var(--app-text-secondary);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-sm);
  cursor: pointer;
}

.scg-success-retry:hover:not(:disabled) {
  color: var(--app-text);
  border-color: var(--app-border-strong, var(--app-border));
}

.scg-success-retry:disabled {
  /* S21-F5：opacity 0.5 会把 12px 文字连带压到实算 ~2.1:1（WCAG AA 不达标）→ 去 opacity；
     「重试进行中」的禁用语义由「muted 填充 + 墨色降档 tertiary」承担
     （PropertyPanel v2-prop-number:disabled 同款语言）。tertiary 对 muted
     4.69（light）/ ~6（dark）全 AA，且与启用态（secondary + 卡底白）肉眼可分。 */
  color: var(--app-text-tertiary);
  background: var(--app-bg-muted);
  cursor: not-allowed;
}

.scg-success-err {
  font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
}

.scg-success-guide {
  margin: 0;
  font-size: 12px;
}
</style>
