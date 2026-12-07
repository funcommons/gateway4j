<template>
  <div class="v2-chain" :class="{ 'is-editable': canWrite }" data-testid="chn-page">
    <FcSection>
      <!-- Page head: title + scope tabs (data-active follows the active scope; five lanes are never unmounted) -->
      <div class="chain-head">
        <div class="chain-head-main">
          <h1>{{ t('v2.page.chain') }}</h1>
          <p class="chain-sub">{{ t('v2.chain.subtitle') }}</p>
        </div>
        <div class="scope-tabs" data-testid="chn-scope-tabs" role="tablist" :aria-label="t('v2.page.chain')">
          <button
            type="button"
            class="scope-tab"
            data-testid="chn-scope-global"
            :data-active="scope === 'global' ? 'true' : 'false'"
            role="tab"
            :aria-selected="scope === 'global'"
            @click="scope = 'global'"
          >
            <span>{{ t('v2.chain.scopeGlobal') }}</span>
            <span class="scope-n">{{ globalCount }}</span>
          </button>
          <button
            type="button"
            class="scope-tab"
            data-testid="chn-scope-route"
            :data-active="scope === 'route' ? 'true' : 'false'"
            role="tab"
            :aria-selected="scope === 'route'"
            @click="enterRouteScope"
          >
            <span>{{ t('v2.chain.scopeRoute') }}</span>
            <!-- S12-C5: honest count — renders only after the lazy listRoutes pull succeeded
                 (routesLoaded never rolls back on scope switch; unknown count renders nothing) -->
            <span v-if="routesLoaded" class="scope-n" data-testid="chn-scope-route-count">{{ routeOptions.length }}</span>
          </button>
        </div>
      </div>

      <!-- S14-1: scope semantics hint under the scope switcher (global view only) — route-level
           plugins live in the route scope, so the global view shows global lanes only -->
      <p v-if="scope === 'global'" class="scope-route-hint" data-testid="chn-scope-route-hint" role="note">{{ t('v2.chain.scopeRouteHint') }}</p>

      <!-- No two-stage save: enable/disable + sort persist immediately and reach the gateway via config sync -->
      <p class="sync-hint" role="note">
        <FcIcon name="ri-information-line" :size="13" />
        <span>{{ t('v2.chain.syncHint') }}</span>
      </p>
      <!-- Route scope (S10b): picker (lazy first pull on scope entry) + unselected empty state + join semantics note -->
      <template v-if="scope === 'route'">
        <div class="route-picker" data-testid="chn-route-picker">
          <label class="rp-label" for="chn-route-search">{{ t('v2.chain.routePickerLabel') }}</label>
          <FcInput
            v-model="routeSearch"
            id="chn-route-search"
            data-testid="chn-route-search"
            size="small"
            :placeholder="t('v2.chain.routeSearchPlaceholder')"
          />
          <div class="rp-list">
            <!-- S17-U1 D-4: options = top-level + flattened children; child routes indent
                 one level and show the chain label "parent › child" -->
            <button
              v-for="r in filteredRoutes"
              :key="r.id"
              type="button"
              class="rp-opt"
              :class="{ 'is-child': r.depth > 0 }"
              :data-testid="`chn-route-opt-${r.id}`"
              :data-selected="selectedRouteId === r.id ? 'true' : 'false'"
              @click="selectRoute(r.id)"
            >
              <b class="rp-opt-name">{{ r.chainLabel ?? r.route_name }}</b>
              <span v-if="r.path" class="rp-opt-path">{{ r.path }}</span>
            </button>
          </div>
        </div>
        <!-- S13-U1: route-list failure inside route scope is explicit with retry
             (was silent routes=[] with only the "select a route" hint left) -->
        <LoadErrorBar v-if="routesLoadFailed" testid="chn-routes-error" message-key="v2.chain.routesLoadFailed" class="rp-error" @retry="loadRouteOptions" />
        <p v-if="!selectedRouteId && !routesLoadFailed" class="route-empty" data-testid="chn-route-empty" role="status">{{ t('v2.chain.routeSelectEmpty') }}</p>
        <p class="join-hint" data-testid="chn-join-hint" role="note">
          <FcIcon name="ri-git-branch-line" :size="13" />
          <span>{{ t('v2.chain.routeJoinHint') }}</span>
        </p>
      </template>

      <!-- Load failed: banner + retry; retry stays clickable while a request is in flight (loadEpoch drops stale responses) -->
      <div v-if="failed" class="hint-banner is-error chain-error" data-testid="chn-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ t('v2.chain.loadFailed') }}</span>
        <FcButton class="retry-btn" variant="secondary" size="sm" data-testid="chn-retry" @click="reload">
          <FcIcon name="ri-refresh-line" :size="13" />
          <span>{{ t('v2.chain.retry') }}</span>
        </FcButton>
      </div>

      <!-- enable/disable / sort / install failure bar (message passthrough) -->
      <div v-if="actionError" class="hint-banner is-error" data-testid="chn-action-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ actionError }}</span>
      </div>

      <FcSkeleton v-if="loading && !rowsLoaded" variant="text" :rows="6" />

      <!-- S23-U1: lanes follow the scope — global view renders the global lane + forward;
           route view renders all three with the global lane locked read-only (single chain:
           global rows → route bindings → forward) -->
      <div v-if="rowsLoaded" class="chain-scroll" data-testid="chn-scroll">
        <!-- S23-U1: single-chain onion hint above the lane diagram (request top-down, response
             bottom-up; a plugin that does not call downstream returns immediately) -->
        <p class="onion-hint" data-testid="chn-onion-hint" role="note">
          <FcIcon name="ri-arrow-up-down-line" :size="13" />
          <span>{{ t('v2.chain.onionHint') }}</span>
        </p>
        <!-- S13-U3: SCG filter strips at the true chain edges (engine fact: request-direction SCG
             route filters run before every plugin, response-direction after all of them). Pure
             display strips — no drag handlers, never a drop target. Route scope with a selected
             route lists its real filters split by direction (direction-local chip order); global
             scope / no selection keeps the generic note only. -->
        <div class="scg-lane" data-testid="chn-scg-req">
          <span class="scg-lane-title">{{ t('v2.chain.scgLaneReq') }}</span>
          <span v-if="!scgRoute" class="scg-lane-note">{{ t('v2.chain.scgLaneGeneric') }}</span>
          <span v-else-if="scgReqFilters.length === 0" class="scg-lane-note">{{ t('v2.chain.scgLaneNone') }}</span>
          <span v-else class="scg-lane-chips">
            <span
              v-for="(f, i) in scgReqFilters"
              :key="`req-${f.index}`"
              class="scg-lane-chip"
              :data-testid="`chn-scg-req-${i}`"
            >
              <b>{{ definitionName(f.definition) }}</b>
              <small v-if="definitionArgs(f.definition)">{{ definitionArgs(f.definition) }}</small>
            </span>
          </span>
        </div>
        <div class="chain-grid" :class="{ 'is-global': scope === 'global' }">
          <template v-for="lane in laneViews" :key="lane.key">
            <!-- Forward lane: static gateway core, not pluggable, no count / no cards / no market slot -->
            <section v-if="lane.key === 'forward'" class="lane lane-forward" data-testid="chn-lane-forward">
              <header class="lane-h"><b>{{ t(lane.labelKey) }}</b></header>
              <div class="lane-b lane-b-forward">
                <div class="forward-card" data-testid="chn-forward-card">
                  <span class="forward-ring" aria-hidden="true"><FcIcon name="ri-arrow-right-line" :size="22" /></span>
                  <b class="forward-name">{{ t('v2.chain.forwardCore') }}</b>
                  <p class="forward-note">{{ t('v2.chain.forwardNotPluggable') }}</p>
                </div>
              </div>
            </section>

            <!-- Pluggable lane: header count includes disabled cards; the global lane buckets disabled
                 cards to the tail, the binding lane keeps binding sort_order as-is (disabled never sink).
                 S14-1 + S23-U1: in route scope the global lane renders locked — the ROOT testid stays
                 chn-lane-{key} in both views (existing E2E must not break on a view switch); the root
                 gains data-locked="true" and the lane HEADER carries chn-lane-locked-{key} next to the
                 lock icon. Locked lanes are read-only: no grip / no switch / no unbind / not draggable /
                 no add slot. -->
            <section
              v-else
              class="lane"
              :class="{ 'is-locked': lane.locked }"
              :data-testid="`chn-lane-${lane.key}`"
              :data-locked="lane.locked ? 'true' : undefined"
            >
              <header class="lane-h" :data-testid="lane.locked ? `chn-lane-locked-${lane.key}` : undefined">
                <FcIcon v-if="lane.locked" name="ri-lock-line" :size="13" />
                <b>{{ t(lane.labelKey) }}</b>
                <span class="lane-count">{{ t('v2.chain.countPrefix') }}{{ lane.cards.length }}</span>
              </header>
              <p v-if="lane.locked" class="lane-locked-note" role="note">{{ t('v2.chain.laneLockedNote') }}</p>
              <div class="lane-b">
                <article
                  v-for="(card, i) in lane.cards"
                  :key="card.key"
                  class="pg"
                  :class="{ 'is-disabled': card.status === 'DISABLED' }"
                  :data-state="card.status === 'DISABLED' ? 'disabled' : 'enabled'"
                  :data-testid="`chn-card-${card.id}`"
                  :draggable="!lane.locked && canWrite ? 'true' : 'false'"
                  @dragstart="onDragStart(i, lane.key)"
                  @dragover.prevent
                  @drop="onDrop(i, lane.key)"
                  @dragend="onDragEnd"
                >
                  <div class="pg-top">
                    <span v-if="canWrite && !lane.locked" class="pg-grip" aria-hidden="true">{{ t('v2.chain.dragGrip') }}</span>
                    <b class="pg-name" :title="card.name">{{ card.name }}</b>
                    <FcTag color="gray" size="sm">{{ card.kind === 'global' ? t('v2.chain.badgeGlobal') : t('v2.chain.badgeRoute') }}</FcTag>
                    <!-- S23-U1: stage badge from the builtin catalog stages (PRE / POST / both);
                         catalog miss (JAR / Groovy custom plugin) renders nothing -->
                    <FcTag
                      v-if="stageBadge(card)"
                      color="gray"
                      size="sm"
                      :data-testid="`chn-stage-${card.id}`"
                    >{{ stageBadge(card) }}</FcTag>
                    <FcTag v-if="card.status === 'DISABLED'" color="warning" size="sm">{{ t('v2.chain.disabledLabel') }}</FcTag>
                    <FcTag
                      v-if="runtimeBadge(card) === 'wired'"
                      color="success"
                      size="sm"
                      :data-testid="`chn-runtime-${card.id}`"
                    >{{ t('v2.chain.runtimeWired') }}</FcTag>
                    <FcTag
                      v-else-if="runtimeBadge(card) === 'unwired'"
                      color="warning"
                      size="sm"
                      :data-testid="`chn-runtime-${card.id}`"
                    >{{ t('v2.chain.runtimeUnwired') }}</FcTag>
                    <!-- S14-1: the enable/disable switch belongs to GLOBAL cards only (it edits the underlying
                         row, which is global). Binding cards get Unbind (the binding table has no enabled
                         column — "off" for a route means unbind) plus, when the underlying row is DISABLED,
                         a one-way Enable: POST /v1/plugins ignores the request status, so freshly created
                         ROUTE rows land DISABLED and this page is the only place to turn them on. No
                         "disable" here — disabling the row would hit every route bound to it; unbind
                         instead. Locked lanes render neither. FcSwitch drops attrs (inheritAttrs:false):
                         testid + click live on this wrapper span -->
                    <span
                      v-if="canWrite && !lane.locked && card.kind === 'global'"
                      class="pg-switch"
                      :data-testid="`chn-switch-${card.id}`"
                      @click="toggleCard(card)"
                    >
                      <!-- S21-F3 axe (button-name critical): role=switch needs an accessible
                           name; FcSwitch sets inheritAttrs=false so use its explicit ariaLabel prop -->
                      <FcSwitch
                        :model-value="card.status !== 'DISABLED'"
                        size="small"
                        :aria-label="t('v2.chain.switchAria', { name: card.name })"
                      />
                    </span>
                    <FcButton
                      v-else-if="canWrite && !lane.locked && card.kind === 'binding' && card.status === 'DISABLED'"
                      variant="secondary"
                      size="sm"
                      class="pg-unbind"
                      :data-testid="`chn-enable-${card.id}`"
                      @click="enableBinding(card)"
                    >{{ t('common.enable') }}</FcButton>
                    <FcButton
                      v-if="canWrite && !lane.locked && card.kind === 'binding'"
                      variant="secondary"
                      size="sm"
                      class="pg-unbind"
                      :data-testid="`chn-unbind-${card.id}`"
                      @click="unbindBinding(card)"
                    >{{ t('v2.chain.unbind') }}</FcButton>
                  </div>
                  <p v-if="statsText(card)" class="pg-stats" :data-testid="`chn-stats-${card.id}`">{{ statsText(card) }}</p>
                </article>
                <!-- S14-1: add slot is clickable (opens the lane picker); locked lanes have none -->
                <button
                  v-if="!lane.locked"
                  type="button"
                  class="lane-add"
                  :data-testid="`chn-add-${lane.key}`"
                  @click="openAddPicker(lane.key)"
                >
                  <FcIcon name="ri-add-line" :size="13" />
                  <span>{{ t('v2.chain.addFromMarket') }}</span>
                </button>
              </div>
            </section>
          </template>
        </div>
        <!-- S13-U3: response-direction strip after the last lane; same contract as above -->
        <div class="scg-lane scg-lane-res" data-testid="chn-scg-res">
          <span class="scg-lane-title">{{ t('v2.chain.scgLaneRes') }}</span>
          <span v-if="!scgRoute" class="scg-lane-note">{{ t('v2.chain.scgLaneGeneric') }}</span>
          <span v-else-if="scgResFilters.length === 0" class="scg-lane-note">{{ t('v2.chain.scgLaneNone') }}</span>
          <span v-else class="scg-lane-chips">
            <span
              v-for="(definition, i) in scgResFilters"
              :key="`res-${i}`"
              class="scg-lane-chip"
              :data-testid="`chn-scg-res-${i}`"
            >
              <b>{{ definitionName(definition) }}</b>
              <small v-if="definitionArgs(definition)">{{ definitionArgs(definition) }}</small>
            </span>
          </span>
        </div>
      </div>
    </FcSection>

    <!-- Market: builtin types grouped by category (server category first, id-map fallback) + custom gw_plugin rows -->
    <section class="market" data-testid="chn-market">
      <header class="market-h">
        <b>{{ t('v2.chain.marketTitle') }}</b>
        <!-- P4a-1 deep-link reversal (T ruling): both shortcuts open the v2 editor in create mode
             with the plugin type preselected via query — read-only navigation, always rendered -->
        <span class="market-actions">
          <FcButton variant="secondary" size="sm" data-testid="chn-market-upload-jar" @click="newPluginEntry('JAR')">
            <FcIcon name="ri-upload-2-line" :size="13" />
            <span>{{ t('v2.chain.marketUploadJar') }}</span>
          </FcButton>
          <FcButton variant="secondary" size="sm" data-testid="chn-market-new-groovy" @click="newPluginEntry('GROOVY')">
            <FcIcon name="ri-code-s-slash-line" :size="13" />
            <span>{{ t('v2.chain.marketNewGroovy') }}</span>
          </FcButton>
        </span>
      </header>
      <div v-if="marketGroups.length || customRows.length" class="market-grid">
        <div v-for="g in marketGroups" :key="g.key" class="market-cat" :data-testid="`chn-market-cat-${g.key}`">
          <h4 class="market-cat-h">{{ t(CAT_LABEL_KEYS[g.key]) }}</h4>
          <div v-for="item in g.items" :key="item.plugin_id" class="mkt-card" :data-testid="`chn-mkt-${item.plugin_id}`">
            <div class="mkt-top">
              <b class="mkt-name" :title="item.plugin_name">{{ item.plugin_name }}</b>
              <FcTag color="gray" size="sm">{{ t('v2.chain.marketBuiltin') }}</FcTag>
            </div>
            <p v-if="item.description" class="mkt-desc">{{ item.description }}</p>
            <!-- S14-1: the market is a catalog — the install button is gone (installing a global row
                 happens via the global lane picker); installed builtins show an Installed tag and keep
                 their Configure entry (P4a-1) -->
            <div v-if="canWrite" class="mkt-act">
              <FcTag
                v-if="isInstalled(item.plugin_id)"
                color="success"
                size="sm"
                class="mkt-installed"
                :data-testid="`chn-mkt-installed-${item.plugin_id}`"
              >{{ t('v2.chain.installedTag') }}</FcTag>
              <FcButton
                v-if="isInstalled(item.plugin_id)"
                variant="secondary"
                size="sm"
                :data-testid="`chn-mkt-config-${item.plugin_id}`"
                @click="openBuiltinConfig(item)"
              >{{ t('v2.chain.marketConfig') }}</FcButton>
            </div>
          </div>
        </div>
        <div v-if="customRows.length" class="market-cat" data-testid="chn-market-custom">
          <h4 class="market-cat-h">{{ t('v2.chain.marketCustom') }}</h4>
          <div v-for="p in customRows" :key="p.id" class="mkt-card" :data-testid="`chn-mkt-${p.plugin_id}`">
            <div class="mkt-top">
              <b class="mkt-name" :title="p.plugin_name">{{ p.plugin_name }}</b>
              <FcTag color="brand" size="sm">{{ p.plugin_type }}</FcTag>
            </div>
            <p v-if="p.remark" class="mkt-desc">{{ p.remark }}</p>
            <!-- Manage = read-only navigation to the v2 editor (kept regardless of canEdit);
                 Delete (P4a-1) is a write action, gated by canWrite -->
            <div class="mkt-act">
              <FcButton
                variant="secondary"
                size="sm"
                :data-testid="`chn-mkt-manage-${p.plugin_id}`"
                @click="managePlugin(p)"
              >{{ t('v2.chain.marketManage') }}</FcButton>
              <FcButton
                v-if="canWrite"
                variant="danger"
                size="sm"
                :data-testid="`chn-mkt-delete-${p.plugin_id}`"
                @click="removeCustom(p)"
              >{{ t('v2.chain.marketDelete') }}</FcButton>
            </div>
          </div>
        </div>
      </div>
      <p v-else class="market-empty">{{ t('v2.routes.placeholder') }}</p>
    </section>

    <!-- P4a-1: installed-builtin config dialog. Content root is bound to the selected row, so a
         successful save (or cancel) unmounts both the dialog body and PluginDynamicForm -->
    <FcDialog v-model:open="cfgOpen" :title="t('v2.chain.configTitle')" width="640px">
      <div v-if="cfgOpen && cfgRow" class="cfg-body" data-testid="chn-cfg-dialog">
        <PluginDynamicForm :plugin-id="cfgRow.plugin_id" v-model="cfgModel" />
        <p v-if="cfgError" class="hint-banner is-error cfg-error" data-testid="chn-cfg-error" role="alert">{{ cfgError }}</p>
      </div>
      <template #footer>
        <FcButton variant="secondary" data-testid="chn-cfg-cancel" @click="closeCfg">{{ t('common.cancel') }}</FcButton>
        <FcButton variant="primary" :loading="cfgSaving" data-testid="chn-cfg-save" @click="saveCfg">{{ t('common.save') }}</FcButton>
      </template>
    </FcDialog>

    <!-- S14-1 + S23-U1: lane add picker. Catalog = ALL builtin types (single chain: no phase
         filter any more). Per-item four states follow the single-row model (gw_plugin
         plugin_id is unique per table, scope fixed at creation → a plugin is either global or
         route-level, never both):
         - route lane / no row        → Add (creates a ROUTE row, then binds it)
         - route lane / GLOBAL row    → greyed chn-pick-global-{id} (already applies to all routes)
         - route lane / ROUTE bound   → greyed chn-pick-added-{id}
         - route lane / ROUTE unbound → Add (binds the existing row id)
         - global lane / no row       → Add (= installBuiltin, GLOBAL row)
         - global lane / GLOBAL row   → greyed chn-pick-added-{id} (installed)
         - global lane / ROUTE row    → greyed chn-pick-route-{id}
         A GLOBAL row id is never passed to bindPlugin. -->
    <FcDialog v-model:open="pickerOpen" :title="t('v2.chain.addPickerTitle', { lane: pickerLaneLabel })" width="520px">
      <div v-if="pickerOpen" class="picker-body" data-testid="chn-add-picker">
        <!-- S14-1/V-fix: scope semantics + the fresh-row-is-disabled fact (POST /v1/plugins ignores
             the request status, new rows land DISABLED — enable them from the route card) -->
        <p class="picker-scope-note" role="note">{{ t('v2.chain.pickScopeNote') }}</p>
        <p v-if="pickerItems.length === 0" class="picker-empty" role="status">{{ t('v2.chain.pickerEmpty') }}</p>
        <div v-else class="picker-list">
          <div
            v-for="item in pickerItems"
            :key="item.plugin_id"
            class="picker-row"
            :class="{ 'is-muted': pickerState(item) !== 'none' }"
          >
            <div class="picker-main">
              <b class="picker-name" :title="item.plugin_name">{{ item.plugin_name }}</b>
              <span v-if="pickerState(item) === 'global'" class="pick-flag" :data-testid="`chn-pick-global-${item.plugin_id}`">
                <FcIcon name="ri-global-line" :size="12" />
                <span>{{ t('v2.chain.pickGlobalTag') }}</span>
              </span>
              <span v-else-if="pickerState(item) === 'route'" class="pick-flag" :data-testid="`chn-pick-route-${item.plugin_id}`">
                <FcIcon name="ri-git-branch-line" :size="12" />
                <span>{{ t('v2.chain.pickRouteTag') }}</span>
              </span>
              <span v-else-if="pickerState(item) === 'added'" class="pick-flag" :data-testid="`chn-pick-added-${item.plugin_id}`">
                <FcIcon name="ri-check-line" :size="12" />
                <span>{{ isGlobalLane(pickerLane) ? t('v2.chain.installedTag') : t('v2.chain.pickAdded') }}</span>
              </span>
            </div>
            <p v-if="item.description" class="picker-desc">{{ item.description }}</p>
            <p v-if="pickerNote(item)" class="picker-note">{{ pickerNote(item) }}</p>
            <div class="picker-act">
              <FcButton
                v-if="pickerState(item) === 'none'"
                variant="secondary"
                size="sm"
                :disabled="pickerBusy"
                :data-testid="`chn-pick-${item.plugin_id}`"
                @click="pickBuiltin(item)"
              >{{ t('v2.chain.pickAdd') }}</FcButton>
            </div>
          </div>
        </div>
      </div>
      <template #footer>
        <FcButton variant="secondary" data-testid="chn-picker-cancel" @click="closePicker">{{ t('common.cancel') }}</FcButton>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import { FcButton, FcDialog, FcIcon, FcInput, FcSection, FcSkeleton, FcSwitch, FcTag } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'
