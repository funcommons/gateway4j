<!--
  S8-C：v2 路由详情页（原型 prototype-v2/07-route-detail.html + shots/07-route-detail.png）。
  分区：页头 / 请求链路（静态预览） / 四联图（SVG 自绘） / 变更历史（diff 懒加载） / 操作记录。
  裁决落点（契约 §4 S8）：① 页头 = listRoutes() 树递归 find，无 id 或 BusinessError(10601 主 /
  10400 兼容) → dtl-not-found（DecisionTree 口径）；② 链路 = 静态预览，dur 位一律 '—' 不造数，
  「N 实例」禁渲染（S2 单上游语义）；③ 四联图 = SVG 自绘，snapshot 提示只跟 timeseries source，
  页头不加第二处；状态码环走 fetchTrafficSummary 按 route_id find 的三桶；④ 历史 = getRouteVersions
  按返回序 + diff 懒加载 (id, 前一版本, 本版本)，changeType 全枚举映射；⑤ 命中日志是硬缺口 →
  卡如实降级「操作记录」= listAuditLogs({ target, page:1, pageSize:5 })；⑥ 刷新 = 手动按钮，
  只重发 traffic + timeseries；⑦ canEdit=false 时发布/编辑动作不渲染。
  V14：五源 allSettled 并行、分区独立降级。OPT-6：页头加 per-route 同步角标（dtl-sync-badge）。
  S13-U7：A 路由定义卡 dtl-scg（谓词 Path= 由 path 派生 / 过滤器按方向打标 / metadata 逐键值，
  坏 JSON 显式报错）；B 链路条按真实顺序（请求方向 SCG 过滤器先于一切插件、响应方向晚于一切
  插件——契约侦察事实 1）+ 节点可点（activeKey/@select，条下 dtl-node-detail）；D 操作记录
  人话化（auditLabels，原文保留在 title）；E 遮蔽横幅 dtl-shadow（certain 红 / possible 琥珀，
  空数组零渲染）；metadata 第六源 getRoute（独立 try/catch，旧 mock 缺成员 → TypeError 被吞
  静默降级，loadSyncBadge 同款）。
  DOM 契约（dtl-*）与 i18n 全表（v2.detail.* 53 key）
  见 __tests__/Detail.test.ts 头注释。
