<template>
  <!-- S26-F2: route topology page — the overview map without metrics/health data.
       Root defines --ov-violet (dispatch node semantic violet alias, same as Overview).
       S26-F3: fixed two-column shell (map + always-present right panel), pan/zoom enabled,
       desktop viewport-fitting height (is-full, measured offset), gateway-origin compact map.
       S26-F4b: gateway node click / placeholder button both enter gateway mode — the right
       panel hosts the shared plugin-chain panel (SharedChainPanel).
       S27-W1: full wiring — toolbar above the map (who-URL / create entries), config sync
       chip in the card header (S27-X1, moved out of the toolbar so it stays one line),
       server-backed node layout (drag / reset / save-state hint), node add button, node
       context menu, right-panel tabs (overview / plugins), delete undo bar, empty state,
       first-load skeleton and shadow-warning markers. -->
  <div
    ref="rootEl"
    class="v2-route-topology"
    data-testid="rt-root"
    :class="{ 'is-full': fullH != null }"
    :style="fullH != null ? { height: `${fullH}px` } : undefined"
  >
      <!-- Both topology and route-list must succeed before drawing; either failing shows one
           error bar with a retry that reloads both sources. -->
      <LoadErrorBar v-if="failed" testid="rt-error" message-key="v2.routeTopology.loadFailed" @retry="reloadAll" />

      <!-- S26-F3: fixed two columns on desktop (map + 336px panel, both viewport-fitting);
           ≤1100px collapses to one column with the panel below the map. -->
      <div class="rt-grid">
        <!-- S27-W1-D1: capture-level pointer/wheel taps mark the map as user-touched — a layout
             landing afterwards must not steal the view back to fit (see layoutRefitKey below) -->
        <div
          class="rt-canvas-card"
          data-testid="rt-canvas"
          @pointerdown.capture="markMapTouched"
          @wheel.capture="markMapTouched"
        >
          <div class="rt-card-h">
            <b>{{ t('v2.routeTopology.title') }}</b>
            <!-- S27-X1: config sync chip at the far right of the card header — moved out of
                 the toolbar (user ruling: the toolbar stays on one line in every sync state,
                 including the delayed state's extra retry button). The hint + chip share a
                 right-aligned wrapper so narrow single-column viewports wrap them as a unit
                 (chip right-aligned, never overlapping the title / hint text). Hidden while
                 the first load failed, same as the toolbar line below (chip followed the
                 toolbar). -->
            <span class="rt-card-h-right">
              <span class="rt-card-hint">{{ t('v2.routeTopology.hint') }}</span>
              <FcButton
                v-if="!failed"
                variant="secondary"
                size="sm"
                :loading="exporting"
                data-testid="rt-export-json"
                @click="onExportJson"
              >
                <FcIcon name="ri-download-2-line" :size="13" />
                <span>{{ t('common.export') }}</span>
              </FcButton>
              <FcButton
                v-if="!failed"
                variant="secondary"
                size="sm"
                :loading="ymlLoading"
                data-testid="rt-view-yml"
                @click="onOpenYmlConfig"
              >
                <FcIcon name="ri-file-code-line" :size="13" />
                <span>{{ t('v2.routeTransfer.viewYml') }}</span>
              </FcButton>
              <FcButton
                v-if="!failed && canEditRoutePerm"
                variant="secondary"
                size="sm"
                data-testid="rt-import-json"
                @click="importDialogOpen = true"
              >
                <FcIcon name="ri-upload-2-line" :size="13" />
                <span>{{ t('common.import') }}</span>
              </FcButton>
              <FcButton
                v-if="!failed && draftCount > 0 && canEditRoutePerm"
                variant="primary"
                size="sm"
                data-testid="rt-pending-publish-btn"
                @click="pendingPublishOpen = true"
              >
                <FcIcon name="ri-rocket-line" :size="13" />
                <span>{{ t('v2.pendingPublish.triggerBtn', { n: draftCount }) }}</span>
              </FcButton>
              <SyncStatusChip v-if="!failed" ref="syncRef" />
            </span>
          </div>
          <!-- S27-W1: toolbar above the map (hidden with the map on failure). S27-X1: the
               row holds only the who-URL group + create group, so its height never changes
               with sync state (the sync chip lives in the card header above).
               S27-W1-D-2: the layout save-state hint used to share this flex row — its
               appearance squeezed the toolbar into a second line (+38px) and the map jumped
               on every save. It is now an overlay inside the map card (see below), so this
               row's height never changes with save state. -->
          <div v-if="!failed" class="rt-toolbar-line">
            <TopologyToolbar
              :can-edit="canEditRoutePerm"
              delegate-simulate
              @create="goCreateRoute"
              @create-dispatch="goCreateDispatch"
              @create-rule="goCreateRule"
              @create-service="goCreateService"
              @who-resolved="onWhoResolved"
              @simulate="onToolbarSimulate"
            />
          </div>
          <!-- Both sources must succeed before drawing (ticket contract). S27-W1 wiring:
               node-drag + positions override (same ref into the layout composable and the
               component), key-based selection (gateway highlight), focus pulse, add button
               (route:edit only) and context menu. S27-W1-D1: refitKey bumps when a server
               layout lands (load / refresh / reset) so a late-arriving layout is fitted too —
               selection still never triggers a re-fit; the map container width no longer
               follows selection. Hidden while the first load is in flight or when there are
               no routes at all (empty state below). -->
          <TopologyGraph
            v-if="!failed && topoNodes.length > 0"
            pan-zoom
            node-drag
            context-menu
            :refit-key="layoutRefitKey"
            :show-add-button="canEditRoutePerm"
            :connectable="canEditRoutePerm"
            :show-edge-labels="false"
            :zoom-labels="zoomLabels"
            :nodes="visibleNodes"
            :edges="visibleEdges"
            :canvas-w="canvasW"
            :canvas-h="canvasH"
            :positions="positions"
            :selected-route-id="selRouteId"
            :selected-node-key="selectedNodeKey"
            :focus-key="focusKey"
            :plugins-degraded="pluginsDegraded"
            show-lifecycle
            :lifecycle-text="lifecycleText"
            @node-click="onNodeClick"
            @node-dblclick="openNodeDetail"
            @node-enter="onNodeEnter"
            @node-space="onNodeSpace"
            @node-move="onNodeMove"
            @node-add="onNodeAdd"
            @auto-layout="onAutoLayout"
            @node-contextmenu="onNodeContextmenu"
            @edge-connect="onEdgeConnect"
            @edge-disconnect="onEdgeDisconnect"
            @node-drop="onPaletteDrop"
          />
          <!-- S27-W1: empty state (no routes at all) with a create entry (route:edit only) -->
          <div v-else-if="empty" class="rt-empty" data-testid="rt-empty">
            <FcEmpty type="empty" :title="t('v2.routeTopology.empty')" />
            <FcButton v-if="canEditRoutePerm" variant="primary" size="sm" data-testid="rt-empty-create" @click="goCreateRoute">
              {{ t('v2.routes.create') }}
            </FcButton>
          </div>
          <!-- S27-W1: first-load skeleton (retry keeps the error bar / map instead) -->
          <div v-if="loading && !failed" class="rt-skeleton" data-testid="rt-skeleton">
            <FcSkeleton variant="text" :rows="6" />
          </div>
          <!-- S27-W1-D-2: layout save-state hint as a map-card overlay (pending / offline
               only) — never takes part in the toolbar row layout, so pending↔synced
               transitions cannot shift the map; pointer-events none keeps map gestures alive;
               stacked above the zoom toolbar (bottom-right), clear of the undo bar (left). -->
          <div
            v-if="layoutSyncText"
            class="rt-layout-sync"
            data-testid="rt-layout-sync"
            :data-state="layoutSyncState"
            role="status"
          >{{ layoutSyncText }}</div>
          <!-- #1 全链路演练结果卡片浮层（左下角，不遮挡工具条与右下缩放条） -->
          <div v-if="simulating || dryRunResult" class="rt-dryrun-overlay" data-testid="rt-dryrun-overlay">
            <DryRunResultCard
              :result="dryRunResult"
              :loading="simulating"
              @select-route="onDryRunSelectRoute"
              @close="closeDryRun"
            />
          </div>
          <!-- S27-W1: undo bar for pending deletes (same semantics as the list page:
               optimistic removal here, real delete after the 5s window, restore on undo).
               S29-U1: the auto-layout undo row lives in the same bottom-left column (first
               item) — both kinds can be visible at once and stack without overlapping. -->
          <div v-if="undoEntries.length > 0 || layoutUndo" class="rt-undo-bar" data-testid="rt-undo-bar" role="status">
            <div v-if="layoutUndo" class="rt-undo-item" data-testid="rt-layout-undo">
              <span class="rt-undo-text">{{ t('v2.routeTopology.autoLayoutDone') }}</span>
              <span class="rt-undo-countdown" data-testid="rt-layout-undo-countdown">{{ t('v2.routes.delUndoCountdown', { n: layoutUndo.remaining }) }}</span>
              <FcButton
                variant="secondary"
                size="sm"
                data-testid="rt-layout-undo-btn"
                :disabled="autoLayoutBusy"
                @click="undoAutoLayout"
              >
                {{ t('v2.routes.delUndoBtn') }}
              </FcButton>
            </div>
            <div v-for="p in undoEntries" :key="p.id" class="rt-undo-item" :data-testid="`rt-undo-${p.id}`">
              <span class="rt-undo-text">{{ t('v2.routes.delUndoDeleted', { name: p.name }) }}</span>
              <span class="rt-undo-countdown" :data-testid="`rt-undo-countdown-${p.id}`">{{ t('v2.routes.delUndoCountdown', { n: p.remaining }) }}</span>
              <FcButton
                variant="secondary"
                size="sm"
                :data-testid="`rt-undo-btn-${p.id}`"
                :disabled="busy"
                @click="routeActions.undoRemove(p.id)"
              >
                {{ t('v2.routes.delUndoBtn') }}
              </FcButton>
            </div>
          </div>
        </div>

        <!-- S26-F3: right panel column is always present. S27-W1: route branch = tabs
             (overview [default] / plugins), tab choice survives route switches; gateway
             branch = SharedChainPanel (S26-F4b, the panel handles Esc nowhere itself — the
             page dispatches it on this container by kind); empty selection = placeholder
             with the shared-chain entry button. -->
        <div class="rt-side" data-testid="rt-side" @keydown.esc="onSideEsc">
          <template v-if="sel?.kind === 'route'">
            <!-- 可折叠分栏属性面板：只读横幅 / 诊断告警 / 概览 / 分发条件 / SCG 谓词 / 过滤器 / 插件 / 历史版本 -->
            <div class="rt-sections" data-testid="rt-sections">
              <!-- 统一只读横幅（仅 PUBLISHED/不可编辑状态且有编辑权限时展示一次，附带快捷下线） -->
              <div
                v-if="selectedRoute && canEditRoutePerm && !canEditRoute(selectedRoute.status)"
                class="rt-readonly-banner"
                data-testid="rt-readonly-banner"
                role="status"
              >
                <FcIcon name="ri-information-line" :size="14" class="rt-readonly-icon" />
                <span class="rt-readonly-text">{{ t('v2.routeOverview.publishedReadonly') }}</span>
                <FcButton
                  v-if="selectedRoute.status === 'PUBLISHED'"
                  variant="secondary"
                  size="sm"
                  :disabled="busy"
                  data-testid="rt-readonly-offline"
                  @click="onOverviewAction('offline')"
                >
                  {{ t('v2.routes.actOffline') }}
                </FcButton>
              </div>

              <!-- 诊断告警区块（选中路由存在诊断告警时展示） -->
              <section
                v-if="selectedDiagnostics.length > 0"
                class="rt-diag-panel"
                data-testid="rt-diagnostics-section"
              >
                <div class="rt-diag-head">
                  <FcIcon name="ri-alert-line" :size="14" />
                  <span class="rt-diag-title">{{ t('v2.diagnostics.panelTitle') }}</span>
                  <FcTag size="sm" :color="selectedDiagHasError ? 'danger' : 'warning'">
                    {{ selectedDiagnostics.length }}
                  </FcTag>
                </div>
                <ul class="rt-diag-list">
                  <li
                    v-for="(item, dIdx) in selectedDiagnostics"
                    :key="`${item.code ?? 'diag'}-${dIdx}`"
                    class="rt-diag-item"
                    :data-testid="`rt-diag-item-${dIdx}`"
                  >
                    <div class="rt-diag-item-top">
                      <FcTag size="sm" :color="diagSeverityColor(item.severity)">
                        {{ String(item.severity || 'WARN').toUpperCase() }}
                      </FcTag>
                      <span v-if="item.title || item.code" class="rt-diag-item-title">
                        {{ item.title || item.code }}
                      </span>
                    </div>
                    <p v-if="item.detail || item.message" class="rt-diag-item-detail">
                      {{ item.detail || item.message }}
                    </p>
                    <p v-if="item.suggestion" class="rt-diag-item-suggestion">
                      {{ t('v2.diagnostics.suggestionPrefix') }}{{ item.suggestion }}
                    </p>
                  </li>
                </ul>
              </section>

              <!-- 分栏 1：概览（基础信息 + 生命周期操作） -->
              <section class="rt-sec" :class="{ 'is-open': secOpen.overview }">
                <button
                  type="button"
                  class="rt-sec-head fc-button-ghost"
                  :aria-expanded="secOpen.overview"
                  data-testid="rt-tab-overview"
                  @click="secOpen.overview = !secOpen.overview"
                >
                  <FcIcon :name="secOpen.overview ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
                  <span class="rt-sec-title">{{ t('v2.routeTopology.tabOverview') }}</span>
                </button>
                <div v-show="secOpen.overview" class="rt-sec-body">
                  <RouteOverviewPanel
                    v-if="selectedRoute"
                    :route="selectedRoute"
                    :host="selectedRouteHost"
                    :node-role="selectedNodeRole"
                    :can-edit="canEditRoutePerm"
                    :busy="busy"
                    hide-readonly-banner
                    @action="onOverviewAction"
                    @saved="reloadAll"
                  />
                  <div v-else class="rt-skeleton" data-testid="rt-overview-pending">
                    <FcSkeleton variant="text" :rows="3" />
                  </div>
                </div>
              </section>

              <!-- 分栏 1.5：分发条件（仅 DISPATCH 节点展示） -->
              <section v-if="selectedRoute && selectedRoute.route_type === 'DISPATCH'" class="rt-sec" :class="{ 'is-open': secOpen.conditions }">
                <button
                  type="button"
                  class="rt-sec-head fc-button-ghost"
                  :aria-expanded="secOpen.conditions"
                  data-testid="rt-tab-conditions"
                  @click="secOpen.conditions = !secOpen.conditions"
                >
                  <FcIcon :name="secOpen.conditions ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
                  <span class="rt-sec-title">{{ t('v2.routeTopology.tabConditions') }}</span>
                </button>
                <div v-show="secOpen.conditions" class="rt-sec-body">
                  <RouteConditionPanel
                    :route="selectedRoute"
                    :routes="routes"
                    :can-edit="canEditRoutePerm"
                    hide-readonly-banner
                    :reload-key="conditionReloadKey"
                    :fallback-edges="selectedRouteFallbackEdges"
                    @changed="reloadAll"
                  />
                </div>
              </section>

              <!-- 分栏 2：SCG 谓词（仅路径/条件节点展示） -->
              <section v-if="selectedRoute && selectedNodeRole === 'rule'" class="rt-sec" :class="{ 'is-open': secOpen.predicates }">
                <button
                  type="button"
                  class="rt-sec-head fc-button-ghost"
                  :aria-expanded="secOpen.predicates"
                  data-testid="rt-tab-predicates"
                  @click="secOpen.predicates = !secOpen.predicates"
                >
                  <FcIcon :name="secOpen.predicates ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
                  <span class="rt-sec-title">{{ t('v2.routeFilter.predicatesTitle') }}</span>
                </button>
                <div v-show="secOpen.predicates" class="rt-sec-body">
                  <RouteFilterPanel
                    :route="selectedRoute"
                    :node-role="selectedNodeRole"
                    :can-edit="canEditRoutePerm"
                    mode="predicates"
                    hide-readonly-banner
                    @changed="reloadAll"
                  />
                </div>
              </section>

              <!-- 分栏 3：过滤器 -->
              <section v-if="selectedRoute" class="rt-sec" :class="{ 'is-open': secOpen.filters }">
                <button
                  type="button"
                  class="rt-sec-head fc-button-ghost"
                  :aria-expanded="secOpen.filters"
                  data-testid="rt-tab-filters"
                  @click="secOpen.filters = !secOpen.filters"
                >
                  <FcIcon :name="secOpen.filters ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
                  <span class="rt-sec-title">{{ t('v2.routeTopology.tabFilters') }}</span>
                </button>
                <div v-show="secOpen.filters" class="rt-sec-body">
                  <RouteFilterPanel
                    :route="selectedRoute"
                    :node-role="selectedNodeRole"
                    :can-edit="canEditRoutePerm"
                    mode="filters"
                    hide-readonly-banner
                    @changed="reloadAll"
                  />
                </div>
              </section>

              <!-- 分栏 4：插件 -->
              <section class="rt-sec" :class="{ 'is-open': secOpen.plugins }">
                <button
                  type="button"
                  class="rt-sec-head fc-button-ghost"
                  :aria-expanded="secOpen.plugins"
                  data-testid="rt-tab-plugins"
                  @click="secOpen.plugins = !secOpen.plugins"
                >
                  <FcIcon :name="secOpen.plugins ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="15" />
                  <span class="rt-sec-title">{{ t('v2.routeTopology.tabPlugins') }}</span>
                </button>
                <div v-show="secOpen.plugins" class="rt-sec-body">
                  <RoutePluginPanel
                    v-model:route-id="selRouteId"
                    :route-name="selectedRoute?.route_name"
                    :show-header="false"
                    plain
                    @close="closeRoutePanel"
                    @changed="reloadAll"
                  />
                </div>
              </section>

              <!-- 分栏 5：历史版本与一键回滚 -->
              <RouteVersionPanel
                v-if="selectedRoute"
                :route-id="selectedRoute.id"
                :can-edit="canEditRoutePerm"
                :reload-key="versionReloadKey"
                @rolled-back="onVersionRolledBack"
              />
            </div>
          </template>
          <!-- S26-F4b: gateway selection = shared plugin-chain panel (shared-segment writes only) -->
          <template v-else-if="sel?.kind === 'gateway'">
            <section
              v-if="selectedDiagnostics.length > 0"
              class="rt-diag-panel"
              data-testid="rt-diagnostics-section"
            >
              <div class="rt-diag-head">
                <FcIcon name="ri-alert-line" :size="14" />
                <span class="rt-diag-title">{{ t('v2.diagnostics.panelTitle') }}</span>
                <FcTag size="sm" :color="selectedDiagHasError ? 'danger' : 'warning'">
                  {{ selectedDiagnostics.length }}
                </FcTag>
              </div>
              <ul class="rt-diag-list">
                <li
                  v-for="(item, dIdx) in selectedDiagnostics"
                  :key="`${item.code ?? 'diag'}-${dIdx}`"
                  class="rt-diag-item"
                  :data-testid="`rt-diag-item-${dIdx}`"
                >
                  <div class="rt-diag-item-top">
                    <FcTag size="sm" :color="diagSeverityColor(item.severity)">
                      {{ String(item.severity || 'WARN').toUpperCase() }}
                    </FcTag>
                    <span v-if="item.title || item.code" class="rt-diag-item-title">
                      {{ item.title || item.code }}
                    </span>
                  </div>
                  <p v-if="item.detail || item.message" class="rt-diag-item-detail">
                    {{ item.detail || item.message }}
                  </p>
                  <p v-if="item.suggestion" class="rt-diag-item-suggestion">
                    {{ t('v2.diagnostics.suggestionPrefix') }}{{ item.suggestion }}
                  </p>
                </li>
              </ul>
            </section>
            <SharedChainPanel @changed="reloadAll" />
          </template>
          <div v-else class="rt-side-ph" data-testid="rt-side-placeholder">
            <FcIcon name="ri-cursor-line" :size="22" />
            <p>{{ t('v2.routeTopology.sidePlaceholder') }}</p>
            <!-- S26-F4b: second entry into the shared-chain panel (same gateway mode) -->
            <FcButton variant="secondary" size="sm" data-testid="rt-open-shared" @click="selectGatewayNode">
              <FcIcon name="ri-plug-line" :size="13" />
              <span>{{ t('v2.routeTopology.openShared') }}</span>
            </FcButton>
          </div>
        </div>
      </div>
    <!-- S27-W1: route node context menu (teleported; entries from buildRouteMenu,
         execution shared with the overview panel via onRouteAction) -->
    <RouteNodeMenu
      :open="menuOpen"
      :x="menuPos.x"
      :y="menuPos.y"
      :items="menuItems"
      @select="onMenuSelect"
      @close="onMenuClose"
    />
    <!-- S28-U4b: node-add two-item menu (same RouteNodeMenu presentation; anchored under the
         "＋" button via the nodeAdd anchor) + the in-page create dialog it opens. Opening one
         closes the other; dialog close returns focus to the "＋" (createSourceKey). -->
    <RouteNodeMenu
      :open="addMenuOpen"
      :x="addMenuPos.x"
      :y="addMenuPos.y"
      :items="addMenuItems"
      @select="onAddMenuSelect"
      @close="onAddMenuClose"
    />
    <RouteCreateDialog
      v-model:open="createDialogOpen"
      :kind="createKind"
      :node-role="createRole"
      :parent="createParent"
      :parent-at-max-depth="createParentAtMaxDepth"
      @created="onRouteCreated"
    />
    <!-- 缺口①：发布确认弹窗（含发布前变更对比 publish-diff + 可选变更说明） -->
    <FcDialog
      :open="publishDialog.open"
      :title="t('v2.routes.qaPublishConfirm', { name: publishDialog.name })"
      width="520px"
      @update:open="(v) => { if (!publishDialog.submitting) publishDialog.open = v }"
    >
      <div class="rt-pub-body">
        <div class="rt-pub-diff" data-testid="rt-publish-diff">
          <div class="rt-pub-diff-head">{{ t('v2.publishDiff.title') }}</div>
          <div v-if="publishDialog.diffLoading" class="rt-pub-diff-note" data-testid="rt-publish-diff-loading">
            <FcIcon name="ri-loader-4-line" :size="14" class="rt-spin" />
            <span>{{ t('v2.publishDiff.loading') }}</span>
          </div>
          <template v-else-if="publishDialog.diff">
            <div v-if="publishDialog.diff.isFirstPublish" class="rt-pub-diff-note is-info" data-testid="rt-publish-diff-first">
              <FcIcon name="ri-information-line" :size="14" />
              <span>{{ t('v2.publishDiff.firstPublish') }}</span>
            </div>
            <div v-else-if="publishDialog.diff.changes.length === 0" class="rt-pub-diff-note" data-testid="rt-publish-diff-empty">
              <FcIcon name="ri-check-line" :size="14" />
              <span>{{ t('v2.publishDiff.noChanges') }}</span>
            </div>
            <ul v-if="publishDialog.diff.changes.length > 0" class="rt-pub-diff-list" data-testid="rt-publish-diff-list">
              <li v-for="(item, idx) in publishDialog.diff.changes" :key="`${item.field}-${idx}`" class="rt-pub-diff-item">
                <FcTag size="sm" :color="diffTypeColor(item.type)">
                  {{ diffTypeLabel(item.type) }}
                </FcTag>
                <span class="rt-pub-diff-label">{{ item.label }}</span>
                <span class="rt-pub-diff-vals">
                  <template v-if="item.type === 'ADDED'">
                    <code class="rt-pub-val is-after">{{ item.after ?? '-' }}</code>
                  </template>
                  <template v-else-if="item.type === 'REMOVED'">
                    <code class="rt-pub-val is-before">{{ item.before ?? '-' }}</code>
                  </template>
                  <template v-else>
                    <code class="rt-pub-val is-before">{{ item.before ?? '-' }}</code>
                    <FcIcon name="ri-arrow-right-line" :size="12" class="rt-pub-arrow" />
                    <code class="rt-pub-val is-after">{{ item.after ?? '-' }}</code>
                  </template>
                </span>
              </li>
            </ul>
          </template>
        </div>

        <label class="rt-pub-label" for="rt-pub-desc">{{ t('v2.routes.publishDescLabel') }}</label>
        <el-input
          id="rt-pub-desc"
          v-model="publishDialog.desc"
          class="fc-input"
          type="textarea"
          :rows="3"
          maxlength="200"
          show-word-limit
          :placeholder="t('v2.routes.publishDescPlaceholder')"
          data-testid="rt-publish-desc"
        />
      </div>
      <template #footer>
        <FcButton variant="secondary" :disabled="publishDialog.submitting" @click="publishDialog.open = false">
          {{ t('common.cancel') }}
        </FcButton>
        <FcButton variant="primary" :loading="publishDialog.submitting" data-testid="rt-publish-confirm" @click="confirmPublishDialog">
          {{ t('v2.routes.actPublish') }}
        </FcButton>
      </template>
    </FcDialog>
    <FcDialog
      v-model:open="ymlDialogOpen"
      :title="t('v2.routeTransfer.ymlTitle')"
      width="760px"
    >
      <div class="rt-yml-body" data-testid="rt-yml-dialog">
        <pre class="rt-yml-pre">{{ ymlText }}</pre>
      </div>
      <template #footer>
        <FcButton variant="secondary" @click="ymlDialogOpen = false">{{ t('common.close') }}</FcButton>
        <FcButton variant="secondary" @click="onCopyYml">
          <FcIcon name="ri-file-copy-line" :size="13" />
          {{ t('v2.routeTransfer.copyYml') }}
        </FcButton>
        <FcButton variant="primary" @click="onDownloadYml">
          <FcIcon name="ri-download-2-line" :size="13" />
          {{ t('v2.routeTransfer.downloadYml') }}
        </FcButton>
      </template>
    </FcDialog>
    <RouteImportDialog
      v-model:open="importDialogOpen"
      @imported="reloadAll"
    />
    <PendingPublishDrawer
      v-model="pendingPublishOpen"
      :routes="routes"
      :can-publish="canEditRoutePerm"
      @published="onBulkPublished"
      @select-route="onPendingSelectRoute"
    />
    <!-- 拖线连接确认/编辑分发条件弹窗（取消不写入） -->
    <FcDialog
      :open="connectDialog.open"
      :title="t('v2.edgeRule.connectTitle')"
      width="460px"
      :show-close="!connectDialog.submitting"
      @update:open="(v) => { if (!connectDialog.submitting) connectDialog.open = v }"
    >
      <div class="rt-conn-body" data-testid="rt-connect-dialog">
        <p class="rt-conn-summary">
          {{ t('v2.edgeRule.connectRouteSummary', { from: connectDialog.sourceName, to: connectDialog.targetName }) }}
        </p>
        <p v-if="connectDialog.oldServiceEdges.length > 0" class="rt-conn-warn" role="status">
          <FcIcon name="ri-information-line" :size="13" />
          <span>{{ t('v2.edgeRule.connectSwitchWarn') }}</span>
        </p>
        <div class="rt-conn-row-2">
          <div class="rt-conn-field">
            <label class="rt-conn-label">{{ t('v2.routeCondition.typeLabel') }}</label>
            <FcSelect
              v-model="connectDialog.condition_type"
              :options="CONNECT_TYPE_OPTIONS"
              data-testid="rt-conn-type"
            />
          </div>
          <div class="rt-conn-field">
            <label class="rt-conn-label">{{ t('v2.routeCondition.operatorLabel') }}</label>
            <FcSelect
              v-model="connectDialog.operator"
              :options="CONNECT_OP_OPTIONS"
              data-testid="rt-conn-operator"
            />
          </div>
        </div>
        <div class="rt-conn-field">
          <label class="rt-conn-label" for="rt-conn-key">{{ t('v2.routeCondition.keyLabel') }}</label>
          <el-input
            id="rt-conn-key"
            v-model="connectDialog.condition_key"
            class="fc-input"
            :placeholder="t('v2.routeCondition.keyPlaceholder')"
            data-testid="rt-conn-key"
          />
        </div>
        <div v-if="connectDialog.operator !== 'EXISTS'" class="rt-conn-field">
          <label class="rt-conn-label" for="rt-conn-value">{{ t('v2.routeCondition.valueLabel') }}</label>
          <el-input
            id="rt-conn-value"
            v-model="connectDialog.condition_value"
            class="fc-input"
            :placeholder="t('v2.routeCondition.valuePlaceholder')"
            data-testid="rt-conn-value"
          />
        </div>
        <div class="rt-conn-field">
          <label class="rt-conn-label" for="rt-conn-priority">{{ t('v2.routeCondition.priorityLabel') }}</label>
          <el-input-number
            id="rt-conn-priority"
            v-model="connectDialog.priority"
            :min="0"
            :max="9999"
            controls-position="right"
            style="width: 100%"
            data-testid="rt-conn-priority"
          />
        </div>
      </div>
      <template #footer>
        <FcButton variant="secondary" :disabled="connectDialog.submitting" @click="connectDialog.open = false">
          {{ t('common.cancel') }}
        </FcButton>
        <FcButton
          variant="primary"
          :loading="connectDialog.submitting"
          :disabled="connectDialog.operator !== 'EXISTS' && !connectDialog.condition_value.trim()"
          data-testid="rt-conn-confirm"
          @click="confirmEdgeConnect"
        >
          {{ t('v2.edgeRule.connectConfirm') }}
        </FcButton>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
// S26-F2：路由拓扑页 —— 以 S26-F1 共用拓扑地图（配置模式）为底、去指标/健康数据的只读页。
// 数据两源独立降级：getTopology()（节点/连线）+ listRoutes()（匹配 path 与名称的配置来源，
// 不碰 traffic-summary / 审计接口）；两份都成功才画图，任一失败 → rt-error 错误条 + 重试（重拉两份）。
// S26-F3：① pan-zoom 平移缩放地图（文案走 i18n，经 zoom-labels 传入，组件不写死）；
// ② 桌面高度用满（is-full = innerHeight − 根顶实测偏移 − 外壳 .v2-page 下内边距，窄屏回自然流）；
// ③ 右栏固定两列常驻（未选中 = 占位态；S26-F4b 起网关节点 / 占位态按钮 → gateway 模式 = 共享段面板）；选中不触发重新适应（不传再适应 key）；
// ④ gateway 起点模式（origin: 'gateway'，去掉客户端/插件链节点）+ 紧凑节点（compact: true）。
// S27-W1：总接线 ——
// ⑤ 布局存储 createServerTopologyLayoutStore（多用户共用一份，页面只用 patch / reset）：
//    同一个 positions 同时传给 useTopologyLayout 与地图组件（连线与包围盒跟随，接线约定）；
//    拖完 patch（存储层去抖合并 PATCH），重置走确认；窗口重可见 refresh；卸载 dispose；
//    syncState pending/offline 出小字提示（rt-layout-sync），其余静默。
// ⑥ 节点动作：node-drag / show-add-button（仅 route:edit）/ context-menu / selected-node-key
//    （网关 = 'gateway'）/ focus-key；右键菜单（buildRouteMenu 过滤 visible）与右栏「概览」
//    操作区共用 onRouteAction；菜单关闭后焦点回来源节点。
// ⑦ 右栏标签页：路由选中 = 「概览（默认）/ 插件」，切路由保持当前标签；gateway / 占位态不变。
// ⑧ 删除撤销条（地图卡底部浮层，列表页同语义：乐观移除 + 5s 窗口 + 超时真删）。
// ⑨ 工具条（谁会接 / 新建入口；S27-X1 起同步 chip 在地图卡卡头 = SyncStatusChip，页内唯一
//    同步轮询唯一实例；S30-U1 起新建入口——工具条两钮 / 空状态按钮 / 「＋」——统一页内窗体，
//    不再跳页）+ ?select= 深链选中。
// ⑩ 空状态 / 首装骨架 / 遮蔽预警标记（routeInfo.shadow_warnings，归纳同 List.vue）。
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { FcButton, FcDialog, FcEmpty, FcIcon, FcSelect, FcSkeleton, FcTag, toast } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import { getTopology, type TopologyNode, type TopologyEdge } from '@/api/misc'
import {
  addCondition,
  deleteCondition,
  exportRoutes,
  getRoutePublishDiff,
  getTopologyDiagnostics,
  listRoutes,
  sortRoutes,
  type RouteConditionDto,
  type RouteNode
} from '@/api/routes'
import { toYaml } from '@/utils/yamlDump'
import { fetchDecisionTree } from '@/api/v2'
import { withTransientRetry } from '@/api/http'
// S25-F2b：路由插件侧栏面板（自包含组件，自己取数自己发写请求；本页只管选中态与事件编排）
import RoutePluginPanel from '@/views-v2/plugins/components/RoutePluginPanel.vue'
// S26-F4b：共享段面板（自包含组件，只做共享段写操作；本页管 gateway 选中态 / Esc / 跳链页）
import SharedChainPanel from '@/views-v2/plugins/components/SharedChainPanel.vue'
// S26-F1：拓扑地图共用件（布局 composable 配置模式 + 纯展示组件）；LaidNode 供节点事件签名
import TopologyGraph from '@/components-v2/topology/TopologyGraph.vue'
import {
  useTopologyLayout,
  type DiagnosticItem,
  type LaidNode,
  type LaidEdge,
  type TopologyRouteInfo
} from '@/components-v2/topology/useTopologyLayout'
// S27-W1：布局存储（服务端为主、本机缓存）与单条路由动作（列表页同语义）
import { createServerTopologyLayoutStore } from '@/utils/topologyLayoutServerStore'
import type { NodePosition } from '@/utils/topologyLayoutStore'
import { canEditRoute, useRouteActions } from '@/composables/useRouteActions'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
// S27-F2/F3 零件：工具条 / 概览面板 / 右键菜单 / 菜单条目（显隐矩阵与列表页逐项对齐）
// S27-X1：同步 chip 独立组件（卡头右端；发布成功后经其 expose 的 restartSync 重启轮询）
import TopologyToolbar, { type ToolbarSimulatePayload } from '@/views-v2/routes/components/TopologyToolbar.vue'
import SyncStatusChip from '@/views-v2/routes/components/SyncStatusChip.vue'
import RouteOverviewPanel from '@/views-v2/routes/components/RouteOverviewPanel.vue'
import RouteConditionPanel from '@/views-v2/routes/components/RouteConditionPanel.vue'
import RouteFilterPanel from '@/views-v2/routes/components/RouteFilterPanel.vue'
import RouteNodeMenu from '@/views-v2/routes/components/RouteNodeMenu.vue'
import { buildRouteMenu, type RouteMenuItem } from '@/views-v2/routes/components/routeMenu'
import RouteCreateDialog from '@/views-v2/routes/components/RouteCreateDialog.vue'
import RouteImportDialog from '@/views-v2/routes/components/RouteImportDialog.vue'
import DryRunResultCard, { type DryRunResult } from '@/views-v2/routes/components/DryRunResultCard.vue'
import RouteVersionPanel from '@/views-v2/routes/components/RouteVersionPanel.vue'
import PendingPublishDrawer from '@/views-v2/routes/components/PendingPublishDrawer.vue'
const MAX_DISPATCH_DEPTH = 5
import type { WhoResolvedPayload } from '@/views-v2/routes/components/whoSimulate'

const { t } = useI18n()
const { confirm: fcConfirm } = useFcConfirm()
const router = useRouter()
const route = useRoute()

const topoNodes = ref<TopologyNode[]>([])
const topoEdges = ref<TopologyEdge[]>([])
const globalChain = ref<string[]>([])
const globalBypassCount = ref(0)
const globalBypassNames = ref<string[]>([])
const topoFailed = ref(false)
const pluginsDegraded = ref(false)
const routes = ref<RouteNode[]>([])
const routesFailed = ref(false)
const diagnosticsByRoute = ref<Record<string, DiagnosticItem[]>>({})
const globalDiagnostics = ref<DiagnosticItem[]>([])
const pendingPublishOpen = ref(false)
const simulating = ref(false)
const dryRunResult = ref<DryRunResult | null>(null)
const versionReloadKey = ref(0)
const conditionReloadKey = ref(0)

/** 两份都成功才画图；任一失败 → 单一错误条（重试重拉两份，口径同票面） */
const failed = computed(() => topoFailed.value || routesFailed.value)

// ── S27-W1：权限（usePermission 单一事实源；canEdit('route') = route:edit）────────
const { canEdit } = usePermission()
const canEditRoutePerm = computed(() => canEdit('route'))

// ── S27-W1：布局存储（A）——多用户共用一份：页面只用 patch / reset，不用整份 save ──
const layout = createServerTopologyLayoutStore({
  layoutKey: 'route-topology',
  writable: () => canEditRoutePerm.value
})
/** 布局位置（同时进布局 composable 与地图组件 —— 接线约定，缺一连线/包围盒就跟错） */
const positions = computed<Record<string, NodePosition>>(() => layout.current.value?.positions ?? {})
const layoutSyncState = computed(() => layout.syncState.value)
/** 保存状态提示：pending = 保存中 / offline = 离线稍后重试；其余（idle/loading/synced）静默 */
const layoutSyncText = computed(() => {
  if (layoutSyncState.value === 'pending') return t('v2.routeTopology.layoutSaving')
  if (layoutSyncState.value === 'offline') return t('v2.routeTopology.layoutOffline')
  return ''
})

// ── S27-W1-D1：首图「适应」与布局位置落地的竞速收口 ─────────────────────────
// 拓扑先到、布局位置后到时，组件的首图 fit 会按自动布局闩死，远位置节点初始在视野外。
// 页面在布局 load / refresh / reset 落定后 bump 一次 refitKey 传给地图组件（语义 = 变化即重新适应）；
// 用户碰过地图（拖动 / 平移 / 选中起手，容器捕获层置位）后外部位置落地不再抢视图。
const mapTouched = ref(false)
function markMapTouched(): void {
  mapTouched.value = true
}
const layoutRefitKey = ref(0)
function refitAfterLayoutLands(force = false): void {
  if (disposed || (!force && mapTouched.value)) return
  layoutRefitKey.value += 1
}
/** S27-W1-L8：拓扑重拉 / 窗口重可见时刷新布局（自带 flush 欠账），落地后按需补适应 */
function refreshLayout(): void {
  void layout.refresh().then(() => refitAfterLayoutLands())
}

// ── S27-W1：首次装载骨架（retry / 面板 changed 不回骨架）与空状态（G）────────────
const loading = ref(true)
const empty = computed(() => !loading.value && !failed.value && topoNodes.value.length === 0)

// ── S27-W1：URL 选中（F，?select=<id> 创建后返回的深链）──
// S27-W1-N1（2b 裁决）：选中态进地址栏，双向同步——
//  (a) 进入时 ?select= 命中 → 选中 + 聚焦，地址栏【保留】select（不再 replace 摘除，刷新/后退回来仍在）；
//  (b) 用户改选中 → router.replace 同步 select；选中网关 / 清选中 → 移除（本来没有就不动）；
//  (e) select 指向不存在的 id → 忽略且地址栏原样，重拉出现该 id 后补选（applyPendingSelect）；
//  (f) 首装失败 → 重试成功 → 补选命中（失败清选中不同步地址栏，select 留给重试）；
//  (g) 重拉后选中路由消失 → 清选中的同时移除地址栏 select；
//  (h) 卸载（disposed）后不再 replace、不再改选中（initLoad / reloadBoth 的异步尾巴全部以此为闸）。
let disposed = false

/** 地址栏 ↔ 选中态同步（replace 不新增历史项；目标值与当前值相同则零操作，天然防回环） */
function syncSelectQuery(id: string | null): void {
  if (disposed) return
  const cur = typeof route.query.select === 'string' ? route.query.select : ''
  const next = id ?? ''
  if (cur === next) return
  const query = { ...route.query }
  if (next) query.select = next
  else delete query.select
  void router.replace({ query })
}

function hasPendingSelectQuery(): boolean {
  return typeof route.query.select === 'string' && route.query.select.trim() !== ''
}

/** URL 驱动选中：query.select 命中拓扑节点才选中 + 聚焦；已有选中时不抢（用户驱动优先） */
function applyPendingSelect(): void {
  if (disposed || sel.value != null) return
  const selectId = typeof route.query.select === 'string' ? route.query.select.trim() : ''
  if (!selectId) return
  const n = nodes.value.find((x) => x.routeId != null && x.routeId === selectId)
  if (!n) return
  selectRouteNode(selectId)
  pulseFocus(n.key)
}

async function initLoad(): Promise<void> {
  loading.value = true
  await Promise.all([loadTopology(), loadRoutes(), loadDiagnostics(), layout.load()])
  applyPendingSelect()
  // 无 ?select= 深链且拓扑就绪时，默认选中集群网关节点
  if (!disposed && !failed.value && sel.value == null && !hasPendingSelectQuery() && topoNodes.value.length > 0) {
    sel.value = { kind: 'gateway' }
  }
  refitAfterLayoutLands() // S27-W1-D1：布局位置落地后补一次适应（修复首图 fit 与位置落地的竞速）
  loading.value = false
  // #1：支持 ?simulateUrl=... 深链自动填充「谁会接」并触发全链路演练
  const simUrl = typeof route.query.simulateUrl === 'string' ? route.query.simulateUrl.trim() : ''
  if (simUrl && !disposed && !failed.value) {
    const simMethod = typeof route.query.simulateMethod === 'string' && route.query.simulateMethod.trim()
      ? route.query.simulateMethod.trim().toUpperCase()
      : 'GET'
    await nextTick()
    const input = rootEl.value?.querySelector<HTMLInputElement>('[data-testid="rt-who-input"]')
    if (input) {
      input.value = simUrl
      input.dispatchEvent(new Event('input', { bubbles: true }))
    }
    const select = rootEl.value?.querySelector<HTMLSelectElement>('[data-testid="rt-who-method"]')
    if (select && simMethod) {
      select.value = simMethod
      select.dispatchEvent(new Event('change', { bubbles: true }))
    }
    let simPath = simUrl
    let simHost = ''
    const simQuery: Record<string, string> = {}
    if (/^https?:\/\//i.test(simUrl)) {
      try {
        const parsed = new URL(simUrl)
        simHost = parsed.host
        simPath = parsed.pathname || '/'
        parsed.searchParams.forEach((v, k) => {
          simQuery[k] = v
        })
      } catch {
        /* fallback */
      }
    }
    void runDryRun(simPath, simMethod, simHost, simQuery)
  }
}

onMounted(() => {
  measureFull()
  window.addEventListener('resize', onResize)
  // S27-W1：窗口重新可见 → 补传欠账 + 重拉服务端布局（多用户共用，别人可能改过）
  document.addEventListener('visibilitychange', onVisibilityChange)
  void initLoad()
})

onBeforeUnmount(() => {
  disposed = true // S27-W1-N1(h)：此后不再 replace 地址栏 / 不再改选中（异步尾巴全以此为闸）
  window.removeEventListener('resize', onResize)
  document.removeEventListener('visibilitychange', onVisibilityChange)
  // S27-W1：布局去抖定时器与删除撤销窗口都随页收口；S29-U1：自动排版撤销窗口同收口
  closeLayoutUndo()
  layout.dispose()
  routeActions.dispose()
})

function onResize(): void {
  measureFull()
}

function onVisibilityChange(): void {
  if (document.visibilityState === 'visible') refreshLayout()
}

// ── S26-F3 追加 ②：桌面高度用满 —— 根钉到「视口高 − 根顶实测偏移 − 外壳下内边距」，页面不出
// 纵向滚动条；窄屏（≤1100px 单列、侧栏下沉）保持自然流（地图靠组件 min-height 480 兜底）。
const rootEl = ref<HTMLElement | null>(null)
const fullH = ref<number | null>(null)

function measureFull(): void {
  const el = rootEl.value
  const inner = window.innerHeight
  const narrow = typeof window.matchMedia === 'function' && window.matchMedia('(max-width: 1100px)').matches
  if (!el || narrow || !(inner > 0)) {
    fullH.value = null
    return
  }
  // 偏移全走实测：根顶 y + 外壳 .v2-page 下内边距（S27-X2 全局基线 body{margin:0} 后无 UA
  // 外边距偏移；旧注「全站 scrollHeight = 100vh + 16」已随该基线作废——修后实测本页贴底、
  // 恰无纵向滚动；本页保证「内容不再额外撑出滚动」。）
  const page = document.querySelector('.v2-page')
  const padBottom = page ? parseFloat(getComputedStyle(page).paddingBottom) || 0 : 0
  const h = Math.round(inner - el.getBoundingClientRect().top - padBottom)
  // 过矮（窗口极端矮/被遮挡）不启用，回自然流
  fullH.value = h >= 320 ? h : null
}

/** 拓扑主体；失败 → topoFailed（瞬时故障先自动退避重试至多 2 次，同总览口径） */
async function loadTopology() {
  try {
    const res = await withTransientRetry(() => getTopology())
    topoNodes.value = res?.nodes ?? []
    topoEdges.value = res?.edges ?? []
    globalChain.value = Array.isArray(res?.global_chain) ? res.global_chain : []
    globalBypassCount.value = Number((res as any)?.global_bypass_count ?? 0)
    globalBypassNames.value = Array.isArray((res as any)?.global_bypass_names) ? (res as any).global_bypass_names : []
    pluginsDegraded.value = res?.plugins_degraded === true
    topoFailed.value = false
  } catch {
    topoNodes.value = []
    topoEdges.value = []
    globalChain.value = []
    globalBypassCount.value = 0
    globalBypassNames.value = []
    pluginsDegraded.value = false
    topoFailed.value = true
  }
}

/** 路由清单树（匹配 path / 名称的配置来源）；失败 → routesFailed */
async function loadRoutes() {
  try {
    routes.value = await withTransientRetry(() => listRoutes())
    routesFailed.value = false
  } catch {
    routes.value = []
    routesFailed.value = true
  }
}

/** 主动护栏诊断（非致命：失败或旧后端时静默置空） */
async function loadDiagnostics() {
  try {
    const res = (await getTopologyDiagnostics()) as any
    if (res && typeof res === 'object' && (res.by_route || res.global)) {
      diagnosticsByRoute.value = res.by_route && typeof res.by_route === 'object' ? res.by_route : {}
      globalDiagnostics.value = Array.isArray(res.global) ? res.global : []
    } else if (Array.isArray(res?.issues)) {
      const byRoute: Record<string, DiagnosticItem[]> = {}
      const globalList: DiagnosticItem[] = []
      for (const item of res.issues) {
        if (item?.route_id) {
          const key = String(item.route_id)
          if (!byRoute[key]) byRoute[key] = []
          byRoute[key].push(item)
        } else {
          globalList.push(item)
        }
      }
      diagnosticsByRoute.value = byRoute
      globalDiagnostics.value = globalList
    } else {
      diagnosticsByRoute.value = {}
      globalDiagnostics.value = []
    }
  } catch {
    diagnosticsByRoute.value = {}
    globalDiagnostics.value = []
  }
}

/**
 * 面板 changed / 错误条重试 / 操作类动作收尾共用：两份各重拉一次（互不拖垮，各自落各自的失败位）。
 * 落定后依次：S27-W1-L4 收敛 removedIds 残留（真删成功后拓扑里已消失的 id；重拉前不清，避免节点闪回）、
 * S27-W1-L8 刷新布局（flush 欠账 + 拉服务端）、S27-W1-N1(e) 补选地址栏 select 还没命中的路由。
 */
async function reloadBoth(): Promise<void> {
  await Promise.all([loadTopology(), loadRoutes(), loadDiagnostics()])
  pruneRemovedIds()
  refreshLayout()
  applyPendingSelect()
}

function reloadAll() {
  void reloadBoth()
}

/** S27-W1-L4：removedIds 只收敛「新拓扑里仍存在」的 id——真删成功的残留 id 随首次重拉离场 */
function pruneRemovedIds(): void {
  if (removedIds.value.size === 0) return
  const alive = new Set(topoNodes.value.map((n) => n.id))
  const next = new Set([...removedIds.value].filter((id) => alive.has(id)))
  if (next.size !== removedIds.value.size) removedIds.value = next
}

/** 从 SCG predicates 中提取 Host= 域名（如 Host=api.example.com → api.example.com） */
function extractHostFromPredicates(predicates?: string[]): string | undefined {
  for (const raw of predicates ?? []) {
    const s = String(raw ?? '').trim()
    if (s.startsWith('Host=')) {
      const val = s.slice('Host='.length).trim()
      if (val) return val
    }
  }
  return undefined
}

/** S26-F2：listRoutes 树拍平成 id → { name, path, host } 索引（useTopologyLayout 配置模式数据源） */
const routeInfo = computed(() => {
  const map = new Map<string, TopologyRouteInfo>()
  const walk = (list: RouteNode[]) => {
    for (const n of list ?? []) {
      const host = (n.host ?? '').trim() || extractHostFromPredicates(n.predicates)
      const upstreamUrl = (n.upstream_url ?? '').trim()
      const remark = (n.remark ?? '').trim()
      const filters = (n.filters ?? []).map((f) => String(f ?? '').trim()).filter(Boolean)
      const predicates = (n.predicates ?? [])
        .map((p) => String(p ?? '').trim())
        .filter((p) => p !== '' && !p.startsWith('Host=') && !p.startsWith('Path='))
      map.set(n.id, {
        name: n.route_name,
        path: n.path,
        ...(host ? { host } : {}),
        ...(upstreamUrl ? { upstreamUrl } : {}),
        ...(remark ? { remark } : {}),
        ...(filters.length > 0 ? { filterCount: filters.length, filterTitle: filters.join(' → ') } : {}),
        ...(predicates.length > 0 ? { predicateCount: predicates.length, predicateTitle: predicates.join(' · ') } : {}),
        ...shadowInfo(n)
      })
      if (n.children?.length) walk(n.children)
    }
  }
  walk(routes.value)
  return map
})

const selectedRouteHost = computed(() => {
  if (sel.value?.kind !== 'route') return ''
  const id = sel.value.routeId
  return routeInfo.value.get(id)?.host || topoNodes.value.find((n) => n.id === id)?.host || ''
})

const selectedNodeRole = computed<'domain' | 'rule' | 'service' | undefined>(() => {
  if (sel.value?.kind !== 'route') return undefined
  const id = sel.value.routeId
  return nodes.value.find((n) => n.routeId === id)?.nodeRole
})

/** S27-W1（H）：遮蔽预警 → 节点标记（归纳同 List.vue shadowLevel：any certain → certain） */
function shadowInfo(n: RouteNode): Pick<TopologyRouteInfo, 'shadowLevel' | 'shadowMessages'> {
  const ws = n.shadow_warnings ?? []
  if (!ws.length) return {}
  return {
    shadowLevel: ws.some((w) => w?.level === 'certain') ? 'certain' : 'possible',
    shadowMessages: ws.map((w) => w?.message ?? '')
  }
}

/** S27-W1（C）：listRoutes 树拍平 id → RouteNode（概览面板 / 菜单条目的配置数据源） */
const routeById = computed(() => {
  const map = new Map<string, RouteNode>()
  const walk = (list: RouteNode[]) => {
    for (const n of list ?? []) {
      map.set(n.id, n)
      if (n.children?.length) walk(n.children)
    }
  }
  walk(routes.value)
  return map
})

/** #3：待发布草稿数（拍平路由树统计 status === 'DRAFT'） */
const draftCount = computed(() => {
  let count = 0
  for (const r of routeById.value.values()) {
    if (r.status === 'DRAFT') count += 1
  }
  return count
})

// ── S26-F3 追加 B/C：gateway 起点模式（无客户端/插件链节点，网关→根路由合成边）+ 紧凑节点 ──
// S27-W1（A）：positions 选项与组件 prop 同源（见上），连线与画布包围盒跟着覆盖位置走。
const { nodes, edges, canvasW, canvasH } = useTopologyLayout({
  topoNodes,
  topoEdges,
  text: t,
  routeInfo,
  origin: 'gateway',
  compact: true,
  positions,
  globalChain,
  globalBypassCount,
  globalBypassNames,
  diagnosticsByRoute,
  globalDiagnostics
})

// ── S27-W1（D）：删除撤销期的乐观移除（节点先从地图拿掉，撤销 / 失败回滚放回）──────
const removedIds = ref(new Set<string>())
const visibleNodes = computed(() => nodes.value.filter((n) => n.routeId == null || !removedIds.value.has(n.routeId)))
/** 被移除节点的连线一并摘除（边端点都在存活集合才渲染）；S28-U3：两端取显式 from/to 字段
 *  （旧实现从 key 正则反拆，id 含连字符时贪婪拆错 → 撤销期负数 id 路由的连线被误摘/误留） */
const visibleEdges = computed<LaidEdge[]>(() => {
  if (removedIds.value.size === 0) return edges.value
  const alive = new Set(visibleNodes.value.map((n) => n.eid))
  return edges.value.filter((e) => alive.has(e.from) && alive.has(e.to))
})

// ── S26-F3：缩放工具条文案（组件不写死文案，全经 zoom-labels 传入）──────────────
// S27-W1（A/B）：addNode = 选中节点「＋」的可访问名；S29-U1：resetLayout 退役 →
// autoLayout（「自动排版」钮文案）+ autoLayoutIdle（无手动位置时的置灰提示）
// S27-W1-DEF-1（2b）口径沿用：无 route:edit 不传——「自动排版」钮不渲染（写布局影响
// 所有用户，与「＋」同一权限口径）。
const zoomLabels = computed(() => ({
  zoomIn: t('v2.routeTopology.zoomIn'),
  zoomOut: t('v2.routeTopology.zoomOut'),
  zoomFit: t('v2.routeTopology.zoomFit'),
  hint: t('v2.routeTopology.zoomHint'),
  addNode: t('v2.routeTopology.addNode'),
  ...(canEditRoutePerm.value
    ? { autoLayout: t('v2.routeTopology.autoLayout'), autoLayoutIdle: t('v2.routeTopology.autoLayoutIdle') }
    : {})
}))

// ── 生命周期角标（S26-F2 新增小增强）：文案复用 v2.routes.status* 既有 key；
// PUBLISHED 不出角标（TopologyGraph LIFECYCLE_SHOWN 只认 DRAFT/OFFLINE/CHANGING）──
const STATUS_KEYS: Record<string, string> = {
  DRAFT: 'v2.routes.statusDraft',
  OFFLINE: 'v2.routes.statusOffline',
  CHANGING: 'v2.routes.statusChanging'
}
function lifecycleText(status: string): string {
  const key = STATUS_KEYS[status]
  return key ? t(key) : ''
}

// ── 右栏选择对象（S26-F3 追加 A；S26-F4b 起 gateway 分支落地 = 共享段面板）────────
type RtSelection = { kind: 'route'; routeId: string } | { kind: 'gateway' } | null
const sel = ref<RtSelection>(null)

/** RoutePluginPanel 的 v-model:route-id 接线（面板内切换路由 → 选中态跟随；S27-W1-N1(b) 地址栏同步） */
const selRouteId = computed({
  get: () => (sel.value?.kind === 'route' ? sel.value.routeId : ''),
  set: (v: string) => {
    if (v) {
      sel.value = { kind: 'route', routeId: v }
      syncSelectQuery(v)
    }
  }
})

// S26-FV（票面 A2.2）：失败后不得残留上一次成功时的半截地图与选中态 ——
// ① 任一源失败 → 地图已撤（v-if=!failed），选中态一并清（右栏回占位态）；
// ② 重拉成功但选中路由不在存活节点里（路由被删 / 撤销期乐观移除）→ 同样回占位态。
// 与总览「重拉后仍保持选中」的差异是票面明定的收口：本页选中态跟随地图存活。
// S27-W1-N1(f)：失败清选中【不同步】地址栏——?select= 留给重试成功后的补选（applyPendingSelect）。
watch(failed, (isFailed) => {
  if (isFailed && sel.value) sel.value = null
})
watch(visibleNodes, (list) => {
  const cur = sel.value
  if (cur?.kind !== 'route') return
  if (!list.some((n) => n.routeId != null && n.routeId === cur.routeId)) {
    sel.value = null
    syncSelectQuery(null) // S27-W1-N1(g)：路由确实消失（重拉 / 乐观移除），地址栏 select 一并移除
  }
})

// ── S27-W1（B）：节点 key 选中（网关等 routeId=null 的节点也能高亮）与聚焦脉冲 ────
const selectedNodeKey = computed(() => {
  const cur = sel.value
  if (cur?.kind === 'gateway') return 'gateway'
  if (cur?.kind === 'route') {
    return visibleNodes.value.find((n) => n.routeId != null && n.routeId === cur.routeId)?.key ?? ''
  }
  return ''
})

const focusKey = ref('')
/** 聚焦脉冲：先清再设 —— 同一节点重复聚焦（who 命中 / ?select）也能再次触发组件 watch */
function pulseFocus(key: string): void {
  if (!key) return
  focusKey.value = ''
  void nextTick(() => {
    focusKey.value = key
  })
}

function openNodeDetail(n: LaidNode): void {
  if (!n.routeId) return
  selectRouteNode(n.routeId)
  secOpen.overview = true
}

/** 选中路由节点：打开右栏面板 + 地址栏 select 同步（S27-W1-N1(b)）；≤1100px 单列下沉时把面板滚进视口 */
function selectRouteNode(routeId: string): void {
  if (!routeId) return
  sel.value = { kind: 'route', routeId }
  syncSelectQuery(routeId)
  scrollSideIntoView()
}

/**
 * S26-F4b：选中网关集群 → gateway 模式（右栏切共享段面板）。
 * S27-W1 起网关节点自身也带选中高亮（selected-node-key="gateway"）。
 */
function selectGatewayNode(): void {
  sel.value = { kind: 'gateway' }
  syncSelectQuery(null) // S27-W1-N1(b)：网关无路由 id，地址栏 select 移除（本来没有就不动）
  scrollSideIntoView()
}

/**
 * ≤1100px 单列：右栏滚进视野（S25-F2b 既有逻辑自 selectRouteNode 抽出，路由 / 共享段两个
 * 入口共用）。桌面双列 no-op。
 */
function scrollSideIntoView(): void {
  void nextTick(() => {
    if (typeof window.matchMedia !== 'function' || !window.matchMedia('(max-width: 1100px)').matches) return
    const scrollSide = () => (document.querySelector('.rt-side') as HTMLElement | null)?.scrollIntoView({ block: 'nearest' })
    scrollSide()
    // S26-FV（A2.4 真浏览器核验）：面板五源并发取数异步撑高侧栏——nextTick 一次 nearest
    // 量的是骨架高度（面板尚短不滚动），长高后大半落在折叠线下（1000×800 实测 top=553 不动，
    // 总览右列因自带三张静态卡不存在此问题）→ 撑高期间补滚，1.5s 后撤观察器兜底收敛。
    if (typeof ResizeObserver !== 'function') return
    const el = document.querySelector('.rt-side')
    if (!el) return
    const ro = new ResizeObserver(() => scrollSide())
    ro.observe(el)
    window.setTimeout(() => ro.disconnect(), 1500)
  })
}

/** 关闭面板（rpp-close / 面板内 Esc / S27-W1-L2 概览标签下 Esc）→ 清选中回占位态 + 地址栏 select 移除，焦点回来源路由节点 */
function closeRoutePanel(): void {
  const prev = sel.value
  sel.value = null
  syncSelectQuery(null)
  if (prev?.kind !== 'route') return
  void nextTick(() => {
    const n = visibleNodes.value.find((x) => x.routeId != null && x.routeId === prev.routeId)
    if (!n) return
    ;(document.querySelector(`[data-testid="topo-node-${n.key}"]`) as HTMLElement | null)?.focus()
  })
}

/** 单击：路由节点 = 选中开右栏面板（不导航，双击才是详情）；网关集群 = gateway 模式开共享段面板（S26-F4b） */
function onNodeClick(n: LaidNode): void {
  if (n.kind === 'gateway') {
    selectGatewayNode()
    return
  }
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** 路由 / 网关节点 Space = 单击语义（.prevent 防页面滚动） */
function onNodeSpace(n: LaidNode): void {
  if (n.kind === 'gateway') {
    selectGatewayNode()
    return
  }
  if (n.routeId != null) selectRouteNode(n.routeId)
}

/** Enter：路由节点 = 双击的键盘等价 */
function onNodeEnter(n: LaidNode): void {
  openNodeDetail(n)
}

// ── S26-F4b：共享段面板（gateway 模式）的关闭与跳转 ─────────────────────────
/** 关闭共享段面板（Esc，焦点在面板内）→ 清选中回占位态 + 地址栏 select 移除，焦点回来源节点（网关） */
function closeGatewayPanel(): void {
  sel.value = null
  syncSelectQuery(null)
  void nextTick(() => {
    // 首选焦点回网关节点（key 恒为 gateway）；地图组件目前只给路由 / 链节点 tabindex
    //（S26-F4b 不在票内，归地图组件票）→ 落不上时兜底把焦点送到占位态入口按钮，
    // 键盘连续性不落空（Esc 后可直接 Enter 重开共享段面板）。
    const gw = document.querySelector('[data-testid="topo-node-gateway"]') as HTMLElement | null
    if (gw && gw.getAttribute('tabindex') != null) {
      gw.focus()
      return
    }
    ;(document.querySelector('[data-testid="rt-open-shared"]') as HTMLElement | null)?.focus()
  })
}

/**
 * 右栏容器 Esc 分发（S26-F4b）：SharedChainPanel 自身不处理 Esc（组件无 close emit，归页面层）；
 * route + 插件标签由 RoutePluginPanel 自处理并 emit close（kind/tag 守卫互斥，不会双重处理）。
 * S27-W1-L6：菜单开着时此处让位——RouteNodeMenu 的 document 级 Esc 只收菜单，右栏不动；
 * S27-W1-L2：route + 概览标签（概览面板无关闭钮）也走 closeRoutePanel，键盘用户有出口。
 * S28-U4b：「＋」菜单同口径让位（两套菜单共用 RouteNodeMenu 的 document 级 Esc）。
 */
function onSideEsc(): void {
  if (menuOpen.value || addMenuOpen.value) return
  if (sel.value?.kind === 'gateway') closeGatewayPanel()
  else if (sel.value?.kind === 'route') closeRoutePanel()
}

// ══ S27-W1（E）：工具条接线（谁会接 / 新建入口）══════════════════════════════
// S27-X1：同步 chip 在卡头（SyncStatusChip，页内唯一同步轮询实例）——发布成功后
// 的 restartSync 走它的 expose，工具条不再承担同步状态（任何状态下都单行）。
const syncRef = ref<InstanceType<typeof SyncStatusChip> | null>(null)

// S30-U1：工具条两钮与空状态按钮的新建入口统一为页内窗体（不再跳页）——与「＋」入口共用
// openCreateDialog 一份打开与收口逻辑，窗体内容 / 校验 / 成功失败处理完全一致（URL 不变）。
// ── JSON 导入 / 导出 & YAML 配置查看 ──────────────────────────────────────
const exporting = ref(false)
const importDialogOpen = ref(false)
const ymlDialogOpen = ref(false)
const ymlLoading = ref(false)
const ymlText = ref('')

async function onOpenYmlConfig(): Promise<void> {
  if (ymlLoading.value) return
  ymlLoading.value = true
  try {
    const pkg = await exportRoutes()
    ymlText.value = toYaml(pkg)
    ymlDialogOpen.value = true
  } catch (e: any) {
    toast.error(e?.message || t('common.exportFailed'))
  } finally {
    ymlLoading.value = false
  }
}

async function onCopyYml(): Promise<void> {
  if (!ymlText.value) return
  await navigator.clipboard.writeText(ymlText.value)
  toast.success(t('v2.routeTransfer.ymlCopied'))
}

function onDownloadYml(): void {
  if (!ymlText.value) return
  const blob = new Blob([ymlText.value], { type: 'text/yaml;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  const ts = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)
  a.href = url
  a.download = `gateway4j-topology-${ts}.yml`
  document.body.appendChild(a)
  a.click()
  a.remove()
  URL.revokeObjectURL(url)
}

async function onExportJson(): Promise<void> {
  if (exporting.value) return
  exporting.value = true
  try {
    const pkg = await exportRoutes()
    const blob = new Blob([JSON.stringify(pkg, null, 2)], { type: 'application/json;charset=utf-8' })
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    const ts = new Date().toISOString().replace(/[:.]/g, '-').slice(0, 19)
    a.href = url
    a.download = `gateway4j-topology-${ts}.json`
    document.body.appendChild(a)
    a.click()
    a.remove()
    URL.revokeObjectURL(url)
    toast.success(t('v2.routeTransfer.exportSuccess'))
  } catch (e: any) {
    toast.error(e?.message || t('common.exportFailed'))
  } finally {
    exporting.value = false
  }
}

/** 新建域名（工具条「新建域名」/ 空状态按钮共用） */
function goCreateRoute(): void {
  openCreateDialog('DISPATCH', null, 'DOMAIN')
}

/** 新建域名（兼容别名） */
function goCreateDispatch(): void {
  openCreateDialog('DISPATCH', null, 'DOMAIN')
}

/** 新建独立路径/条件节点（可拖线挂到域名下，并向下连服务） */
function goCreateRule(): void {
  openCreateDialog('DISPATCH', null, 'RULE')
}

/** 新建独立/游离服务（BACKEND，不先挂路由，后续在画布上从路径节点拖线连接） */
function goCreateService(): void {
  openCreateDialog('BACKEND', null, 'SERVICE')
}

/** 将路由路径归一为条件前缀：去掉末尾通配符 /** 或 /*；纯根通配（/ 或 /**）视为无具体路径。 */
function normalizeConditionPrefix(raw?: string | null): string {
  const s = (raw ?? '').trim()
  if (!s) return ''
  const stripped = s.replace(/\/\*+$/, '')
  return stripped && stripped !== '/' ? stripped : ''
}

// ── 拖线连接：弹窗预填条件并由用户确认写入（取消不落库） ───────────────────
const CONNECT_TYPE_OPTIONS = ['PATH', 'HEADER', 'QUERY', 'BODY', 'GROOVY', 'WEIGHT'].map((v) => ({ value: v, label: v }))
const CONNECT_OP_OPTIONS = ['EQ', 'NE', 'CONTAINS', 'REGEX', 'EXISTS', 'GT', 'LT'].map((v) => ({ value: v, label: v }))

const connectDialog = reactive({
  open: false,
  submitting: false,
  sourceId: '',
  sourceName: '',
  targetId: '',
  targetName: '',
  condition_type: 'PATH',
  operator: 'CONTAINS',
  condition_key: '',
  condition_value: '',
  priority: 1,
  oldServiceEdges: [] as LaidEdge[]
})

function onEdgeConnect(source: LaidNode, target: LaidNode): void {
  if (!canEditRoutePerm.value || !source.routeId || !target.routeId) return
  if (source.routeId === target.routeId) return

  const existingFromSource = edges.value.filter((e) => e.editable && e.from === source.routeId)
  if (existingFromSource.some((e) => e.to === target.routeId)) return

  const targetPrefix = normalizeConditionPrefix(routeInfo.value.get(target.routeId)?.path)
  const sourcePrefix = normalizeConditionPrefix(routeInfo.value.get(source.routeId)?.path)
  const conditionPath = targetPrefix || sourcePrefix

  // N 路径 → 1 服务：单条路径最多指向 1 个服务；连向新服务时自动替换旧服务连线。
  const isTargetService =
    target.nodeRole === 'service' || routeById.value.get(target.routeId)?.route_type === 'BACKEND'
  const oldServiceEdges = isTargetService
    ? existingFromSource.filter((e) => {
        const node = nodes.value.find((n) => n.routeId === e.to)
        return node?.nodeRole === 'service' || routeById.value.get(e.to)?.route_type === 'BACKEND'
      })
    : []

  const maxPrio = existingFromSource.reduce((m, e) => Math.max(m, Number(e.priority ?? 0)), 0)

  connectDialog.sourceId = source.routeId
  connectDialog.sourceName = source.name || source.routeId
  connectDialog.targetId = target.routeId
  connectDialog.targetName = target.name || target.routeId
  connectDialog.condition_type = 'PATH'
  connectDialog.operator = 'CONTAINS'
  connectDialog.condition_key = conditionPath
  connectDialog.condition_value = conditionPath
  connectDialog.priority = maxPrio + 1
  connectDialog.oldServiceEdges = oldServiceEdges
  connectDialog.submitting = false
  connectDialog.open = true
}

async function confirmEdgeConnect(): Promise<void> {
  if (connectDialog.submitting || !connectDialog.sourceId || !connectDialog.targetId) return
  if (connectDialog.operator !== 'EXISTS' && !connectDialog.condition_value.trim()) return
  connectDialog.submitting = true
  try {
    await addCondition(connectDialog.sourceId, {
      condition_type: connectDialog.condition_type as RouteConditionDto['condition_type'],
      operator: connectDialog.operator as RouteConditionDto['operator'],
      condition_key: connectDialog.condition_key.trim() || undefined,
      condition_value: connectDialog.operator === 'EXISTS' ? undefined : connectDialog.condition_value.trim(),
      target_route_id: connectDialog.targetId,
      priority: Number(connectDialog.priority ?? 1)
    })

    if (connectDialog.oldServiceEdges.length > 0) {
      let treeBranches: any[] | null = null
      for (const oldEdge of connectDialog.oldServiceEdges) {
        let condId = oldEdge.conditionId
        if (!condId) {
          if (treeBranches == null) {
            try {
              const tree = await fetchDecisionTree(connectDialog.sourceId)
              treeBranches = Array.isArray(tree?.children) ? tree.children : []
            } catch {
              treeBranches = []
            }
          }
          const match = treeBranches.find((b: any) => String(b?.target_route_id ?? '') === oldEdge.to)
          const rawId = match?.condition_id ?? match?.id
          if (rawId != null) condId = String(rawId)
        }
        if (condId) {
          await deleteCondition(connectDialog.sourceId, condId)
        }
      }
      toast.success(t('v2.routeTopology.connectSwitched'))
    } else {
      toast.success(t('common.success'))
    }
    connectDialog.open = false
    conditionReloadKey.value += 1
    await reloadBoth()
  } catch (e: any) {
    toast.error(e?.message || t('common.saveFailed'))
  } finally {
    connectDialog.submitting = false
  }
}

async function onEdgeDisconnect(edge: LaidEdge): Promise<void> {
  if (!canEditRoutePerm.value || !edge.editable) return
  let condId = edge.conditionId
  if (!condId) {
    try {
      const tree = await fetchDecisionTree(edge.from)
      const branches = Array.isArray(tree?.children) ? tree.children : []
      const match = branches.find((b: any) => String(b?.target_route_id ?? '') === edge.to) as any
      const rawId = match?.condition_id ?? match?.id
      if (rawId != null) condId = String(rawId)
    } catch {
      /* ignore */
    }
  }
  if (!condId) return

  const fromName = routeById.value.get(edge.from)?.route_name || nodes.value.find((n) => n.eid === edge.from)?.name || edge.from
  const toName = routeById.value.get(edge.to)?.route_name || nodes.value.find((n) => n.eid === edge.to)?.name || edge.to
  const ok = await fcConfirm({
    variant: 'danger',
    title: t('v2.edgeRule.disconnectConfirmTitle'),
    content: t('v2.edgeRule.disconnectConfirmBody', { from: fromName, to: toName }),
    confirmText: t('v2.edgeRule.disconnect'),
    cancelText: t('common.cancel'),
    testid: 'edge-disconnect-confirm'
  })
  if (!ok) return

  try {
    await deleteCondition(edge.from, condId)
    toast.success(t('common.success'))
    conditionReloadKey.value += 1
    await reloadBoth()
  } catch (e: any) {
    toast.error(e?.message || t('common.deleteFailed'))
  }
}

/** 谁会接这个 URL：命中且在拓扑 → 选中 + 聚焦（高亮 + 移入视野）；null / 不在拓扑 → 不动作 */
function onWhoResolved(p: WhoResolvedPayload): void {
  if (!p.routeId) return
  const n = nodes.value.find((x) => x.routeId != null && x.routeId === p.routeId)
  if (!n) return
  selectRouteNode(p.routeId)
  pulseFocus(n.key)
}

/** #1：工具条委托触发单次全链路演练（消除双发重复请求） */
function onToolbarSimulate(payload: ToolbarSimulatePayload): void {
  void runDryRun(payload.path, payload.method, payload.host, payload.query)
}

async function runDryRun(
  path: string,
  method = 'GET',
  host = '',
  query: Record<string, string> = {}
): Promise<void> {
  const trimmed = path.trim()
  if (!trimmed || simulating.value) return
  simulating.value = true
  try {
    const { routeSimulate } = await import('@/api/debug')
    const headers: Record<string, string> = host.trim() ? { Host: host.trim() } : {}
    const res = await routeSimulate({ path: trimmed, method, headers, query })
    if (disposed) return
    if (res && typeof res === 'object') {
      dryRunResult.value = res as DryRunResult
      if (res.matched) {
        const rid = res.dispatch?.resolved_target?.id || res.route?.id || (res as any).route_id
        if (rid) {
          const n = nodes.value.find((x) => x.routeId != null && x.routeId === String(rid))
          if (n) {
            selectRouteNode(String(rid))
            pulseFocus(n.key)
          }
        }
      }
    } else {
      dryRunResult.value = null
    }
  } catch {
    if (!disposed) dryRunResult.value = null
  } finally {
    if (!disposed) simulating.value = false
  }
}

function onDryRunSelectRoute(routeId: string): void {
  if (!routeId) return
  selectRouteNode(routeId)
  const n = nodes.value.find((x) => x.routeId != null && x.routeId === routeId)
  if (n) pulseFocus(n.key)
}

function closeDryRun(): void {
  dryRunResult.value = null
}

/** #3：待发布抽屉定位路由 / 批量发布收尾 */
function onPendingSelectRoute(routeId: string): void {
  pendingPublishOpen.value = false
  onDryRunSelectRoute(routeId)
}

function onBulkPublished(): void {
  versionReloadKey.value += 1
  reloadAll()
  syncRef.value?.restartSync()
}

function onVersionRolledBack(): void {
  versionReloadKey.value += 1
  reloadAll()
}

// ══ S27-W1（B）：「＋」创建入口 → S28-U4b：弹两项菜单，选中后页内弹「新建窗体」═════
//（URL 不变不跳页；S30-U1 起工具条两钮 / 空状态按钮同走页内窗体 = 共用 openCreateDialog 一份）

// ── S28-U4b：「＋」两项菜单（复用 RouteNodeMenu 外观，不另造第三种菜单）——
//    文案复用既有 key（工具条 createDispatch / 列表页 routes.create，不新增 i18n）；
//    icon 与工具条同款：分发 ri-git-merge-line、路由 ri-add-line（「＋」钮同款）。
const addMenuOpen = ref(false)
const addMenuPos = ref({ x: 0, y: 0 })
const addMenuNode = ref<LaidNode | null>(null)
const addMenuSourceKey = ref<string | null>(null)

const addMenuItems: RouteMenuItem[] = [
  { key: 'createDispatch', labelKey: 'v2.routeToolbar.createSubRoute', icon: 'ri-git-merge-line', visible: true },
  { key: 'createRoute', labelKey: 'v2.routeToolbar.createService', icon: 'ri-server-line', visible: true }
]

/** 「＋」激活：网关→新建域名；域名→新建路径；路径→弹出「新建子路径 / 新建服务」菜单 */
function onNodeAdd(n: LaidNode, anchor: { x: number; y: number }): void {
  if (n.kind !== 'gateway' && !(n.kind === 'dispatch' && n.routeId != null)) return
  if (menuOpen.value) onMenuClose()
  if (n.kind === 'gateway') {
    openCreateDialog('DISPATCH', null, 'DOMAIN', n.key)
    return
  }
  if (n.nodeRole === 'domain' && n.routeId != null) {
    const r = routeById.value.get(n.routeId)
    openCreateDialog('DISPATCH', { id: n.routeId, name: r?.route_name || n.name, dispatch: true }, 'RULE', n.key)
    return
  }
  addMenuNode.value = n
  addMenuSourceKey.value = n.key
  addMenuPos.value = { x: anchor.x, y: anchor.y }
  addMenuOpen.value = true
}

/** 菜单选中 → 当前页弹「新建窗体」 */
function onAddMenuSelect(key: string): void {
  const n = addMenuNode.value
  if (!n) return
  if (n.kind === 'gateway') {
    openCreateDialog(key === 'createDispatch' ? 'DISPATCH' : 'BACKEND', null, key === 'createDispatch' ? 'DOMAIN' : 'SERVICE', n.key)
  } else if (n.kind === 'dispatch' && n.routeId != null) {
    const r = routeById.value.get(n.routeId)
    const isSub = key === 'createDispatch'
    openCreateDialog(isSub ? 'DISPATCH' : 'BACKEND', { id: n.routeId, name: r?.route_name || n.name, dispatch: true }, isSub ? 'RULE' : 'SERVICE', n.key)
  } else {
    return
  }
}

/** 关闭（点外 / Esc / 选中后）→ 收菜单 + 焦点回那个「＋」按钮（页面兜底，右键菜单同款口径） */
function onAddMenuClose(): void {
  if (!addMenuOpen.value) return
  addMenuOpen.value = false
  const key = addMenuSourceKey.value
  addMenuNode.value = null
  addMenuSourceKey.value = null
  if (!key) return
  void nextTick(() => {
    ;(document.querySelector(`[data-testid="topo-node-add-${key}"]`) as HTMLElement | null)?.focus()
  })
}

// ── S28-U4b：新建窗体（页内模态）────────────────────────────────────────
const createDialogOpen = ref(false)
const createKind = ref<'DISPATCH' | 'BACKEND'>('DISPATCH')
const createRole = ref<'DOMAIN' | 'RULE' | 'SERVICE'>('DOMAIN')
const createParent = ref<{ id: string; name: string; dispatch: boolean } | null>(null)
/** 从工具栏拖入画布创建时记录落点坐标，创建成功后直接定位到该位置 */
const pendingDropPos = ref<{ role: 'DOMAIN' | 'RULE' | 'SERVICE'; x: number; y: number } | null>(null)
/** 触发窗体的那个「＋」（关窗回焦用；addMenuSourceKey 在菜单关闭时已清，这里单独记） */
const createSourceKey = ref<string | null>(null)

function onPaletteDrop(role: 'DOMAIN' | 'RULE' | 'SERVICE', pos: { x: number; y: number }): void {
  if (!canEditRoutePerm.value) return
  pendingDropPos.value = { role, x: pos.x, y: pos.y }
  openCreateDialog(role === 'SERVICE' ? 'BACKEND' : 'DISPATCH', null, role, null)
}

function openCreateDialog(
  kind: 'DISPATCH' | 'BACKEND',
  parent: { id: string; name: string; dispatch: boolean } | null,
  role?: 'DOMAIN' | 'RULE' | 'SERVICE',
  sourceKey: string | null = null
): void {
  createKind.value = kind
  createRole.value = role ?? (kind === 'BACKEND' ? 'SERVICE' : parent ? 'RULE' : 'DOMAIN')
  createParent.value = parent
  createSourceKey.value = sourceKey
  createDialogOpen.value = true
}

/** 父路由是否已在最大嵌套深度（listRoutes 树层数，根 = 1；树里找不到 = 不警示） */
const createParentAtMaxDepth = computed(() => {
  const pid = createParent.value?.id
  if (!pid) return false
  const walk = (list: RouteNode[] | undefined, depth: number): number | null => {
    for (const n of list ?? []) {
      if (String(n.id) === pid) return depth
      const found = walk(n.children, depth + 1)
      if (found != null) return found
    }
    return null
  }
  const d = walk(routes.value, 1)
  return d != null && d >= MAX_DISPATCH_DEPTH
})

/** 窗体收口（完全成功 / 离开未挂载态都发）：关窗 + 提示 + 两源重拉 + 选中新节点并移入视野。
 *  attached=false = 已创建未挂载（孤立根节点）→ warning 文案区分。 */
async function onRouteCreated(p: { id: string; attached: boolean }): Promise<void> {
  if (p.attached) toast.success(t('v2.routeCreate.toastCreated'))
  else toast.warning(t('v2.routeCreate.toastNotAttached'))
  const drop = pendingDropPos.value
  pendingDropPos.value = null
  createDialogOpen.value = false
  if (drop && p.id) {
    const nodeKey = drop.role === 'SERVICE' ? `backend-${p.id}` : `dispatch-${p.id}`
    layout.patch(nodeKey, { x: Math.max(0, Math.round(drop.x - 94)), y: Math.max(0, Math.round(drop.y - 26)) })
  }
  await reloadBoth()
  const n = nodes.value.find((x) => x.routeId != null && x.routeId === p.id)
  if (!n) return
  selectRouteNode(p.id)
  pulseFocus(n.key)
}

/** 窗体关闭（含未创建的取消 / Esc / X）→ 焦点回触发它的「＋」（回焦口径与菜单关闭一致） */
watch(createDialogOpen, (v) => {
  if (v) return
  pendingDropPos.value = null
  const key = createSourceKey.value
  createSourceKey.value = null
  if (!key) return
  void nextTick(() => {
    ;(document.querySelector(`[data-testid="topo-node-add-${key}"]`) as HTMLElement | null)?.focus()
  })
})

// ══ S27-W1（A）：拖动 / 重置（布局存储的页面出口）════════════════════════════
/** 节点拖动松手（或 Shift+方向微调）→ 坐标钳到 ≥0 后入存储层 patch（立即本机可见，去抖后
 *  合并 PATCH）。钳位是评审补充的硬约束：画布包围盒只向右 / 下增长，负坐标会把节点拖出画布 */
function onNodeMove(pos: { key: string; x: number; y: number; w?: number; h?: number }): void {
  const nx = Math.max(0, pos.x)
  const ny = Math.max(0, pos.y)
  const prev = positions.value[pos.key]
  const next: NodePosition = {
    x: nx,
    y: ny,
    ...(pos.w != null ? { w: pos.w } : prev?.w != null ? { w: prev.w } : {}),
    ...(pos.h != null ? { h: pos.h } : prev?.h != null ? { h: prev.h } : {})
  }
  layout.patch(pos.key, next)
  if (pos.w == null && pos.h == null) {
    void syncSortOrderFromPositions(pos.key, ny)
  }
}

/** 拖动节点后按画布纵坐标（从上到下）同步所有路由/服务的 sort_order */
async function syncSortOrderFromPositions(movedKey: string, movedY: number): Promise<void> {
  if (!canEditRoutePerm.value) return
  const movedNode = visibleNodes.value.find((n) => n.key === movedKey)
  if (!movedNode?.routeId) return

  const routeNodes = visibleNodes.value.filter((n): n is LaidNode & { routeId: string } => n.routeId != null)
  if (routeNodes.length < 2) return

  const posMap = positions.value
  const ordered = [...routeNodes].sort((a, b) => {
    const ay = (a.key === movedKey ? movedY : (posMap[a.key]?.y ?? a.y)) + a.h / 2
    const by = (b.key === movedKey ? movedY : (posMap[b.key]?.y ?? b.y)) + b.h / 2
    if (Math.abs(ay - by) > 1) return ay - by
    const ax = posMap[a.key]?.x ?? a.x
    const bx = posMap[b.key]?.x ?? b.x
    return ax - bx
  })

  const orderedIds = ordered.map((n) => n.routeId)
  const changed = orderedIds.some((id, idx) => routeById.value.get(id)?.sort_order !== idx)
  if (!changed) return

  // 本地同步更新 sort_order，右侧属性面板即时反映最新排序值
  const orderMap = new Map(orderedIds.map((id, idx) => [id, idx]))
  const applyOrder = (list: RouteNode[]) => {
    for (const r of list) {
      const next = orderMap.get(r.id)
      if (next !== undefined) r.sort_order = next
      if (r.children?.length) applyOrder(r.children)
    }
  }
  applyOrder(routes.value)

  try {
    await sortRoutes(orderedIds)
  } catch (e: any) {
    toast.error(e?.message || t('common.sortFailed'))
  }
}

// ── S29-U1：自动排版（一键回自动布局 + 10s 撤销窗口）────────────────────────
// 语义与原「重置布局」一致（清手动位置 → 所有用户回自动布局），但：无确认框直接执行；
// 执行后出 10s 撤销条；无手动位置时按钮置灰（组件层）且这里兜底不发请求；执行中防重复
// 点击；reset 失败（存储层不抛错、失败落 syncState=offline）时把执行前位置原样逐条
// patch 写回（本机立即可见 + 待发队列合并 PATCH 回服务端），toast 明确提示，不留
// 「本机清了服务端没清」的半成品。撤销 = 全部手动位置逐条 patch 写回 + 恢复本机视图。
const AUTO_LAYOUT_UNDO_MS = 10000
const autoLayoutBusy = ref(false)
const layoutUndo = ref<{ positions: Record<string, NodePosition>; remaining: number } | null>(null)
let layoutUndoTimer: ReturnType<typeof setTimeout> | null = null
let layoutUndoTicker: ReturnType<typeof setInterval> | null = null

/** 把一份位置快照原样写回（撤销 / 失败恢复共用）：patch 立即改本机（视图即时恢复），
 *  可写时入待发队列，去抖合并成一次 PATCH（存储层合并语义不变，页面不整份 save）。
 *  S29-F1：恢复 = 完整回到快照——快照里没有、当前还挂着的键（失败恢复瞬间不会有；
 *  撤销前执行后新拖的会有）以 null 入队（PATCH null = 删键，契约 §22.3；本机经
 *  sanitize 同步丢键）。否则「执行后拖动再撤销」会留半截位置：同一动作、结果却取决于
 *  该节点执行前是否恰好有手动位置。 */
function restoreLayoutPositions(prev: Record<string, NodePosition>): void {
  const cur = layout.current.value?.positions ?? {}
  for (const key of Object.keys(cur)) {
    if (!(key in prev)) layout.patch(key, null as unknown as NodePosition)
  }
  for (const [key, pos] of Object.entries(prev)) layout.patch(key, pos)
}

function closeLayoutUndo(): void {
  if (layoutUndoTimer != null) clearTimeout(layoutUndoTimer)
  if (layoutUndoTicker != null) clearInterval(layoutUndoTicker)
  layoutUndoTimer = null
  layoutUndoTicker = null
  layoutUndo.value = null
}

function openLayoutUndo(prev: Record<string, NodePosition>): void {
  closeLayoutUndo()
  layoutUndo.value = { positions: prev, remaining: Math.round(AUTO_LAYOUT_UNDO_MS / 1000) }
  layoutUndoTicker = setInterval(() => {
    const cur = layoutUndo.value
    if (!cur) return
    const remaining = cur.remaining - 1
    if (remaining <= 0) closeLayoutUndo()
    else layoutUndo.value = { ...cur, remaining }
  }, 1000)
  layoutUndoTimer = setTimeout(closeLayoutUndo, AUTO_LAYOUT_UNDO_MS)
}

async function onAutoLayout(): Promise<void> {
  if (autoLayoutBusy.value) return // 执行中防重复点击
  const prev = { ...(layout.current.value?.positions ?? {}) }
  if (Object.keys(prev).length === 0) return // 无手动位置：组件已置灰，这里兜底不发请求
  autoLayoutBusy.value = true
  try {
    await layout.reset()
  } finally {
    autoLayoutBusy.value = false
  }
  // 失败判定：存储层 reset 吞错落 offline（rt-layout-sync 离线浮层同源）；成功为 synced
  if (layout.syncState.value === 'offline') {
    restoreLayoutPositions(prev)
    toast.error(t('v2.routeTopology.autoLayoutFailed'))
    return
  }
  // S27-W1-DEF-2 口径沿用：自动排版是用户明确意图——落定后无视 mapTouched 强制补适应
  mapTouched.value = false
  refitAfterLayoutLands(true)
  openLayoutUndo(prev)
}

/** 撤销：执行前的全部手动位置原样写回（服务端 + 本机）+ 恢复本机视图（强制补适应回旧包围盒） */
function undoAutoLayout(): void {
  const snap = layoutUndo.value
  if (!snap) return
  closeLayoutUndo()
  restoreLayoutPositions(snap.positions)
  mapTouched.value = false
  refitAfterLayoutLands(true)
}

// ══ S27-W1（B/D）：节点右键菜单（执行与概览操作区共用 onRouteAction）══════════
// S29-U1：确认框出口随「重置布局」一并退役（删除/发布/下线的确认在 useRouteActions 内）

const menuOpen = ref(false)
const menuPos = ref({ x: 0, y: 0 })
const menuRouteId = ref<string | null>(null)
const menuSourceKey = ref<string | null>(null)

/** 菜单条目 = buildRouteMenu 过滤 visible（显隐矩阵与列表页逐项对齐，纯函数出自零件） */
const menuItems = computed<RouteMenuItem[]>(() => {
  const r = menuRouteId.value != null ? routeById.value.get(menuRouteId.value) : null
  return r ? buildRouteMenu(r, { canEdit: canEditRoutePerm.value }).filter((i) => i.visible) : []
})

/** 右键：仅路由节点且配置清单就绪才出菜单（网关 / 虚拟节点不出）；S28-U4b：两套菜单互斥 ——
 *  「＋」菜单开着先收（焦点随即由右键菜单第一项接管） */
function onNodeContextmenu(n: LaidNode, pos: { x: number; y: number }): void {
  if (n.kind === 'gateway' || n.routeId == null) return
  if (!routeById.value.has(n.routeId)) return
  if (addMenuOpen.value) onAddMenuClose()
  menuSourceKey.value = n.key
  menuRouteId.value = n.routeId
  menuPos.value = { x: pos.x, y: pos.y }
  menuOpen.value = true
}

/** 关闭（点外 / Esc / 选中后）→ 收菜单 + 焦点回来源节点（零件不负责回焦，页面兜） */
function onMenuClose(): void {
  if (!menuOpen.value) return
  menuOpen.value = false
  const key = menuSourceKey.value
  menuSourceKey.value = null
  if (!key) return
  void nextTick(() => {
    ;(document.querySelector(`[data-testid="topo-node-${key}"]`) as HTMLElement | null)?.focus()
  })
}

/** 菜单选中 → 派发动作（close 由 RouteNodeMenu 紧随 emit，onMenuClose 统一收口回焦） */
function onMenuSelect(key: string): void {
  const r = menuRouteId.value != null ? routeById.value.get(menuRouteId.value) : null
  if (!r) {
    onMenuClose()
    return
  }
  onRouteAction(key, r)
}

// ══ S27-W1（C/D）：右栏可折叠分栏 + 操作执行 ══════════════════════════════════
const secOpen = reactive({
  overview: true,
  conditions: true,
  predicates: true,
  filters: true,
  plugins: true
})

/** 概览面板数据源：选中路由的配置行（拓扑到了清单未到的窗口期为 null，面板暂缺） */
const selectedRoute = computed(() => (sel.value?.kind === 'route' ? routeById.value.get(sel.value.routeId) ?? null : null))

/** 选中路由的拓扑出边（作为 RouteConditionPanel 的降级数据源） */
const selectedRouteFallbackEdges = computed(() => {
  if (sel.value?.kind !== 'route') return []
  const rid = sel.value.routeId
  return topoEdges.value.filter((e) => e.source_id === rid)
})

/** 选中节点（路由或网关）的诊断告警列表 */
const selectedDiagnostics = computed<DiagnosticItem[]>(() => {
  if (sel.value?.kind === 'route') return diagnosticsByRoute.value[sel.value.routeId] ?? []
  if (sel.value?.kind === 'gateway') return globalDiagnostics.value
  return []
})

const selectedDiagHasError = computed(() =>
  selectedDiagnostics.value.some((d) => String(d.severity ?? '').toUpperCase() === 'ERROR')
)

function diagSeverityColor(sev?: string): 'danger' | 'warning' | 'gray' {
  const upper = String(sev ?? '').toUpperCase()
  if (upper === 'ERROR') return 'danger'
  if (upper === 'WARN') return 'warning'
  return 'gray'
}

// ── S27-W1（D）：单条路由动作（useRouteActions = 列表页同语义的确认 / toast / 撤销窗口）──
const routeActions = useRouteActions({
  canEdit: () => canEditRoutePerm.value,
  reload: reloadAll,
  // 发布成功 → 重启卡头同步 chip 轮询（S27-X1 起为 SyncStatusChip 的 expose；列表页 sync.start 同口径）
  restartSync: () => syncRef.value?.restartSync(),
  // 乐观移除唯一出口：先把节点从地图拿掉（撤销条期间不渲染）
  onRemoved: (id) => {
    removedIds.value.add(id)
    if (sel.value?.kind === 'route' && sel.value.routeId === id) {
      sel.value = { kind: 'gateway' }
    }
  },
  // 撤销 / 超时真删失败 → 节点放回
  onRestored: (id) => removedIds.value.delete(id)
})
const { undoEntries, isCommitting } = routeActions
/** 操作在途（真删 committing）：概览操作区与撤销钮禁用 */
const busy = isCommitting

/**
 * 动作分发（右键菜单 / 概览操作区共用）。导航类直接 push；执行类全走 useRouteActions
 *（确认 / toast / reload / restartSync 由它负责）；copy 成功后页面补一次重拉让副本上地图。
 */
function onRouteAction(key: string, row: RouteNode): void {
  const id = row.id
  switch (key) {
    case 'edit':
      selectRouteNode(id)
      secOpen.overview = true
      break
    case 'quickPublish':
      openPublishDialog(id, row.route_name)
      break
    case 'offline':
      void routeActions.offline(id).then((ok) => {
        if (ok) versionReloadKey.value += 1
      })
      break
    case 'copy':
      void routeActions.duplicate(id).then((ok) => {
        if (ok) reloadAll()
      })
      break
    case 'delete':
      void routeActions.remove(id, row.route_name)
      break
    default:
      break
  }
}

interface NormalizedDiffItem {
  field: string
  label: string
  type: 'ADDED' | 'REMOVED' | 'CHANGED'
  before: string | null
  after: string | null
}

interface NormalizedPublishDiff {
  isFirstPublish: boolean
  changes: NormalizedDiffItem[]
}

const publishDialog = reactive({
  open: false,
  id: '',
  name: '',
  desc: '',
  submitting: false,
  diffLoading: false,
  diff: null as NormalizedPublishDiff | null
})

function diffTypeColor(type: NormalizedDiffItem['type']): 'success' | 'danger' | 'warning' {
  if (type === 'ADDED') return 'success'
  if (type === 'REMOVED') return 'danger'
  return 'warning'
}

function diffTypeLabel(type: NormalizedDiffItem['type']): string {
  if (type === 'ADDED') return t('v2.publishDiff.added')
  if (type === 'REMOVED') return t('v2.publishDiff.removed')
  return t('v2.publishDiff.changed')
}

function openPublishDialog(id: string, name: string): void {
  publishDialog.id = id
  publishDialog.name = name || id
  publishDialog.desc = ''
  publishDialog.diff = null
  publishDialog.diffLoading = true
  publishDialog.open = true
  void loadPublishDiff(id)
}

async function loadPublishDiff(id: string): Promise<void> {
  try {
    const raw = (await getRoutePublishDiff(id)) as any
    if (publishDialog.id !== id || !publishDialog.open) return
    const isFirstPublish = Boolean(raw?.is_first_publish)
    const rawList = Array.isArray(raw?.changes) ? raw.changes : Array.isArray(raw?.fields) ? raw.fields : []
    const changes: NormalizedDiffItem[] = rawList.map((item: any) => {
      const before = item?.before !== undefined ? item.before : (item?.from ?? null)
      const after = item?.after !== undefined ? item.after : (item?.to ?? null)
      const rawType = String(item?.type ?? '').toUpperCase()
      const type: NormalizedDiffItem['type'] =
        rawType === 'ADDED' || rawType === 'REMOVED' || rawType === 'CHANGED'
          ? rawType
          : before == null && after != null
            ? 'ADDED'
            : before != null && after == null
              ? 'REMOVED'
              : 'CHANGED'
      return {
        field: String(item?.field ?? ''),
        label: String(item?.label ?? item?.field ?? ''),
        type,
        before: before == null ? null : String(before),
        after: after == null ? null : String(after)
      }
    })
    publishDialog.diff = { isFirstPublish, changes }
  } catch {
    if (publishDialog.id === id) publishDialog.diff = null
  } finally {
    if (publishDialog.id === id) publishDialog.diffLoading = false
  }
}

async function confirmPublishDialog(): Promise<void> {
  if (publishDialog.submitting || !publishDialog.id) return
  publishDialog.submitting = true
  try {
    const ok = await routeActions.quickPublish(publishDialog.id, publishDialog.name, publishDialog.desc, true)
    if (ok) {
      publishDialog.open = false
      versionReloadKey.value += 1
    }
  } finally {
    publishDialog.submitting = false
  }
}

/** 概览操作区（面板只 emit，路由恒为当前选中） */
function onOverviewAction(key: string): void {
  const r = selectedRoute.value
  if (r) onRouteAction(key, r)
}
</script>

<style scoped lang="scss">
/* 分发类型语义紫：与总览页同款收编（--app-secondary 第四色相档），页内保留 --ov-violet 别名
   ——TopologyGraph 的 is-dispatch 节点样式依赖页面根定义该别名（S26-F2 裁决②） */
.v2-route-topology {
  --ov-violet: var(--app-secondary);
  min-width: 0;
  flex: 1;
  display: flex;
  flex-direction: column;
  min-height: 0;
}

.v2-route-topology.is-full {
  display: flex;
  flex-direction: column;
}

/* —— 主栅格：桌面满屏两列（左画布吃满剩余视口 + 右 340px 属性栏，无嵌套 FcSection）—— */
.rt-grid {
  display: grid;
  grid-template-columns: minmax(0, 1fr) 340px;
  gap: 0;
  flex: 1;
  min-height: 0;
}
.rt-canvas-card {
  position: relative;
  min-width: 0;
  min-height: 0;
  display: flex;
  flex-direction: column;
  background: var(--app-bg-card);

  /* 拓扑页专属：地图吃掉卡头之外的剩余高度 */
  :deep(.topo-scroll) {
    flex: 1;
    min-height: 0;
  }
}
.rt-side {
  display: flex;
  flex-direction: column;
  gap: 12px;
  min-width: 0;
  min-height: 0;
  padding: 12px;
  background: var(--app-bg-card);
  border-left: 1px solid var(--app-separator);
  /* 桌面同高列内滚动（内容过长不把页面撑长）；自然流下高度自适应无效果 */
  overflow-y: auto;
}
.rt-card-h {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 8px;
  padding: 10px 16px;
  background: var(--app-bg-card);
  border-bottom: 1px solid var(--app-border-extra-light);

  b {
    font-size: 15px;
    font-weight: 600;
    color: var(--app-text-primary);
  }
}
/* S27-X1: hint + sync chip live in one right-aligned wrapper — desktop identical to the
   old hint-only margin-left:auto (pair flush right), narrow viewports wrap the pair as a
   whole to its own right-aligned line, and at extreme widths hint/chip wrap internally
   (justify-content keeps both flush right), never overlapping the title */
.rt-card-h-right {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  justify-content: flex-end;
  gap: 8px;
  min-width: 0;
  margin-left: auto;
}
.rt-card-hint {
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* S27-W1：工具条行（地图卡内、卡头之下）。S27-W1-D-2 起行内只有工具条——
   保存状态提示改为地图卡浮层（见下），行高不再随 pending/offline 抖动 */
.rt-toolbar-line {
  display: flex;
  align-items: flex-start;
  padding: 10px 16px 0;

  > :first-child {
    flex: 1;
    min-width: 0;
  }
}
/* S27-W1-D-2：布局保存状态浮层——卡内绝对定位（缩放工具条上方一行、右对齐），
   不占工具条行宽度、不引起任何布局位移；pointer-events:none 不挡地图手势；
   左下角撤销条与之互不相碰（撤销条 max-width min(420px,80%)，1000 宽下也到不了右缘） */
.rt-layout-sync {
  position: absolute;
  right: 12px;
  bottom: 46px;
  z-index: 5;
  padding: 3px 10px;
  font-size: 11px;
  color: var(--app-text-secondary);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-full);
  box-shadow: var(--app-shadow-sm);
  white-space: nowrap;
  pointer-events: none;
}

/* S27-W1：空状态（无任何路由）与首装骨架 */
.rt-empty {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 12px;
  padding: 32px 16px;
}
.rt-skeleton {
  padding: 16px;
}

/* #1 全链路演练结果卡片浮层（左下角，不遮挡工具条与右下缩放条） */
.rt-dryrun-overlay {
  position: absolute;
  left: 12px;
  bottom: 12px;
  z-index: 7;
  width: min(460px, calc(100% - 24px));
  max-height: 62%;
  overflow-y: auto;
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-lg);
}

/* #2 发布前变更对比区块（发布确认弹窗内） */
.rt-pub-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rt-pub-label {
  font-size: 12.5px;
  font-weight: 500;
  color: var(--app-text-secondary);
}
.rt-pub-diff {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 10px 12px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}
.rt-pub-diff-head {
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}
.rt-pub-diff-note {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12px;
  color: var(--app-text-secondary);

  &.is-info {
    color: var(--app-primary);
  }
}
.rt-spin {
  animation: rt-rotate 1s linear infinite;
}
@keyframes rt-rotate {
  from {
    transform: rotate(0deg);
  }
  to {
    transform: rotate(360deg);
  }
}
.rt-pub-diff-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-height: 220px;
  overflow-y: auto;
}
.rt-pub-diff-item {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  padding: 5px 8px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
  font-size: 12px;
}
.rt-pub-diff-label {
  font-weight: 500;
  color: var(--app-text-primary);
}
.rt-pub-diff-vals {
  display: inline-flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 4px;
  margin-left: auto;
  max-width: 100%;
}
.rt-pub-val {
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  font-size: 11.5px;
  padding: 1px 5px;
  border-radius: var(--app-radius-sm);
  word-break: break-all;

  &.is-before {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 10%, transparent);
    text-decoration: line-through;
  }
  &.is-after {
    color: var(--app-color-success-text);
    background: color-mix(in srgb, var(--app-color-success) 10%, transparent);
  }
}
.rt-pub-arrow {
  color: var(--app-text-tertiary);
}

/* S27-W1：删除撤销条 —— 地图卡底部浮层（列表页同语义；真删在途时撤销钮禁用） */
.rt-undo-bar {
  position: absolute;
  left: 12px;
  bottom: 12px;
  z-index: 6;
  display: flex;
  flex-direction: column;
  gap: 6px;
  max-width: min(420px, 80%);
}
.rt-undo-item {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 6px 10px;
  font-size: 12px;
  color: var(--app-text);
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
  box-shadow: var(--app-shadow-sm);
}
.rt-undo-countdown {
  color: var(--app-text-tertiary);
  font-variant-numeric: tabular-nums;
}

/* 右栏可折叠分栏（概览 / 分发条件 / 插件 / 过滤器） */
.rt-readonly-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 10px;
  font-size: 12px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-warning) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-warning) 35%, transparent);
  border-radius: var(--app-radius-md);
}
.rt-readonly-icon {
  flex: none;
}
.rt-readonly-text {
  flex: 1;
  min-width: 0;
  line-height: 1.4;
}
.rt-diag-panel {
  display: flex;
  flex-direction: column;
  gap: 8px;
  padding: 9px 10px;
  background: color-mix(in srgb, var(--app-color-warning) 8%, var(--app-bg-muted));
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  border-radius: var(--app-radius-md);
}
.rt-diag-head {
  display: flex;
  align-items: center;
  gap: 6px;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text-primary);
}
.rt-diag-title {
  flex: 1;
}
.rt-diag-list {
  list-style: none;
  margin: 0;
  padding: 0;
  display: flex;
  flex-direction: column;
  gap: 6px;
}
.rt-diag-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 7px 9px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-sm);
}
.rt-diag-item-top {
  display: flex;
  align-items: center;
  gap: 6px;
  flex-wrap: wrap;
}
.rt-diag-item-title {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-primary);
}
.rt-diag-item-detail {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.45;
  color: var(--app-text-secondary);
  word-break: break-word;
}
.rt-diag-item-suggestion {
  margin: 0;
  font-size: 11.5px;
  line-height: 1.45;
  color: var(--app-primary);
  word-break: break-word;
}
.rt-conn-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}
.rt-conn-summary {
  margin: 0;
  font-size: 12.5px;
  font-weight: 500;
  color: var(--app-text-primary);
}
.rt-conn-warn {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0;
  padding: 7px 10px;
  font-size: 11.5px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-warning) 12%, transparent);
  border-radius: var(--app-radius-md);
}
.rt-conn-row-2 {
  display: grid;
  grid-template-columns: 1fr 1fr;
  gap: 10px;
}
.rt-conn-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 0;
}
.rt-conn-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}
.rt-sections {
  display: flex;
  flex-direction: column;
  gap: 8px;
}
.rt-sec {
  display: flex;
  flex-direction: column;
  border-bottom: 1px solid var(--app-border-extra-light);
  padding-bottom: 8px;

  &:last-child {
    border-bottom: none;
    padding-bottom: 0;
  }
}
.rt-sec-head {
  display: flex;
  align-items: center;
  gap: 4px;
  width: 100%;
  padding: 6px 4px;
  font-size: 13px;
  font-weight: 600;
  color: var(--app-text);
  background: transparent;
  border: none;
  border-radius: var(--app-radius-sm);
  cursor: pointer;
  text-align: left;
  transition: background-color 0.15s ease;

  &:hover {
    background: var(--app-bg-muted);
  }
}
.rt-sec-title {
  flex: 1;
}
.rt-sec-body {
  padding: 6px 2px 4px;
}

/* S26-F3 追加 A：右栏占位态（未选中）——S26-F4b 起内含「配置插件链（共享段）」入口按钮 */
.rt-side-ph {
  flex: 1;
  display: flex;
  flex-direction: column;
  align-items: center;
  justify-content: center;
  gap: 8px;
  padding: 24px 16px;
  color: var(--app-text-tertiary);
  border: 1px dashed color-mix(in srgb, var(--app-border-strong) 45%, transparent);
  border-radius: var(--app-radius-lg);

  p {
    margin: 0;
    font-size: 12px;
    text-align: center;
  }
}

.rt-yml-pre {
  margin: 0;
  padding: 12px 14px;
  max-height: 62vh;
  overflow: auto;
  border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  font-size: 12px;
  line-height: 1.55;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-text-primary);
  white-space: pre;
}

/* 窄视口：侧栏下沉单列（选中后滚入视野由 selectRouteNode 负责）；占位态高度收小 */
@media (max-width: 1100px) {
  .rt-grid {
    grid-template-columns: 1fr;
  }
  .rt-side {
    overflow: visible;
  }
  .rt-side-ph {
    flex: none;
    min-height: 96px;
  }
}
</style>