import {
  listPlugins, listBuiltinTypes, enablePlugin, disablePlugin, sortGlobalPlugins, createPlugin, getRuntimeStatus,
  updatePlugin, deletePlugin, validateConfig, type PluginItem, type BuiltinTypeMeta
} from '@/api/plugins'
import { listRoutes, listBindings, bindPlugin, unbindPlugin, sortRoutePlugins, type RouteNode } from '@/api/routes'
import { withTransientRetry } from '@/api/http'
import { definitionName, definitionArgs, partitionFiltersByDirection } from '@/views-v2/routes/scgModel'
import { getBuiltinCategory, BUILTIN_CATEGORIES, type BuiltinCategoryKey } from '@/views-v2/plugins/builtinCategories'

/**
 * S10a-C：v2 插件链（scope 泳道 + 启停 + 排序 + 市场区 + runtime 徽标）。
 *
 * S23-U1（契约 §16.6 插件链单链化批）：行模型去相位，一条链 = 全局行（sort_order 升序）→
 * 路由绑定行（绑定 sort_order 升序）→ 转发；排在前面的插件先处理请求、后处理响应（洋葱）。
 * - 泳道三条：chn-lane-global（全局插件，外→内）→ chn-lane-route（路由插件，仅路由视图）→
 *   chn-lane-forward（静态转发卡）；全局泳道 DISABLED 置灰排尾（状态分桶），路由泳道绑定
 *   sort_order 即权威序、停用【不】沉尾。
 * - 卡片阶段徽章 chn-stage-{id}（id = 全局行 id / binding_id，与卡片 testid 同源）= 目录
 *   builtin-types 的 stages 派生（["PRE"]前置 / ["POST"]后置 / 双向前后）；目录缺失
 *   （JAR/Groovy 自定义插件）不渲染（缺口不造数）。
 * - 全局泳道取数 = listPlugins({ scope:'GLOBAL' })（全状态含 DISABLED；不用 listGlobalPlugins）。
 * - 缺口不造数：p95/泳道耗时/合计开销/QPS/命中率/实例数一律不渲染；stats 仅引擎上报的
 *   executed/skipped/error 计数，Long→String 契约下按字符串原样直出（不做千分位）。
 * - 无「保存编排」两段式：enable/disable + sortGlobalPlugins 即时落库并经配置同步生效。
 * - 启停 = FcSwitch（disable 需 confirm({ variant:'danger' })，enable 直接）；排序 = 手写
 *   HTML5 DnD（同 lane reorder → sortGlobalPlugins(ids) 全量提交，失败 reload 回滚）；
 *   竞态防护 = loadEpoch（丢弃过期响应，retry 在请求挂起期间保持可点）。
 * - 市场区 = listBuiltinTypes()（按 builtinCategories 分组，server category 优先、
 *   getBuiltinCategory 兜底）∪ listPlugins 的 JAR/GROOVY/GROUP 行；已装判定 = gw_plugin
 *   行 plugin_id 比对；S14-1 起市场是目录——安装钮拆除，已装内置显示「已安装」tag
 *   （chn-mkt-installed-*）+「配置」保留；全局安装入口移至全局泳道选择器（installBuiltin）；
 *   管理 = 跳 v2 编辑器 /v2/plugins/editor/{行主键}（P4a-1 深链反转，
 *   只读导航，不受 canEdit 限制）；已装内置卡「配置」= FcDialog + PluginDynamicForm +
 *   validateConfig 先行 + updatePlugin(行主键)（P4a-1）；自定义卡「删除」= confirm(danger)
 *   + deletePlugin(行主键) + reload（P4a-1）。
 * - runtime 徽标 = getRuntimeStatus()（items 按 plugin_id 接线；available=false 或接口异常
 *   静默降级无徽标不崩）；仅 BUILTIN 卡渲染（JAR/GROOVY/GROUP 与数据面接线无关）。
 *
 * S10b-C：路由级 scope（路由选择器 / 绑定泳道 / 绑定排序 / join 提示）。
 * - 惰性取数：进入路由级 scope 才拉 listRoutes()；选中路由才发 listBindings(routeId) +
 *   不带 scope 的 listPlugins()（第二取数，join 解析绑定卡底层 gw_plugin 行启停状态与
 *   目录徽章的 plugin_id）。
 * - 绑定泳道卡序 = binding sort_order 升序、停用卡【不】沉尾（listBindings orderByAsc 即权威序，
 *   状态分桶会与 sortRoutePlugins 全量提交打架）——与全局泳道状态分桶规则刻意相反。
 * - S14-1：绑定卡启停拆除（gw_route_plugin_binding 无 enabled 列，开关实际关的是底层全局行）
 *   → 路由卡改「解绑」= confirm(danger) → DELETE /v1/routes/{id}/plugins/{bindingId} → 重拉绑定；
 *   路由级视图下全局泳道灰显只读（chn-lane-locked-global，无把手/开关/拖拽/添加，带锁标说明）；
 *   全局视图只渲染 全局插件/转发 两列（路由泳道按路由装配，归路由级视图）。
 * - S14-1 + S23-U1 泳道选择器（chn-add-* 可点 → chn-add-picker）：目录全量（单链不再按相位
 *   过滤）；单行模型（gw_plugin.plugin_id 全表唯一 uk_plugin_id + validatePluginIdUnique，
 *   scope 创建时定）→ 每项四态：无行=添加（路由泳道：createPlugin(scope ROUTE) 取行 id 再
 *   bindPlugin；全局泳道：installBuiltin）；GLOBAL 行=置灰「全局生效」；ROUTE 行已绑=置灰
 *   「已添加」；ROUTE 行未绑=添加（直接用该行 id bind）。任何路径绝不以 GLOBAL 行 id 调
 *   bindPlugin（引擎按 scope 分桶，绑 GLOBAL 行会在全局与路由各跑一遍）。注意：POST
 *   /v1/plugins 忽略请求 status、新行一律落 DISABLED（且内置行不可删除）→ 新添加的路由卡
 *   显示「已停用」+「启用」钮（enablePlugin 行主键，单侧无「停用」——停用波及绑定同一行的
 *   其它路由）。新建请求体不再带相位字段（S23 行模型）。
 * - 绑定排序 = sortRoutePlugins(routeId, bindingIds) 全量提交（单链无相位参）；join 语义
 *   （路由级链接在全局链之后、响应反向返回）由 chn-join-hint + routeJoinHint 文案钉住。
 * - scope 往返泳道不卸载；routeScopeWip 占位退场（key 留在 locale 供既有用例）。
 */