-->
<template>
  <div class="dtl-page" data-testid="dtl-page">
    <FcSection>
      <FcSkeleton v-if="loading" variant="text" :rows="8" />

      <!-- Route missing: BusinessError 10601 primary / 10400 compat, DecisionTree contract -->
      <FcEmpty v-else-if="notFound" data-testid="dtl-not-found" type="empty" :title="t('v2.detail.notFound')" />

      <!-- Tree load failed (non not-found): error bar + retry (S13-U1), the page never crashes -->
      <LoadErrorBar v-else-if="loadFailed" testid="dtl-error" message-key="v2.detail.errorLoad" @retry="loadAll" />

      <!-- 375 viewport: horizontal scroll lives inside this container, the body is never stretched -->
      <div v-else class="dtl-scroll" data-testid="dtl-scroll">
        <!-- header -->
        <div class="dtl-header" data-testid="dtl-header">
          <div class="dtl-head-main">
            <div class="dtl-title-row">
              <h1 class="dtl-name" data-testid="dtl-name">{{ node?.route_name }}</h1>
              <!-- raw dictionary value on purpose (contract: no i18n mapping for dtl-status) -->
              <span class="dtl-status dtl-mono" data-testid="dtl-status">{{ node?.status }}</span>
              <span v-if="node?.environment" class="dtl-env dtl-mono" data-testid="dtl-environment">{{ node.environment }}</span>
              <!-- OPT-6 per-route sync badge: rendered only after a successful query
                   (hidden while querying / on failure / on legacy 404). No dedicated
                   retry button - re-check goes through the existing dtl-refresh. -->
              <span
                v-if="syncState"
                class="dtl-sync"
                :class="`is-${syncState}`"
                :data-state="syncState"
                data-testid="dtl-sync-badge"
                role="status"
              >
                <FcIcon :name="syncIcon" :size="12" />
                {{ syncLabel }}
              </span>
            </div>
            <div class="dtl-meta-row">
              <FcTag class="dtl-mono" data-testid="dtl-path" color="gray" size="sm">{{ node?.path || t('v2.routes.placeholder') }}</FcTag>
              <span class="dtl-chiplike" data-testid="dtl-plugin-count">{{ t('v2.detail.pluginCount', { n: sortedPlugins.length }) }}</span>
              <span class="dtl-plugins">
                <FcTag v-for="p in sortedPlugins" :key="p.plugin_id" color="gray" size="sm" :data-testid="`dtl-plugin-chip-${p.plugin_id}`">
                  {{ p.plugin_name }}
                </FcTag>
              </span>
              <span v-if="childCount > 0" class="dtl-chiplike" data-testid="dtl-child-count">{{ t('v2.detail.childCount', { n: childCount }) }}</span>
            </div>
            <div class="dtl-stat-row">
              <span class="dtl-stat" data-testid="dtl-hits">
                <FcIcon name="ri-bar-chart-2-line" :size="13" />
                {{ t('v2.detail.hitsLabel') }}
                <b>{{ hitsText }}</b>
              </span>
              <span class="dtl-stat" data-testid="dtl-qps">
                <FcIcon name="ri-flashlight-line" :size="13" />
                {{ t('v2.detail.qpsLabel') }}
                <b>{{ qpsText }}</b>
              </span>
            </div>
          </div>
          <div class="dtl-head-actions">
            <FcButton v-if="canEdit('route')" variant="primary" size="sm" data-testid="dtl-action-publish" @click="goPublish">
              <FcIcon name="ri-upload-2-line" :size="13" />
              {{ t('v2.routes.actPublish') }}
            </FcButton>
            <!-- Live-fix: published routes are immutable (backend 10616) — surface the gate
                 upfront: keep the button in place (disabled + title hint) instead of hiding it,
                 so users know the feature exists but is unavailable right now -->
            <FcButton
              v-if="canEdit('route') && !editOpen"
              variant="secondary"
              size="sm"
              :disabled="isPublished"
              :title="isPublished ? t('v2.detail.editDisabledTip') : undefined"
              data-testid="dtl-action-edit"
              @click="openEdit"
            >
              <FcIcon name="ri-edit-line" :size="13" />
              {{ t('common.edit') }}
            </FcButton>
            <!-- S13-U6: try-it (predict-only; no canEdit gate - read-only navigation, the debug
                 console degrades to its own read-only state for viewers without route:edit) -->
            <FcButton variant="secondary" size="sm" data-testid="dtl-action-try" :title="t('v2.detail.tryTip')" @click="goTry">
              <FcIcon name="ri-flask-line" :size="13" />
              {{ t('v2.detail.tryIt') }}
            </FcButton>
            <FcButton variant="text" size="sm" data-testid="dtl-refresh" @click="refresh">
              <FcIcon name="ri-refresh-line" :size="13" />
              {{ t('v2.detail.refresh') }}
            </FcButton>
          </div>
        </div>

        <!-- S13-U7-E: shadow banner right under the header (empty array -> zero render) -->
        <div v-if="shadowWarnings.length" class="dtl-shadow" data-testid="dtl-shadow" role="alert">
          <div class="dtl-shadow-sum" data-testid="dtl-shadow-sum">
            <FcIcon name="ri-error-warning-line" :size="13" />
            {{ t('v2.detail.shadowSummary', { n: shadowWarnings.length }) }}
          </div>
          <p
            v-for="(w, k) in shadowWarnings"
            :key="k"
            class="dtl-shadow-item"
            :class="w.level === 'certain' ? 'is-certain' : 'is-possible'"
            :data-level="w.level === 'certain' ? 'certain' : 'possible'"
            :data-testid="`dtl-shadow-${k}`"
          >{{ w.message }}</p>
        </div>

        <!-- P4c-2: in-page edit state. Mount point dtl-edit-panel hosts RouteEditForm;
             hidden while closed, re-openable; the edit button hides while editing so the
             form is never remounted (draft loss). saved = reload header data. -->
        <div v-if="editOpen" class="dtl-edit-panel" data-testid="dtl-edit-panel">
          <RouteEditForm :route-id="routeId" @saved="onEditSaved" @close="editOpen = false" />
        </div>

        <!-- request chain (static preview, node order = real execution order).
             S13-U2: the strip itself is extracted into RouteChainStrip.vue.
             S13-U7: real order (request-direction SCG filters run before every plugin,
             response-direction after every plugin) + clickable nodes (activeKey/@select,
             detail row dtl-node-detail below; the dtl-chain-* DOM contract stays).
             S23-U2: plugins render as ONE ordered chain (binding sort_order asc, all before
             the forward node — no pre/post grouping); the node detail stage row is an
             item-inline stages badge (dtl-node-stage, S23-U4). -->
        <div class="dtl-card" data-testid="dtl-chain">
          <div class="dtl-card-h"><b>{{ t('v2.detail.chainTitle') }}</b></div>
          <RouteChainStrip :nodes="chainNodes" testid-prefix="dtl-chain" :active-key="activeNodeKey" @select="onChainSelect" />
          <p v-if="chainNodes.length" class="dtl-chain-tip">{{ t('v2.detail.nodeClickTip') }}</p>
          <div v-if="nodeDetailRows.length" class="dtl-node-detail" data-testid="dtl-node-detail">
            <div v-for="(row, i) in nodeDetailRows" :key="i" class="dtl-node-detail-row">
              <span v-if="row.label" class="dtl-node-detail-label">{{ row.label }}</span>
              <!-- S23-U4: stage badge (item-inline stages); no stages (old backend / custom plugin) renders no stage row.
                   S24-U3: config rows carry row-level testids (dtl-node-config / dtl-node-effective). -->
              <span v-if="row.stage" class="dtl-node-stage" data-testid="dtl-node-stage">{{ row.value }}</span>
              <span v-else class="dtl-node-detail-val dtl-mono" :data-testid="row.testid">{{ row.value }}</span>
            </div>
          </div>
        </div>

        <!-- S13-U7-A: SCG definition card (predicates / filters / metadata) -->
        <div class="dtl-card" data-testid="dtl-scg">
          <div class="dtl-card-h"><b>{{ t('v2.detail.scgTitle') }}</b></div>
          <div class="dtl-scg-row">
            <span class="dtl-scg-label">{{ t('v2.detail.scgPredicates') }}</span>
            <span v-if="!scgPredicateChips.length" class="dtl-scg-none">{{ t('v2.detail.scgNone') }}</span>
            <span v-else class="dtl-scg-chips">
              <span
                v-for="(chip, i) in scgPredicateChips"
                :key="`${chip}-${i}`"
                class="dtl-scg-chip dtl-mono"
                :data-testid="`dtl-pred-${i}`"
                :title="chip"
              >{{ chip }}</span>
            </span>
          </div>
          <div class="dtl-scg-row">
            <span class="dtl-scg-label">{{ t('v2.detail.scgFilters') }}</span>
            <span v-if="!scgFilterChips.length" class="dtl-scg-none">{{ t('v2.detail.scgNone') }}</span>
            <span v-else class="dtl-scg-chips">
              <span
                v-for="chip in scgFilterChips"
                :key="chip.index"
                class="dtl-scg-chip dtl-mono"
                :data-testid="`dtl-filter-${chip.index}`"
                :title="chip.definition"
              ><i class="dtl-scg-dir">{{ t(chip.dirKey) }}</i>{{ chip.definition }}</span>
            </span>
          </div>
          <div class="dtl-scg-row">
            <span class="dtl-scg-label">{{ t('v2.detail.scgMeta') }}</span>
            <template v-if="metaInvalid">
              <!-- bad JSON: raw string stays visible + explicit warning (failure is never hidden) -->
              <span class="dtl-scg-meta-bad">
                <span class="dtl-scg-none is-invalid" data-testid="dtl-meta-invalid">
                  <FcIcon name="ri-error-warning-line" :size="12" />
                  {{ t('v2.detail.scgMetaInvalid') }}
                </span>
                <span class="dtl-meta-kv dtl-mono" :title="t('v2.detail.metaErrorTitle')" data-testid="dtl-meta">{{ rawMetadata }}</span>
              </span>
            </template>
            <span v-else-if="!metaEntries.length" class="dtl-scg-none dtl-meta-kv" data-testid="dtl-meta">{{ t('v2.detail.scgNone') }}</span>
            <span v-else class="dtl-meta" data-testid="dtl-meta">
              <span v-for="entry in metaEntries" :key="entry.key" class="dtl-meta-kv dtl-mono" :title="`${entry.key}: ${entry.value}`">
                <i>{{ entry.key }}</i><b>{{ entry.value }}</b>
              </span>
            </span>
          </div>
        </div>

        <!-- four charts (hand-drawn SVG, per-source independent degradation) -->
        <div class="dtl-charts" data-testid="dtl-charts">
          <LoadErrorBar v-if="tsFailed" testid="dtl-charts-error" message-key="v2.detail.errorCharts" @retry="refresh" />
          <!-- keyed on the timeseries source only (contract: header gets no second hint).
               S13-U1: full-width banner collapsed into a compact source badge (detail in popover) -->
          <MetricSourceBadge v-if="showSnapshotHint" testid="dtl-snapshot-hint" class="dtl-src-badge" />
          <div class="dtl-charts-row">
            <div class="dtl-card" data-testid="dtl-chart-qps">
              <div class="dtl-card-h"><b>{{ t('v2.detail.qpsTitle') }}</b></div>
              <svg v-if="qpsPoints" class="dtl-chart" viewBox="0 0 260 88" role="img" :aria-label="t('v2.detail.qpsTitle')">
                <line class="dtl-grid" x1="0" y1="21" x2="260" y2="21" />
                <line class="dtl-grid" x1="0" y1="44" x2="260" y2="44" />
                <line class="dtl-grid" x1="0" y1="67" x2="260" y2="67" />
                <polyline class="dtl-line is-primary" :points="qpsPoints" />
              </svg>
              <div v-else class="dtl-chart-empty">{{ t('v2.routes.placeholder') }}</div>
            </div>

            <div class="dtl-card" data-testid="dtl-chart-latency">
              <div class="dtl-card-h">
                <b>{{ t('v2.detail.latencyTitle') }}</b>
                <span class="dtl-legend">
                  <span v-if="hasP50" class="dtl-legend-item"><i class="dtl-legend-dot is-p50" aria-hidden="true"></i>{{ LEGEND_P50 }}</span>
                  <span v-if="hasP95" class="dtl-legend-item"><i class="dtl-legend-dot is-p95" aria-hidden="true"></i>{{ LEGEND_P95 }}</span>
                </span>
              </div>
              <svg v-if="hasP50 || hasP95" class="dtl-chart" viewBox="0 0 260 88" role="img" :aria-label="t('v2.detail.latencyTitle')">
                <line class="dtl-grid" x1="0" y1="21" x2="260" y2="21" />
                <line class="dtl-grid" x1="0" y1="44" x2="260" y2="44" />
                <line class="dtl-grid" x1="0" y1="67" x2="260" y2="67" />
                <!-- snapshot source lacks p50: the p95 line degrades to a single line -->
                <polyline v-if="hasP50" class="dtl-line is-secondary" :points="p50Points" />
                <polyline v-if="hasP95" class="dtl-line is-primary" :points="p95Points" />
              </svg>
              <div v-else class="dtl-chart-empty">{{ t('v2.routes.placeholder') }}</div>
            </div>

            <div class="dtl-card" data-testid="dtl-chart-error">
              <div class="dtl-card-h"><b>{{ t('v2.detail.errorRateTitle') }}</b></div>
              <svg v-if="errorBars.length" class="dtl-chart" viewBox="0 0 260 88" role="img" :aria-label="t('v2.detail.errorRateTitle')">
                <line class="dtl-grid" x1="0" y1="44" x2="260" y2="44" />
                <line class="dtl-grid" x1="0" y1="67" x2="260" y2="67" />
                <rect v-for="(bar, i) in errorBars" :key="i" class="dtl-bar" :x="bar.x" :y="bar.y" :width="bar.w" :height="bar.h" rx="2" />
              </svg>
              <div v-else class="dtl-chart-empty">{{ t('v2.routes.placeholder') }}</div>
            </div>

            <div class="dtl-card" data-testid="dtl-chart-status">
              <div class="dtl-card-h"><b>{{ t('v2.detail.statusCodeTitle') }}</b></div>
              <div v-if="statusView" class="dtl-status-body">
                <svg class="dtl-ring" viewBox="0 0 74 74" role="img" :aria-label="t('v2.detail.statusCodeTitle')">
                  <circle class="dtl-ring-track" cx="37" cy="37" r="30" />
                  <g transform="rotate(-90 37 37)">
                    <circle v-for="seg in statusView.segs" :key="seg.key" class="dtl-ring-seg" :class="`is-${seg.name}`" cx="37" cy="37" r="30" :stroke-dasharray="seg.dash" :stroke-dashoffset="seg.offset" />
                  </g>
                  <text class="dtl-ring-num" x="37" y="41" text-anchor="middle">{{ statusView.pct2 }}</text>
                </svg>
                <div class="dtl-buckets">
                  <div v-for="seg in statusView.segs" :key="seg.key" class="dtl-bucket" :data-testid="`dtl-bucket-${seg.key}`">
                    <i class="dtl-bucket-dot" :class="`is-${seg.name}`" aria-hidden="true"></i>
                    <span class="dtl-bucket-name dtl-mono">{{ seg.name }}</span>
                    <b class="dtl-bucket-val">{{ seg.hits }}</b>
                    <span class="dtl-bucket-pct">{{ seg.pct }}</span>
                  </div>
                </div>
              </div>
              <div v-else class="dtl-status-empty" data-testid="dtl-status-empty">
                <FcIcon name="ri-inbox-line" :size="18" />
                <span>{{ t('v2.detail.statusEmpty') }}</span>
              </div>
            </div>
          </div>
        </div>

        <!-- history + operation log + lazy diff -->
        <div class="dtl-bottom">
          <div class="dtl-card" data-testid="dtl-history">
            <div class="dtl-card-h"><b>{{ t('v2.detail.historyTitle') }}</b></div>
            <LoadErrorBar v-if="versionsFailed" testid="dtl-history-error" message-key="v2.detail.errorHistory" @retry="reloadVersions" />
            <div v-else-if="versions.length" class="dtl-tl">
              <div
                v-for="(v, i) in versions"
                :key="v.id ?? v.config_version"
                class="dtl-tl-item"
                :class="{ 'is-cur': i === 0 }"
                :data-testid="`dtl-version-row-${v.config_version}`"
              >
                <div class="dtl-tl-head">
                  <b class="dtl-mono dtl-tl-ver">{{ v.config_version }}</b>
                  <span v-if="i === 0" class="dtl-badge-current" data-testid="dtl-badge-current">{{ t('v2.detail.current') }}</span>
                  <span class="dtl-type">{{ changeTypeLabel(v) }}</span>
                </div>
                <div class="dtl-tl-meta">
                  <span class="dtl-tl-actor">{{ v.actor || t('v2.routes.placeholder') }}</span>
                  <span class="dtl-mono" :data-testid="`dtl-time-${v.config_version}`">{{ formatTime(v.published_at) }}</span>
                </div>
                <div v-if="v.change_description" class="dtl-tl-desc">{{ v.change_description }}</div>
                <div class="dtl-tl-actions">
                  <FcButton
                    variant="text"
                    size="sm"
                    :disabled="!prevVersionOf(i)"
                    :data-testid="`dtl-diff-btn-${v.config_version}`"
                    @click="viewDiff(i)"
                  >
                    {{ t('v2.detail.viewDiff') }}
                  </FcButton>
                </div>
              </div>
            </div>
            <div v-else class="dtl-empty" data-testid="dtl-history-empty">
              <FcIcon name="ri-information-line" :size="20" />
              <span>{{ t('v2.detail.historyEmpty') }}</span>
            </div>
          </div>

          <!-- operation log: audit data source, labelled honestly (never poses as hit logs) -->
          <div class="dtl-card" data-testid="dtl-audit">
            <div class="dtl-card-h"><b>{{ t('v2.detail.auditTitle') }}</b></div>
            <LoadErrorBar v-if="auditFailed" testid="dtl-audit-error" message-key="v2.detail.errorAudit" @retry="reloadAudit" />
            <template v-else>
              <!-- S13-U7-D: human-readable action/actor (auditLabels); raw action kept in title -->
              <div v-for="a in auditLogs" :key="a.id" class="dtl-audit-row" :data-testid="`dtl-audit-row-${a.id}`">
                <span class="dtl-mono dtl-audit-action" :title="a.action">{{ auditActionLabel(a.action) }}</span>
                <span class="dtl-audit-actor">{{ auditActorLabel(a.actor) }}</span>
                <span class="dtl-mono dtl-audit-time" :data-testid="`dtl-audit-time-${a.id}`">{{ formatTime(a.created_at) }}</span>
              </div>
              <div v-if="!auditLogs.length" class="dtl-empty-line">{{ t('v2.routes.placeholder') }}</div>
            </template>
          </div>

          <!-- S13-U1: lazy diff load failure is explicit (was silent diff=null, button click dead-ended) -->
          <LoadErrorBar v-if="diffFailed" testid="dtl-diff-error" message-key="v2.detail.errorDiff" @retry="retryDiff" />
          <!-- lazy diff card: only mounted after clicking a version's view-diff button -->
          <div v-if="diff" class="dtl-card dtl-span" data-testid="dtl-diff">
            <div class="dtl-card-h"><b>{{ t('v2.detail.diffTitle') }}</b></div>
            <div class="dtl-diff-table">
              <div
                v-for="row in diff.rows"
                :key="row.field"
                class="dtl-diff-row"
                :class="{ 'is-changed': row.from !== row.to }"
                :data-testid="`dtl-diff-row-${row.field}`"
              >
                <span class="dtl-mono dtl-diff-field">{{ row.field }}</span>
                <span class="dtl-mono dtl-diff-val">{{ row.from }}</span>
                <span class="dtl-mono dtl-diff-val">{{ row.to }}</span>
              </div>
            </div>
          </div>
        </div>
      </div>
    </FcSection>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { FcButton, FcEmpty, FcIcon, FcSection, FcSkeleton, FcTag } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import MetricSourceBadge from '@/components-v2/feedback/MetricSourceBadge.vue'
