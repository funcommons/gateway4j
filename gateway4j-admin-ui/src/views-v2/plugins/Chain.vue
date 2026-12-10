<template>
  <div class="v2-chain" :class="{ 'is-editable': canWrite }" data-testid="chn-page">
    <FcSection>
      <!-- Page head: title + view tabs (data-active follows the active view; five lanes are never unmounted) -->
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
            <span class="scope-n">{{ sharedCount }}</span>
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

      <!-- S24-U2: placement semantics hint under the view switcher (shared-segment view only) —
           route-segment placements are configured per route in the route view -->
      <p v-if="scope === 'global'" class="scope-route-hint" data-testid="chn-scope-route-hint" role="note">{{ t('v2.chain.scopeRouteHint') }}</p>

      <!-- No two-stage save: enable/disable + sort persist immediately and reach the gateway via config sync -->
      <p class="sync-hint" role="note">
        <FcIcon name="ri-information-line" :size="13" />
        <span>{{ t('v2.chain.syncHint') }}</span>
      </p>
      <!-- Route view (S10b): picker (lazy first pull on view entry) + unselected empty state + join semantics note -->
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
        <!-- S13-U1: route-list failure inside route view is explicit with retry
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

      <!-- enable/disable / sort / placement failure bar (message passthrough) -->
      <div v-if="actionError" class="hint-banner is-error" data-testid="chn-action-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ actionError }}</span>
      </div>

      <FcSkeleton v-if="loading && !rowsLoaded" variant="text" :rows="6" />

      <!-- S24-U2: lanes follow the view — shared-segment view renders the shared lane + forward;
           route view renders all three with the shared lane locked read-only (valid chain:
           shared segment (not overridden) → route segment → forward) -->
      <div v-if="rowsLoaded" class="chain-scroll" data-testid="chn-scroll">
        <!-- S23-U1: single-chain onion hint above the lane diagram (request top-down, response
             bottom-up; shared first / route last; a route-segment placement overrides the shared
             one; a plugin that does not call downstream returns immediately) -->
        <p class="onion-hint" data-testid="chn-onion-hint" role="note">
          <FcIcon name="ri-arrow-up-down-line" :size="13" />
          <span>{{ t('v2.chain.onionHint') }}</span>
        </p>
        <!-- S13-U3: SCG filter strips at the true chain edges (engine fact: request-direction SCG
             route filters run before every plugin, response-direction after all of them). Pure
             display strips — no drag handlers, never a drop target. Route view with a selected
             route lists its real filters split by direction (direction-local chip order); shared
             view / no selection keeps the generic note only. -->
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

            <!-- Pluggable lane: header count includes disabled cards; the shared lane buckets disabled
                 cards to the tail, the binding lane keeps binding sort_order as-is (disabled never sink).
                 S14-1 + S24-U2: in the route view the shared lane renders locked — the ROOT testid stays
                 chn-lane-{key} in both views (existing E2E must not break on a view switch); the root
                 gains data-locked="true" and the lane HEADER carries chn-lane-locked-{key} next to the
                 lock icon. Locked lanes are read-only: no grip / no switch / no placement actions /
                 not draggable / no add slot. Shared cards overridden by this route carry the
                 chn-overridden-{rowId} tag + data-overridden="true" (S24-U2, C). -->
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
              <!-- S25-F1: the lane container owns the gaps between cards — dragover keeps cards'
                   gaps droppable while holding the last drop point (line stays continuous),
                   dragleave clears the point only on a real container exit, drop inside a gap
                   commits at that point. Card-level drop is .stop-ed so one release is handled
                   once. On locked / read-only / non-source lanes these handlers are no-ops
                   (onLaneDragOver and the card-level onDragOver skip preventDefault, so the
                   browser shows the no-drop cursor there and drop never fires).
                   S25-F1-FV2: a real container exit clears the drop POINT only — the source
                   state (dragFrom/dragLane) lives until drop/dragend, so the card stays faded
                   and re-entering the lane revives the line (excursion ≠ dead drag). -->
              <div
                class="lane-b"
                @dragover="onLaneDragOver(lane.key, $event)"
                @dragleave="onLaneDragLeave(lane.key, $event)"
                @drop="onLaneDrop(lane.key)"
              >
                <article
                  v-for="(card, i) in lane.cards"
                  :key="card.key"
                  class="pg"
                  :class="{ 'is-disabled': card.status === 'DISABLED', 'is-dragging': isDraggingCard(lane.key, i) }"
                  :data-state="card.status === 'DISABLED' ? 'disabled' : 'enabled'"
                  :data-dragging="isDraggingCard(lane.key, i) ? 'true' : undefined"
                  :data-testid="`chn-card-${card.id}`"
                  :data-overridden="isOverridden(card) ? 'true' : undefined"
                  :draggable="!lane.locked && canWrite ? 'true' : 'false'"
                  @dragstart="onDragStart(i, lane.key)"
                  @dragover="onDragOver(i, lane.key, $event)"
                  @drop.stop="onDrop(i, lane.key)"
                  @dragend="onDragEnd"
                >
                  <div class="pg-top">
                    <span v-if="canWrite && !lane.locked" class="pg-grip" aria-hidden="true">{{ t('v2.chain.dragGrip') }}</span>
                    <b class="pg-name" :title="card.name">{{ card.name }}</b>
                  </div>
                  <!-- S24-U3b: two-row card layout — row 1 (above) keeps grip + name only so the
                       name never gets squeezed to an ellipsis stub by tags/buttons; row 2 carries
                       badges + switch + actions and wraps when space runs out. Shared cards follow
                       the same rule. Narrow-viewport lane stacking (the 768px media query) is
                       unaffected. -->
                  <div class="pg-meta">
                    <FcTag color="gray" size="sm">{{ card.kind === 'shared' ? t('v2.chain.badgeGlobal') : t('v2.chain.badgeRoute') }}</FcTag>
                    <!-- S24-U2: stage badge from the placement row inline stages (shared lane) /
                         the builtin catalog stages (route lane, listBindings sends no stages);
                         empty / missing stages (custom plugins) render nothing -->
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
                    <!-- S24-U2 (C): overridden tag — this route binds the same definition, so the
                         route-segment placement wins (config and position); the shared card stays
                         read-only in the locked lane -->
                    <FcTag
                      v-if="isOverridden(card)"
                      color="warning"
                      size="sm"
                      :data-testid="`chn-overridden-${card.id}`"
                    >{{ t('v2.chain.overriddenTag') }}</FcTag>
                    <!-- S24-U2 (A): the enable/disable switch belongs to SHARED cards and edits the
                         underlying definition row (global total switch). Binding cards get Unbind
                         plus, when the underlying row is DISABLED, a one-way Enable: POST /v1/plugins
                         ignores the request status, so freshly created rows land DISABLED and this
                         page is the only place to turn them on. No "disable" here — disabling the
                         row would hit every route using it. Locked lanes render neither.
                         FcSwitch drops attrs (inheritAttrs:false): testid + click live on this
                         wrapper span -->
                    <span
                      v-if="canWrite && !lane.locked && card.kind === 'shared'"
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
                    <!-- S24-U2 (A/B): placement config — writes the position's binding_config
                         (override config); shared cards go through updateGlobalPlacement,
                         binding cards through updateBinding. Editable lanes only. -->
                    <FcButton
                      v-if="canWrite && !lane.locked"
                      variant="secondary"
                      size="sm"
                      class="pg-unbind"
                      :data-testid="`chn-placecfg-${card.id}`"
                      @click="openPlaceCfg(card)"
                    >{{ t('v2.chain.placeCfg') }}</FcButton>
                    <!-- S14-1/V-fix: binding-card Enable (one-way, no disable side — disabling the
                         underlying row would hit every route bound to it) -->
                    <FcButton
                      v-if="canWrite && !lane.locked && card.kind === 'binding' && card.status === 'DISABLED'"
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
                    <!-- S24-U2 (A): remove from shared segment — deletes ONLY the placement row,
                         the definition stays (confirm danger). Shared cards, editable lane only. -->
                    <FcButton
                      v-if="canWrite && !lane.locked && card.kind === 'shared'"
                      variant="secondary"
                      size="sm"
                      class="pg-unbind"
                      :data-testid="`chn-remove-${card.id}`"
                      @click="removeShared(card)"
                    >{{ t('v2.chain.removeShared') }}</FcButton>
                  </div>
                  <p v-if="isOverridden(card)" class="pg-overridden">{{ t('v2.chain.overriddenNote') }}</p>
                  <p v-if="statsText(card)" class="pg-stats" :data-testid="`chn-stats-${card.id}`">{{ statsText(card) }}</p>
                  <!-- S25-F1: drop-target line — rendered ONLY while this card is the current
                       drop point (absent from the DOM at rest, zero pixel change); data-pos
                       marks the side (before = top edge / after = bottom edge) and always
                       matches onDrop's real landing spot: the line is where the drop lands -->
                  <span
                    v-if="isDropTarget(lane.key, i)"
                    class="pg-drop-line"
                    :data-pos="dropPos"
                    :data-testid="`chn-drop-line-${card.id}`"
                    aria-hidden="true"
                  />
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

    <!-- Market: builtin types grouped by category (server category first, id-map fallback) + custom definition rows -->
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
            <!-- S14-1: the market is a catalog — the install button is gone (placing into the
                 shared segment happens via the shared lane picker); definitions already present
                 show an Installed tag and keep their Configure entry (P4a-1) -->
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

    <!-- S24-U2 (A/B): placement config dialog (chn-placecfg-dialog). Edits the POSITION's
         binding_config — an override on top of the definition config ({} = use the definition
         config as-is); the read-only block shows the backend-merged effective_config, refreshed
         after a successful save. Shared cards persist via updateGlobalPlacement(binding_id),
         binding cards via updateBinding(routeId, binding_id). Same FcDialog recipe as
         chn-cfg-dialog (SDK components only). -->
    <FcDialog v-model:open="placeCfgOpen" :title="t('v2.chain.placeCfgTitle', { name: placeCfgCard?.name ?? '' })" width="640px">
      <div v-if="placeCfgOpen && placeCfgCard" class="cfg-body" data-testid="chn-placecfg-dialog">
        <p class="placecfg-hint" role="note">{{ t('v2.chain.placeCfgHint') }}</p>
        <label class="placecfg-label" for="chn-placecfg-input">{{ t('v2.chain.placeCfgInput') }}</label>
        <FcInput
          v-model="placeCfgText"
          id="chn-placecfg-input"
          data-testid="chn-placecfg-input"
          type="textarea"
          :rows="6"
          :placeholder="t('v2.chain.placeCfgHint')"
        />
        <p v-if="placeCfgError" class="hint-banner is-error cfg-error" data-testid="chn-placecfg-error" role="alert">{{ placeCfgError }}</p>
        <div class="placecfg-effective">
          <b class="placecfg-effective-h">{{ t('v2.chain.placeCfgEffective') }}</b>
          <pre class="placecfg-effective-pre" data-testid="chn-placecfg-effective">{{ placeCfgEffective }}</pre>
        </div>
      </div>
      <template #footer>
        <FcButton variant="secondary" data-testid="chn-placecfg-cancel" @click="closePlaceCfg">{{ t('common.cancel') }}</FcButton>
        <FcButton variant="primary" :loading="placeCfgSaving" data-testid="chn-placecfg-save" @click="savePlaceCfg">{{ t('common.save') }}</FcButton>
      </template>
    </FcDialog>

    <!-- S24-U2 (D): lane add picker. Catalog = ALL builtin types + custom definition rows resolve
         through listPlugins. Per-item states follow the placement model (a definition can hold a
         shared-segment position AND route-segment positions at the same time):
         - shared lane / already placed          → greyed chn-pick-added-{id}
         - shared lane / definition elsewhere    → Add = placeGlobal(row PK) (even if bound to routes)
         - shared lane / no definition           → Add = createPlugin (no scope / sort_order) → placeGlobal
         - route lane / already bound            → greyed chn-pick-added-{id}
         - route lane / shared definition        → override flag (bind-overrides-shared) + bindPlugin
         - route lane / unbound definition       → Add = bindPlugin
         - route lane / no definition            → Add = createPlugin → bindPlugin
         The abolished mutual-exclusive scope states (global-tag / route-tag) must never render. -->
    <FcDialog v-model:open="pickerOpen" :title="t('v2.chain.addPickerTitle', { lane: pickerLaneLabel })" width="520px">
      <div v-if="pickerOpen" class="picker-body" data-testid="chn-add-picker">
        <!-- S24-U2: placement semantics + the fresh-row-is-disabled fact (POST /v1/plugins ignores
             the request status, new rows land DISABLED — enable them from the card) -->
        <p class="picker-scope-note" role="note">{{ t('v2.chain.pickScopeNote') }}</p>
        <p v-if="pickerItems.length === 0" class="picker-empty" role="status">{{ t('v2.chain.pickerEmpty') }}</p>
        <div v-else class="picker-list">
          <div
            v-for="item in pickerItems"
            :key="item.plugin_id"
            class="picker-row"
            :class="{ 'is-muted': pickerState(item) === 'added' }"
          >
            <div class="picker-main">
              <b class="picker-name" :title="item.plugin_name">{{ item.plugin_name }}</b>
              <span v-if="pickerState(item) === 'override'" class="pick-flag is-warn" :data-testid="`chn-pick-override-${item.plugin_id}`">
                <FcIcon name="ri-git-branch-line" :size="12" />
                <span>{{ t('v2.chain.pickOverrideTag') }}</span>
              </span>
              <span v-else-if="pickerState(item) === 'added'" class="pick-flag" :data-testid="`chn-pick-added-${item.plugin_id}`">
                <FcIcon name="ri-check-line" :size="12" />
                <span>{{ t('v2.chain.pickAdded') }}</span>
              </span>
            </div>
            <p v-if="item.description" class="picker-desc">{{ item.description }}</p>
            <div class="picker-act">
              <FcButton
                v-if="pickerState(item) !== 'added'"
                variant="secondary"
                size="sm"
                :disabled="pickerBusy"
                :data-testid="`chn-pick-${item.plugin_id}`"
                @click="pickBuiltin(item)"
              >{{ pickerState(item) === 'override' ? t('v2.chain.pickOverrideAdd') : t('v2.chain.pickAdd') }}</FcButton>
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
import { computed, onMounted, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRouter } from 'vue-router'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import { FcButton, FcDialog, FcIcon, FcInput, FcSection, FcSkeleton, FcSwitch, FcTag } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'
import {
  listGlobalChain, listPlugins, listBuiltinTypes, enablePlugin, disablePlugin, sortGlobalChain,
  placeGlobal, updateGlobalPlacement, removeGlobalPlacement, createPlugin, getRuntimeStatus,
  updatePlugin, deletePlugin, validateConfig, type PluginItem, type BuiltinTypeMeta, type SharedChainItem
} from '@/api/plugins'
import { listRoutes, listBindings, bindPlugin, unbindPlugin, updateBinding, sortRoutePlugins, type RouteNode } from '@/api/routes'
import { withTransientRetry } from '@/api/http'
import { definitionName, definitionArgs, partitionFiltersByDirection } from '@/views-v2/routes/scgModel'
import { getBuiltinCategory, BUILTIN_CATEGORIES, type BuiltinCategoryKey } from '@/views-v2/plugins/builtinCategories'