type ChainLaneKey = 'global' | 'route'
type LaneDefKey = ChainLaneKey | 'forward'

/**
 * 泳道卡视图模型（global / binding 两类卡共用一套渲染）：
 * - global：testid key = gw_plugin 行 id，targetId = 同一行 id（启停参数）。
 * - binding：testid key = binding_id，targetId = binding.plugin_id（底层 gw_plugin 行主键，
 *   启停参数）—— 两者刻意错位，传错即红。
 */
type LaneCard = {
  key: string
  /** testid key：global = 插件行 id；binding = binding_id */
  id: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  kind: 'global' | 'binding'
  /** 启停 API 参数：底层 gw_plugin 行主键 */
  targetId: string
  /** 阶段徽章查目录用的 plugin_id（global = 行 plugin_id；binding = 底层行 plugin_id） */
  stagePluginId: string | null
  /** global 卡回引用（runtime 徽标 / stats）；binding 行不带接线数据 → 无（缺口不造数） */
  plugin: PluginItem | null
}

/** listBindings 实际返回行（S23 契约：{binding_id, route_id, plugin_id, plugin_name, sort_order, binding_config}） */
type BindingRow = {
  binding_id: string
  route_id?: string
  plugin_id: string
  plugin_name?: string
  sort_order?: number | string
  binding_config?: string
}