import { listRoutes, getRouteVersions, getRouteVersionDiff, getRouteSyncStatus, getRoute, getPluginChain } from '@/api/routes'
import type { RouteNode, RouteVersionDto, RouteVersionDiffRow, RouteSyncStatus, RouteDetail, ScgShadowWarning, PluginChain, PluginChainEntry, ChainOverriddenItem } from '@/api/routes'
import { stageBadgeText } from '@/utils/pluginStages'
import RouteEditForm from './RouteEditForm.vue'
import RouteChainStrip, { type RouteChainNode } from './RouteChainStrip.vue'
import { catalogEntry } from './scgCatalog'
import {
  definitionArgs, definitionName, parseMetadataObject,
  partitionFiltersByDirection, sanitizeDefinitions
} from './scgModel'
import { auditActionLabel, auditActorLabel } from '@/utils/auditLabels'
import { fetchTrafficSummary, fetchRouteTimeseries, type RouteTrafficSummaryItem } from '@/api/v2'
import { listAuditLogs, type AuditLogItem, type AuditLogPage, type TimeseriesResponse } from '@/api/misc'
import { BusinessError, withTransientRetry } from '@/api/http'
import { usePermission } from '@/composables/usePermission'

/**
 * S8-C：v2 路由详情。五源并行、分区独立降级（V14）；只读为主，动作按钮仅导航。
 * - 页头 + 链路共用 listRoutes() 树上的节点（递归 find，V2b 嵌套命中）；
 * - 四联图全部 SVG 自绘（QPS polyline / 延迟双 polyline / 错误率 rect / 状态码 stroke-dasharray 环）；
 * - diff 与操作记录均为懒加载 / 独立分区，失败各自出错误条，互不拖垮。
 */

/** 路由不存在判定码：后端 ErrorCode.ROUTE_NOT_FOUND=10601 为主；10400（framework4j ApiCode.NOT_FOUND）兼容 */
const ROUTE_NOT_FOUND_CODES = [10601, 10400]
/** 操作记录固定取 5 条（管理审计语义，非请求命中日志） */
const AUDIT_PAGE_SIZE = 5
/** 四联图 viewBox（与原型 07 同款 260×88 级） */
const CHART_W = 260
const CHART_H = 88
const CHART_PAD = 8
/** 延迟图例分位标记（指标记法非文案，随 P4c-2 lint 清零从模板裸字改为常量插值） */
const LEGEND_P50 = 'P50'
const LEGEND_P95 = 'P95'
/** 状态码环几何（viewBox 74×74，r=30） */
const RING_R = 30
const RING_C = 2 * Math.PI * RING_R

const { t } = useI18n()
const route = useRoute()
const router = useRouter()
const { canEdit } = usePermission()

const routeId = computed(() => String(route.params.id ?? ''))

// ── 页面状态（树为页头/链路唯一数据源，决定 not-found / error）───────────────
const loading = ref(true)
const loadFailed = ref(false)
const notFound = ref(false)
const node = ref<RouteNode | null>(null)

// ── 其余四源：各自独立的失败旗标（V14 分区独立）────────────────────────────
const trafficList = ref<RouteTrafficSummaryItem[]>([])
const ts = ref<TimeseriesResponse | null>(null)
const tsFailed = ref(false)
const versions = ref<RouteVersionDto[]>([])
const versionsFailed = ref(false)
const auditLogs = ref<AuditLogItem[]>([])
const auditFailed = ref(false)

// ── OPT-6 per-route 同步角标（一次性快照；查询中/失败/旧版后端404 → null = 隐藏）──
const syncStatus = ref<RouteSyncStatus | null>(null)

// ── S13-U7：SCG 明细第六源（metadata 仅 GET /v1/routes/{id} 下发）─────────────
const scgDetail = ref<RouteDetail | null>(null)

// ── S24-U3：有效链第七源（GET /v1/routes/{id}/plugin-chain，契约 §16.7）───────
/** null = 未取得（失败 / 旧 mock 缺成员）→ 链路回退树节点 plugins[] 渲染（既有契约不回退） */
const chainData = ref<PluginChain | null>(null)

onMounted(() => {
  // S17-U2 D-5：角标查询等树落定再发——DRAFT 路由不发 sync-status 查询（草稿没有
  // 「生效」语义）；仍不并入 loadAll 的五源 allSettled（独立 try/catch，见 loadSyncBadge 注释）
  void loadAll().then(() => {
    void loadSyncBadge()
  })
  // metadata 源同口径：独立 try/catch，旧 mock 缺 getRoute 成员时 TypeError 被吞
  // （scgDetail 置 null = metadata 落「无」），绝不浮动 rejection。
  void loadScgDetail()
  // S24-U3 有效链源同口径：独立 try/catch（旧测试 mock 缺 getPluginChain → TypeError
  // 被吞 → chainData 置 null = 链路回退树节点渲染），绝不浮动 rejection。
  void loadPluginChain()
})

/**
 * OPT-6：per-route 同步状态（GET /v1/routes/{id}/sync-status）查询一次。
 *
 * 【旧测试兼容铁律】必须放在本函数的独立 try/catch 里：
 * - 绝不并入 loadAll 的五源 allSettled 数组
 * - 旧 Detail.test.ts 的 @/api/routes mock 只有 listRoutes/getRouteVersions/
 *   getRouteVersionDiff 三个成员 → 新 import 的 getRouteSyncStatus 在其 mock 下是
 *   undefined，调用即抛 TypeError。必须被这里的 catch 吞掉：角标置 null（隐藏）、
 *   promise 正常 resolve（禁止浮动 rejection）。
 * - 查询失败不轮询、不重试，只等下一次 dtl-refresh 手动刷新。
 */
async function loadSyncBadge() {
  // S17-U2 D-5：草稿路由不调 sync-status（sync-status 是全局水位口径，草稿也回 in_sync:true
  // ——那是假话）；角标改由 syncState 的 'draft' 分支渲染「草稿 · 未发布」
  if (node.value?.status === 'DRAFT') {
    syncStatus.value = null
    return
  }
  try {
    const st = await getRouteSyncStatus(routeId.value)
    syncStatus.value = st ?? null
  } catch {
    syncStatus.value = null
  }
}

/**
 * S13-U7：SCG 明细（metadata / shadow_warnings 的详情端点源）。
 * 旧测试兼容铁律（同 loadSyncBadge）：独立 try/catch 吞掉一切（含旧 mock 下
 * getRoute 为 undefined 的 TypeError），失败静默降级为 null（定义卡 metadata 落「无」，
 * 谓词/过滤器回退树节点），promise 正常 resolve。
 * S14-U4：瞬时故障先退避重试至多 2 次（loadAll 五源同口径），耗尽仍静默降级 null。
 */
async function loadScgDetail() {
  try {
    scgDetail.value = await withTransientRetry(() => getRoute(routeId.value))
  } catch {
    scgDetail.value = null
  }
}

/**
 * S24-U3：有效链（GET /v1/routes/{id}/plugin-chain）查询一次。独立 try/catch 吞掉一切
 * （含旧 mock 下 getPluginChain 为 undefined 的 TypeError），失败静默降级 null ——
 * 链路回退树节点 plugins[] 渲染（S23-U2 既有形状），promise 正常 resolve。
 * 有效链只在编辑保存后可能变化（绑定增改删），与 loadScgDetail 同批重拉。
 */
async function loadPluginChain() {
  try {
    chainData.value = await getPluginChain(routeId.value)
  } catch {
    chainData.value = null
  }
}