/**
 * S10a-C：v2 插件链（泳道 + 启停 + 排序 + 市场区 + runtime 徽标）。历史脉络：S10a-C 建页 →
 * S14-1 作用域隔离 → S23-U1 单链洋葱 → S24-U2 插件位置模型（本页现状口径）。
 *
 * S24-U2（契约 §16.7 插件位置模型）：行 = 定义；位置 = 放在哪——共享段（route_id IS NULL 的
 * 绑定行，对所有路由生效）或路由段（绑定到某条路由）。一条链 = 共享段（未被本路由覆盖的，
 * ENABLED 定义、sort 升序）→ 路由段（sort 升序）→ 转发；同一插件在路由段出现就覆盖共享段里的
 * 同名位置（配置与位置都以路由段为准，否则 logging / metrics 双跑）。位置的 binding_config =
 * 覆盖配置（{} = 全用定义配置；生效配置 = 定义配置 ‖ 位置覆盖配置，浅合并同名键覆盖）。
 * - 泳道三条：chn-lane-global（共享段，外→内）→ chn-lane-route（路由段，仅路由视图）→
 *   chn-lane-forward（静态转发卡）；共享段泳道 DISABLED 置灰排尾（状态分桶），路由泳道绑定
 *   sort_order 即权威序、停用【不】沉尾。
 * - 共享段取数 = listGlobalChain()（全状态含 DISABLED，sort 升序）；卡片从 SharedChainItem
 *   派生：卡片 testid = 定义行主键（item.plugin_id，chn-card/switch/enable/stage/runtime/stats
 *   全部同源），写接口参数 = 位置行 binding_id（placecfg/remove/sort）——两者刻意错位，传错即红。
 * - 阶段徽章 chn-stage-{id}：共享段卡直接用位置行内联 stages（B2b 下发；自定义 [] 不渲染），
 *   路由段卡仍按底层行 plugin_id 查目录（listBindings 不下发 stages）；缺口不造数。
 * - 位置配置 chn-placecfg-{rowId|bindingId}（chn-placecfg-dialog）：只写要覆盖的键（JSON 对象，
 *   留空 {} = 全用定义配置），只读区显示后端合并的生效配置（保存成功后重拉刷新）；共享段卡
 *   updateGlobalPlacement(binding_id)，路由段卡 updateBinding(routeId, binding_id)。
 * - 移出共享段 chn-remove-{rowId}：confirm(danger) → removeGlobalPlacement(binding_id)——只删
 *   位置行、定义保留；定义总开关 chn-switch-{rowId} = enable/disablePlugin(行主键) 不变。
 * - 被覆盖标记 chn-overridden-{rowId} + data-overridden="true"（路由视图）：本路由绑定了同名
 *   定义 → 共享段位置被覆盖，卡片加说明行；泳道仍是锁定的只读视图。
 * - 排序：共享段拖拽 → sortGlobalChain(binding_ids 全量提交)，失败 reload 回滚；路由段
 *   sortRoutePlugins 不变；竞态防护 = loadEpoch（丢弃过期响应，retry 挂起期间保持可点）。
 * - 定义行 = listPlugins() 全量一份（市场自定义行 / 已装判定 / 配置弹窗 / 选择器判态 /
 *   runtime 徽标与 stats 的类型 join 共用）；拉取失败静默保留上次结果（rows 状态未知不造数，
 *   不拖垮链路）；共享段列表失败才是整页错误条。
 * - 市场区 = listBuiltinTypes()（按 builtinCategories 分组，server category 优先、
 *   getBuiltinCategory 兜底）∪ 定义行的 JAR/GROOVY/GROUP 行；已装判定 = 定义行 plugin_id 比对；
 *   S14-1 起市场是目录——安装钮拆除，已装内置显示「已安装」tag（chn-mkt-installed-*）+
 *   「配置」保留；管理 = 跳 v2 编辑器 /v2/plugins/editor/{行主键}（P4a-1 深链反转，
 *   只读导航，不受 canEdit 限制）；已装内置卡「配置」= FcDialog + PluginDynamicForm +
 *   validateConfig 先行 + updatePlugin(行主键)（P4a-1）；自定义卡「删除」= confirm(danger)
 *   + deletePlugin(行主键) + reload（P4a-1）。
 * - runtime 徽标 = getRuntimeStatus()（items 按类型 plugin_id 接线；available=false 或接口异常
 *   静默降级无徽标不崩）；仅共享段 BUILTIN 卡渲染（JAR/GROOVY/GROUP 与数据面接线无关）。
 *
 * S10b-C：路由段视图（路由选择器 / 绑定泳道 / 绑定排序 / join 提示）。
 * - 惰性取数：进入路由视图才拉 listRoutes()；选中路由才发 listBindings(routeId)。
 * - 路由泳道卡序 = binding sort_order 升序、停用卡【不】沉尾（listBindings orderByAsc 即权威序，
 *   状态分桶会与 sortRoutePlugins 全量提交打架）——与共享段泳道状态分桶规则刻意相反。
 * - S14-1：绑定卡启停拆除（gw_route_plugin_binding 无 enabled 列，开关实际关的是底层定义行）
 *   → 路由卡改「解绑」= confirm(danger) → DELETE /v1/routes/{id}/plugins/{bindingId} → 重拉绑定；
 *   路由视图下共享段泳道灰显只读（chn-lane-locked-global，无把手/开关/位置操作/拖拽/添加，
 *   带锁标说明）；共享段视图只渲染 共享段/转发 两列（路由泳道按路由装配，归路由视图）。
 * - S24-U2 泳道选择器（chn-add-* 可点 → chn-add-picker）：目录全量；位置模型四态——
 *   共享段泳道：已在共享段 = 置灰「已添加」；定义存在（哪怕已绑路由）= placeGlobal(行主键)；
 *   无定义 = createPlugin（请求体不带 scope/sort_order）取行 id 再 placeGlobal。路由段泳道：
 *   已绑本路由 = 置灰「已添加」；定义在共享段未绑 = 「绑定即覆盖」态（chn-pick-override-*，
 *   按钮「绑定（覆盖共享段）」= bindPlugin）；定义存在未绑 = bindPlugin 直绑；无定义 =
 *   createPlugin 再 bindPlugin。旧的「全局/路由级互斥置灰」两态随位置模型废除。
 *   注意：POST /v1/plugins 忽略请求 status、新行一律落 DISABLED → 新添加的卡显示「已停用」，
 *   启用入口在卡片（共享段卡开关 / 路由卡 chn-enable-{binding_id}）。
 * - 绑定排序 = sortRoutePlugins(routeId, bindingIds) 全量提交；join 语义（有效链 = 共享段在前、
 *   路由段在后、同名覆盖；响应反向返回）由 chn-join-hint + routeJoinHint 文案钉住。
 * - scope 往返泳道不卸载；routeScopeWip 占位退场（键已随位置模型清理）。
 */