const { t } = useI18n()
const router = useRouter()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()

/** 泳道定义（S23-U1 单链：DOM 顺序 = 执行外→内序：全局插件 → 路由插件 → 转发） */
const LANE_DEFS: Array<{ key: LaneDefKey; labelKey: string }> = [
  { key: 'global', labelKey: 'v2.chain.laneGlobal' },
  { key: 'route', labelKey: 'v2.chain.laneRoute' },
  { key: 'forward', labelKey: 'v2.chain.laneForward' }
]

/** 市场内置分组头 → v2.chain.cat* key（不引用 plugin.category* 旧树，契约 ⑨） */
const CAT_LABEL_KEYS: Record<BuiltinCategoryKey, string> = {
  security: 'v2.chain.catSecurity',
  'rate-limit': 'v2.chain.catRateLimit',
  'traffic-rewrite': 'v2.chain.catTrafficRewrite',
  observability: 'v2.chain.catObservability',
  'traffic-control': 'v2.chain.catTrafficControl',
  response: 'v2.chain.catResponse',
  other: 'v2.chain.catOther'
}

const canWrite = computed(() => canEdit('plugin'))

// ── 数据态 ────────────────────────────────────────────────────────────────
const loading = ref(false)
const failed = ref(false)
const rowsLoaded = ref(false)
const actionError = ref('')

const rows = ref<PluginItem[]>([])
const lanes = ref<Record<ChainLaneKey, LaneCard[]>>({ global: [], route: [] })
const builtinTypes = ref<BuiltinTypeMeta[]>([])

// ── S10b 路由级 scope 状态（惰性取数：进 scope 才拉路由清单，选中路由才拉绑定 + join 行）──
const scope = ref<'global' | 'route'>('global')
const routesLoaded = ref(false)
const routes = ref<RouteNode[]>([])
const routeSearch = ref('')
const selectedRouteId = ref('')
const bindings = ref<BindingRow[]>([])
/** 绑定卡启停状态 join 源：listPlugins 不带 scope 的全量行（plugin 行主键 → status） */
const routeRows = ref<PluginItem[]>([])
/** 全量行是否已拉过（S14-1：全局泳道选择器判态需要 ROUTE 行数据，未拉过则打开时补拉） */
const routeRowsLoaded = ref(false)

let loadEpoch = 0
let dragFrom = -1
let dragLane: ChainLaneKey | '' = ''

onMounted(() => {
  void reload()
  void loadRuntimeStatus()
  void loadBuiltinTypes()
})

/** 取数：分页形状 records/total；失败 → 错误条 + 泳道不渲染；loadEpoch 防陈旧覆盖 */
async function reload() {
  const my = ++loadEpoch
  loading.value = true
  try {
    const page = await listPlugins({ page: 1, pageSize: 200, scope: 'GLOBAL' })
    if (my !== loadEpoch) return
    applyRows((page?.records ?? []).filter((p) => p.scope === 'GLOBAL'))
    failed.value = false
    rowsLoaded.value = true
  } catch {
    if (my !== loadEpoch) return
    failed.value = true
    rows.value = []
    lanes.value = { global: [], route: [] }
  } finally {
    if (my === loadEpoch) loading.value = false
  }
}

function applyRows(list: PluginItem[]) {
  rows.value = list
  rebuildLanes()
}

/**
 * 泳道重建（全局 + 绑定两路数据汇齐后统一派生，S23-U1 单链）：
 * - global：全部 GLOBAL 行，ENABLED 按 sort_order 升序在前，DISABLED 置灰排尾；
 * - route：全部绑定行，binding sort_order 升序即权威序，停用卡【不】沉尾
 *   （绑定 sort_order 是每路由泳道的持久化序，状态分桶会与 sortRoutePlugins 全量提交打架）。
 */
function rebuildLanes() {
  const rowById = new Map(routeRows.value.map((r) => [r.id, r]))
  const rowStatus = new Map(routeRows.value.map((r) => [r.id, r.status]))
  const toGlobalCard = (p: PluginItem): LaneCard => ({
    key: `g-${p.id}`,
    id: p.id,
    name: p.plugin_name,
    status: p.status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
    kind: 'global',
    targetId: p.id,
    stagePluginId: p.plugin_id,
    plugin: p
  })
  const bindingRank = (b: BindingRow) => (Number.isFinite(Number(b.sort_order)) ? Number(b.sort_order) : 0)
  const routeCards: LaneCard[] = [...bindings.value]
    .sort((a, b) => bindingRank(a) - bindingRank(b))
    .map((b) => ({
      key: `b-${b.binding_id}`,
      id: b.binding_id,
      // S23-U4：悬空绑定（底层插件行被物理删除）→ plugin_name 是空串（非 null），
      // `??` 兜不住 → 空白卡；空名一律回退「已删除插件 (#<行主键>)」占位
      name: bindingCardName(b),
      status: rowStatus.get(b.plugin_id) === 'DISABLED' ? 'DISABLED' : 'ENABLED',
      kind: 'binding' as const,
      targetId: b.plugin_id,
      stagePluginId: rowById.get(b.plugin_id)?.plugin_id ?? null,
      plugin: null
    }))
  lanes.value = {
    global: orderLane(rows.value).map(toGlobalCard),
    route: routeCards
  }
}

/**
 * S23-U4：绑定卡名兜底。listBindings 行的 plugin_name 来自插件行 join——底层插件行被物理
 * 删除（悬空绑定）时后端给空串（非 null，`??` 兜不住）→ 卡名空白；空名（含 null/undefined/
 * 纯空白）一律回退「已删除插件 (#<行主键>)」占位，绝不渲染空白卡。
 */
function bindingCardName(b: BindingRow): string {
  const name = (b.plugin_name ?? '').trim()
  return name === '' ? t('v2.chain.deletedPlugin', { id: b.plugin_id }) : name
}