/** S13-U8-F：?edit=1 直达编辑只落地一次（refresh 重拉不重复弹） */
let autoEditDone = false

/** 五源 Promise.allSettled 并行；树之外任何一源失败只降级自己的分区。
 *  S14-U4：五源各套 withTransientRetry —— 瞬时故障（HTTP 5xx / 信封 10001 两形态 /
 *  网络错误）先退避重试至多 2 次，耗尽仍走各分区既有显式失败条（dtl-error 等）；
 *  非瞬时失败不重试 —— 树源的 not-found 确定性分流（BusinessError 10601/10400 与
 *  裸 404，isTransientFailure 均判非瞬时）保持「1 次即落 dtl-not-found」，不被退避拖慢。 */
async function loadAll() {
  loading.value = true
  loadFailed.value = false
  notFound.value = false
  const [treeRes, trafficRes, tsRes, verRes, auditRes] = await Promise.allSettled([
    withTransientRetry(() => listRoutes()),
    withTransientRetry(() => fetchTrafficSummary()),
    withTransientRetry(() => fetchRouteTimeseries(routeId.value, '24h', '1h')),
    withTransientRetry(() => getRouteVersions(routeId.value)),
    withTransientRetry(() => listAuditLogs({ target: routeId.value, page: 1, pageSize: AUDIT_PAGE_SIZE }))
  ])

  if (treeRes.status === 'fulfilled') {
    node.value = findNode(Array.isArray(treeRes.value) ? treeRes.value : [], routeId.value)
    if (!node.value) notFound.value = true
  } else if (isRouteNotFound(treeRes.reason)) {
    notFound.value = true
  } else {
    loadFailed.value = true
  }

  applyTraffic(trafficRes)
  applyTimeseries(tsRes)
  applyVersions(verRes)
  applyAudit(auditRes)
  loading.value = false
  // S13-U8-F：列表悬停「编辑」经 ?edit=1 直达编辑态——仅首次装载落地一次（refresh 重拉不
  // 重复弹）；openEdit 内含 isPublished 双保险（已发布保持只读），canEdit=false 不弹。
  if (!autoEditDone && route.query.edit === '1' && node.value) {
    autoEditDone = true
    if (canEdit('route')) openEdit()
  }
}

/** 变更历史分区级重拉（dtl-history-error 重试入口，S13-U1；loadAll 与手动重试共用） */
async function reloadVersions() {
  const [res] = await Promise.allSettled([getRouteVersions(routeId.value)])
  applyVersions(res)
}

/** 操作记录分区级重拉（dtl-audit-error 重试入口，S13-U1；loadAll 与手动重试共用） */
async function reloadAudit() {
  const [res] = await Promise.allSettled([listAuditLogs({ target: routeId.value, page: 1, pageSize: AUDIT_PAGE_SIZE })])
  applyAudit(res)
}

function applyVersions(res: PromiseSettledResult<RouteVersionDto[]>) {
  if (res.status === 'fulfilled') {
    versions.value = Array.isArray(res.value) ? res.value : []
    versionsFailed.value = false
  } else {
    versions.value = []
    versionsFailed.value = true
  }
}

function applyAudit(res: PromiseSettledResult<AuditLogPage>) {
  if (res.status === 'fulfilled') {
    auditLogs.value = res.value?.records ?? []
    auditFailed.value = false
  } else {
    auditLogs.value = []
    auditFailed.value = true
  }
}

/** 手动刷新（侦察结论 ⑥：不做轮询）：重发 traffic + timeseries 两源 + 同步角标再查一次 */
async function refresh() {
  void loadSyncBadge()
  const [trafficRes, tsRes] = await Promise.allSettled([
    fetchTrafficSummary(),
    fetchRouteTimeseries(routeId.value, '24h', '1h')
  ])
  applyTraffic(trafficRes)
  applyTimeseries(tsRes)
}

function applyTraffic(res: PromiseSettledResult<RouteTrafficSummaryItem[]>) {
  trafficList.value = res.status === 'fulfilled' && Array.isArray(res.value) ? res.value : []
}

function applyTimeseries(res: PromiseSettledResult<TimeseriesResponse>) {
  if (res.status === 'fulfilled') {
    ts.value = res.value ?? null
    tsFailed.value = false
  } else {
    ts.value = null
    tsFailed.value = true
  }
}

function isRouteNotFound(e: unknown): boolean {
  return e instanceof BusinessError && ROUTE_NOT_FOUND_CODES.includes(Number(e.code))
}

/** 树递归 find（V2b：嵌套 children 里的 id 也要命中） */
function findNode(nodes: RouteNode[], id: string): RouteNode | null {
  for (const n of nodes) {
    if (String(n.id) === id) return n
    const hit = findNode(n.children ?? [], id)
    if (hit) return hit
  }
  return null
}

// ── 动作导航（仅导航；canEdit=false 时按钮整体不渲染，V11）──────────────────
function goPublish() {
  void router.push(`/v2/publish/${routeId.value}`)
}

/** S13-U6：试一试（只预测跳调试台；无编辑门禁——模拟接口只读，调试台自身按权限降只读态） */
function goTry() {
  const query: Record<string, string> = { mode: 'sim', route_id: routeId.value }
  const p = node.value?.path
  if (p) query.path = p
  void router.push({ path: '/v2/debug', query })
}

// ── P4c-2 页内编辑态（dtl-action-edit 改开 RouteEditForm，画布保持结构编辑定位）──
const editOpen = ref(false)

/** 已发布路由不可改（后端 10616）；编辑入口前置显式禁用（按钮保留位置，V 实播必修） */
const isPublished = computed(() => node.value?.status === 'PUBLISHED')

function openEdit() {
  // 双保险：disabled 按钮的 jsdom dispatchEvent 仍会送达监听器，门禁在处理函数内再拦一道
  if (isPublished.value) return
  editOpen.value = true
}

/** 编辑组件保存成功：页头与只读分区重拉（listRoutes 第二次调用）+ SCG 明细（metadata 可能已改）
 *  + S24-U3 有效链（绑定增改删 → 有效链与被覆盖集合可能已变） */
function onEditSaved() {
  void loadAll()
  void loadScgDetail()
  void loadPluginChain()
}

// ── 页头派生 ─────────────────────────────────────────────────────────────
const trafficItem = computed<RouteTrafficSummaryItem | null>(
  () => trafficList.value.find((s) => s.route_id === routeId.value) ?? null
)

const sortedPlugins = computed(() => {
  const list = [...(node.value?.plugins ?? [])]
  list.sort((a, b) => (toNum(a.sort_order) || 0) - (toNum(b.sort_order) || 0))
  return list
})

const childCount = computed(() => node.value?.children?.length ?? 0)

const hitsText = computed(() => (trafficItem.value ? formatHits(trafficItem.value.hits_24h) : '—'))

// ── OPT-6 同步角标派生（available=false 时诚实呈现「状态未知」，不摆假警报）──
/** null = 隐藏（未取得 / 查询失败）。data-state ∈ synced | delayed | unknown | draft
 *  S17-U2 D-5：草稿不问「是否同步」——先按 status 分流（全局水位口径对草稿是假话） */
const syncState = computed<'synced' | 'delayed' | 'unknown' | 'draft' | null>(() => {
  if (node.value?.status === 'DRAFT') return 'draft'
  const s = syncStatus.value
  if (!s) return null
  if (s.available === false) return 'unknown'
  return s.in_sync === true ? 'synced' : 'delayed'
})

const syncLabel = computed(() => {
  switch (syncState.value) {
    case 'synced': return t('v2.routes.syncSynced')
    case 'delayed': return t('v2.routes.syncDelayed')
    case 'unknown': return t('v2.routes.syncUnknown')
    case 'draft': return t('v2.routes.syncDraft')
    default: return ''
  }
})

const syncIcon = computed(() => {
  switch (syncState.value) {
    case 'synced': return 'ri-check-line'
    case 'delayed': return 'ri-time-line'
    case 'unknown': return 'ri-question-line'
    case 'draft': return 'ri-draft-line'
    default: return ''
  }
})

const qpsText = computed(() => {
  if (!trafficItem.value) return '—'
  const n = toNum(trafficItem.value.qps)
  return Number.isFinite(n) ? String(Math.round(n)) : '—'
})

/** 响应节点内嵌 p95（traffic-summary 有数据源，非造数）；无数据则不渲染 */
const responseP95 = computed(() => {
  const ms = toNum(trafficItem.value?.p95_latency_ms)
  return Number.isFinite(ms) ? `P95 ${ms} ms` : ''
})

// ── 链路时间线派生（静态预览，DOM 序 = 真实执行顺序，S13-U7 依据契约侦察事实 1）──
/**
 * S13-U2：条带本体抽为 RouteChainStrip（./RouteChainStrip.vue），此处只产出节点数据。
 * S13-U7 真实顺序：请求方向 SCG 过滤器先于一切插件（SCG order 1..n < PluginExecutionFilter
 * 10020），响应方向晚于一切插件（PluginResponseDecorationBridgeFilter=-2 / NettyWriteResponse
 * Filter=-1 在 write 阶段）。
 * S23-U2 单链：插件不再按相位拆前/后两组 —— 树节点 plugins[]（绑定 sort_order 升序 = 执行的
 * 外→内序）整体排在 forward 之前 → client › match › filter-{行号}… › plugin(绑定序)… ›
 * forward › upstream › resp-filter-{行号}… › response。dur 位「—」占位与 responseP95
 * 原样保留（Detail V4 契约不回退）。
 */

/**
 * S17-U1 D-6：已停用插件（底层插件行 status='DISABLED'）——拓扑与引擎都按 ENABLED 过滤
 * （实际不执行），链路图不排除（排除会复发「配了看不见」），改灰显 + 标注「已停用，不执行」。
 * status 是可选字段（后端待补：RouteService.toTreeNode 现不下发）——缺失/其它值一律按启用
 * 处理，旧后端零变化。
 */