type ChainLaneKey = 'global' | 'route'
type LaneDefKey = ChainLaneKey | 'forward'

/**
 * 泳道卡视图模型（shared / binding 两类卡共用一套渲染）：
 * - shared：testid key = 定义行主键（SharedChainItem.plugin_id），targetId = 同值（启停参数），
 *   bindingId = 位置行 id（placecfg / remove / sort 参数）——行主键与位置 id 刻意错位，传错即红。
 * - binding：testid key = binding_id，targetId = binding.plugin_id（底层定义行主键，启停参数）。
 */
type LaneCard = {
  key: string
  /** testid key：shared = 定义行主键；binding = binding_id */
  id: string
  name: string
  status: 'ENABLED' | 'DISABLED'
  kind: 'shared' | 'binding'
  /** 启停 API 参数：底层 gw_plugin 定义行主键 */
  targetId: string
  /** 位置写接口参数（位置配置 / 移出共享段 / 共享段排序）：位置行 binding_id */
  bindingId: string
  /** 位置覆盖配置（binding_config，'{}' = 全用定义配置） */
  bindingConfig: string
  /** 生效配置（后端 effective_config；旧后端缺失 → undefined，位置配置弹窗不造数） */
  effectiveConfig?: string
  /** shared 卡：位置行内联 stages（自定义 → []）；binding 卡不带（查目录）→ null */
  stages: string[] | null
  /** binding 卡：阶段徽章查目录用的底层行 plugin_id（shared 卡已内联 → null） */
  stagePluginId: string | null
  /** shared 卡回引用（runtime 徽标 / stats 的定义行 join）；binding 卡不带 → 无（缺口不造数） */
  plugin: PluginItem | null
}

