<!--
  S5-C：v2 发布与版本页（原型 prototype-v2/10-publish.html）。
  左：版本时间线（getRouteVersions 倒序渲染，最新行「当前」徽章）；右：发布表单（复用
  publishRoute(id, changeDescription)，canEdit('route') 控制）+ diff 卡（getRouteVersionDiff，
  from=前一版本）+ 影响面卡（fetchTrafficSummary 的 hits_24h + listRoutes 树 children 数）。

  灰度只读数据源声明（S5a）：后端无 GET conditions 端点、路由树节点不含 conditions，故灰度布局
  取【最新一条 RouteVersion.snapshot_data.conditions】。WEIGHT 条件形状同旧画布 Canvas.weight-edge：
  权重数字存 condition_key（'10'），互补分支 condition_value='residual'（key 空）；residual =
  100 − Σ显式权重。无 WEIGHT 条件整卡不渲染；卡内只读（无 input/button/slider），操作归 P2/S7。

  S13-U9 追加：①页头显示路由名（getRoute 实体）+ 等宽 id + 元信息胶囊（类型/环境/状态/path）；
  getRoute 404 → 沿用 not-found 惯例（页头回落 id、不出错误条）；其它失败 → pub-head-error
  可重试（只降级页头）。②禁用原因可见（pub-publish-disabled-reason-{i} 并列：无变更说明 /
  状态非 DRAFT/OFFLINE（后端 publishRoute 口径 10605，实播裁决）/ 检查有失败项 /
  检查进行中——末条只说明不阻止）。③发布前检查卡
  pub-precheck（定义串 scgValidate + 生效条件 + 遮蔽 scgShadowCheck + 上游可达性；fail 阻止
  发布，warn/error 仅提示；总结 pub-precheck-summary；重新检查 pub-precheck-refresh；
  error 项行内重试 pub-precheck-{key}-retry）。旧测试 mock 面不含 getRoute/scgValidate/
  scgShadowCheck → 三个调用全落 try/catch（缺成员 TypeError 被吞 → 降级 skipped/error，
  同 Detail.vue loadScgDetail 铁律）。

  DOM 契约（data-testid，pub-*）见 __tests__/Publish.test.ts 与 Publish.precheck.test.ts 头注释。