function isPluginDisabled(p: { status?: string }): boolean {
  return String(p.status ?? '') === 'DISABLED'
}

/** 该路由的 SCG 过滤器定义串（树节点优先，详情端点回退；按 sort_order 下发） */
const scgFilterDefs = computed(() =>
  sanitizeDefinitions(node.value?.filters ?? scgDetail.value?.filters ?? [])
)

/**
 * 过滤器按方向拆分（partitionFiltersByDirection：请求方向 / 响应方向，各自保持行序）。
 * 行号 = filters[] 原始行号（执行序），进节点 key（filter-{行号} / resp-filter-{行号}）；
 * 目录 phase==='terminal'（SetStatus/RedirectTo）归「终止」标签（仍在请求方向位置执行）。
 */
const scgFiltersView = computed(() => {
  const defs = scgFilterDefs.value
  const { request, response } = partitionFiltersByDirection(defs)
  const rowIndexOf = new Map<string, number>()
  defs.forEach((d, i) => rowIndexOf.set(d, rowIndexOf.get(d) ?? i))
  const responseRows = response.map((definition) => ({ index: rowIndexOf.get(definition) ?? 0, definition }))
  const responseSet = new Set(response)
  const dirKeyOf = (definition: string): string => {
    if (catalogEntry('filter', definitionName(definition))?.phase === 'terminal') return 'v2.detail.filterDirTerminal'
    if (responseSet.has(definition)) return 'v2.detail.filterDirResponse'
    return 'v2.detail.filterDirRequest'
  }
  return { request, responseRows, dirKeyOf }
})

/** 插件节点：停用 → 灰显 + 「已停用，不执行」标注位（testid dtl-chain-disabled-{plugin_id}） */
function pluginNode(p: { plugin_id: string; plugin_name: string; status?: string }): RouteChainNode {
  const disabled = isPluginDisabled(p)
  return {
    key: `plugin-${p.plugin_id}`,
    label: p.plugin_name,
    sub: '',
    icon: 'ri-plug-line',
    tone: 'is-plugin',
    ...(disabled ? { disabled: true, disabledTestid: `dtl-chain-disabled-${p.plugin_id}` } : {})
  }
}

// ── S24-U3：有效链插件节点段（getPluginChain 在场 = 主源；契约 §16.7）────────
const chainEntries = computed<PluginChainEntry[] | null>(() => {
  const list = chainData.value?.chain
  return Array.isArray(list) ? list : null
})

/** 顶层 overridden（被本路由同名路由段位置覆盖掉的共享段位置；旧后端缺省 → 空） */
const overriddenEntries = computed<ChainOverriddenItem[]>(() => {
  const list = chainData.value?.overridden
  return Array.isArray(list) ? list : []
})

/** 树节点 plugins[] 里的行状态（S17-U1 D-6 停用灰显数据源；链上 join 不到 → undefined = 启用） */
function treePluginStatus(pluginId: string): string | undefined {
  return sortedPlugins.value.find((p) => String(p.plugin_id) === pluginId)?.status
}

/** 有效链项 → 链路节点（testid dtl-chain-node-plugin-{plugin_id} 形状不变；停用态 join 树节点） */
function chainEntryNode(e: PluginChainEntry): RouteChainNode {
  const base: RouteChainNode = {
    key: `plugin-${e.plugin_id}`,
    label: e.plugin_name || String(e.plugin_id),
    sub: '',
    icon: 'ri-plug-line',
    tone: 'is-plugin'
  }
  return isPluginDisabled({ status: treePluginStatus(String(e.plugin_id)) })
    ? { ...base, disabled: true, disabledTestid: `dtl-chain-disabled-${e.plugin_id}` }
    : base
}

/** 被覆盖共享段位置 → 链路节点（灰显不排除 + 标签 dtl-chain-overridden-{plugin_id}） */
function overriddenNode(o: ChainOverriddenItem): RouteChainNode {
  return {
    key: `plugin-${o.plugin_id}`,
    label: o.plugin_name || String(o.plugin_id),
    sub: '',
    icon: 'ri-plug-line',
    tone: 'is-plugin',
    overridden: true,
    overriddenTestid: `dtl-chain-overridden-${o.plugin_id}`
  }
}

/**
 * 有效链插件节点序：chain 原序直用（共享段未被覆盖的在前、路由段在后，后端已排好）；
 * overridden 项以「被覆盖」态插回共享段**原位**——S24-U4（契约 §16.7）：overridden 项
 * 带 sort_order（共享段位置序），与共享段有效位置一起按 sort_order 升序归并（同值有效
 * 位置在前；缺 sort_order 的旧形状落段尾 = 原「块尾」口径兜底，稳定排序保持各自相对序）。
 * 无有效链源（getPluginChain 失败 / 旧后端缺成员）→ null = 调用方回退树节点渲染。
 */
const chainPluginNodes = computed<RouteChainNode[] | null>(() => {
  const entries = chainEntries.value
  if (entries === null) return null
  const nodes = entries.map(chainEntryNode)
  const overridden = overriddenEntries.value
  if (overridden.length === 0) return nodes
  // 共享段槽位 = scope GLOBAL 的有效位置（契约：连续位于链首；防御式全扫不假设连续）
  const sharedIdxs: number[] = []
  entries.forEach((e, i) => {
    if (String(e.scope ?? '') === 'GLOBAL') sharedIdxs.push(i)
  })
  const orderOf = (v: number | undefined): number =>
    typeof v === 'number' && Number.isFinite(v) ? v : Number.POSITIVE_INFINITY
  const slots = [
    ...sharedIdxs.map((i) => ({ node: nodes[i], sort: orderOf(entries[i].sort_order), effective: true })),
    ...overridden.map((o) => ({ node: overriddenNode(o), sort: orderOf(o.sort_order), effective: false }))
  ]
  slots.sort((a, b) => {
    if (a.sort !== b.sort) return a.sort - b.sort
    if (a.effective !== b.effective) return a.effective ? -1 : 1
    return 0
  })
  const mergedShared = slots.map((s) => s.node)
  // 回填：首个共享段槽位处整段落归并序列（替换原共享段块），其余共享段槽位让位；
  // 无共享段有效位置（全被覆盖 / 旧形状）时共享段块仍在链首 → 落链首
  const out: RouteChainNode[] = []
  let placed = false
  entries.forEach((e, i) => {
    if (String(e.scope ?? '') !== 'GLOBAL') {
      out.push(nodes[i])
      return
    }
    if (!placed) {
      out.push(...mergedShared)
      placed = true
    }
  })
  if (!placed) out.unshift(...mergedShared)
  return out
})

const chainNodes = computed<RouteChainNode[]>(() => {
  const n = node.value
  if (!n) return []
  const list: RouteChainNode[] = [
    { key: 'client', label: t('v2.detail.chainClient'), sub: '', icon: 'ri-global-line', tone: 'is-client' },
    { key: 'match', label: t('v2.detail.chainMatch'), sub: n.path ?? '', icon: 'ri-filter-3-line', tone: 'is-match' }
  ]
  // 请求方向 SCG 过滤器（行序 = 执行序，先于一切插件——契约侦察事实 1）
  for (const f of scgFiltersView.value.request) {
    list.push({
      key: `filter-${f.index}`,
      label: definitionName(f.definition),
      sub: definitionArgs(f.definition) !== '' ? definitionArgs(f.definition) : undefined,
      icon: 'ri-equalizer-line',
      tone: 'is-filter'
    })
  }
  // S24-U3：有效链在场 = 主源（共享段未被覆盖项在前、路由段在后，被覆盖共享段项按
  // sort_order 以「被覆盖」态插回共享段原位——S24-U4）；回退 = S23-U2 既有形状（树节点
  // 绑定按 sort_order 升序排在转发之前）。两种源都排在转发之前、不拆相位组。
  const pluginNodes = chainPluginNodes.value
  if (pluginNodes) {
    list.push(...pluginNodes)
  } else {
    for (const p of sortedPlugins.value) {
      list.push(pluginNode(p))
    }
  }
  list.push({ key: 'forward', label: t('v2.detail.chainForward'), sub: '', icon: 'ri-arrow-right-up-line', tone: 'is-forward' })
  // DISPATCH 无 upstream_url：只留标签（侦察结论 ②，绝不渲染「N 实例」）
  list.push({
    key: 'upstream',
    label: t('v2.detail.chainUpstream'),
    sub: n.upstream_url ? upstreamHost(n.upstream_url) : '',
    icon: 'ri-server-line',
    tone: 'is-upstream'
  })
  // 响应方向 SCG 过滤器（晚于一切插件）
  for (const r of scgFiltersView.value.responseRows) {
    list.push({
      key: `resp-filter-${r.index}`,
      label: definitionName(r.definition),
      sub: definitionArgs(r.definition) !== '' ? definitionArgs(r.definition) : undefined,
      icon: 'ri-equalizer-line',
      tone: 'is-filter'
    })
  }
  // 响应节点内嵌 p95（traffic-summary 有数据源，非造数）；无数据不渲染 extra
  list.push({
    key: 'response',
    label: t('v2.detail.chainResponse'),
    sub: '',
    icon: 'ri-check-line',
    tone: 'is-response',
    extra: responseP95.value || undefined
  })
  return list
})

// ── S13-U7-B：节点选中态 + 详情行（条下 dtl-node-detail，再点取消）────────────
const activeNodeKey = ref('')

function onChainSelect(key: string) {
  activeNodeKey.value = activeNodeKey.value === key ? '' : key
}

/** 详情行模型：label 空 = 纯文本行（定义串/说明句）；非空 = 键值行（插件名称/ID 等）；
 *  stage=true = 阶段徽章行（S23-U4：树节点项内联 stages，渲染 dtl-node-stage 徽章位）；
 *  testid = 行级 testid（S24-U3 配置区：dtl-node-config / dtl-node-effective；缺省不落属性） */
interface NodeDetailRow {
  label: string
  value: string
  stage?: boolean
  testid?: string
}