/** listBindings 实际返回行（S24 契约：{binding_id, route_id, plugin_id, plugin_name, sort_order,
 *  binding_config, effective_config}） */
type BindingRow = {
  binding_id: string
  route_id?: string
  plugin_id: string
  plugin_name?: string
  sort_order?: number | string
  binding_config?: string
  effective_config?: string
}

const { t } = useI18n()
const router = useRouter()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()

/** 泳道定义（S23-U1 单链：DOM 顺序 = 执行外→内序：共享段 → 路由段 → 转发） */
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

/** 共享段位置行（listGlobalChain 的 chain，含 DISABLED 定义，sort 升序） */
const sharedChain = ref<SharedChainItem[]>([])
/** 全量定义行（listPlugins 无过滤：市场 / 选择器判态 / runtime join 共用一份） */
const rows = ref<PluginItem[]>([])
const lanes = ref<Record<ChainLaneKey, LaneCard[]>>({ global: [], route: [] })
const builtinTypes = ref<BuiltinTypeMeta[]>([])

// ── S10b 路由视图状态（惰性取数：进视图才拉路由清单，选中路由才拉绑定）──────────
const scope = ref<'global' | 'route'>('global')
const routesLoaded = ref(false)
const routes = ref<RouteNode[]>([])
const routeSearch = ref('')
const selectedRouteId = ref('')
const bindings = ref<BindingRow[]>([])

let loadEpoch = 0
// ── S25-F1 拖拽态（改响应式：模板要渲染落点粗横线 + 原卡变淡，普通变量跟不上渲染）──
/** 来源卡下标（-1 = 无拖拽）与来源泳道（'' = 无拖拽） */
const dragFrom = ref(-1)
const dragLane = ref<ChainLaneKey | ''>('')
/** 当前落点：目标卡下标（-1 = 尚无落点 / 悬停自己 / 已清除） */
const dropAt = ref(-1)
/** 落点方位：下拖 = 目标卡下沿 after；上拖 = 目标卡上沿 before */
const dropPos = ref<'before' | 'after'>('after')

onMounted(() => {
  void reload()
  void loadRuntimeStatus()
  void loadBuiltinTypes()
})

/**
 * 取数（S24-U2）：共享段泳道 = listGlobalChain()——失败即整页错误条 + 泳道不渲染；
 * 定义行 = listPlugins() 全量——失败静默保留上次结果（rows 状态未知不造数，不拖垮链路）。
 * loadEpoch 防陈旧覆盖。
 */
async function reload() {
  const my = ++loadEpoch
  loading.value = true
  try {
    const [chainRes, pageRes] = await Promise.all([
      listGlobalChain(),
      listPlugins({ page: 1, pageSize: 200 }).catch(() => null)
    ])
    if (my !== loadEpoch) return
    sharedChain.value = chainRes?.chain ?? []
    if (pageRes) rows.value = pageRes?.records ?? []
    failed.value = false
    rowsLoaded.value = true
    rebuildLanes()
  } catch {
    if (my !== loadEpoch) return
    failed.value = true
    sharedChain.value = []
    rows.value = []
    lanes.value = { global: [], route: [] }
  } finally {
    if (my === loadEpoch) loading.value = false
  }
}

/** 定义行重拉（静默：失败保留上次结果；refreshRouteData 与选择器兜底共用） */
async function reloadRows() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    rows.value = page?.records ?? []
    rebuildLanes()
  } catch {
    // 定义行状态未知：保留上次结果，不造数
  }
}

/**
 * 泳道重建（共享段 + 绑定两路数据汇齐后统一派生，S24-U2 位置模型）：
 * - global：全部共享段位置（卡片 id = 定义行主键），ENABLED 按 sort_order 升序在前，
 *   DISABLED 置灰排尾；
 * - route：全部绑定行，binding sort_order 升序即权威序，停用卡【不】沉尾
 *   （绑定 sort_order 是每路由泳道的持久化序，状态分桶会与 sortRoutePlugins 全量提交打架）。
 */