-->
<template>
  <div class="pub-page" data-testid="pub-page">
    <FcSection>
      <LoadErrorBar v-if="versionsFailed" testid="pub-error" message-key="v2.publish.errorLoad" @retry="loadVersions" />

      <div class="pub-head">
        <h1 class="pub-title">{{ t('v2.publish.title') }}</h1>
        <span class="pub-head-route" :class="{ 'is-id': !routeMetaOk }" data-testid="pub-head-route">{{ headName }}</span>
        <span v-if="routeMetaOk" class="pub-mono pub-head-id" data-testid="pub-head-id">{{ routeId }}</span>
        <span v-if="routeMetaOk" class="pub-head-meta" data-testid="pub-head-meta">
          <span class="pub-meta-pill" data-testid="pub-head-type">{{ typeLabel }}</span>
          <span v-if="environmentLabel" class="pub-meta-pill pub-mono" data-testid="pub-head-env">{{ environmentLabel }}</span>
          <span class="pub-meta-pill" data-testid="pub-head-status">{{ routeStatusLabel }}</span>
          <span class="pub-meta-pill pub-mono" data-testid="pub-head-path">{{ metaPath || t('v2.routes.placeholder') }}</span>
        </span>
      </div>
      <!-- S13-U9 A：getRoute 失败（非 404）→ 页头回落显示 id + 行内可重试（U1 口径；404 走 not-found 惯例不出条） -->
      <LoadErrorBar
        v-if="routeMetaState === 'error'"
        testid="pub-head-error"
        message-key="v2.publish.errorRouteLoad"
        @retry="loadRouteMeta"
      />

      <div class="pub-grid">
        <!-- 左：版本时间线 / 空态 -->
        <div class="pub-side">
          <FcSectionCard v-if="versions.length" padding="sm" shadow="sm" data-testid="pub-timeline">
            <div class="pub-card-head"><b>{{ t('v2.publish.versionTimeline') }}</b></div>
            <div class="tl">
              <div
                v-for="(v, i) in versions"
                :key="v.id ?? v.config_version"
                class="tl-item"
                :class="{ 'is-cur': i === 0 }"
                :data-testid="`pub-version-row-${v.config_version}`"
              >
                <div class="tl-head">
                  <b class="pub-mono tl-ver">{{ v.config_version }}</b>
                  <span v-if="i === 0" class="pub-badge-current" data-testid="pub-badge-current">
                    {{ t('v2.publish.current') }}
                  </span>
                </div>
                <div class="tl-meta">
                  <span class="pub-actor">{{ v.actor || t('v2.routes.placeholder') }}</span>
                  <span class="pub-mono" :data-testid="`pub-time-${v.config_version}`">{{ formatTime(v.published_at) }}</span>
                  <span class="pub-type">{{ changeTypeLabel(v) }}</span>
                </div>
                <div v-if="v.change_description" class="tl-desc">{{ v.change_description }}</div>
                <div class="tl-actions">
                  <FcButton
                    variant="text"
                    size="sm"
                    :data-testid="`pub-diff-btn-${v.config_version}`"
                    :disabled="!prevVersionOf(i)"
                    @click="viewDiffAt(i)"
                  >
                    {{ t('v2.publish.viewDiff') }}
                  </FcButton>
                </div>
              </div>
            </div>
          </FcSectionCard>
          <div v-else-if="versionsLoaded" class="pub-empty" data-testid="pub-empty">
            <FcIcon name="ri-information-line" :size="22" />
            <span>{{ t('v2.publish.empty') }}</span>
          </div>
        </div>

        <!-- 右：发布前检查 + 发布表单 + diff/影响面 + 灰度只读 -->
        <div class="pub-main">
          <!-- S13-U9 C：发布前检查（fail 阻止发布；warn/error 仅提示——诊断不可用 ≠ 配置有问题） -->
          <FcSectionCard v-if="canEdit('route')" padding="sm" shadow="sm" data-testid="pub-precheck">
            <div class="pub-card-head">
              <b>{{ t('v2.publish.precheckTitle') }}</b>
              <FcButton
                class="pub-precheck-refresh"
                variant="text"
                size="sm"
                data-testid="pub-precheck-refresh"
                :disabled="precheckRunning"
                @click="onRefreshPrecheck"
              >
                <FcIcon name="ri-refresh-line" :size="13" />
                <span>{{ t('v2.publish.precheckRefresh') }}</span>
              </FcButton>
            </div>
            <div v-if="precheckRunning" class="pub-precheck-hint" data-testid="pub-precheck-running">
              {{ t('v2.publish.precheckRunning') }}
            </div>
            <div class="pub-precheck-list">
              <div
                v-for="item in checks"
                :key="item.key"
                class="pub-precheck-item"
                :class="`is-${item.state}`"
                :data-state="item.state"
                :data-testid="`pub-precheck-${item.key}`"
              >
                <div class="pub-precheck-item-head">
                  <span class="pub-precheck-dot" />
                  <b>{{ checkLabel(item.key) }}</b>
                  <!-- S15-U3：草稿/离线（行缺失/降级 → skipped「未知」）时按需探测上游；
                       不自动外呼，结果出来后改「重新探测」可再点；探测结果永不 fail -->
                  <FcButton
                    v-if="item.key === 'upstream' && canProbeUpstream && !precheckRunning"
                    class="pub-probe-btn"
                    variant="text"
                    size="sm"
                    data-testid="pub-probe-btn"
                    :disabled="probeState === 'running'"
                    :aria-busy="probeState === 'running' ? 'true' : undefined"
                    @click="probeUpstream"
                  >
                    <FcIcon :name="probeState === 'running' ? 'ri-loader-4-line' : 'ri-radar-line'" :size="13" />
                    <span>{{ probeBtnLabel }}</span>
                  </FcButton>
                  <FcButton
                    v-if="item.state === 'error'"
                    class="pub-precheck-item-retry"
                    variant="text"
                    size="sm"
                    :data-testid="`pub-precheck-${item.key}-retry`"
                    @click="retryCheck(item.key)"
                  >
                    {{ t('common.retry') }}
                  </FcButton>
                </div>
                <p
                  v-for="(line, li) in item.lines"
                  :key="li"
                  class="pub-precheck-line"
                  :class="`is-${line.tone}`"
                  :data-level="line.level"
                  :data-testid="line.testid"
                >
                  <span v-if="line.level" class="pub-precheck-tag">
                    {{ line.level === 'certain' ? t('v2.scg.u5ShadowCertain') : t('v2.scg.u5ShadowPossible') }}
                  </span>
                  <span>{{ line.text }}</span>
                </p>
              </div>
            </div>
            <div v-if="precheckDone && !precheckRunning" class="pub-precheck-summary" data-testid="pub-precheck-summary">
              <span>{{ t('v2.publish.precheckSummary', checkCounts) }}</span>
              <span v-if="checkCounts.err > 0" class="pub-precheck-unavailable" data-testid="pub-precheck-unavailable">
                {{ t('v2.publish.precheckUnavailable', { n: checkCounts.err }) }}
              </span>
            </div>
          </FcSectionCard>

          <FcSectionCard v-if="canEdit('route')" padding="sm" shadow="sm" data-testid="pub-publish-form">
            <div class="pub-card-head"><b>{{ t('v2.publish.changeDescription') }}</b></div>
            <div class="pub-form-row">
              <FcInput
                v-model="desc"
                class="pub-desc"
                data-testid="pub-desc-input"
                :placeholder="t('v2.publish.descriptionPlaceholder')"
                :maxlength="200"
                :aria-label="t('v2.publish.changeDescription')"
              />
              <FcButton variant="primary" data-testid="pub-publish-btn" :disabled="publishDisabled" @click="onPublish">
                {{ t('v2.publish.publishNow') }}
              </FcButton>
            </div>
            <!-- S13-U9 B：禁用原因可见（有原因才渲染；检查进行中的说明不阻止发布，也在此列） -->
            <div v-if="disableReasons.length" class="pub-reasons" data-testid="pub-publish-disabled-reason">
              <span
                v-for="(reason, i) in disableReasons"
                :key="`${i}-${reason}`"
                class="pub-reason"
                :data-testid="`pub-publish-disabled-reason-${i}`"
              >
                <FcIcon name="ri-information-line" :size="13" />
                <span>{{ reason }}</span>
              </span>
            </div>
            <div v-if="publishFailed" class="hint-banner is-error" data-testid="pub-publish-error" role="alert">
              <FcIcon name="ri-error-warning-line" :size="14" />
              <span>{{ t('v2.publish.publishFailed') }}</span>
            </div>
            <!-- OPT-6 同步角标：发布成功后 usePublishSync.start()、synced/delayed 即停。
                 未发布 / 发布失败时 phase=idle 所以不渲染；仅 delayed 时出现重试按钮。 -->
            <div
              v-if="syncPhase !== 'idle'"
              class="pub-sync"
              :class="`is-${syncPhase}`"
              :data-phase="syncPhase"
              data-testid="pub-sync-badge"
              role="status"
            >
              <FcIcon :name="syncIcon" :size="13" />
              <span>{{ syncLabel }}</span>
              <FcButton
                v-if="syncPhase === 'delayed'"
                class="pub-sync-retry"
                variant="text"
                size="sm"
                data-testid="pub-sync-retry"
                @click="sync.retry()"
              >
                {{ t('v2.routes.syncRetry') }}
              </FcButton>
            </div>
          </FcSectionCard>

          <!-- S13-U1：diff 懒加载失败显式化（此前静默 diff=null，点「查看 diff」无反馈） -->
          <LoadErrorBar v-if="diffFailed" testid="pub-diff-error" message-key="v2.publish.errorDiff" @retry="retryDiff" />

          <div class="pub-main-grid">
            <!-- diff 卡：点时间线「查看 diff」后出现；from = 前一版本 -->
            <FcSectionCard v-if="diff" padding="sm" shadow="sm" data-testid="pub-diff-card">
              <div class="pub-card-head">
                <b>{{ t('v2.publish.diffTitle') }}</b>
                <span class="pub-diff-range">
                  <span class="pub-diff-ver" data-testid="pub-diff-from">
                    {{ t('v2.publish.diffFrom') }} <b class="pub-mono">{{ diff.from }}</b>
                  </span>
                  <FcIcon name="ri-arrow-right-s-line" :size="13" />
                  <span class="pub-diff-ver" data-testid="pub-diff-to">
                    {{ t('v2.publish.diffTo') }} <b class="pub-mono">{{ diff.to }}</b>
                  </span>
                </span>
              </div>
              <div v-if="diff.rows.length" class="pub-diff-table" data-testid="pub-diff-table">
                <div
                  v-for="row in diff.rows"
                  :key="row.field"
                  class="pub-diff-row"
                  :class="{ 'is-changed': row.from !== row.to }"
                  :data-testid="`pub-diff-row-${row.field}`"
                  :data-changed="row.from !== row.to || undefined"
                >
                  <span class="pub-mono pub-diff-field">{{ row.field }}</span>
                  <span class="pub-mono pub-diff-val">{{ row.from }}</span>
                  <span class="pub-mono pub-diff-val">{{ row.to }}</span>
                </div>
              </div>
              <div v-else class="pub-diff-empty" data-testid="pub-diff-empty">{{ t('v2.publish.noDiff') }}</div>
            </FcSectionCard>

            <!-- 影响面卡：近 24h 真实流量 + 树 children 数；取数失败显式（S15-U4-4：失败条与
                 「0 流量」区分，样式同 U3 在 List/Overview 铺的 LoadErrorBar 失败条），不再静默「—」 -->
            <FcSectionCard padding="sm" shadow="sm" data-testid="pub-impact">
              <div class="pub-card-head"><b>{{ t('v2.publish.affectedTitle') }}</b></div>
              <LoadErrorBar
                v-if="impactFailed"
                testid="pub-impact-error"
                retry-testid="pub-impact-retry"
                message-key="v2.publish.errorImpact"
                @retry="loadImpact"
              />
              <div class="pub-impact-list">
                <p class="pub-impact-line" data-testid="pub-impact-hits">
                  {{ t('v2.publish.impactHits', { n: formatHits(trafficHits) }) }}
                </p>
                <p class="pub-impact-line" data-testid="pub-impact-children">
                  {{ t('v2.publish.impactChildren', { n: formatCount(childCount) }) }}
                </p>
              </div>
            </FcSectionCard>
          </div>

          <!-- 灰度只读卡：数据源 = 最新版本 snapshot_data.conditions 的 WEIGHT 条件；无则整卡不渲染 -->
          <FcSectionCard v-if="grayLayout" padding="sm" shadow="sm" data-testid="pub-gray">
            <div class="pub-gray-bar" data-testid="pub-gray-bar">
              <div
                v-for="(seg, i) in grayLayout"
                :key="`${seg.target}-${i}`"
                class="pub-gray-seg"
                :class="{ 'is-residual': seg.residual }"
                :style="{ width: `${seg.pct}%` }"
              >
                <span class="pub-mono pub-gray-pct">{{ fmtPct(seg.pct) }}</span>
              </div>
            </div>
            <p class="pub-gray-hint">
              <FcIcon name="ri-lock-line" :size="13" />
              <span>{{ t('v2.publish.readonlyGray') }}</span>
            </p>
          </FcSectionCard>
        </div>
      </div>
    </FcSection>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute } from 'vue-router'