const nodeDetailRows = computed<NodeDetailRow[]>(() => {
  const key = activeNodeKey.value
  const n = node.value
  if (!key || !n) return []
  if (key === 'client') return [{ label: '', value: t('v2.detail.nodeClientDesc') }]
  if (key === 'forward') return [{ label: '', value: t('v2.detail.nodeForwardDesc') }]
  if (key === 'response') return [{ label: '', value: t('v2.detail.nodeResponseDesc') }]
  if (key === 'match') {
    const rows: NodeDetailRow[] = [{ label: 'Path', value: n.path || t('v2.routes.placeholder') }]
    // 其余谓词逐条（树节点 predicates 不含 Path=，Path= 落 path 字段——S13-B1 口径）
    for (const definition of sanitizeDefinitions(n.predicates ?? scgDetail.value?.predicates ?? [])) {
      rows.push({ label: '', value: definition })
    }
    if (rows.length === 1 && !(n.path)) rows.push({ label: '', value: t('v2.detail.nodeNoPredicates') })
    return rows
  }
  if (key === 'upstream') {
    return [{ label: t('v2.detail.nodeUpstreamAddr'), value: n.upstream_url || '—' }]
  }
  const filterMatch = /^(resp-)?filter-(\d+)$/.exec(key)
  if (filterMatch) {
    const index = Number(filterMatch[2])
    const definition = scgFilterDefs.value[index]
    if (!definition) return []
    const doc = catalogEntry('filter', definitionName(definition))?.doc ?? ''
    const rows: NodeDetailRow[] = [{ label: '', value: definition }]
    if (doc) rows.push({ label: '', value: doc })
    return rows
  }
  const pluginMatch = /^plugin-(.+)$/.exec(key)
  if (pluginMatch) {
    const pid = pluginMatch[1]
    // S24-U3：有效链项优先——配置区两行（dtl-node-config = 位置覆盖配置；dtl-node-effective
    // = 生效配置）+ 项内 stages 徽章。binding_config 缺省落 '{}'（位置无覆盖 = 全用定义配置，
    // 与保存归一口径一致）；effective_config 缺省（旧后端）落 '—'（缺口不造数）。
    const entry = (chainEntries.value ?? []).find((e) => String(e.plugin_id) === pid)
    if (entry) {
      const rows: NodeDetailRow[] = [
        { label: t('v2.detail.pluginNodeName'), value: entry.plugin_name || String(entry.plugin_id) },
        { label: t('v2.detail.pluginNodeId'), value: String(entry.plugin_id) }
      ]
      const stage = stageBadgeText(entry.stages ?? [], t)
      if (stage) rows.push({ label: t('v2.detail.pluginNodeStage'), value: stage, stage: true })
      rows.push({ label: t('v2.detail.pluginNodeBindingConfig'), value: String(entry.binding_config ?? '{}'), testid: 'dtl-node-config' })
      rows.push({ label: t('v2.detail.pluginNodeEffectiveConfig'), value: entry.effective_config != null ? String(entry.effective_config) : '—', testid: 'dtl-node-effective' })
      if (isPluginDisabled({ status: treePluginStatus(pid) })) rows.push({ label: '', value: t('v2.detail.chainDisabledTip') })
      return rows
    }
    // S24-U3：被覆盖共享段位置——契约无 binding_config / effective_config，无配置区
    // （缺口不造数），只出名称/ID/说明行。
    const ov = overriddenEntries.value.find((o) => String(o.plugin_id) === pid)
    if (ov) {
      return [
        { label: t('v2.detail.pluginNodeName'), value: ov.plugin_name || String(ov.plugin_id) },
        { label: t('v2.detail.pluginNodeId'), value: String(ov.plugin_id) },
        { label: '', value: t('v2.detail.chainOverriddenTip') }
      ]
    }
    const p = [...(n.plugins ?? [])].find((x) => String(x.plugin_id) === pid)
    if (!p) return []
    const rows: NodeDetailRow[] = [
      { label: t('v2.detail.pluginNodeName'), value: p.plugin_name || p.plugin_id },
      { label: t('v2.detail.pluginNodeId'), value: String(p.plugin_id) }
    ]
    // S23-U4：阶段徽章读树节点项内联 stages（plugin_id 是行主键，查 builtin-types 目录
    // 永远 miss）；无 stages（旧后端 / 自定义插件）不出阶段行（缺口不造数，?? [] 兜底不抛错）
    const stage = stageBadgeText(p.stages ?? [], t)
    if (stage) rows.push({ label: t('v2.detail.pluginNodeStage'), value: stage, stage: true })
    // S17-U1 D-6：停用插件的详情行如实说明（与链路节点标注同口径）
    if (isPluginDisabled(p)) rows.push({ label: '', value: t('v2.detail.chainDisabledTip') })
    return rows
  }
  return []
})

// ── S13-U7-A：路由定义卡派生（谓词 Path= 由 path 派生 / 过滤器方向标签 / metadata）──

/** 谓词 chips：首项 Path=<path>（path 字段派生，Path= 不落谓词行——S13-B1 口径），其余按 predicates[] */
const scgPredicateChips = computed<string[]>(() => {
  const n = node.value
  if (!n) return []
  const chips: string[] = []
  const path = n.path ?? ''
  if (path) chips.push(`Path=${path}`)
  for (const definition of sanitizeDefinitions(n.predicates ?? scgDetail.value?.predicates ?? [])) {
    chips.push(definition)
  }
  return chips
})

/** 过滤器 chips（行号 = filters[] 行号；方向标签 = 目录 phase + partitionFiltersByDirection） */
const scgFilterChips = computed<Array<{ index: number; definition: string; dirKey: string }>>(() =>
  scgFilterDefs.value.map((definition, index) => ({
    index,
    definition,
    dirKey: scgFiltersView.value.dirKeyOf(definition)
  }))
)

/** metadata 原文（详情端点 JSON 文本，原样不 trim——坏 JSON 时原串照显；旧后端/失败 → '' = 无） */
const rawMetadata = computed(() => String(scgDetail.value?.metadata ?? ''))

/** metadata 逐键值（合法 JSON 对象才拆键值；空对象 → 空数组 = 「无」） */
const metaEntries = computed<Array<{ key: string; value: string }>>(() => {
  const parsed = parseMetadataObject(rawMetadata.value)
  if (!parsed) return []
  return Object.entries(parsed).map(([key, value]) => ({
    key,
    value: typeof value === 'string' ? value : JSON.stringify(value)
  }))
})

/** 坏 JSON（非对象 / 语法错）：非空原文解析不出对象 → 显式警示 + 原串照显 */
const metaInvalid = computed(() => rawMetadata.value !== '' && parseMetadataObject(rawMetadata.value) === null)

// ── S13-U7-E：遮蔽横幅（树节点与详情端点同源，S13-B3 仅已发布 BACKEND 非空）────
const shadowWarnings = computed<ScgShadowWarning[]>(() => {
  const fromNode = node.value?.shadow_warnings
  const fromDetail = scgDetail.value?.shadow_warnings
  const list = fromNode ?? fromDetail ?? []
  return Array.isArray(list) ? list : []
})

// ── 四联图派生 ───────────────────────────────────────────────────────────
const tsPoints = computed(() => ts.value?.data_points ?? [])
const showSnapshotHint = computed(() => ts.value?.source === 'snapshot')

/** Long→String 契约兜底：数值/数值字符串归一，null/undefined → NaN（展示为 —） */
function toNum(v: unknown): number {
  if (v == null) return NaN
  if (typeof v === 'number') return v
  const n = Number(v)
  return Number.isFinite(n) ? n : NaN
}

function round2(v: number): number {
  return Math.round(v * 100) / 100
}

/** 序列 → polyline points（viewBox 260×88，上下留 pad，最低可见 2px） */
function linePoints(values: number[]): string {
  if (!values.length) return ''
  const max = Math.max(...values, 1)
  const stepX = values.length > 1 ? (CHART_W - CHART_PAD * 2) / (values.length - 1) : 0
  return values
    .map((v, i) => {
      const x = CHART_PAD + i * stepX
      const h = Math.max(2, (Math.max(0, v) / max) * (CHART_H - CHART_PAD * 2))
      return `${round2(x)},${round2(CHART_H - CHART_PAD - h)}`
    })
    .join(' ')
}

const qpsPoints = computed(() => linePoints(tsPoints.value.map((p) => Math.max(0, toNum(p.total_requests) || 0))))

/** p50/p95 任一点缺值即放弃该线（snapshot 口径：p50 缺 → 单 p95 线，V7b） */
function quantileSeries(key: 'p50_latency_ms' | 'p95_latency_ms') {
  return tsPoints.value.map((p) => toNum(p[key]))
}
const hasP50 = computed(() => tsPoints.value.length > 0 && quantileSeries('p50_latency_ms').every(Number.isFinite))
const hasP95 = computed(() => tsPoints.value.length > 0 && quantileSeries('p95_latency_ms').every(Number.isFinite))
const p50Points = computed(() => (hasP50.value ? linePoints(quantileSeries('p50_latency_ms').map((n) => Math.max(0, n))) : ''))
const p95Points = computed(() => (hasP95.value ? linePoints(quantileSeries('p95_latency_ms').map((n) => Math.max(0, n))) : ''))

/** 错误率序列（每点一根柱；负值/缺值归 0） */
const errorRates = computed(() =>
  tsPoints.value.map((p) => {
    const r = toNum(p.error_rate)
    return Number.isFinite(r) && r > 0 ? r : 0
  })
)

/** 每个数据点一根 rect 柱（相对最大错误率归一，最低 2px 保证可见） */
const errorBars = computed(() => {
  const rates = errorRates.value
  if (!rates.length) return []
  const max = Math.max(...rates, 1e-9)
  const slot = (CHART_W - CHART_PAD * 2) / rates.length
  const w = Math.max(4, Math.min(10, Math.round(slot * 0.6)))
  return rates.map((r, i) => {
    const h = Math.max(2, Math.round((r / max) * (CHART_H - CHART_PAD * 2)))
    return { x: round2(CHART_PAD + i * slot + (slot - w) / 2), y: round2(CHART_H - CHART_PAD - h), w, h }
  })
})