// ── S10b：路由选择器（惰性首拉 + 客户端子串过滤）─────────────────────────
/** S17-U1 D-4：选择器选项 = 树全展平（父在前、子紧随父后）。子路由带链名「父 › 子」与
 *  层深（缩进用）——子路由（含唯一有路由级绑定的那些）从此可在路由级链视图操作。
 *  routes 仍存顶层清单：chn-scope-route-count 计数语义不变（顶层路由数）。 */
interface ChainRouteOption extends RouteNode {
  /** 子路由的链名（「父 › 子」，多层逐级拼接）；顶层 undefined */
  chainLabel?: string
  /** 树深（顶层 0，子 1…缩进用） */
  depth: number
}

const routeOptions = computed<ChainRouteOption[]>(() => {
  const out: ChainRouteOption[] = []
  const walk = (nodes: RouteNode[], ancestors: string[], depth: number) => {
    for (const n of nodes) {
      const label = n.route_name ?? ''
      out.push({ ...n, depth, chainLabel: ancestors.length ? [...ancestors, label].join(' › ') : undefined })
      walk(n.children ?? [], [...ancestors, label], depth + 1)
    }
  }
  walk(routes.value, [], 0)
  return out
})

/** 客户端子串过滤：子串同时匹配 路由名 / path / 链名（链名含父名 → 搜父名连带出全部子路由） */
const filteredRoutes = computed(() => {
  const q = routeSearch.value.trim().toLowerCase()
  if (!q) return routeOptions.value
  return routeOptions.value.filter(
    (r) =>
      r.route_name?.toLowerCase().includes(q) ||
      r.path?.toLowerCase().includes(q) ||
      r.chainLabel?.toLowerCase().includes(q)
  )
})

/** S13-U1：路由级作用域的路由清单加载失败旗标（chn-routes-error + 重试） */
const routesLoadFailed = ref(false)

/** 进入路由级 scope：路由清单只在首次进入时拉取（全局 scope 不发请求；失败 routesLoaded
 * 仍 false —— chn-scope-route-count 数量未知不造数契约不变，S13-U1 起另出 chn-routes-error） */
async function enterRouteScope() {
  if (scope.value === 'route') return
  scope.value = 'route'
  if (routesLoaded.value) return
  await loadRouteOptions()
}

/** 路由清单拉取（enterRouteScope 首拉 + chn-routes-retry 重试共用一份）。
 *  S14-U3：套 withTransientRetry —— 瞬时故障（HTTP 5xx / 信封 10001 两形态 / 网络错误）
 *  退避重试至多 2 次，耗尽才落 chn-routes-error（可点重试）；非瞬时失败首次即错误条。 */
async function loadRouteOptions() {
  routesLoadFailed.value = false
  try {
    routes.value = (await withTransientRetry(() => listRoutes())) ?? []
    routesLoaded.value = true
  } catch {
    routes.value = []
    routesLoadFailed.value = true
  }
}

/** 选中路由：拉绑定泳道 + join 全量插件行（解析绑定卡底层行启停状态） */
async function selectRoute(id: string) {
  selectedRouteId.value = id
  actionError.value = ''
  await refreshRouteData()
}

async function reloadBindings() {
  if (!selectedRouteId.value) return
  try {
    bindings.value = ((await listBindings(selectedRouteId.value)) ?? []) as BindingRow[]
    rebuildLanes()
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

async function loadRouteRows() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    routeRows.value = page?.records ?? []
    routeRowsLoaded.value = true
    rebuildLanes()
  } catch {
    // 状态未知：保留上次 join 结果，不造数（routeRowsLoaded 不置位，下次打开选择器重试）
  }
}

async function refreshRouteData() {
  await Promise.all([reloadBindings(), loadRouteRows()])
}

/** 泳道序：ENABLED 按 sort_order 升序在前，DISABLED 置灰排尾（两桶各自按 sort_order 升序） */
function orderLane(list: PluginItem[]): PluginItem[] {
  const rank = (p: PluginItem) => (Number.isFinite(Number(p.sort_order)) ? Number(p.sort_order) : 0)
  const enabled = list.filter((p) => p.status !== 'DISABLED').sort((a, b) => rank(a) - rank(b))
  const disabled = list.filter((p) => p.status === 'DISABLED').sort((a, b) => rank(a) - rank(b))
  return [...enabled, ...disabled]
}

// ── S14-1 + S23-U1：泳道锁定语义（路由级视图下全局泳道只读——作用域 = 你在改谁）──
const isLaneLocked = (laneKey: ChainLaneKey) => scope.value === 'route' && laneKey === 'global'
const isGlobalLane = (laneKey: ChainLaneKey) => laneKey === 'global'

// ── 模板泳道视图（forward 为标记位，v-else 分支的 key 已收窄为 ChainLaneKey）──
const laneViews = computed(() =>
  LANE_DEFS
    // S23-U1: 全局视图只渲染 全局插件/转发 —— 路由泳道按路由装配，归路由级视图
    .filter((d) => scope.value === 'route' || d.key === 'forward' || d.key === 'global')
    .map((d) => {
      const locked = d.key !== 'forward' && isLaneLocked(d.key)
      if (d.key === 'forward') return { key: d.key, labelKey: d.labelKey, locked, cards: [] as LaneCard[] }
      return { key: d.key, labelKey: d.labelKey, locked, cards: lanes.value[d.key] }
    })
)

const globalCount = computed(() => lanes.value.global.length)

// ── S23-U1：卡片阶段徽章（目录 stages 派生；目录缺失 = 自定义插件 → 不渲染）──
/**
 * stages → 徽章文案：["PRE"] 前置 / ["POST"] 后置 / ["PRE","POST"] 前后（双向）。
 * 绑定卡按底层行 plugin_id 查目录（stagePluginId 在泳道重建时 join）；查不到返回 null。
 */
function stageBadge(card: LaneCard): string | null {
  if (!card.stagePluginId) return null
  const item = builtinTypes.value.find((b) => b.plugin_id === card.stagePluginId)
  const stages = item?.stages
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  // 缺口不造数：非 PRE/POST 形态（如运行态目录异常下发 ["AROUND"]）不渲染，而非误标「后置」
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}

// ── S13-U3：泳道标出 SCG 过滤器真实位置（侦察事实 1 的引擎事实：请求方向 SCG 路由过滤器
//    先于一切插件执行，响应方向晚于一切插件 —— 旧泳道图漏了这一层）────────────────
/** 当前选中路由（仅路由级 scope；全局 scope / 未选路由 → null = 细条只出通用说明）。
 *  S17-U1 D-4：在展平选项里找——选中子路由时其 SCG 过滤器同样落位。 */
const scgRoute = computed(() =>
  scope.value === 'route' ? routeOptions.value.find((r) => r.id === selectedRouteId.value) ?? null : null
)
/** 选中路由的真实 SCG 过滤器按方向拆分（filters 旧后端不下发 → undefined 按空处理，不崩） */
const scgReqFilters = computed(() => partitionFiltersByDirection(scgRoute.value?.filters ?? []).request)
const scgResFilters = computed(() => partitionFiltersByDirection(scgRoute.value?.filters ?? []).response)

// ── 数据面接线状态（engine reload 后写入 Redis；available=false / 接口异常 → 静默降级）──
type RuntimeEntry = { registered: boolean; stats?: Record<string, unknown> }
const runtimeMap = ref<Record<string, RuntimeEntry>>({})
const runtimeAvailable = ref(false)

async function loadRuntimeStatus() {
  runtimeAvailable.value = false
  runtimeMap.value = {}
  try {
    const res = await getRuntimeStatus()
    if (!res || res.available !== true) return
    const map: Record<string, RuntimeEntry> = {}
    for (const it of res.items ?? []) {
      if (it && it.plugin_id) {
        map[it.plugin_id] = { registered: !!it.registered, stats: it.stats as Record<string, unknown> | undefined }
      }
    }
    runtimeMap.value = map
    runtimeAvailable.value = true
  } catch {
    // 接口异常按状态未知处理：无徽标无计数，不打扰用户
  }
}

/** 数据面徽标：仅 global BUILTIN 卡与接线有关（绑定行不带接线数据）；未知 → 未接线（Builtin.vue 先例） */
function runtimeBadge(card: LaneCard): 'wired' | 'unwired' | 'none' {
  if (card.kind !== 'global' || !card.plugin) return 'none'
  if (card.plugin.plugin_type !== 'BUILTIN') return 'none'
  if (!runtimeAvailable.value) return 'none'
  return runtimeMap.value[card.plugin.plugin_id]?.registered ? 'wired' : 'unwired'
}

/** 执行计数：Long→String 契约下按字符串原样直出（不千分位）；引擎未上报 → 不渲染 */
function statsText(card: LaneCard): string | null {
  if (card.kind !== 'global' || !card.plugin) return null
  if (!runtimeAvailable.value) return null
  const s = runtimeMap.value[card.plugin.plugin_id]?.stats
  if (!s || typeof s !== 'object') return null
  const { executed, skipped, error } = s
  if (executed == null && skipped == null && error == null) return null
  return t('v2.chain.statsLabel', { executed: countText(executed), skipped: countText(skipped), error: countText(error) })
}

function countText(v: unknown): string {
  return v == null ? '—' : String(v)
}