import { ElMessage } from 'element-plus'
import { FcButton, FcIcon, FcInput, FcSection, FcSectionCard } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import { BusinessError } from '@/api/http'
import { getRoute, listRoutes, publishRoute, getRouteVersions, getRouteVersionDiff, scgValidate, scgShadowCheck, probeRouteUpstream } from '@/api/routes'
import type { UpstreamProbeResult } from '@/api/routes'
import type { RouteDetail, RouteNode, RouteVersionDto, RouteVersionDiffRow, ScgValidateResult } from '@/api/routes'
import { fetchTrafficSummary } from '@/api/v2'
import type { RouteTrafficSummaryItem } from '@/api/v2'
import { usePermission } from '@/composables/usePermission'
import { usePublishSync } from '@/composables/usePublishSync'

const { t } = useI18n()
const route = useRoute()
const { canEdit } = usePermission()
// OPT-6：发布成功确认轮询（本页是全站唯一的单条发布成功回调所在地；默认 1s/15s）
const sync = usePublishSync()

const routeId = computed(() => String(route.params.id ?? ''))

// ══ S13-U9 A：路由实体（页头名称/元信息数据源；页头失败只降级页头，不碰下方分区）══
/** 404 判定同 Detail.vue isRouteNotFound 口径（10601 ROUTE_NOT_FOUND / 10400 兼容） */
const ROUTE_NOT_FOUND_CODES = [10601, 10400]

const routeMeta = ref<RouteDetail | null>(null)
const routeMetaState = ref<'loading' | 'ok' | 'notfound' | 'error'>('loading')
const routeMetaOk = computed(() => routeMetaState.value === 'ok' && !!routeMeta.value)
/** 页头主文本：路由名；未取到实体（404 / 失败 / 装载中）回落显示 id（既有口径） */
const headName = computed(() => (routeMetaOk.value ? routeMeta.value?.route_name : '') || routeId.value)

let metaInflight: Promise<void> | null = null
/** getRoute 取实体（页头重试与 runPrecheck 共用同一在途 promise，不重复请求） */
function loadRouteMeta(): Promise<void> {
  metaInflight = doLoadRouteMeta()
  return metaInflight
}

async function doLoadRouteMeta() {
  routeMetaState.value = 'loading'
  try {
    const detail = await getRoute(routeId.value)
    routeMeta.value = detail ?? null
    routeMetaState.value = detail ? 'ok' : 'notfound'
    // 页头重试成功 → 重跑一轮检查（此前 definitions/effective 因「路由信息不可用」被 skip）。
    // 首装时 runPrecheck 正在本 promise 上等，被 running 守卫挡掉，不会双跑。
    if (detail) void runPrecheck()
  } catch (e) {
    routeMeta.value = null
    routeMetaState.value = e instanceof BusinessError && ROUTE_NOT_FOUND_CODES.includes(Number(e.code))
      ? 'notfound'
      : 'error'
  }
}

const typeLabel = computed(() => {
  const rt = routeMeta.value?.route_type
  if (rt === 'BACKEND') return t('v2.publish.metaTypeBackend')
  if (rt === 'DISPATCH') return t('v2.publish.metaTypeDispatch')
  return String(rt ?? '')
})

const environmentLabel = computed(() => routeMeta.value?.environment ?? '')
const metaPath = computed(() => (routeMeta.value?.path ?? '').trim())
const routeStatusLabel = computed(() => statusLabel(routeMeta.value?.status ?? ''))

function statusLabel(s: string): string {
  switch (s) {
    case 'DRAFT': return t('v2.routes.statusDraft')
    case 'PUBLISHED': return t('v2.routes.statusPublished')
    case 'OFFLINE': return t('v2.routes.statusOffline')
    case 'CHANGING': return t('v2.routes.statusChanging')
    default: return s
  }
}

// —— 版本时间线 ——
const versions = ref<RouteVersionDto[]>([])
const versionsLoaded = ref(false)
const versionsFailed = ref(false)

// —— 影响面 ——
const trafficHits = ref<number | null>(null)
const childCount = ref<number | null>(null)

// —— 发布表单 ——
const desc = ref('')
const publishing = ref(false)
const publishFailed = ref(false)
const hasDesc = computed(() => desc.value.trim().length > 0)

// —— diff 视图 ——
const diff = ref<{ from: string; to: string; rows: RouteVersionDiffRow[] } | null>(null)

async function loadVersions() {
  versionsFailed.value = false
  try {
    const list = await getRouteVersions(routeId.value)
    versions.value = Array.isArray(list) ? list : []
    versionsLoaded.value = true
  } catch {
    versions.value = []
    versionsLoaded.value = false
    versionsFailed.value = true
  }
}