// ── 状态码三桶 + 环图几何（fetchTrafficSummary 按 route_id find，V8a）───────
/** key = 契约桶 id（c2xx/c4xx/c5xx，作 dtl-bucket-* testid）；name = 2xx 展示名（作染色类） */
interface StatusSeg {
  key: 'c2xx' | 'c4xx' | 'c5xx'
  name: '2xx' | '4xx' | '5xx'
  hits: string
  pct: string
  dash: string
  offset: number
}

interface StatusView {
  pct2: string
  segs: StatusSeg[]
}

function pctText(p: number): string {
  const r = Math.round(p * 10) / 10
  return Number.isInteger(r) ? `${r}%` : `${r.toFixed(1)}%`
}

function dashFor(pct: number): string {
  const len = (Math.max(0, Math.min(100, pct)) / 100) * RING_C
  return `${round2(len)} ${round2(RING_C - len)}`
}

const statusView = computed<StatusView | null>(() => {
  const sc = trafficItem.value?.status_codes
  if (!sc) return null
  const counts = [sc.c2xx, sc.c4xx, sc.c5xx].map((v) => Math.max(0, toNum(v) || 0))
  const total = counts[0] + counts[1] + counts[2]
  if (total <= 0) return null
  const keys = ['c2xx', 'c4xx', 'c5xx'] as const
  const names = ['2xx', '4xx', '5xx'] as const
  let cumulative = 0
  const segs = counts.map((v, i) => {
    const pct = (v / total) * 100
    const seg: StatusSeg = {
      key: keys[i],
      name: names[i],
      hits: formatHits(v),
      pct: pctText(pct),
      dash: dashFor(pct),
      offset: round2(-(cumulative / 100) * RING_C)
    }
    cumulative += pct
    return seg
  })
  return { pct2: segs[0].pct, segs }
})

// ── 变更历史 + diff 懒加载（Publish.vue 同款：未点不调，from = 前一版本）──────
const diff = ref<{ rows: RouteVersionDiffRow[] } | null>(null)

function prevVersionOf(i: number): string | null {
  return versions.value[i + 1]?.config_version ?? null
}

/** 最近一次 diff 请求的版本序号（S13-U1 重试入口用；diffFailed 期间 dtl-diff-error 常驻） */
const lastDiffIndex = ref(-1)
const diffFailed = ref(false)

async function viewDiff(i: number) {
  const to = versions.value[i]?.config_version
  const from = prevVersionOf(i)
  if (!to || !from) return
  lastDiffIndex.value = i
  diffFailed.value = false
  try {
    const rows = await getRouteVersionDiff(routeId.value, from, to)
    diff.value = { rows: Array.isArray(rows) ? rows : [] }
    diffFailed.value = false
  } catch {
    diff.value = null
    diffFailed.value = true
  }
}

/** dtl-diff-error 重试：重发最近一次版本的 diff 请求 */
function retryDiff() {
  if (lastDiffIndex.value >= 0) void viewDiff(lastDiffIndex.value)
}

/** changeType 全枚举映射（CREATE/PUBLISH/OFFLINE），未知值原文直出 */
function changeTypeLabel(v: RouteVersionDto): string {
  if (v.change_type === 'CREATE') return t('v2.detail.changeCreate')
  if (v.change_type === 'PUBLISH') return t('v2.detail.changePublish')
  if (v.change_type === 'OFFLINE') return t('v2.detail.changeOffline')
  return String(v.change_type ?? '')
}

// ── 展示格式化（口径同 S3/S5/S6：hits 缩写 / 时间双兼容）────────────────────
/** 命中量千分位缩写：<1k 原样；k 取整；M/B 一位小数去尾 0（1500→2k、84000→84k） */
function formatHits(v: unknown): string {
  const n = toNum(v)
  if (!Number.isFinite(n)) return '—'
  if (n >= 1e9) return `${trimUnit(n / 1e9)}B`
  if (n >= 1e6) return `${trimUnit(n / 1e6)}M`
  if (n >= 1e3) return `${Math.round(n / 1e3)}k`
  return String(n)
}

function trimUnit(v: number): string {
  const s = v.toFixed(1)
  return s.endsWith('.0') ? s.slice(0, -2) : s
}

/** upstream_url → host（10.0.0.11:9001）；空/非法回退原文 */
function upstreamHost(url: string): string {
  try {
    return new URL(url).host
  } catch {
    return url
  }
}

/** 时间展示：epoch ms（版本 published_at）与 ISO-8601（审计 created_at）双兼容；无值 → — */
function formatTime(v: string | number | null | undefined): string {
  const n = typeof v === 'number' ? v : v == null ? NaN : Date.parse(String(v))
  if (!Number.isFinite(n)) return t('v2.routes.placeholder')
  const d = new Date(n)
  const p = (x: number) => String(x).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}
</script>

<style scoped lang="scss">
/* token only：violet 档收编全局第四色相档 --app-secondary（P3-e 建档，S7-1 收编；
   页内保留 --dtl-violet 别名，dark 下随 token 翻转为 #a38dff） */
.dtl-page {
  --dtl-violet: var(--app-secondary);
  min-width: 0;
}