function rebuildLanes() {
  const rowById = new Map(rows.value.map((r) => [r.id, r]))
  const toSharedCard = (item: SharedChainItem): LaneCard => ({
    key: `g-${item.plugin_id}`,
    // 卡片 testid = 定义行主键；写接口参数 = 位置行 binding_id（见 LaneCard 注）
    id: item.plugin_id,
    name: sharedCardName(item),
    status: item.plugin_status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
    kind: 'shared',
    targetId: item.plugin_id,
    bindingId: item.binding_id,
    bindingConfig: item.binding_config ?? '{}',
    effectiveConfig: item.effective_config,
    stages: Array.isArray(item.stages) ? item.stages : [],
    stagePluginId: null,
    plugin: rowById.get(item.plugin_id) ?? null
  })
  const bindingRank = (b: BindingRow) => (Number.isFinite(Number(b.sort_order)) ? Number(b.sort_order) : 0)
  const routeCards: LaneCard[] = [...bindings.value]
    .sort((a, b) => bindingRank(a) - bindingRank(b))
    .map((b) => ({
      key: `b-${b.binding_id}`,
      id: b.binding_id,
      // S23-U4：悬空绑定（底层定义行被物理删除）→ plugin_name 是空串（非 null），
      // `??` 兜不住 → 空白卡；空名一律回退「已删除插件 (#<行主键>)」占位
      name: bindingCardName(b),
      status: rowById.get(b.plugin_id)?.status === 'DISABLED' ? 'DISABLED' : 'ENABLED',
      kind: 'binding' as const,
      targetId: b.plugin_id,
      bindingId: b.binding_id,
      bindingConfig: b.binding_config ?? '{}',
      effectiveConfig: b.effective_config,
      stages: null,
      stagePluginId: rowById.get(b.plugin_id)?.plugin_id ?? null,
      plugin: null
    }))
  lanes.value = {
    global: orderLane(sharedChain.value).map(toSharedCard),
    route: routeCards
  }
}

/**
 * S23-U4：卡名兜底。列表行的 plugin_name 来自定义行 join——定义行被物理删除（悬空）时后端给
 * 空串（非 null，`??` 兜不住）→ 卡名空白；空名（含 null/undefined/纯空白）一律回退
 * 「已删除插件 (#<行主键>)」占位，绝不渲染空白卡（共享段悬空项后端已跳过，兜底保留）。
 */
function bindingCardName(b: BindingRow): string {
  const name = (b.plugin_name ?? '').trim()
  return name === '' ? t('v2.chain.deletedPlugin', { id: b.plugin_id }) : name
}

function sharedCardName(item: SharedChainItem): string {
  const name = (item.plugin_name ?? '').trim()
  return name === '' ? t('v2.chain.deletedPlugin', { id: item.plugin_id }) : name
}

// ── S10b：路由选择器（惰性首拉 + 客户端子串过滤）─────────────────────────
/** S17-U1 D-4：选择器选项 = 树全展平（父在前、子紧随父后）。子路由带链名「父 › 子」与
 *  层深（缩进用）——子路由（含唯一有路由段绑定的那些）从此可在路由视图操作。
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

/** S13-U1：路由视图的路由清单加载失败旗标（chn-routes-error + 重试） */
const routesLoadFailed = ref(false)

/** 进入路由视图：路由清单只在首次进入时拉取（共享段视图不发请求；失败 routesLoaded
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

/** 选中路由：拉绑定泳道（定义行已在 mount 时全量拉过，卡片状态 join 不缺源） */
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

async function refreshRouteData() {
  await Promise.all([reloadBindings(), reloadRows()])
}

/** 泳道序：ENABLED 按 sort_order 升序在前，DISABLED 置灰排尾（两桶各自按 sort_order 升序） */
function orderLane(list: SharedChainItem[]): SharedChainItem[] {
  const rank = (i: SharedChainItem) => (Number.isFinite(Number(i.sort_order)) ? Number(i.sort_order) : 0)
  const enabled = list.filter((i) => i.plugin_status !== 'DISABLED').sort((a, b) => rank(a) - rank(b))
  const disabled = list.filter((i) => i.plugin_status === 'DISABLED').sort((a, b) => rank(a) - rank(b))
  return [...enabled, ...disabled]
}

// ── S14-1：泳道锁定语义（路由视图下共享段泳道只读——视图 = 你在改哪一段）───────
const isLaneLocked = (laneKey: ChainLaneKey) => scope.value === 'route' && laneKey === 'global'
const isSharedLane = (laneKey: ChainLaneKey) => laneKey === 'global'

/**
 * S24-U2（C）：路由视图下，本路由绑定了同一定义（binding.plugin_id = 定义行主键）→
 * 共享段位置被覆盖（配置与位置都以路由段为准）。共享段视图恒 false（绑定数据不在场也不该标）。
 */
const isOverridden = (card: LaneCard) =>
  card.kind === 'shared' && scope.value === 'route' && bindings.value.some((b) => b.plugin_id === card.id)

// ── 模板泳道视图（forward 为标记位，v-else 分支的 key 已收窄为 ChainLaneKey）──
const laneViews = computed(() =>
  LANE_DEFS
    // S23-U1: 共享段视图只渲染 共享段/转发 —— 路由泳道按路由装配，归路由视图
    .filter((d) => scope.value === 'route' || d.key === 'forward' || d.key === 'global')
    .map((d) => {
      const locked = d.key !== 'forward' && isLaneLocked(d.key)
      if (d.key === 'forward') return { key: d.key, labelKey: d.labelKey, locked, cards: [] as LaneCard[] }
      return { key: d.key, labelKey: d.labelKey, locked, cards: lanes.value[d.key] }
    })
)

const sharedCount = computed(() => lanes.value.global.length)

// ── 卡片阶段徽章（共享段卡 = 位置行内联 stages；路由段卡 = 目录 stages 派生）──
/**
 * stages → 徽章文案：["PRE"] 前置 / ["POST"] 后置 / ["PRE","POST"] 前后（双向）。
 * 共享段卡直接读位置行 stages（S24-U2：B2b 内联下发，自定义 → [] 不渲染）；路由段卡按底层行
 * plugin_id 查目录（listBindings 不下发 stages）；查不到 / 空数组返回 null。
 */
function stageBadge(card: LaneCard): string | null {
  const stages: unknown = card.kind === 'shared'
    ? card.stages
    : builtinTypes.value.find((b) => b.plugin_id === card.stagePluginId)?.stages
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  // 缺口不造数：非 PRE/POST 形态（如运行态目录异常下发 ["AROUND"]）不渲染，而非误标「后置」
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}

// ── S13-U3：泳道标出 SCG 过滤器真实位置（请求方向 SCG 路由过滤器
//    先于一切插件执行，响应方向晚于一切插件）────────────────────────────────
/** 当前选中路由（仅路由视图；共享段视图 / 未选路由 → null = 细条只出通用说明）。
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

/** 数据面徽标：仅共享段 BUILTIN 卡与接线有关（定义行 join 取类型键；绑定行不带接线数据）；
 *  未知 → 未接线（Builtin.vue 先例） */
function runtimeBadge(card: LaneCard): 'wired' | 'unwired' | 'none' {
  if (card.kind !== 'shared' || !card.plugin) return 'none'
  if (card.plugin.plugin_type !== 'BUILTIN') return 'none'
  if (!runtimeAvailable.value) return 'none'
  return runtimeMap.value[card.plugin.plugin_id]?.registered ? 'wired' : 'unwired'
}