// —— 影响面 / S13-U9 检查共用的流量行 + 路由树节点 ——
/** 本路由的 traffic-summary 行（影响面 hits 与上游可达性检查共用；失败 ≠ 缺行，分旗标记） */
const trafficRow = ref<RouteTrafficSummaryItem | null>(null)
const trafficFailed = ref(false)
const treeNode = ref<RouteNode | null>(null)

let trafficInflight: Promise<void> | null = null
/** traffic-summary 单行装载（loadImpact 与 runPrecheck 共用同一在途 promise，不重复请求） */
function loadTrafficRow(): Promise<void> {
  if (trafficInflight) return trafficInflight
  trafficInflight = doLoadTrafficRow().finally(() => {
    trafficInflight = null
  })
  return trafficInflight
}

async function doLoadTrafficRow() {
  trafficFailed.value = false
  try {
    const summary = await fetchTrafficSummary()
    trafficRow.value = (Array.isArray(summary) ? summary : []).find((s) => s.route_id === routeId.value) ?? null
  } catch {
    trafficRow.value = null
    trafficFailed.value = true
  }
  trafficHits.value = trafficRow.value ? toNum(trafficRow.value.hits_24h) : null
}

/** S15-U4-4：影响面取数失败显式旗标（traffic 行或路由树任一侧失败即置位；与 precheck 的
 *  上游行 skipped 语义解耦——失败条不改 pub-precheck 四项 state） */
const impactFailed = ref(false)

/** S17-U1 D-3：路由树一侧失败旗标（区别于「树可用但查无此节点」）——effective 的 DISPATCH
 *  分支据此区分「影响面加载失败」与「路由树不可用」两种 skipped 原因 */
const treeFailed = ref(false)

let impactInflight: Promise<void> | null = null
/** 影响面装载（onMounted 与 runPrecheck 共用同一在途 promise，不重复请求）。
 *  S17-U1 D-3：runPrecheck 等本 promise 落定再跑四项检查——DISPATCH 的 effective 判定
 *  依赖 treeNode，首跑就等树到位（竞态修复：首屏一次出对，不再靠「重新检查」自纠）。 */
function loadImpact(): Promise<void> {
  if (impactInflight) return impactInflight
  impactInflight = doLoadImpact().finally(() => {
    impactInflight = null
  })
  return impactInflight
}

async function doLoadImpact() {
  impactFailed.value = false
  treeFailed.value = false
  await loadTrafficRow()
  try {
    const tree = await listRoutes()
    treeNode.value = findNode(Array.isArray(tree) ? tree : [], routeId.value)
    childCount.value = treeNode.value ? (treeNode.value.children?.length ?? 0) : null
  } catch {
    treeNode.value = null
    childCount.value = null
    treeFailed.value = true
  }
  impactFailed.value = trafficFailed.value || treeFailed.value
}

function findNode(nodes: RouteNode[], id: string): RouteNode | null {
  for (const n of nodes) {
    if (String(n.id) === id) return n
    const hit = findNode(n.children ?? [], id)
    if (hit) return hit
  }
  return null
}

// ══ S13-U9 C：发布前检查（definitions / effective / shadow / upstream）══
type CheckKey = 'definitions' | 'effective' | 'shadow' | 'upstream'
// S15-U3：'running' = 上游按需探测进行中（仅 upstream 行会进入；不参与计数/放行判定）
type CheckState = 'pass' | 'warn' | 'fail' | 'skipped' | 'error' | 'running'

interface CheckLine {
  text: string
  tone: 'ok' | 'muted' | 'warning' | 'danger' | 'error'
  /** 预置行级 testid（def 逐条 / shadow 逐条） */
  testid?: string
  /** 遮蔽告警级（渲染「确定遮蔽/可能遮蔽」标签）；非遮蔽行无 */
  level?: 'certain' | 'possible'
}

interface CheckItem {
  key: CheckKey
  state: CheckState
  lines: CheckLine[]
}

const checks = ref<CheckItem[]>([
  { key: 'definitions', state: 'skipped', lines: [] },
  { key: 'effective', state: 'skipped', lines: [] },
  { key: 'shadow', state: 'skipped', lines: [] },
  { key: 'upstream', state: 'skipped', lines: [] }
])
const precheckRunning = ref(false)
const precheckDone = ref(false)

const checkCounts = computed(() => ({
  pass: checks.value.filter((c) => c.state === 'pass').length,
  warn: checks.value.filter((c) => c.state === 'warn').length,
  fail: checks.value.filter((c) => c.state === 'fail').length,
  err: checks.value.filter((c) => c.state === 'error').length
}))

function itemOf(key: CheckKey): CheckItem {
  return checks.value.find((c) => c.key === key) as CheckItem
}

function checkLabel(key: CheckKey): string {
  switch (key) {
    case 'definitions': return t('v2.publish.precheckItemDefs')
    case 'effective': return t('v2.publish.precheckItemEffective')
    case 'shadow': return t('v2.publish.precheckItemShadow')
    default: return t('v2.publish.precheckItemUpstream')
  }
}

/**
 * 进页跑一轮（与 getRoute / 影响面并行启动，内部等两者落定再判）；「重新检查」复跑同一函数。
 * 各检查只降级自己：接口失败 → 该项 error（不阻止发布，总结行如实计「不可用」）。
 */
async function runPrecheck() {
  if (precheckRunning.value) return
  precheckRunning.value = true
  try {
    // S17-U1 D-3：等路由实体 / 流量行 / 影响面（含路由树 treeNode）三个在途 promise 都落定再判
    // —— effective 的 DISPATCH 分支依赖 treeNode，只等前两个会首跑恒 skipped「路由树不可用」
    await Promise.allSettled([metaInflight ?? loadRouteMeta(), loadTrafficRow(), impactInflight ?? loadImpact()])
    for (const item of checks.value) {
      item.state = 'skipped'
      item.lines = []
    }
    // S15-U3：「重新检查」清场上一轮探测结果（probeEligible 由 runUpstreamCheck 重新判定）
    probeState.value = 'idle'
    probeResult.value = null
    await Promise.allSettled([runDefsCheck(), runShadowCheck()])
    runEffectiveCheck()
    runUpstreamCheck()
    precheckDone.value = true
  } finally {
    precheckRunning.value = false
  }
}

function onRefreshPrecheck() {
  void runPrecheck()
}

/** error 项行内重试：单查该项，不重跑其余三项 */
async function retryCheck(key: CheckKey) {
  if (key === 'definitions') await runDefsCheck()
  else if (key === 'shadow') await runShadowCheck()
  else if (key === 'upstream') {
    // S15-U3：error 若来自探测端点失败（而非 traffic-summary 失败）→ 重发探测，不重拉监控行
    if (probeState.value === 'error') await probeUpstream()
    else {
      await loadTrafficRow()
      runUpstreamCheck()
    }
  }
  precheckDone.value = true
}