// ── 市场区：内置按 category 分组 + 自定义行 ────────────────────────────────
/** 内置类型清单；失败降级为空（市场只剩自定义行，不拖垮泳道） */
async function loadBuiltinTypes() {
  try {
    builtinTypes.value = (await listBuiltinTypes()) ?? []
  } catch {
    builtinTypes.value = []
  }
}

const CATEGORY_KEYS = new Set<string>(BUILTIN_CATEGORIES.map((c) => c.key))

const marketGroups = computed(() => {
  const grouped = new Map<BuiltinCategoryKey, BuiltinTypeMeta[]>()
  for (const item of builtinTypes.value) {
    const serverCat = item.category
    const cat: BuiltinCategoryKey = serverCat && CATEGORY_KEYS.has(serverCat)
      ? serverCat as BuiltinCategoryKey
      : getBuiltinCategory(item.plugin_id)
    const bucket = grouped.get(cat) ?? []
    bucket.push(item)
    grouped.set(cat, bucket)
  }
  return BUILTIN_CATEGORIES.filter((c) => grouped.has(c.key)).map((c) => ({ key: c.key, items: grouped.get(c.key)! }))
})

/** 自定义行 = gw_plugin 的 JAR/GROOVY/GROUP（BUILTIN 之外），与泳道共用一次取数 */
const customRows = computed(() => rows.value.filter((p) => p.plugin_type && p.plugin_type !== 'BUILTIN'))

const installedIds = computed(() => new Set(rows.value.map((p) => p.plugin_id)))
const isInstalled = (pluginId: string) => installedIds.value.has(pluginId)

// ── 写操作：启停（仅全局卡）/ 解绑（仅绑定卡）/ 安装 / 排序 ──────────────────
/**
 * 启停（S14-1 起仅全局卡：开关改的是底层 gw_plugin 行、全局生效；绑定卡已改「解绑」）：
 * disable 需 confirm(danger)，enable 直接；失败 → action-error。参数 = card.targetId
 * （底层 gw_plugin 行主键）。成功后重拉全局泳道。
 */