/** 执行计数：Long→String 契约下按字符串原样直出（不千分位）；引擎未上报 → 不渲染 */
function statsText(card: LaneCard): string | null {
  if (card.kind !== 'shared' || !card.plugin) return null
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

// ── 市场区：内置按 category 分组 + 自定义定义行 ────────────────────────────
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

/** 自定义行 = 定义行的 JAR/GROOVY/GROUP（BUILTIN 之外），与泳道共用一次取数 */
const customRows = computed(() => rows.value.filter((p) => p.plugin_type && p.plugin_type !== 'BUILTIN'))

const installedIds = computed(() => new Set(rows.value.map((p) => p.plugin_id)))
const isInstalled = (pluginId: string) => installedIds.value.has(pluginId)

// ── 写操作：定义启停（共享段卡）/ 解绑·启用（路由卡）/ 移出共享段 / 排序 ─────
/**
 * 定义总开关（共享段卡独有：开关改的是 gw_plugin 定义行，对其所有位置生效）：
 * disable 需 confirm(danger)，enable 直接；失败 → action-error。参数 = card.targetId
 * （定义行主键）。成功后重拉共享段 + 定义行。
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
 * status（实体缺省 DISABLED）→ 选择器新建的定义一律「已停用」，路由卡又没有开关 → 本页给
 * 「启用」= enablePlugin(定义行主键 card.targetId) → refreshRouteData()。不提供「停用」：
 * 停用定义行会波及它的全部位置，要停请解绑或到共享段视图关总开关。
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

/**
 * S24-U2（A）：移出共享段 = confirm(danger) → DELETE /v1/plugins/global-chain/{bindingId}
 * （card.bindingId = 位置行 id，非定义行主键）→ 重拉共享段。只删位置、定义保留；拒绝/失败
 * 不落库（失败 reload 回滚 + chn-action-error）。
 */
async function removeShared(card: LaneCard) {
  if (!canEdit('plugin')) return
  const ok = await confirm({
    variant: 'danger',
    title: t('v2.chain.removeSharedConfirmTitle'),
    content: t('v2.chain.removeSharedConfirmText')
  })
  if (!ok) return
  actionError.value = ''
  try {
    await removeGlobalPlacement(card.bindingId)
    await reload()
  } catch (e: any) {
    const msg = e?.message || t('v2.chain.actionFailed')
    await reload()
    actionError.value = msg
  }
}

// ── S24-U2（A/B）：位置配置弹窗（覆盖配置 JSON + 生效配置只读）────────────────
const placeCfgOpen = ref(false)
const placeCfgCard = ref<LaneCard | null>(null)
const placeCfgText = ref('')
const placeCfgSaving = ref(false)
const placeCfgError = ref('')
/** 生效配置展示值（打开 = 位置行 effective_config；保存成功后从重拉结果刷新） */
const placeCfgEffective = ref('')

function openPlaceCfg(card: LaneCard) {
  if (!canEdit('plugin')) return
  placeCfgCard.value = card
  placeCfgText.value = card.bindingConfig ?? ''
  placeCfgEffective.value = card.effectiveConfig ?? ''
  placeCfgError.value = ''
  placeCfgOpen.value = true
}

function closePlaceCfg() {
  placeCfgOpen.value = false
  placeCfgCard.value = null
  placeCfgError.value = ''
}

/** 覆盖配置校验：空文本 = {}（全用定义配置）；其余必须 JSON.parse 出普通对象（数组/标量/null 不行） */
function parsePlacementConfig(text: string): { ok: true; value: string } | { ok: false } {
  const trimmed = text.trim()
  if (trimmed === '') return { ok: true, value: '{}' }
  try {
    const parsed = JSON.parse(trimmed)
    if (parsed === null || typeof parsed !== 'object' || Array.isArray(parsed)) return { ok: false }
    return { ok: true, value: trimmed }
  } catch {
    return { ok: false }
  }
}

/** S24-U3b：输入即校验（watch 配置文本）——非法 JSON / 非对象立刻出 placecfg-error，合法即清除
 *  （实播打回：输入 [] 后不点保存没有任何提示）。保存守卫（savePlaceCfg 校验先行）保留；
 *  弹窗关着不动错误位，写接口失败落下的 e.message 只在文本变化时才被覆盖。 */
watch(placeCfgText, (text) => {
  if (!placeCfgOpen.value) return
  placeCfgError.value = parsePlacementConfig(text).ok ? '' : t('v2.chain.placeCfgInvalid')
})

/** 重拉后的数据里按 binding_id 定位位置行（共享段 / 路由段各回各的源） */
function findPlacement(kind: 'shared' | 'binding', bindingId: string): { binding: string; effective?: string } | null {
  if (kind === 'shared') {
    const item = sharedChain.value.find((i) => i.binding_id === bindingId)
    return item ? { binding: item.binding_config ?? '{}', effective: item.effective_config } : null
  }
  const b = bindings.value.find((x) => x.binding_id === bindingId)
  return b ? { binding: b.binding_config ?? '{}', effective: b.effective_config } : null
}

/**
 * 保存（S24-U2）：覆盖配置校验先行（非 JSON 对象 → placecfg-error 不落库）；
 * 共享段卡 → updateGlobalPlacement(binding_id, { binding_config })，路由段卡 →
 * updateBinding(routeId, binding_id, { binding_config })。成功后重拉并按 binding_id 回读
 * 生效配置刷新只读区（弹窗保持打开；位置行已被并发移出 → 弹窗退场）；失败 → placecfg-error
 * + 弹窗保持、不重拉。
 */
async function savePlaceCfg() {
  if (!canEdit('plugin') || !placeCfgCard.value || placeCfgSaving.value) return
  const parsed = parsePlacementConfig(placeCfgText.value)
  if (!parsed.ok) {
    placeCfgError.value = t('v2.chain.placeCfgInvalid')
    return
  }
  const card = placeCfgCard.value
  placeCfgSaving.value = true
  placeCfgError.value = ''
  try {
    if (card.kind === 'shared') {
      await updateGlobalPlacement(card.bindingId, { binding_config: parsed.value })
      await reload()
    } else {
      if (!selectedRouteId.value) throw new Error(t('v2.chain.actionFailed'))
      await updateBinding(selectedRouteId.value, card.bindingId, { binding_config: parsed.value })
      await reloadBindings()
    }
    const fresh = findPlacement(card.kind, card.bindingId)
    if (!fresh) {
      closePlaceCfg()
      return
    }
    placeCfgEffective.value = fresh.effective ?? ''
    placeCfgCard.value = { ...card, bindingConfig: fresh.binding }
    placeCfgText.value = fresh.binding
  } catch (e: any) {
    placeCfgError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    placeCfgSaving.value = false
  }
}

// ── S14-1 + S24-U2：泳道「从市场添加」选择器（目录全量 + 位置模型四态）────────
const pickerOpen = ref(false)
const pickerLane = ref<ChainLaneKey>('global')
const pickerBusy = ref(false)

const pickerLaneLabel = computed(() => {
  const d = LANE_DEFS.find((x) => x.key === pickerLane.value)
  return d ? t(d.labelKey) : ''
})

/** 目录 = 内置类型全量 */
const pickerItems = computed(() => builtinTypes.value)

/** 共享段已放置的定义行主键集合（判态数据源：listGlobalChain 结果，两视图 mount 即已加载） */
const sharedIds = computed(() => new Set(sharedChain.value.map((i) => i.plugin_id)))
const defByPluginId = (typeId: string) => rows.value.find((r) => r.plugin_id === typeId)

/** 选择器态：none=可添加 / added=已在本泳道置灰 / override=共享段定义未绑本路由（绑定即覆盖，可点） */
type PickState = 'none' | 'added' | 'override'

function pickerState(item: BuiltinTypeMeta): PickState {
  const row = defByPluginId(item.plugin_id)
  if (isSharedLane(pickerLane.value)) {
    // 共享段泳道：已在共享段 → 置灰；其余（定义存在哪怕已绑路由 / 无定义）→ 都可放置
    return row && sharedIds.value.has(row.id) ? 'added' : 'none'
  }
  // 路由段泳道：已绑本路由 → 置灰；定义在共享段未绑 → 「绑定即覆盖」；其余可绑
  if (row) {
    if (bindings.value.some((b) => b.plugin_id === row.id)) return 'added'
    if (sharedIds.value.has(row.id)) return 'override'
  }
  return 'none'
}

function openAddPicker(laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || isLaneLocked(laneKey)) return
  pickerLane.value = laneKey
  pickerOpen.value = true
}