/** 定义串校验：scg-validate 无副作用逐条判（Path= 由 path 字段合成，与引擎注册口径一致） */
async function runDefsCheck() {
  const item = itemOf('definitions')
  const meta = routeMeta.value
  if (!routeMetaOk.value || !meta) {
    item.state = 'skipped'
    item.lines = [{ text: t('v2.publish.precheckSkippedNoMeta'), tone: 'muted' }]
    return
  }
  const path = (meta.path ?? '').trim()
  const predicates = [...(path ? [`Path=${path}`] : []), ...(meta.predicates ?? [])]
  const filters = meta.filters ?? []
  if (!predicates.length && !filters.length) {
    item.state = 'skipped'
    item.lines = [{ text: t('v2.publish.precheckDefsEmpty'), tone: 'muted' }]
    return
  }
  try {
    const res = await scgValidate({ predicates, filters })
    const results = res?.results ?? []
    const bad = results.filter((r) => r.status !== 'OK')
    if (!bad.length) {
      item.state = 'pass'
      item.lines = [{ text: t('v2.publish.precheckDefAllOk', { n: results.length }), tone: 'ok' }]
      return
    }
    item.state = bad.some((r) => r.status === 'INVALID' || r.status === 'UNKNOWN') ? 'fail' : 'warn'
    item.lines = bad.map((r, i) => defLine(r, i))
  } catch {
    item.state = 'error'
    item.lines = [{ text: t('v2.publish.precheckItemError'), tone: 'error' }]
  }
}

/** 非法/未知 → 失败行（发布后恒不匹配或被跳过）；UNSUPPORTED → 提醒行（附替代指引） */
function defLine(r: ScgValidateResult, i: number): CheckLine {
  let text: string
  let tone: CheckLine['tone']
  if (r.status === 'INVALID') {
    text = t('v2.publish.precheckDefInvalid', { definition: r.definition })
    tone = 'danger'
  } else if (r.status === 'UNKNOWN') {
    text = t('v2.publish.precheckDefUnknown', { definition: r.definition })
    tone = 'danger'
  } else {
    text = t('v2.publish.precheckDefUnsupported', { definition: r.definition })
    tone = 'warning'
  }
  if (r.message) text += ` ${t('v2.publish.precheckDefMsg', { msg: r.message })}`
  if (r.suggestion) text += ` ${t('v2.publish.precheckDefSuggestion', { name: r.suggestion })}`
  if (r.alternative) text += ` ${t('v2.publish.precheckDefAlternative', { alt: r.alternative })}`
  return { text, tone, testid: `pub-precheck-def-${i}` }
}

/**
 * 生效条件：BACKEND 无路径无谓词 → 引擎不注册（fail）；缺上游（fail）；
 * DISPATCH 的匹配条件是分发条件（不在 SCG 谓词里），无 path 无谓词属常态——
 * 按「树节点 children + 谓词」判「有没有任何条件」（拿不到树节点 → skipped 不造数）。
 */
function runEffectiveCheck() {
  const item = itemOf('effective')
  const meta = routeMeta.value
  if (!routeMetaOk.value || !meta) {
    item.state = 'skipped'
    item.lines = [{ text: t('v2.publish.precheckSkippedNoMeta'), tone: 'muted' }]
    return
  }
  const path = (meta.path ?? '').trim()
  const predicates = meta.predicates ?? []
  const isDispatch = meta.route_type === 'DISPATCH'
  if (!path && predicates.length === 0 && !isDispatch) {
    item.state = 'fail'
    item.lines = [{ text: t('v2.publish.precheckEffNoMatch'), tone: 'danger' }]
    return
  }
  if (!isDispatch && !(meta.upstream_url ?? '').trim()) {
    item.state = 'fail'
    item.lines = [{ text: t('v2.publish.precheckEffNoUpstream'), tone: 'danger' }]
    return
  }
  if (isDispatch) {
    const node = treeNode.value
    if (!node) {
      item.state = 'skipped'
      // S17-U1 D-3：树侧加载失败 ≠ 树可用但查无节点——原因要如实区分，别把锅甩给「路由树不可用」
      item.lines = [{
        text: t(treeFailed.value ? 'v2.publish.precheckEffImpactFailed' : 'v2.publish.precheckEffDispatchUnknown'),
        tone: 'muted'
      }]
      return
    }
    const children = node.children?.length ?? 0
    if (children === 0 && predicates.length === 0) {
      item.state = 'warn'
      item.lines = [{ text: t('v2.publish.precheckEffDispatchNoCond'), tone: 'warning' }]
      return
    }
    item.state = 'pass'
    item.lines = [{
      text: children > 0 ? t('v2.publish.precheckEffDispatchOk', { n: children }) : t('v2.publish.precheckEffPass'),
      tone: 'ok'
    }]
    return
  }
  item.state = 'pass'
  item.lines = [{ text: t('v2.publish.precheckEffPass'), tone: 'ok' }]
}

/** 遮蔽检查（只读；certain/possible 都是提醒级，不阻止发布） */
async function runShadowCheck() {
  const item = itemOf('shadow')
  try {
    const res = await scgShadowCheck({ route_id: routeId.value })
    const warnings = res?.warnings ?? []
    if (!warnings.length) {
      item.state = 'pass'
      item.lines = [{ text: t('v2.publish.precheckShadowPass'), tone: 'ok' }]
      return
    }
    item.state = 'warn'
    item.lines = warnings.map((w, k) => ({
      text: w.message,
      tone: w.level === 'certain' ? ('danger' as const) : ('warning' as const),
      testid: `pub-precheck-shadow-${k}`,
      level: w.level
    }))
  } catch {
    item.state = 'error'
    item.lines = [{ text: t('v2.publish.precheckItemError'), tone: 'error' }]
  }
}

// ══ S15-U3：上游按需探测（草稿/离线路由「未知」行的显式出口；不做自动探测，只按需外呼）══
// 状态枚举沿 CheckState（pass|warn|fail|skipped|error + 新增 running）；探测结果永不 fail
// —— 不影响「可发布」判定（failedCheckCount 只数 fail）。挂死上游 HEAD 5s + GET 5s 上限 10s，
// 客户端走 http 实例默认 30s 超时（≥15s 门槛），无请求级覆写。
const probeEligible = ref(false)
const probeState = ref<'idle' | 'running' | 'done' | 'error'>('idle')
const probeResult = ref<UpstreamProbeResult | null>(null)

/** 探测钮可见 = 该行因行缺失/降级落过「未知」（runUpstreamCheck 置位）；结果出来后仍显示（重新探测） */
const canProbeUpstream = computed(() => probeEligible.value && probeState.value !== 'running')
const probeBtnLabel = computed(() => {
  if (probeState.value === 'running') return t('v2.publish.probeRunning')
  if (probeState.value === 'done' || probeState.value === 'error') return t('v2.publish.probeRetry')
  return t('v2.publish.probeBtn')
})