async function toggleCard(card: LaneCard) {
  if (!canEdit('plugin')) return
  const isDisabled = card.status === 'DISABLED'
  if (!isDisabled) {
    const ok = await confirm({ title: t('common.confirmDisablePlugin'), variant: 'danger' })
    if (!ok) return
  }
  actionError.value = ''
  try {
    if (isDisabled) await enablePlugin(card.targetId)
    else await disablePlugin(card.targetId)
    await reload()
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

/**
 * S14-1：路由卡「解绑」= confirm(danger) → DELETE /v1/routes/{id}/plugins/{bindingId}
 * （card.id = binding_id）→ 重拉绑定。绑定表无 enabled 列，路由级「关」的语义就是解绑；
 * 拒绝/失败不落库（失败走 chn-action-error）。
 */
async function unbindBinding(card: LaneCard) {
  if (!canEdit('plugin') || !selectedRouteId.value) return
  const ok = await confirm({ title: t('v2.chain.unbindConfirm'), variant: 'danger' })
  if (!ok) return
  actionError.value = ''
  try {
    await unbindPlugin(selectedRouteId.value, card.id)
    await reloadBindings()
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

/**
 * S14-1/V-fix：路由卡「启用」（单侧，无「停用」）。后端事实：POST /v1/plugins 忽略请求的
 * status（PluginCreateRequest 无该字段，实体缺省 DISABLED）→ 选择器新建的 ROUTE 行一律
 * 「已停用」，路由卡又没有开关 → 本页给「启用」= enablePlugin(底层行主键 card.targetId)
 * → refreshRouteData()。不提供「停用」：停用底层行会波及绑定同一 ROUTE 行的其它路由，
 * 要停请解绑。
 */
async function enableBinding(card: LaneCard) {
  if (!canEdit('plugin') || !selectedRouteId.value) return
  actionError.value = ''
  try {
    await enablePlugin(card.targetId)
    await refreshRouteData()
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

/** 全局泳道安装（S14-1 起唯一入口 = 泳道选择器；市场已拆安装钮）：payload 至少含
 *  plugin_id + scope:'GLOBAL'，其余按内置行补齐（S23-U1：请求体不带相位字段）；
 *  成功后 reload 落泳道 */
async function installBuiltin(item: BuiltinTypeMeta) {
  if (!canEdit('plugin')) return
  actionError.value = ''
  try {
    await createPlugin({
      plugin_id: item.plugin_id,
      plugin_name: item.plugin_name,
      plugin_type: 'BUILTIN',
      scope: 'GLOBAL',
      status: 'ENABLED',
      config: '{}'
    })
    await reload()
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  }
}

// ── S14-1 + S23-U1：泳道「从市场添加」选择器（目录全量 + 单行模型四态）────────
const pickerOpen = ref(false)
const pickerLane = ref<ChainLaneKey>('global')
const pickerBusy = ref(false)

const pickerLaneLabel = computed(() => {
  const d = LANE_DEFS.find((x) => x.key === pickerLane.value)
  return d ? t(d.labelKey) : ''
})

/** 目录 = 内置类型全量（S23-U1 单链：不再按相位过滤） */
const pickerItems = computed(() => builtinTypes.value)

/**
 * 单行模型下的行视图：全局泳道页 rows（GLOBAL scope 取数）∪ 全量 join 行 routeRows。
 * 同一 plugin_id 全表只有一行（uk_plugin_id），两处取数覆盖「GLOBAL 行在 rows、ROUTE 行在
 * routeRows」的全部形态；重复 id 不可能（唯一索引兜底）。
 */
const allRows = computed<PluginItem[]>(() => [...rows.value, ...routeRows.value])

const rowByPluginId = (pluginId: string) => allRows.value.find((r) => r.plugin_id === pluginId)
/** 当前路由是否已绑该 gw_plugin 行（binding.plugin_id = 行主键） */
const routeRowBound = (rowId: string) => bindings.value.some((b) => b.plugin_id === rowId)

/** 选择器四态：none=可添加 / global=GLOBAL 行置灰 / added=已在本泳道置灰 / route=ROUTE 行置灰 */
type PickState = 'none' | 'global' | 'added' | 'route'

function pickerState(item: BuiltinTypeMeta): PickState {
  const row = rowByPluginId(item.plugin_id)
  if (!row) return 'none'
  if (row.scope === 'GLOBAL') return isGlobalLane(pickerLane.value) ? 'added' : 'global'
  // ROUTE 行：路由泳道看当前路由是否已绑；全局泳道一律置灰「路由级插件」
  if (!isGlobalLane(pickerLane.value)) return routeRowBound(row.id) ? 'added' : 'none'
  return 'route'
}

/** 置灰态的一句说明（added 自身即语义，无需说明行） */
function pickerNote(item: BuiltinTypeMeta): string {
  const state = pickerState(item)
  if (state === 'global') return t('v2.chain.pickGlobalNote')
  if (state === 'route') return t('v2.chain.pickRouteNote')
  return ''
}

function openAddPicker(laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || isLaneLocked(laneKey)) return
  pickerLane.value = laneKey
  pickerOpen.value = true
  // S14-1：全局泳道选择器的四态判定依赖全量行（ROUTE 行只在 routeRows）；路由级取数前
  // routeRows 为空 → 置灰态判不出来，打开时惰性补拉一次（失败不置位，下次打开重试）
  if (isGlobalLane(laneKey) && !routeRowsLoaded.value) void loadRouteRows()
}

function closePicker() {
  pickerOpen.value = false
}

/**
 * 选择器「添加」：全局泳道 = installBuiltin（GLOBAL 行）；路由泳道 = 单行模型两分支——
 * 既有 ROUTE 行直接 bind 该行 id；无行先 createPlugin({ scope:'ROUTE',
 * status:'ENABLED', config:'{}' }) 取行 id 再 bind（payload 带的 status 后端会忽略、新行落
 * DISABLED——不带「添加即启用」的假设，启用入口在路由卡 chn-enable-{binding_id}；S23-U1：
 * 请求体不带相位字段）。
 * 绝不以 GLOBAL 行 id 调 bindPlugin。createPlugin 返回经 axios 信封归一，行 id 取 res.data.id
 * （兜底 res.id；再兜底重拉后按 plugin_id 找 ROUTE 行）。成功关弹窗；失败 action-error，弹窗保持。
 */
async function pickBuiltin(item: BuiltinTypeMeta) {
  if (!canEdit('plugin') || pickerBusy.value) return
  const laneKey = pickerLane.value
  pickerBusy.value = true
  actionError.value = ''
  try {
    if (isGlobalLane(laneKey)) {
      await installBuiltin(item)
    } else {
      if (!selectedRouteId.value) {
        // 路由泳道必须先选中路由（未选时不发请求，给出既有指引文案）
        actionError.value = t('v2.chain.routeSelectEmpty')
        return
      }
      const existing = routeRows.value.find((r) => r.plugin_id === item.plugin_id && r.scope === 'ROUTE')
      let rowId = existing?.id
      if (!rowId) {
        const res: any = await createPlugin({
          plugin_id: item.plugin_id,
          plugin_name: item.plugin_name,
          plugin_type: 'BUILTIN',
          scope: 'ROUTE',
          status: 'ENABLED',
          config: '{}'
        })
        rowId = res?.data?.id ?? res?.id
        if (!rowId) {
          // 返回形状未知：重拉全量行按 plugin_id 兜底定位 ROUTE 行
          await loadRouteRows()
          rowId = routeRows.value.find((r) => r.plugin_id === item.plugin_id && r.scope === 'ROUTE')?.id
        }
      }
      if (!rowId) throw new Error(t('v2.chain.actionFailed'))
      await bindPlugin(selectedRouteId.value, { plugin_id: String(rowId), binding_config: '{}' })
      await refreshRouteData()
    }
    pickerOpen.value = false
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    pickerBusy.value = false
  }
}

/** 全局泳道同 lane reorder → sortGlobalPlugins(全 lane ids 含停用)；失败 reload 回滚 + 错误条 */
async function saveSort(ids: string[]) {
  if (!canEdit('plugin')) return
  actionError.value = ''
  try {
    await sortGlobalPlugins(ids)
    await reload()
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await reload()
    actionError.value = msg
  }
}

/** 绑定泳道同 lane reorder → sortRoutePlugins(routeId, binding_ids 全量)；失败重拉回滚 + 错误条 */
async function saveBindingSort(bindingIds: string[]) {
  if (!canEdit('plugin') || !selectedRouteId.value) return
  actionError.value = ''
  try {
    await sortRoutePlugins(selectedRouteId.value, bindingIds)
    await reloadBindings()
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await reloadBindings()
    actionError.value = msg
  }
}

// ── 手写 HTML5 DnD（搬 Global.vue:152-179；jsdom 无坐标/无 dataTransfer，全部容错）──
function onDragStart(index: number, laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || isLaneLocked(laneKey)) return
  dragFrom = index
  dragLane = laneKey
}

function onDrop(index: number, laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || dragLane !== laneKey || dragFrom === -1 || dragFrom === index) {
    dragFrom = -1
    dragLane = ''
    return
  }
  const list = [...lanes.value[laneKey]]
  const [moved] = list.splice(dragFrom, 1)
  list.splice(index, 0, moved)
  lanes.value = { ...lanes.value, [laneKey]: list }
  dragFrom = -1
  dragLane = ''
  if (laneKey === 'route') {
    void saveBindingSort(list.map((c) => c.id))
  } else {
    void saveSort(list.map((c) => c.targetId))
  }
}

function onDragEnd() {
  dragFrom = -1
  dragLane = ''
}

/** 管理 = 只读跳 v2 编辑器（P4a-1 深链反转：用【gw_plugin 行主键】p.id，非 plugin_id ——
 *  旧深链 /plugins/<plugin_id>/edit 本就传错参，作废） */
function managePlugin(p: PluginItem) {
  void router.push(`/v2/plugins/editor/${p.id}`)
}

/** P4a-1 深链反转：市场头直达钮 → v2 编辑器 create 模式（'new' 保留字）+ query.type 预选 */
function newPluginEntry(type: 'JAR' | 'GROOVY') {
  void router.push({ path: '/v2/plugins/editor/new', query: { type } })
}

// ── P4a-1：已装内置卡「配置」（FcDialog + PluginDynamicForm + validateConfig 先行）──
const cfgOpen = ref(false)
const cfgRow = ref<PluginItem | null>(null)
const cfgModel = ref<Record<string, any>>({})
const cfgSaving = ref(false)
const cfgError = ref('')

/** 打开配置弹窗：按内置类型的 plugin_id 找已装行（行主键落库用），config 解析失败兜底 {} */
function openBuiltinConfig(item: BuiltinTypeMeta) {
  if (!canEdit('plugin')) return
  const row = rows.value.find((r) => r.plugin_id === item.plugin_id)
  if (!row) return
  cfgRow.value = row
  try {
    cfgModel.value = typeof row.config === 'string' ? JSON.parse(row.config) : (row.config ?? {})
  } catch {
    cfgModel.value = {}
  }
  cfgError.value = ''
  cfgOpen.value = true
}

function closeCfg() {
  cfgOpen.value = false
  cfgRow.value = null
  cfgError.value = ''
}

/**
 * 保存（旧 Builtin.saveConfig 语义随迁）：validateConfig(plugin_id, JSON 串) 先行，
 * 不过 → cfg-error（error_message 优先，兜底 configInvalid）且不落库；通过 →
 * updatePlugin(【行主键】, { config }) → 弹窗内容退场（cfgRow 清空卸载表单）+ reload。
 */
async function saveCfg() {
  if (!canEdit('plugin') || !cfgRow.value || cfgSaving.value) return
  cfgSaving.value = true
  cfgError.value = ''
  try {
    const configStr = JSON.stringify(cfgModel.value)
    const validation = await validateConfig(cfgRow.value.plugin_id, configStr)
    if (!validation?.is_valid) {
      cfgError.value = validation?.error_message || t('v2.chain.configInvalid')
      return
    }
    await updatePlugin(cfgRow.value.id, { config: configStr })
    cfgOpen.value = false
    cfgRow.value = null
    await reload()
  } catch (e: any) {
    cfgError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    cfgSaving.value = false
  }
}

/** P4a-1：自定义卡「删除」= confirm(danger) → deletePlugin(【行主键】) → reload；拒绝/失败不落库 */
async function removeCustom(p: PluginItem) {
  if (!canEdit('plugin')) return
  actionError.value = ''
  const ok = await confirm({ variant: 'danger', title: t('v2.chain.deleteConfirmTitle'), content: t('v2.chain.deleteConfirmText') })
  if (!ok) return
  try {
    await deletePlugin(p.id)
    await reload()
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await reload()
    actionError.value = msg
  }
}
</script>

<style scoped lang="scss">
/* 页面作用域：无自绘动画（悬停仅描边瞬时变色）；焦点环统一 token 兜底 */
.v2-chain {
  min-width: 0;
}

.v2-chain :deep(:focus-visible) {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

/* —— 页头 —— */
.chain-head {
  display: flex;
  align-items: flex-end;
  justify-content: space-between;
  flex-wrap: wrap;
  gap: 12px;
  margin-bottom: 10px;
}

.chain-head-main {
  min-width: 0;

  h1 {
    margin: 0;
    font-size: 18px;
    font-weight: 700;
    letter-spacing: -0.01em;
    color: var(--app-text);
  }
}

.chain-sub {
  margin: 3px 0 0;
  max-width: 560px;
  font-size: 12px;
  line-height: 1.5;
  color: var(--app-text-tertiary);
}

/* —— 作用域 tab（chips 配方，data-active 驱动激活态；S10a 恒激活全局）—— */
.scope-tabs {
  display: inline-flex;
  align-items: center;
  gap: 2px;
  padding: 2px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-full);
}

.scope-tab {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  border: none;
  background: transparent;
  border-radius: var(--app-radius-full);
  cursor: pointer;
  font-size: 12px;
  font-weight: 500;
  color: var(--app-text-secondary);

  &:hover {
    color: var(--app-text);
  }

  &[data-active='true'] {
    color: var(--app-text);
    background: var(--app-bg-card);
    box-shadow: inset 0 0 0 1px var(--app-border-strong);
    font-weight: 600;
  }
}

.scope-n {
  padding: 0 6px;
  font-size: 10.5px;
  font-weight: 600;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  font-variant-numeric: tabular-nums;
}

/* —— 同步语义提示 / 路由级占位提示 —— */
.sync-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 12px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* S14-1: 作用域切换器下的语义提示句（全局视图） */
.scope-route-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: -6px 0 12px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* —— S10b 路由级 scope：选择器 + 未选空态 + join 提示 —— */
.route-picker {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  margin-bottom: 10px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
}

.rp-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.rp-list {
  display: flex;
  flex-direction: column;
  gap: 4px;
  max-height: 220px;
  overflow-y: auto;
}

.rp-opt {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 6px 8px;
  border: 1px solid transparent;
  border-radius: var(--app-radius-md);
  background: transparent;
  cursor: pointer;
  text-align: left;

  &:hover {
    background: var(--app-bg-muted);
  }

  &[data-selected='true'] {
    background: color-mix(in srgb, var(--app-primary) 10%, var(--app-bg-card));
    border-color: color-mix(in srgb, var(--app-primary) 35%, transparent);
  }

  /* S17-U1 D-4：子路由选项缩进一档（链名「父 › 子」已表达从属，缩进强化层级感） */
  &.is-child {
    padding-left: 22px;
  }
}

.rp-opt-name {
  flex: none;
  max-width: 60%;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.rp-opt-path {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

.route-empty {
  margin: 0 0 12px;
  padding: 14px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
  background: var(--app-bg-muted);
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
}

.join-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 12px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* —— 提示条（加载失败 / 操作失败，同 v2 页配方）—— */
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

.chain-error {
  padding: 14px 16px;
  font-size: 13px;
}

.retry-btn {
  margin-left: auto;
}

/* —— S23-U1 单链泳道：容器内横滚（375 下 body 不被撑开）；
      路由视图 grid 三列（全局插件 / 路由插件 / 转发），全局视图两列（全局插件 / 转发）—— */
.chain-scroll {
  min-width: 0;
  overflow-x: auto;
}

/* S23-U1: 单链洋葱一句话（泳道图上方，与 sync-hint 同配方） */
.onion-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 12px;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-tertiary);
}

.chain-grid {
  display: grid;
  grid-template-columns: minmax(200px, 1fr) minmax(200px, 1fr) 200px;
  gap: 10px;
  align-items: stretch;
  min-width: 640px;
}

.chain-grid.is-global {
  grid-template-columns: minmax(240px, 1fr) 200px;
  min-width: 520px;
}

.lane {
  display: flex;
  flex-direction: column;
  min-height: 300px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
}

.lane-h {
  display: flex;
  align-items: center;
  gap: 6px;
  padding: 10px 12px;
  border-bottom: 1px solid var(--app-border-extra-light);

  b {
    font-size: 12.5px;
    color: var(--app-text);
  }
}

.lane-count {
  padding: 1px 7px;
  font-size: 10.5px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  font-variant-numeric: tabular-nums;
}

.lane-b {
  display: flex;
  flex-direction: column;
  gap: 8px;
  flex: 1;
  padding: 10px;
}

.lane-add {
  display: flex;
  align-items: center;
  justify-content: center;
  gap: 5px;
  padding: 10px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
  border: 1px dashed var(--app-border-strong);
  border-radius: var(--app-radius-md);
  /* S14-1: 占位升级为可点按钮（打开泳道选择器） */
  width: 100%;
  background: transparent;
  cursor: pointer;
  text-align: center;

  &:hover {
    color: var(--app-text);
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}

/* —— S14-1：锁定泳道（路由级视图下的全局泳道，只读）—— */
.lane.is-locked {
  background: color-mix(in srgb, var(--app-bg-muted) 45%, var(--app-bg-card));
}

.lane.is-locked .lane-h {
  color: var(--app-text-secondary);

  b {
    color: var(--app-text-secondary);
  }
}

.lane-locked-note {
  margin: 8px 10px 0;
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-text-tertiary);
}

.lane.is-locked .pg {
  cursor: default;
}

/* —— S13-U3：SCG 过滤器细条（不可拖入的纯展示条；与泳道同宽随横滚容器撑开）—— */
.scg-lane {
  display: flex;
  align-items: center;
  gap: 10px;
  min-width: 640px;
  padding: 6px 12px;
  margin-bottom: 10px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
  background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
  border: 1px dashed var(--app-border);
  border-radius: var(--app-radius-md);
}

.scg-lane-res {
  margin-bottom: 0;
  margin-top: 10px;
}

.scg-lane-title {
  flex: none;
  font-weight: 600;
  color: var(--app-text-secondary);
  white-space: nowrap;
}

.scg-lane-note {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}

.scg-lane-chips {
  display: flex;
  align-items: center;
  gap: 6px;
  min-width: 0;
  flex-wrap: wrap;
}

.scg-lane-chip {
  display: inline-flex;
  align-items: baseline;
  gap: 4px;
  padding: 1px 8px;
  font-size: 11px;
  color: var(--app-text-secondary);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-full);

  b {
    font-weight: 600;
    color: var(--app-text);
  }

  small {
    font-size: 10.5px;
    color: var(--app-text-tertiary);
  }
}

/* —— 插件卡：停用置灰排尾（视觉 + data-state 双通道）—— */
.pg {
  padding: 9px 10px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}

.is-editable .pg {
  cursor: grab;

  &:hover {
    border-color: color-mix(in srgb, var(--app-primary) 40%, var(--app-border));
  }
}

.pg.is-disabled {
  /* S21-F3 axe: 整卡 opacity 0.6 会把 12.5px 名称/标签墨色拉到 4.09:1 以下
     （color-contrast serious）→ 去 opacity，弱化语义由底色混灰 + 名称降档承担 */
  background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
  border-style: dashed;

  .pg-name {
    color: var(--app-text-secondary);
  }
}

.pg-top {
  display: flex;
  align-items: center;
  /* S21-F8 R5-2: 路由级卡（199px）双钮（启用 + 解绑）并排放不下 → 溢出卡右缘
     （.pg 无 overflow 裁剪），右侧后绘的 DIV.lane-b-forward 背景盖在其上，解绑钮
     elementFromPoint 命中泳道、真实点击落空。放不下换行收进卡内；row-gap 压一层高度。 */
  flex-wrap: wrap;
  gap: 6px;
  row-gap: 4px;
}

.pg-grip {
  flex: none;
  color: var(--app-text-tertiary);
  font-size: 13px;
  cursor: grab;
  user-select: none;
}

.pg-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.pg-switch {
  flex: none;
  display: inline-flex;
  align-items: center;
  cursor: pointer;
}

.pg-stats {
  margin: 7px 0 0;
  padding-top: 7px;
  border-top: 1px dashed var(--app-border-extra-light);
  font-size: 11px;
  color: var(--app-text-secondary);
  font-variant-numeric: tabular-nums;
}

/* S14-1: 路由卡「解绑」钮（替代旧开关位） */
.pg-unbind {
  flex: none;
  margin-left: auto;
}

/* 同卡双钮（启用 + 解绑）：只有首个钮吃 auto 边距，第二个贴随其后 */
.pg-unbind + .pg-unbind {
  margin-left: 0;
}

/* —— S14-1：泳道选择器（chn-add-picker）—— */
.picker-scope-note {
  margin: 0 0 10px;
  padding: 8px 10px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}

.picker-body {
  min-height: 120px;
}

.picker-list {
  display: flex;
  flex-direction: column;
  gap: 8px;
  max-height: 380px;
  overflow-y: auto;
}

.picker-row {
  display: flex;
  flex-direction: column;
  gap: 5px;
  padding: 9px 10px;
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);

  &.is-muted {
    background: color-mix(in srgb, var(--app-bg-muted) 55%, var(--app-bg-card));
    opacity: 0.75;
  }
}

.picker-main {
  display: flex;
  align-items: center;
  gap: 8px;
}

.picker-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.pick-flag {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 1px 8px;
  font-size: 10.5px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  white-space: nowrap;
}

.picker-desc {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-secondary);
}