function closePicker() {
  pickerOpen.value = false
}

/**
 * 确保定义行存在并返回其行主键：已有定义直接用；无定义先 createPlugin（S24-U2：请求体不带
 * scope/sort_order——scope 退场，位置由 placeGlobal/bindPlugin 决定）。createPlugin 返回经
 * axios 信封归一，行 id 取 res.data.id（兜底 res.id；再兜底重拉后按 plugin_id 找定义行）。
 */
async function ensureDefinitionRow(item: BuiltinTypeMeta): Promise<string> {
  const existing = defByPluginId(item.plugin_id)
  if (existing) return existing.id
  const res: any = await createPlugin({
    plugin_id: item.plugin_id,
    plugin_name: item.plugin_name,
    plugin_type: 'BUILTIN',
    status: 'ENABLED',
    config: '{}'
  })
  const newId = res?.data?.id ?? res?.id
  if (newId) return String(newId)
  // 返回形状未知：重拉全量定义行按 plugin_id 兜底定位
  await reloadRows()
  const row = defByPluginId(item.plugin_id)
  if (!row) throw new Error(t('v2.chain.actionFailed'))
  return row.id
}

/**
 * 选择器「添加」·共享段泳道：placeGlobal(定义行主键)——后端契约：已在该段 → 10402；
 * 定义不存在 → 10608（S24-U4 纠错，ADR-018 口径：领域 not-found 归 106xx）。成功后
 * reload 落泳道；失败 action-error，弹窗保持。
 */
async function placeShared(item: BuiltinTypeMeta) {
  const rowId = await ensureDefinitionRow(item)
  await placeGlobal(rowId)
  await reload()
}

/**
 * 选择器「添加 / 绑定（覆盖共享段）」·路由段泳道：bindPlugin(routeId, { plugin_id: 行主键,
 * binding_config: '{}' })——S24-U2：任何定义都可绑（含已在共享段的，绑定即覆盖）。未选路由
 * 时不发请求（给出既有指引文案）。成功后重拉绑定 + 定义行；失败 action-error，弹窗保持。
 */
async function bindFromPicker(item: BuiltinTypeMeta) {
  if (!selectedRouteId.value) {
    actionError.value = t('v2.chain.routeSelectEmpty')
    return
  }
  const rowId = await ensureDefinitionRow(item)
  await bindPlugin(selectedRouteId.value, { plugin_id: rowId, binding_config: '{}' })
  await refreshRouteData()
}

async function pickBuiltin(item: BuiltinTypeMeta) {
  if (!canEdit('plugin') || pickerBusy.value) return
  pickerBusy.value = true
  actionError.value = ''
  try {
    if (isSharedLane(pickerLane.value)) await placeShared(item)
    else await bindFromPicker(item)
    pickerOpen.value = false
  } catch (e: any) {
    actionError.value = e?.message || t('v2.chain.actionFailed')
  } finally {
    pickerBusy.value = false
  }
}