/* 焦点环兜底：本页所有可聚焦元素统一 token 焦点环（无自绘动画，PRM 无需回退） */
.dtl-page :deep(:focus-visible) {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

/* 提示条（四联图错误 / 快照提示 / 分区错误，同 S3/S6/S7 配方） */
.hint-banner {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px; margin-bottom: 12px;
  font-size: 12px; border-radius: var(--app-radius-md);
  &.is-warn {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  }
  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

/* 375 视口横滚容器：内容在容器内横滚，页面 body 不被撑开（V13） */
.dtl-scroll {
  min-width: 0;
  overflow-x: auto;
}
.dtl-mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }

/* P4c-2 页内编辑态面板（内嵌 RouteEditForm，与只读分区同列宽） */
.dtl-edit-panel {
  min-width: 0; padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}

/* 卡片基底 */
.dtl-card {
  min-width: 0; padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.dtl-card-h {
  display: flex; align-items: center; gap: 8px; margin-bottom: 10px;
  b { font-size: 13px; font-weight: 600; color: var(--app-text); }
}

/* 页头 */
.dtl-header {
  display: flex; flex-wrap: wrap; align-items: flex-start; gap: 12px; padding: 14px 16px; margin-bottom: 14px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
/* flex-basis 240px：窄屏下 base 总和超出换行线，actions 落第二行，main 不再被压成 10px（V-S8 P2-1）；
   宽屏无溢出、grow 均摊自由空间，最终宽度与 flex:1 完全一致，桌面观感零变化 */
.dtl-head-main { flex: 1 1 240px; min-width: 0; }
.dtl-title-row { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.dtl-name { margin: 0; font-size: 18px; font-weight: 700; letter-spacing: -0.01em; color: var(--app-text); }
.dtl-status {
  padding: 1px 8px; font-size: 11px; font-weight: 600; color: var(--app-text-secondary);
  background: var(--app-bg-muted); border-radius: var(--app-radius-full);
}
.dtl-env {
  padding: 1px 8px; font-size: 11px; color: var(--app-text-secondary);
  border: 1px solid var(--app-separator); border-radius: var(--app-radius-full);
}
/* OPT-6 per-route 同步角标（页头 dtl-status 同排；synced=绿 / delayed=黄 / unknown=灰，
   配方同 hint-banner 与 .dtl-env，token only） */
.dtl-sync {
  display: inline-flex; align-items: center; gap: 4px; padding: 1px 8px;
  font-size: 11px; border-radius: var(--app-radius-full); white-space: nowrap;
  border: 1px solid transparent;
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
  &.is-unknown {
    color: var(--app-text-secondary);
    background: var(--app-bg-muted);
    border-color: var(--app-separator);
  }
  /* S17-U2 D-5：草稿徽标（中性灰同 unknown 档——草稿没有「生效」语义，不染色不报警） */
  &.is-draft {
    color: var(--app-text-secondary);
    background: var(--app-bg-muted);
    border-color: var(--app-separator);
  }
}
.dtl-meta-row { display: flex; flex-wrap: wrap; align-items: center; gap: 6px 10px; margin-top: 8px; }
.dtl-plugins { display: inline-flex; flex-wrap: wrap; gap: 4px; }
.dtl-chiplike { font-size: 12px; color: var(--app-text-secondary); }
.dtl-stat-row {
  display: flex; flex-wrap: wrap; gap: 6px 18px; margin-top: 10px; padding-top: 10px;
  border-top: 1px dashed var(--app-border-extra-light);
}
.dtl-stat {
  display: inline-flex; align-items: center; gap: 6px; font-size: 12px; color: var(--app-text-secondary);
  b { color: var(--app-text); font-variant-numeric: tabular-nums; }
}
.dtl-head-actions { display: flex; flex: none; flex-wrap: wrap; align-items: center; gap: 8px; }

/* 窄屏兜底：显式保留页头换行，配合 main 的 240px basis 让 actions 落到第二行（V-S8 P2-1） */
@media (max-width: 768px) {
  .dtl-header { flex-wrap: wrap; }
}

/* 链路时间线样式随 S13-U2 抽入 RouteChainStrip.vue（scoped 到组件，DOM 形态不变） */

/* S13-U7-E：遮蔽横幅（certain 红 / possible 琥珀，配方同 scg-shadow / dtl-sync，token only） */
.dtl-shadow {
  display: flex; flex-direction: column; gap: 6px; padding: 10px 14px; margin-bottom: 14px;
  background: color-mix(in srgb, var(--app-color-danger) 6%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  border-radius: var(--app-radius-lg);
}
.dtl-shadow-sum {
  display: flex; align-items: center; gap: 6px; font-size: 12.5px; font-weight: 600;
  color: var(--app-color-danger-text-on-tint);
}
.dtl-shadow-item {
  margin: 0; padding: 6px 8px; font-size: 12px; border-radius: var(--app-radius-md);
  &.is-certain {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
  &.is-possible {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  }
}

/* S13-U7-B：节点点击提示 + 详情行（条下一行，等宽原文 + 中文说明） */
.dtl-chain-tip { margin: 8px 0 0; font-size: 11px; color: var(--app-text-tertiary); }
.dtl-node-detail {
  display: flex; flex-direction: column; gap: 4px; margin-top: 8px; padding: 8px 10px;
  font-size: 12px; background: var(--app-bg-muted); border-radius: var(--app-radius-md);
}
.dtl-node-detail-row { display: flex; align-items: baseline; gap: 8px; min-width: 0; }
.dtl-node-detail-label { flex: none; color: var(--app-text-secondary); }
.dtl-node-detail-val { color: var(--app-text); word-break: break-all; }
/* S23-U4：节点阶段徽章（树节点项内联 stages；token only，与 FcTag 徽章观感一致的小 chip） */
.dtl-node-stage {
  flex: none;
  padding: 1px 8px;
  font-size: 11px; font-weight: 600;
  color: var(--app-primary);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 30%, transparent);
  border-radius: var(--app-radius-sm);
}

/* S13-U7-A：路由定义卡（三组；chip 等宽原文，方向标签小字前置） */
.dtl-scg-row { display: flex; flex-wrap: wrap; align-items: baseline; gap: 6px 10px; padding: 6px 0; }
.dtl-scg-row + .dtl-scg-row { border-top: 1px dashed var(--app-border-extra-light); }
.dtl-scg-label { flex: none; min-width: 56px; font-size: 12px; color: var(--app-text-secondary); }
.dtl-scg-chips { display: inline-flex; flex-wrap: wrap; gap: 6px; min-width: 0; }
.dtl-scg-chip {
  display: inline-flex; align-items: center; gap: 5px; padding: 2px 8px; font-size: 11.5px;
  color: var(--app-text); background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-chip);
  white-space: nowrap; overflow: hidden; text-overflow: ellipsis; max-width: 100%;
}
.dtl-scg-dir {
  flex: none; padding: 0 5px; font-size: 10px; font-style: normal;
  color: var(--app-text-secondary); background: var(--app-bg-card);
  border: 1px solid var(--app-separator); border-radius: var(--app-radius-full);
}
.dtl-scg-none { font-size: 12px; color: var(--app-text-tertiary); }
.dtl-scg-none.is-invalid {
  display: inline-flex; align-items: center; gap: 4px;
  color: var(--app-color-warning-text-on-tint, var(--app-text-tertiary));
}
.dtl-scg-meta-bad { display: inline-flex; flex-wrap: wrap; align-items: center; gap: 6px; min-width: 0; }
.dtl-meta { display: inline-flex; flex-wrap: wrap; gap: 6px; min-width: 0; }
.dtl-meta-kv {
  display: inline-flex; align-items: baseline; gap: 6px; padding: 2px 8px; font-size: 11.5px;
  color: var(--app-text); background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-chip);
  i { font-style: normal; color: var(--app-text-secondary); }
  b { font-weight: 600; word-break: break-all; }
}

/* 四联图行：窄视口在 dtl-scroll 容器内横滚 */
.dtl-charts { margin-bottom: 14px; }
.dtl-charts-row {
  display: grid; grid-template-columns: repeat(4, minmax(0, 1fr)); gap: 14px; align-items: start;
  /* 可读下限：容器窄于 720px 时容器内出横滚（同 List 表格收口模式） */
  min-width: 720px;
}
.dtl-chart { display: block; width: 100%; height: auto; }
.dtl-grid { stroke: var(--app-border-extra-light); stroke-width: 1; }
.dtl-line {
  fill: none; stroke-width: 1.8; stroke-linecap: round; stroke-linejoin: round;
  &.is-primary { stroke: var(--app-primary); }
  &.is-secondary { stroke: var(--app-text-quaternary); }
}
.dtl-bar { fill: color-mix(in srgb, var(--app-primary) 55%, transparent); }
.dtl-chart-empty { padding: 26px 0; font-size: 12px; color: var(--app-text-tertiary); text-align: center; }
.dtl-legend {
  display: inline-flex; align-items: center; gap: 10px; margin-left: auto;
  font-size: 11px; color: var(--app-text-secondary);
}
.dtl-legend-item { display: inline-flex; align-items: center; gap: 4px; }
.dtl-legend-dot {
  width: 8px; height: 8px; border-radius: 2px;
  &.is-p50 { background: var(--app-text-quaternary); }
  &.is-p95 { background: var(--app-primary); }
}

/* 状态码环 + 三桶 */
.dtl-status-body { display: flex; align-items: center; gap: 14px; }
.dtl-ring { flex: none; width: 74px; height: 74px; }
.dtl-ring-track { fill: none; stroke: var(--app-bg-muted); stroke-width: 10; }
.dtl-ring-seg {
  fill: none; stroke-width: 10;
  &.is-2xx { stroke: var(--app-color-success); }
  &.is-4xx { stroke: var(--app-color-warning); }
  &.is-5xx { stroke: var(--app-color-danger); }
}
.dtl-ring-num { font-size: 12px; font-weight: 600; fill: var(--app-text); font-variant-numeric: tabular-nums; }
.dtl-buckets { display: flex; flex: 1; flex-direction: column; gap: 6px; min-width: 0; }
.dtl-bucket {
  display: flex; align-items: center; gap: 6px; font-size: 11.5px; color: var(--app-text-secondary);
}
.dtl-bucket-dot {
  flex: none; width: 8px; height: 8px; border-radius: 2px;
  &.is-2xx { background: var(--app-color-success); }
  &.is-4xx { background: var(--app-color-warning); }
  &.is-5xx { background: var(--app-color-danger); }
}
.dtl-bucket-name { color: var(--app-text); }
.dtl-bucket-val { color: var(--app-text); font-weight: 600; font-variant-numeric: tabular-nums; }
.dtl-bucket-pct { margin-left: auto; font-variant-numeric: tabular-nums; }
.dtl-status-empty {
  display: flex; flex-direction: column; align-items: center; gap: 6px; padding: 18px 8px;
  font-size: 12px; color: var(--app-text-tertiary);
}

/* 底部：历史 | 操作记录 | diff（跨两列） */
.dtl-bottom {
  display: grid; grid-template-columns: minmax(0, 1.1fr) minmax(0, 1fr); gap: 14px; align-items: start;
}
.dtl-span { grid-column: 1 / -1; }
@media (max-width: 900px) {
  .dtl-bottom { grid-template-columns: minmax(0, 1fr); }
}

/* 版本时间线（Publish.vue 同款 .tl 模式：左轨 + 圆点） */
.dtl-tl {
  position: relative; padding-left: 18px;
  &::before {
    content: ''; position: absolute; top: 6px; bottom: 6px; left: 5px; width: 2px;
    background: var(--app-border-extra-light);
  }
}
.dtl-tl-item {
  position: relative; padding: 8px 0;
  &::before {
    content: ''; position: absolute; top: 14px; left: -17px; width: 8px; height: 8px;
    border-radius: var(--app-radius-full); background: var(--app-text-quaternary);
  }
  &.is-cur::before { background: var(--app-primary); }
  & + .dtl-tl-item { border-top: 1px solid var(--app-border-extra-light); }
}
.dtl-tl-head { display: flex; flex-wrap: wrap; align-items: center; gap: 8px; }
.dtl-tl-ver { font-size: 13px; font-weight: 700; color: var(--app-text); }
.dtl-badge-current {
  display: inline-flex; align-items: center; height: 18px; padding: 0 8px;
  font-size: 11px; font-weight: 600; color: var(--app-accent-text-on-tint);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 30%, transparent);
  border-radius: var(--app-radius-full); white-space: nowrap;
}
.dtl-type {
  padding: 1px 6px; font-size: 10.5px; color: var(--app-text-secondary);
  background: var(--app-bg-muted); border-radius: var(--app-radius-chip); white-space: nowrap;
}
.dtl-tl-meta {
  display: flex; flex-wrap: wrap; align-items: center; gap: 8px; margin-top: 4px;
  font-size: 11.5px; color: var(--app-text-secondary);
}
.dtl-tl-actor { font-weight: 600; }
.dtl-tl-desc { margin-top: 4px; font-size: 12px; line-height: 1.6; color: var(--app-text-secondary); }
.dtl-tl-actions { display: flex; gap: 6px; margin-top: 4px; }
.dtl-empty {
  display: flex; flex-direction: column; align-items: center; gap: 8px; padding: 28px 12px;
  font-size: 12.5px; color: var(--app-text-secondary);
}
.dtl-empty-line { padding: 8px 0; font-size: 12px; color: var(--app-text-tertiary); }

/* 操作记录行（audit 原文直出：action/actor 不做映射） */
.dtl-audit-row {
  display: flex; align-items: center; gap: 10px; padding: 7px 0; font-size: 12px;
  border-bottom: 1px dashed var(--app-border-extra-light);
  &:last-of-type { border-bottom: none; }
}
.dtl-audit-action { font-weight: 600; color: var(--app-text); word-break: break-all; }
.dtl-audit-actor { color: var(--app-text-secondary); }
.dtl-audit-time { margin-left: auto; flex: none; font-size: 11px; color: var(--app-text-tertiary); }

/* diff 表（Publish.vue 同款：field / from / to 三列，变更行淡底） */
.dtl-diff-table {
  overflow: hidden; font-size: 12px;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-md);
}
.dtl-diff-row {
  display: grid; grid-template-columns: minmax(110px, 1fr) minmax(0, 1fr) minmax(0, 1fr); gap: 8px;
  padding: 7px 10px; border-bottom: 1px solid var(--app-border-extra-light);
  &:last-child { border-bottom: none; }
  &.is-changed {
    background: color-mix(in srgb, var(--app-primary) 6%, transparent);
    box-shadow: inset 2px 0 0 var(--app-primary);
  }
}
.dtl-diff-field { font-weight: 600; color: var(--app-text); word-break: break-all; }
.dtl-diff-val { color: var(--app-text-secondary); word-break: break-all; }
</style>