/** 「上游可达 · HEAD 200 · 12ms」——latency_ms 按 Long→String 约定 Number() 化（status_code 亦然） */
const probeLineText = computed(() => {
  const r = probeResult.value
  if (!r) return ''
  const ms = Number(r.latency_ms)
  const msPart = Number.isFinite(ms) ? ` · ${ms}ms` : ''
  return r.reachable
    ? `${t('v2.publish.probeOk')} · ${r.method} ${r.status_code ?? '—'}${msPart}`
    : t('v2.publish.probeUnreachable')
})

/** 按需探测：进行中钮 disabled + aria-busy；可达 pass / 不可达 warn（不阻止发布）/ 调用失败 error */
async function probeUpstream() {
  if (probeState.value === 'running') return
  const item = itemOf('upstream')
  probeState.value = 'running'
  item.state = 'running'
  item.lines = [{ text: t('v2.publish.probeRunning'), tone: 'muted' }]
  try {
    const r = await probeRouteUpstream(routeId.value)
    probeResult.value = r ?? null
    probeState.value = 'done'
    if (r?.reachable) {
      item.state = 'pass'
      item.lines = [{ text: probeLineText.value, tone: 'ok', testid: 'pub-probe-result' }]
    } else {
      // 不可达 → warn（不阻止发布）：「上游不可达 · {error 原文}」同一结果行
      item.state = 'warn'
      const text = r?.error ? `${probeLineText.value} · ${r.error}` : probeLineText.value
      item.lines = [{ text, tone: 'warning', testid: 'pub-probe-result' }]
    }
  } catch {
    probeResult.value = null
    probeState.value = 'error'
    item.state = 'error'
    item.lines = [{ text: t('v2.publish.precheckItemError'), tone: 'error' }]
  }
}

/** 上游可达性：行缺失 / 降级 / upstream 缺 → 「未知」skipped（不提醒不阻止；S15-U3 起出探测钮）；不可达 → 提醒。
 *  S16-U3-D7：分发路由没有上游（不直接转发）→ 「不适用」（skipped、无探测钮、probeEligible=false），
 *  与 runEffectiveCheck 的 DISPATCH 分支口径对齐；已发布分发行在（无 upstream 字段）同样命中本分支。 */
function runUpstreamCheck() {
  const item = itemOf('upstream')
  if (routeMetaOk.value && routeMeta.value?.route_type === 'DISPATCH') {
    probeEligible.value = false
    item.state = 'skipped'
    item.lines = [{ text: t('v2.publish.precheckUpstreamNa'), tone: 'muted' }]
    return
  }
  if (trafficFailed.value) {
    probeEligible.value = false
    item.state = 'error'
    item.lines = [{ text: t('v2.publish.precheckItemError'), tone: 'error' }]
    return
  }
  const row = trafficRow.value
  const up = row?.upstream ?? null
  if (!row || row.degraded === true || !up || typeof up.reachable !== 'boolean') {
    probeEligible.value = true
    item.state = 'skipped'
    item.lines = [{ text: t('v2.publish.precheckUpstreamUnknown'), tone: 'muted' }]
    return
  }
  probeEligible.value = false
  if (up.reachable) {
    item.state = 'pass'
    item.lines = [{ text: t('v2.publish.precheckUpstreamOk'), tone: 'ok' }]
  } else {
    item.state = 'warn'
    item.lines = [{ text: t('v2.publish.precheckUpstreamUnreachable'), tone: 'warning' }]
  }
}

// ══ S13-U9 B：禁用原因（多个并列；「检查进行中」只说明、不阻止）══
const failedCheckCount = computed(() => checks.value.filter((c) => c.state === 'fail').length)

const statusNotPublishable = computed(() => {
  // 可发布 = DRAFT / OFFLINE（S13-U9 实播裁决，以后端口径为准：
  // RouteService.publishRoute !DRAFT && !OFFLINE → 10605「仅 DRAFT/OFFLINE 状态可发布」）
  const st = routeMeta.value?.status
  return !!st && st !== 'DRAFT' && st !== 'OFFLINE'
})

const publishDisabled = computed(() =>
  publishing.value || !hasDesc.value || statusNotPublishable.value || failedCheckCount.value > 0
)

const disableReasons = computed<string[]>(() => {
  const list: string[] = []
  if (!hasDesc.value) list.push(t('v2.publish.reasonNeedDesc'))
  if (statusNotPublishable.value && routeMeta.value) {
    list.push(t('v2.publish.reasonStatus', { status: statusLabel(routeMeta.value.status) }))
  }
  if (failedCheckCount.value > 0) list.push(t('v2.publish.reasonChecks', { n: failedCheckCount.value }))
  if (precheckRunning.value) list.push(t('v2.publish.precheckRunning'))
  return list
})

onMounted(() => {
  void loadVersions()
  void loadImpact()
  void runPrecheck()
})

/** 灰度只读布局（最新版本 snapshot_data.conditions 的 WEIGHT 条件）；接口按 config_version 倒序，最新 = 首行 */
const grayLayout = computed<{ target: string; pct: number; residual: boolean }[] | null>(() => {
  const conditions = (versions.value[0]?.snapshot_data as { conditions?: unknown } | null | undefined)?.conditions
  if (!Array.isArray(conditions)) return null
  const segments: { target: string; pct: number; residual: boolean }[] = []
  let explicitSum = 0
  for (const raw of conditions) {
    if (!raw || (raw as { condition_type?: string }).condition_type !== 'WEIGHT') continue
    const cond = raw as { condition_key?: string; condition_value?: string; target_route_id?: string }
    if (cond.condition_value === 'residual') {
      segments.push({ target: String(cond.target_route_id ?? ''), pct: 0, residual: true })
      continue
    }
    const pct = Number(cond.condition_key)
    if (Number.isFinite(pct)) {
      explicitSum += pct
      segments.push({ target: String(cond.target_route_id ?? ''), pct, residual: false })
    }
  }
  if (!segments.length) return null
  const residual = Math.max(0, 100 - explicitSum)
  for (const seg of segments) {
    if (seg.residual) seg.pct = residual
  }
  return segments
})

function prevVersionOf(i: number): string | null {
  return versions.value[i + 1]?.config_version ?? null
}

/** 最近一次 diff 请求的版本序号（S13-U1 重试入口用；diffFailed 期间 pub-diff-error 常驻） */
const lastDiffIndex = ref(-1)
const diffFailed = ref(false)