/** 共享段同 lane reorder → sortGlobalChain(binding_ids 全 lane 全量)；失败 reload 回滚 + 错误条 */
async function saveSort(bindingIds: string[]) {
  if (!canEdit('plugin')) return
  actionError.value = ''
  try {
    await sortGlobalChain(bindingIds)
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
// S25-F1：拖拽进行中在「插入点」渲染粗横线（chn-drop-line-{id}），线与 onDrop 的真实
// 落点严格一致 —— 线在哪，松手就落哪。落点语义（splice 规则）不变：往下拖（dragFrom <
// index）落目标卡之后（线 = after 卡下沿）；往上拖落之前（线 = before 卡上沿）。

/** 清拖拽态（落点 + 来源）：dragend / drop / 离开泳道共用 */
function clearDrag() {
  dragFrom.value = -1
  dragLane.value = ''
  dropAt.value = -1
  dropPos.value = 'after'
}

function onDragStart(index: number, laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || isLaneLocked(laneKey)) return
  dragFrom.value = index
  dragLane.value = laneKey
  dropAt.value = -1 // S25-F1：起拖无落点，等 dragover 记录
}

/**
 * S25-F1：卡片 dragover —— 记录当前落点；悬停自己 = 无落点（线消失）。
 * S25-F1-FV2：preventDefault 移入处理器、只对来源泳道生效 —— 锁定 / 只读 / 非来源泳道的卡
 * 不再示「可落」光标（与泳道级口径一致），drop 也不会在这些卡上触发。
 */
function onDragOver(index: number, laneKey: ChainLaneKey, event: DragEvent) {
  if (!canEdit('plugin') || isLaneLocked(laneKey) || dragLane.value !== laneKey || dragFrom.value === -1) return
  event.preventDefault()
  if (index === dragFrom.value) {
    dropAt.value = -1
    return
  }
  dropAt.value = index
  dropPos.value = dragFrom.value < index ? 'after' : 'before'
}

/** S25-F1 模板判定：原卡（拖拽中变淡 data-dragging / is-dragging） */
const isDraggingCard = (laneKey: ChainLaneKey, index: number) => dragLane.value === laneKey && dragFrom.value === index
/** S25-F1 模板判定：本卡是当前落点（卡内渲染粗横线） */
const isDropTarget = (laneKey: ChainLaneKey, index: number) => dragLane.value === laneKey && dropAt.value === index

function onDrop(index: number, laneKey: ChainLaneKey) {
  if (!canEdit('plugin') || dragLane.value !== laneKey || dragFrom.value === -1 || dragFrom.value === index) {
    clearDrag()
    return
  }
  const list = [...lanes.value[laneKey]]
  const [moved] = list.splice(dragFrom.value, 1)
  list.splice(index, 0, moved)
  lanes.value = { ...lanes.value, [laneKey]: list }
  clearDrag()
  if (laneKey === 'route') {
    void saveBindingSort(list.map((c) => c.id))
  } else {
    // S24-U2：共享段排序提交 binding_ids（位置行 id），不是定义行主键
    void saveSort(list.map((c) => c.bindingId))
  }
}

/**
 * S25-F1：泳道容器 dragover —— 让「卡片之间的间隙」可落（preventDefault 后 drop 才会触发）
 * 且落点保持上一个（线连续）；锁定 / 只读 / 非来源泳道不 preventDefault（浏览器自然显示
 * 「不可落」，drop 也不会在此触发，处理器等于不生效）。
 */
function onLaneDragOver(laneKey: ChainLaneKey, event: Event) {
  if (!canEdit('plugin') || isLaneLocked(laneKey) || dragLane.value !== laneKey) return
  event.preventDefault()
}

/**
 * S25-F1：dragleave 在光标进出卡片子元素时也会触发（经典坑）—— relatedTarget 仍在泳道
 * 容器内 = 内部移动，不清落点（线保持上一个）；真离开容器（relatedTarget 为空 / 在容器外）
 * 只清落点（线消失）。
 * S25-F1-FV2：来源态（dragFrom / dragLane）保留到 drop / dragend 才清 —— 拖拽中途越界
 * （泳道头 / 别的泳道 / 页头）原卡保持变淡（拖拽确实还在进行），回到来源泳道悬停卡线复活
 * 且松手照常按线提交（旧径语义，不再是「越界即拖拽报废」）；停在间隙无线，松手不提交
 * （onLaneDrop 的 dropAt=-1 分支）。
 */
function onLaneDragLeave(laneKey: ChainLaneKey, event: DragEvent) {
  if (dragLane.value !== laneKey) return
  const container = event.currentTarget as Node | null
  const to = event.relatedTarget
  if (container && to && container.contains(to as Node)) return
  dropAt.value = -1
}

/** S25-F1：间隙松手 → 用当前落点提交（线在哪落哪）；无有效落点只清态 */
function onLaneDrop(laneKey: ChainLaneKey) {
  if (dropAt.value === -1) {
    clearDrag()
    return
  }
  onDrop(dropAt.value, laneKey)
}

function onDragEnd() {
  clearDrag()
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

/** 打开配置弹窗：按内置类型的 plugin_id 找定义行（行主键落库用），config 解析失败兜底 {} */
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

/* —— 视图 tab（chips 配方，data-active 驱动激活态；S10a 恒激活共享段）—— */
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

/* —— 同步语义提示 / 路由段提示 —— */
.sync-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: 0 0 12px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* S14-1: 视图切换器下的语义提示句（共享段视图） */
.scope-route-hint {
  display: flex;
  align-items: center;
  gap: 6px;
  margin: -6px 0 12px;
  font-size: 11.5px;
  color: var(--app-text-tertiary);
}

/* —— S10b 路由视图：选择器 + 未选空态 + join 提示 —— */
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
      路由视图 grid 三列（共享段 / 路由段 / 转发），共享段视图两列（共享段 / 转发）—— */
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

/* —— S14-1：锁定泳道（路由视图下的共享段泳道，只读）—— */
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

/* —— 插件卡：停用置灰排尾（视觉 + data-state 双通道）；被覆盖卡（路由视图）说明行 —— */
.pg {
  /* S25-F1：落点粗横线（.pg-drop-line）的定位锚 */
  position: relative;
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

/* —— S25-F1：拖拽目标落点粗横线（仅拖拽进行中的落点卡渲染，静止页面无此元素；
       absolute 定位不引起布局抖动，与卡片边缘对齐、主色 token 配淡光晕）—— */
.pg.is-dragging {
  /* 被拖原卡变淡：分清「谁在动、落在哪」（原生拖影是 dragstart 快照，不受影响）。
     仅拖拽瞬态存在，不参与静态页的 axe 对比度扫描 */
  opacity: 0.5;
}

.pg-drop-line {
  position: absolute;
  right: 0;
  left: 0;
  height: 4px;
  border-radius: var(--app-radius-full);
  background: var(--app-primary);
  /* 淡同色光晕：主色低透明外圈，light / dark 下都以主色提亮，不新造颜色 */
  box-shadow: 0 0 0 3px color-mix(in srgb, var(--app-primary) 20%, transparent);
  pointer-events: none;
  animation: pg-drop-line-in 120ms ease-out;
  /* 落点方位：.lane-b 卡间距 8px（gap），线 4px 居中间隙 → 探出卡外 7px（绝对定位以
     padding 盒为参照，此处含卡片 1px 边框补偿）；首卡前 / 末卡后落在 .lane-b 的 10px
     padding 内，泳道无 overflow 裁切 */
  &[data-pos='after'] {
    bottom: -7px;
  }

  &[data-pos='before'] {
    top: -7px;
  }
}

@keyframes pg-drop-line-in {
  from {
    opacity: 0;
  }

  to {
    opacity: 1;
  }
}

.pg-top {
  display: flex;
  align-items: center;
  /* S24-U3b：两行布局后本行只剩把手 + 名称（wrap 仅留作极窄兜底，正常恒一行）。
     历史注（S21-F8 R5-2）：路由卡多钮并排放不下曾溢出卡右缘被 lane-b-forward 背景盖住
     → 真实点击落空；现钮已折到 .pg-meta 行，该溢出路径结构性消除。 */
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
  /* S24-U3b：最小可读宽度（实播验收「限流插件」四字完整可见）；名称行独占一行，
     正常宽度下远够 4em，此处只兜住极端挤压 */
  min-width: 4em;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 12.5px;
  font-weight: 600;
  color: var(--app-text);
}

/* S24-U3b：第二行 = 段徽章 + 阶段 / 停用 / 接线 / 被覆盖标签 + 开关 + 操作钮；
   空间不足折行（row-gap 压层高），首钮吃 auto 边距推到行右缘（沿旧单行观感） */
.pg-meta {
  display: flex;
  align-items: center;
  flex-wrap: wrap;
  gap: 6px;
  row-gap: 4px;
  margin-top: 6px;
}

.pg-switch {
  flex: none;
  display: inline-flex;
  align-items: center;
  cursor: pointer;
}

.pg-overridden {
  margin: 7px 0 0;
  padding-top: 7px;
  border-top: 1px dashed var(--app-border-extra-light);
  font-size: 11px;
  line-height: 1.5;
  color: var(--app-color-warning-text, var(--app-text-secondary));
}

.pg-stats {
  margin: 7px 0 0;
  padding-top: 7px;
  border-top: 1px dashed var(--app-border-extra-light);
  font-size: 11px;
  color: var(--app-text-secondary);
  font-variant-numeric: tabular-nums;
}

/* S14-1: 卡片右侧操作钮（位置配置 / 启用 / 解绑 / 移出共享段，同配方复用） */
.pg-unbind {
  flex: none;
  margin-left: auto;
}

/* 同卡多钮：只有首个钮吃 auto 边距，其余贴随其后 */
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

  /* S24-U2：「绑定即覆盖」态用警示色（可点，区别于置灰「已添加」） */
  &.is-warn {
    color: var(--app-color-warning-text, var(--app-text-secondary));
    background: color-mix(in srgb, var(--app-color-warning) 14%, var(--app-bg-muted));
  }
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

/* —— S24-U2：位置配置弹窗（覆盖配置 JSON + 生效配置只读，同 cfg-body 配方）—— */
.placecfg-hint {
  margin: 0;
  padding: 8px 10px;
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
}

.placecfg-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.placecfg-effective {
  display: flex;
  flex-direction: column;
  gap: 6px;
}

.placecfg-effective-h {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

.placecfg-effective-pre {
  margin: 0;
  padding: 8px 10px;
  max-height: 180px;
  overflow: auto;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  font-size: 11.5px;
  line-height: 1.6;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-md);
  white-space: pre-wrap;
  word-break: break-all;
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