.picker-note {
  margin: 0;
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-text-tertiary);
}

.picker-act {
  display: flex;
  justify-content: flex-end;
}

.picker-empty {
  margin: 0;
  padding: 20px 12px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
}

/* —— 转发泳道：暖色底静态卡（网关核心，不可插拔）—— */
.lane-forward {
  background: linear-gradient(
    180deg,
    color-mix(in srgb, var(--app-color-warning) 5%, var(--app-bg-card)),
    color-mix(in srgb, var(--app-color-warning) 11%, var(--app-bg-card))
  );
}

.lane-b-forward {
  align-items: center;
  justify-content: center;
}

.forward-card {
  display: flex;
  flex-direction: column;
  align-items: center;
  gap: 7px;
  padding: 10px;
  text-align: center;
}

.forward-ring {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 56px;
  height: 56px;
  color: var(--app-primary);
  background: var(--app-bg-card);
  border: 2px solid var(--app-primary);
  border-radius: 50%;
  box-shadow: var(--app-shadow-sm);
}

.forward-name {
  font-size: 13px;
  color: var(--app-text);
}

.forward-note {
  margin: 0;
  font-size: 11px;
  line-height: 1.6;
  color: var(--app-text-tertiary);
}

/* —— 市场区：内置分组 + 自定义（JAR/GROOVY/GROUP）—— */
.market {
  margin-top: 16px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg);
  box-shadow: var(--app-shadow-sm);
}

.market-h {
  display: flex;
  align-items: center;
  padding: 12px 16px;
  border-bottom: 1px solid var(--app-border-extra-light);

  b {
    font-size: 13px;
    color: var(--app-text);
  }
}

/* S12-C1：市场头直达钮（右对齐，b 的 margin 由 flex 自然分列） */
.market-actions {
  display: inline-flex;
  align-items: center;
  gap: 8px;
  margin-left: auto;
}

.market-grid {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(280px, 1fr));
  gap: 14px;
  padding: 12px 16px;
}

.market-cat {
  display: flex;
  flex-direction: column;
  gap: 8px;
  min-width: 0;
}

.market-cat-h {
  margin: 0 0 2px;
  padding-bottom: 7px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
  border-bottom: 1px solid var(--app-border-extra-light);
}

.mkt-card {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 9px 10px;
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}

.mkt-top {
  display: flex;
  align-items: center;
  gap: 6px;
}

.mkt-name {
  flex: 1;
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

.mkt-desc {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.5;
  color: var(--app-text-secondary);
}

.mkt-act {
  display: flex;
  gap: 8px;
  margin-top: 2px;
}

/* P4a-1: installed-builtin config dialog body */
.cfg-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cfg-error {
  margin: 0;
}

.market-empty {
  margin: 0;
  padding: 14px 16px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

/* 窄视口：泳道纵向堆叠（chn-scroll 仍兜住更小宽度的溢出） */
@media (max-width: 768px) {
  .chain-grid,
  .chain-grid.is-global {
    grid-template-columns: 1fr;
    min-width: 0;
  }

  .lane-forward {
    min-height: 160px;
  }

  /* S13-U3：细条随泳道纵排收窄（375 下不撑开 body，横滚容器契约不变） */
  .scg-lane {
    min-width: 0;
    flex-wrap: wrap;
  }
}
</style>