async function viewDiffAt(i: number) {
  const to = versions.value[i]?.config_version
  const from = prevVersionOf(i)
  if (!to || !from) return
  lastDiffIndex.value = i
  diffFailed.value = false
  try {
    const rows = await getRouteVersionDiff(routeId.value, from, to)
    diff.value = { from, to, rows: Array.isArray(rows) ? rows : [] }
    diffFailed.value = false
  } catch {
    diff.value = null
    diffFailed.value = true
  }
}

/** pub-diff-error 重试：重发最近一次版本的 diff 请求 */
function retryDiff() {
  if (lastDiffIndex.value >= 0) void viewDiffAt(lastDiffIndex.value)
}

async function onPublish() {
  if (publishDisabled.value) return
  publishing.value = true
  publishFailed.value = false
  try {
    await publishRoute(routeId.value, desc.value.trim())
    ElMessage.success(t('v2.publish.published'))
    // OPT-6：发布成功回调 → 同步轮询一轮（synced 即停；15s 超时 → delayed + 重试）。
    // 失败分支不加（角标不渲染、零同步查询）。
    sync.start()
    desc.value = ''
    // S21-F8 R5-4：发布成功后页头状态徽标（pub-head-status）仍「草稿」、刷新页面才翻——
    // 旧实现只刷版本列表不刷路由元信息。复用 loadRouteMeta 重拉 getRoute（页头 404 /
    // 失败降级口径不变）；内部成功后自动补跑一轮 precheck，与新状态一致。
    void loadRouteMeta()
    await loadVersions()
  } catch {
    publishFailed.value = true
  } finally {
    publishing.value = false
  }
}

function changeTypeLabel(v: RouteVersionDto): string {
  if (v.change_type === 'CREATE') return t('v2.publish.changeCreate')
  if (v.change_type === 'PUBLISH') return t('v2.publish.changePublish')
  return String(v.change_type ?? '')
}

// —— OPT-6 同步角标派生（phase 语义同 usePublishSync 终态原样）——
const syncPhase = computed(() => sync.phase.value)

const syncLabel = computed(() => {
  switch (syncPhase.value) {
    case 'polling': return t('v2.routes.syncSyncing')
    case 'synced': return t('v2.routes.syncSynced')
    case 'delayed': return t('v2.routes.syncDelayed')
    default: return ''
  }
})

const syncIcon = computed(() => {
  switch (syncPhase.value) {
    case 'synced': return 'ri-check-line'
    case 'delayed': return 'ri-error-warning-line'
    default: return 'ri-time-line'
  }
})

// —— 展示格式化（数字/时间缩写，语义同 List.vue；占位一律走 i18n，不造裸 '—'）——
function toNum(v: unknown): number {
  if (v == null) return NaN
  if (typeof v === 'number') return v
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

function formatHits(hits: unknown): string {
  const n = toNum(hits)
  if (!Number.isFinite(n)) return t('v2.routes.placeholder')
  if (n >= 1e9) return `${trimUnit(n / 1e9)}B`
  if (n >= 1e6) return `${trimUnit(n / 1e6)}M`
  if (n >= 1e3) return `${Math.round(n / 1e3)}k`
  return String(n)
}

function trimUnit(v: number): string {
  const s = v.toFixed(1)
  return s.endsWith('.0') ? s.slice(0, -2) : s
}

function formatCount(n: number | null): string {
  return n == null ? t('v2.routes.placeholder') : String(n)
}

function formatTime(ms: unknown): string {
  const n = toNum(ms)
  if (!Number.isFinite(n)) return t('v2.routes.placeholder')
  const d = new Date(n)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

function fmtPct(pct: number): string {
  return `${Number.isInteger(pct) ? String(pct) : pct.toFixed(1)}%`
}
</script>

<style scoped lang="scss">
$mono: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace;

/* 错误提示条（pub-error / pub-publish-error，同 List.vue hint-banner 模式） */
.hint-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 12px;
  border-radius: var(--app-radius-md);

  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

/* 页头 + 两栏布局（时间线 | 主区；窄视口收单列，沿 S3 收口模式） */
.pub-head { display: flex; align-items: baseline; gap: 10px; margin-bottom: 14px; flex-wrap: wrap; }
.pub-title { margin: 0; font-size: 18px; font-weight: 700; color: var(--app-text); }
/* S13-U9：主文本 = 路由名；未取到实体回落 id（.is-id 保留旧的小字等宽胶囊样式） */
.pub-head-route {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text);

  &.is-id {
    font-family: $mono;
    font-size: 12px;
    font-weight: 400;
    color: var(--app-text-secondary);
    padding: 2px 8px;
    border-radius: var(--app-radius-chip);
    background: var(--app-bg-muted);
  }
}
.pub-head-id {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.pub-head-meta {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
}
.pub-meta-pill {
  padding: 2px 8px;
  font-size: 11.5px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-chip);
  white-space: nowrap;
}
.pub-grid { display: grid; grid-template-columns: 300px minmax(0, 1fr); gap: 14px; align-items: start; }
.pub-side,
.pub-main {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}
.pub-main-grid { display: grid; grid-template-columns: minmax(0, 1.4fr) minmax(0, 1fr); gap: 14px; align-items: start; }
@media (max-width: 960px) {
  .pub-grid,
  .pub-main-grid {
    grid-template-columns: minmax(0, 1fr);
  }
}

/* 卡头（FcSectionCard 无头插槽，head 自绘） */
.pub-card-head {
  display: flex;
  align-items: center;
  gap: 8px;
  margin-bottom: 10px;
  font-size: 13px;
  color: var(--app-text);

  b {
    font-weight: 600;
  }
}

.pub-mono { font-family: $mono; }

/* 版本时间线（.tl 模式：左轨 + 圆点，沿原型 10 / List 样式语言） */
.tl {
  position: relative;
  padding-left: 18px;

  &::before {
    content: '';
    position: absolute;
    left: 5px;
    top: 6px;
    bottom: 6px;
    width: 2px;
    background: var(--app-border-extra-light);
  }
}

.tl-item {
  position: relative;
  padding: 8px 0;

  &::before {
    content: '';
    position: absolute;
    left: -17px;
    top: 14px;
    width: 8px;
    height: 8px;
    border-radius: var(--app-radius-full);
    background: var(--app-text-quaternary);
  }

  &.is-cur::before {
    background: var(--app-primary);
  }

  & + .tl-item {
    border-top: 1px solid var(--app-border-extra-light);
  }
}

.tl-head { display: flex; align-items: center; gap: 8px; }
.tl-ver { font-size: 13px; font-weight: 700; color: var(--app-text); }
.pub-badge-current {
  display: inline-flex;
  align-items: center;
  height: 18px;
  padding: 0 8px;
  font-size: 11px;
  font-weight: 600;
  color: var(--app-accent-text-on-tint);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 30%, transparent);
  border-radius: var(--app-radius-full);
  white-space: nowrap;
}
.tl-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 4px;
  font-size: 11.5px;
  color: var(--app-text-secondary);
}
.pub-actor { font-weight: 600; }
.pub-type {
  padding: 1px 6px;
  font-size: 10.5px;
  border-radius: var(--app-radius-chip);
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  white-space: nowrap;
}
.tl-desc { margin-top: 4px; font-size: 12px; line-height: 1.6; color: var(--app-text-secondary); }
.tl-actions { display: flex; gap: 6px; margin-top: 4px; }
.pub-empty {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 8px;
  padding: 32px 12px;
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

/* 发布表单 */
.pub-form-row { display: flex; align-items: flex-start; gap: 10px; }
.pub-desc { flex: 1; min-width: 0; }

/* S13-U9 B：禁用原因并列（每条一行，info 图标 + 文案） */
.pub-reasons {
  display: flex;
  flex-direction: column;
  gap: 4px;
  margin-top: 10px;
}
.pub-reason {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--app-color-warning-text-on-tint);
}

/* S13-U9 C：发布前检查卡（四项，状态点 + 行级明细；配方同 hint-banner / pub-sync 的 token 染色） */
.pub-precheck-refresh {
  height: 24px;
  padding: 0 8px;
  margin-left: auto;
}
.pub-precheck-hint {
  margin-bottom: 8px;
  font-size: 12px;
  color: var(--app-text-secondary);
}
.pub-precheck-list {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.pub-precheck-item-head {
  display: flex;
  align-items: center;
  gap: 7px;
  font-size: 12.5px;
  color: var(--app-text);

  b { font-weight: 600; }
}
.pub-precheck-dot {
  width: 8px;
  height: 8px;
  flex: none;
  border-radius: var(--app-radius-full);
  background: var(--app-text-quaternary);
}
.pub-precheck-item.is-pass .pub-precheck-dot { background: var(--app-color-success); }
.pub-precheck-item.is-warn .pub-precheck-dot { background: var(--app-color-warning); }
.pub-precheck-item.is-fail .pub-precheck-dot { background: var(--app-color-danger); }
.pub-precheck-item.is-error .pub-precheck-dot {
  background: color-mix(in srgb, var(--app-color-danger) 45%, transparent);
}
/* S15-U3：探测进行中（仅 upstream 行；灰点=既有未定态配色，钮转「探测中…」+ aria-busy） */
.pub-precheck-item.is-running .pub-precheck-dot { background: var(--app-text-quaternary); }
.pub-probe-btn {
  height: 22px;
  padding: 0 6px;
  margin-left: auto;
}
.pub-precheck-item-retry {
  height: 22px;
  padding: 0 6px;
  margin-left: auto;
}
.pub-precheck-line {
  display: flex;
  align-items: baseline;
  gap: 6px;
  margin: 4px 0 0 15px;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-secondary);

  &.is-danger { color: var(--app-color-danger-text-on-tint); }
  &.is-warning { color: var(--app-color-warning-text-on-tint); }
  &.is-error { color: var(--app-color-danger-text-on-tint); }
  &.is-ok { color: var(--app-text-secondary); }
}
.pub-precheck-tag {
  flex: none;
  padding: 1px 6px;
  font-size: 10.5px;
  border-radius: var(--app-radius-chip);
  background: var(--app-bg-muted);
  white-space: nowrap;
}
.pub-precheck-summary {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  margin-top: 12px;
  padding-top: 10px;
  border-top: 1px solid var(--app-border-extra-light);
  font-size: 12px;
  color: var(--app-text);
}
.pub-precheck-unavailable { color: var(--app-text-secondary); }

/* OPT-6 同步角标（发布成功后出现；三态染色 token-only，配方同 hint-banner / badge-current） */
.pub-sync {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  margin-top: 10px;
  padding: 5px 12px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
  border: 1px solid transparent;

  &.is-polling {
    color: var(--app-accent-text-on-tint);
    background: color-mix(in srgb, var(--app-primary) 12%, transparent);
    border-color: color-mix(in srgb, var(--app-primary) 30%, transparent);
  }

  &.is-synced {
    color: var(--app-color-success-text-on-tint);
    background: color-mix(in srgb, var(--app-color-success) 12%, transparent);
    border-color: color-mix(in srgb, var(--app-color-success) 30%, transparent);
  }

  &.is-delayed {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border-color: color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  }
}

/* 重试钮在角标内压缩尺寸（text 变体的默认留白偏大） */
.pub-sync-retry {
  height: 22px;
  padding: 0 6px;
  margin-left: auto;
}

/* diff 卡 */
.pub-diff-range {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  margin-left: auto;
  font-size: 12px;
  color: var(--app-text-secondary);
}
.pub-diff-ver { white-space: nowrap; }
.pub-diff-table {
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  overflow: hidden;
  font-size: 12px;
}
.pub-diff-row {
  display: grid;
  grid-template-columns: minmax(110px, 1fr) minmax(0, 1fr) minmax(0, 1fr);
  gap: 8px;
  padding: 7px 10px;
  border-bottom: 1px solid var(--app-border-extra-light);

  &:last-child {
    border-bottom: none;
  }

  /* data-changed="true" 的行：主色淡底 + 左侧强调条 */
  &.is-changed {
    background: color-mix(in srgb, var(--app-primary) 6%, transparent);
    box-shadow: inset 2px 0 0 var(--app-primary);
  }
}
.pub-diff-field { font-weight: 600; color: var(--app-text); word-break: break-all; }
.pub-diff-val { color: var(--app-text-secondary); word-break: break-all; }
.pub-diff-empty {
  padding: 16px 10px;
  font-size: 12.5px;
  color: var(--app-text-secondary);
  text-align: center;
  border: 1px dashed var(--app-separator);
  border-radius: var(--app-radius-md);
}

/* 影响面卡 */
.pub-impact-list { display: flex; flex-direction: column; gap: 8px; }
.pub-impact-line { margin: 0; font-size: 12.5px; line-height: 1.6; color: var(--app-text); }

/* 灰度只读卡：纯形状权重条，无任何编辑控件 */
.pub-gray-bar {
  display: flex;
  height: 28px;
  overflow: hidden;
  border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
}
.pub-gray-seg {
  display: flex;
  align-items: center;
  justify-content: center;
  min-width: 0;
  background: color-mix(in srgb, var(--app-primary) 24%, transparent);

  & + .pub-gray-seg {
    border-left: 1px solid var(--app-bg-card);
  }

  &.is-residual {
    background: color-mix(in srgb, var(--app-text-quaternary) 24%, transparent);
  }
}
.pub-gray-pct { padding: 0 4px; font-size: 11px; color: var(--app-text); white-space: nowrap; }
.pub-gray-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 10px 0 0;
  font-size: 12px;
  line-height: 1.6;
  color: var(--app-text-secondary);
}
</style>
