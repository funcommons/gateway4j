<template>
  <div class="v2-debug" data-testid="dbg-page">
    <!-- 只读门禁：canEdit('route')=false → 表单/警示/历史全退场，仅留只读提示 -->
    <FcSection v-if="!canWrite">
      <p class="dbg-readonly" data-testid="dbg-readonly" role="note">
        <FcIcon name="ri-lock-line" :size="14" />
        <span>{{ t('v2.debug.readonly') }}</span>
      </p>
    </FcSection>

    <template v-else>
      <!-- S13-U6：模式横幅二选一——只预测无副作用（说明句），真实回放才挂常驻警示 -->
      <div v-if="isSim" class="dbg-sim-note" data-testid="dbg-sim-note" role="note">
        <FcIcon name="ri-flask-line" :size="15" />
        <b>{{ t('v2.debug.modeSim') }}</b>
        <span>{{ t('v2.debug.simNote') }}</span>
      </div>
      <div v-else class="dbg-warning" data-testid="dbg-warning" role="alert">
        <FcIcon name="ri-alert-line" :size="15" />
        <b>{{ t('v2.debug.warningTitle') }}</b>
        <span>{{ t('v2.debug.warning') }}</span>
      </div>

      <!-- 请求构造卡 -->
      <FcSection>
        <div class="dbg-form" data-testid="dbg-form">
          <div class="dbg-form-head">
            <h2 class="dbg-card-title">{{ t('v2.debug.formTitle') }}</h2>
            <!-- S13-U6：模式切换（dbg-mode-sim 只预测 / dbg-mode-replay 真实回放；aria-pressed 钉激活态） -->
            <div class="dbg-mode" data-testid="dbg-mode" role="group" :aria-label="t('v2.debug.modeLabel')">
              <button type="button" class="dbg-mode-btn" data-testid="dbg-mode-sim"
                :class="{ 'is-active': isSim }" :aria-pressed="isSim ? 'true' : 'false'"
                @click="switchMode('sim')">
                {{ t('v2.debug.modeSim') }}
              </button>
              <button type="button" class="dbg-mode-btn" data-testid="dbg-mode-replay"
                :class="{ 'is-active': !isSim }" :aria-pressed="!isSim ? 'true' : 'false'"
                @click="switchMode('replay')">
                {{ t('v2.debug.modeReplay') }}
              </button>
            </div>
          </div>
          <div class="dbg-line">
            <select v-model="method" class="dbg-method" data-testid="dbg-method" :aria-label="t('v2.debug.method')">
              <option v-for="m in METHODS" :key="m" :value="m">{{ m }}</option>
            </select>
            <div class="dbg-path-wrap">
              <FcInput v-model="path" data-testid="dbg-path" size="small" :placeholder="t('v2.debug.pathPlaceholder')"
                :error="pathError || undefined" :aria-label="t('v2.debug.path')" />
              <p v-if="pathError" class="dbg-path-error" data-testid="dbg-path-error" role="alert">{{ pathError }}</p>
            </div>
          </div>

          <!-- S13-U6：候选草稿胶囊（query.candidate 预填；预测请求自动携带；✎ 清除） -->
          <p v-if="candidateName !== null" class="dbg-candidate" data-testid="dbg-candidate" role="status">
            <FcIcon name="ri-draft-line" :size="13" />
            <span>{{ candidateLine }}</span>
            <button type="button" class="dbg-candidate-clear" data-testid="dbg-candidate-clear"
              :title="t('v2.debug.candidateClear')" @click="clearCandidate">
              <FcIcon name="ri-eraser-line" :size="13" />
              <span>{{ t('v2.debug.candidateClear') }}</span>
            </button>
          </p>
          <p v-else-if="candidateError" class="dbg-candidate-error" data-testid="dbg-candidate-error" role="alert">
            {{ candidateError }}
          </p>

          <!-- 路由选择器：辅助回填 path，与手动输入并存；清除只清选中态不清 path -->
          <div class="dbg-route-picker" data-testid="dbg-route-picker">
            <div class="dbg-kv-head">
              <label class="dbg-rp-label" for="dbg-route-search">{{ t('v2.debug.routePickerLabel') }}</label>
              <FcButton v-if="selectedRouteId" variant="text" size="sm" data-testid="dbg-route-clear" @click="clearRoute">
                <FcIcon name="ri-close-line" :size="13" />
                <span>{{ t('v2.debug.routeClear') }}</span>
              </FcButton>
            </div>
            <FcInput v-model="routeSearch" id="dbg-route-search" data-testid="dbg-route-search" size="small"
              :placeholder="t('v2.debug.routeSearchPlaceholder')" />
            <div class="dbg-rp-list">
              <!-- S17-U1 D-4: options = top-level + flattened children; child routes indent
                   one level and show the chain label "parent › child" -->
              <button v-for="r in filteredRoutes" :key="r.id" type="button" class="dbg-rp-opt"
                :class="{ 'is-child': r.depth > 0 }"
                :data-testid="`dbg-route-opt-${r.id}`" :data-selected="selectedRouteId === r.id ? 'true' : 'false'"
                @click="selectRoute(r.id)">
                <b class="dbg-rp-name">{{ r.chainLabel ?? r.route_name }}</b>
                <span v-if="r.path" class="dbg-rp-path">{{ r.path }}</span>
              </button>
              <!-- S13-U1: route-list load failure is explicit with retry; the
                   "no route selected" hint must not render alongside it -->
              <LoadErrorBar v-if="routesFailed" testid="dbg-routes-error" message-key="v2.debug.routeLoadFailed" class="dbg-rp-error" @retry="loadRoutes" />
              <!-- S17-U2 D-9: replay mode requires a target route; the by-path note is sim-only -->
              <p v-else-if="replayRouteMissing" class="dbg-rp-note is-required" data-testid="dbg-route-required" role="alert">
                {{ t('v2.debug.routeRequired') }}
              </p>
              <p v-else-if="!selectedRouteId" class="dbg-rp-note" data-testid="dbg-route-empty" role="status">
                {{ t('v2.debug.routeSelectEmpty') }}
              </p>
            </div>
          </div>

          <!-- headers / query KV 行（键 trim 非空才收，值允许空串） -->
          <div class="dbg-kv" data-testid="dbg-headers">
            <div class="dbg-kv-head">
              <b>{{ t('v2.debug.headers') }}</b>
              <FcButton variant="text" size="sm" data-testid="dbg-header-add" @click="addKvRow(headerRows)">
                <FcIcon name="ri-add-line" :size="13" />
                <span>{{ t('v2.debug.addRow') }}</span>
              </FcButton>
            </div>
            <div v-for="(row, i) in headerRows" :key="`h-${i}`" class="dbg-kv-row">
              <FcInput v-model="row.key" :data-testid="`dbg-header-key-${i}`" size="small"
                :placeholder="t('v2.debug.keyPlaceholder')" />
              <FcInput v-model="row.value" :data-testid="`dbg-header-value-${i}`" size="small"
                :placeholder="t('v2.debug.valuePlaceholder')" />
              <FcButton variant="text" size="sm" :data-testid="`dbg-header-del-${i}`" :aria-label="t('common.delete')"
                @click="delKvRow(headerRows, i)">
                <FcIcon name="ri-delete-bin-line" :size="14" />
              </FcButton>
            </div>
          </div>
          <div class="dbg-kv" data-testid="dbg-query">
            <div class="dbg-kv-head">
              <b>{{ t('v2.debug.query') }}</b>
              <FcButton variant="text" size="sm" data-testid="dbg-query-add" @click="addKvRow(queryRows)">
                <FcIcon name="ri-add-line" :size="13" />
                <span>{{ t('v2.debug.addRow') }}</span>
              </FcButton>
            </div>
            <div v-for="(row, i) in queryRows" :key="`q-${i}`" class="dbg-kv-row">
              <FcInput v-model="row.key" :data-testid="`dbg-query-key-${i}`" size="small"
                :placeholder="t('v2.debug.keyPlaceholder')" />
              <FcInput v-model="row.value" :data-testid="`dbg-query-value-${i}`" size="small"
                :placeholder="t('v2.debug.valuePlaceholder')" />
              <FcButton variant="text" size="sm" :data-testid="`dbg-query-del-${i}`" :aria-label="t('common.delete')"
                @click="delKvRow(queryRows, i)">
                <FcIcon name="ri-delete-bin-line" :size="14" />
              </FcButton>
            </div>
          </div>

          <!-- S13-U6：来源地址（只预测模式；驱动 RemoteAddr 谓词与 DISPATCH REMOTE_ADDR 条件）。
               回放模式不渲染——回放链路（DebugReplayService 四参入口）不带该实参，显了就是不诚实。 -->
          <div v-if="isSim" class="dbg-body-wrap">
            <b class="dbg-kv-label">{{ t('v2.debug.remoteAddress') }}</b>
            <FcInput v-model="remoteAddress" data-testid="dbg-remote-address" size="small"
              :placeholder="t('v2.debug.remoteAddressPlaceholder')" :aria-label="t('v2.debug.remoteAddress')" />
          </div>

          <div class="dbg-body-wrap">
            <b class="dbg-kv-label">{{ t('v2.debug.body') }}</b>
            <FcInput v-model="body" type="textarea" :rows="4" data-testid="dbg-body"
              :placeholder="t('v2.debug.bodyPlaceholder')" :aria-label="t('v2.debug.body')" />
          </div>
          <div class="dbg-actions">
            <FcButton data-testid="dbg-send" :disabled="sending || replayRouteMissing" @click="onSend">
              <FcIcon name="ri-send-plane-line" :size="14" />
              <span>{{ sendLabel }}</span>
            </FcButton>
            <!-- S12-C4: copy-as-curl, built from the same form state as the send payload -->
            <FcButton variant="secondary" size="sm" data-testid="dbg-copy-curl" @click="copyCurl">
              <FcIcon name="ri-file-copy-line" :size="14" />
              <span>{{ t('v2.debug.copyCurl') }}</span>
            </FcButton>
          </div>
        </div>
      </FcSection>

      <!-- 失败错误条：按业务码分支文案 + 相同实参重试 -->
      <div v-if="errorState" class="dbg-error" data-testid="dbg-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ errorText }}</span>
        <FcButton variant="secondary" size="sm" data-testid="dbg-retry" @click="retryLast">
          <FcIcon name="ri-refresh-line" :size="13" />
          <span>{{ t('v2.debug.retry') }}</span>
        </FcButton>
      </div>

      <!-- 命中预测卡（S13-U6 升级：赢家摘要 + 逐路由真值表 + 转发预览；两模式共用渲染，
           replay 的 simulate 段与直连 simulate 形状同源；明细行缺省只展开赢家与候选） -->
      <FcSection v-if="sim">
        <div class="dbg-simulate" data-testid="dbg-simulate">
          <h2 class="dbg-card-title">{{ t('v2.debug.simulateTitle') }}</h2>
          <template v-if="simMatched">
            <p><span class="dbg-badge is-band-2xx">{{ t('v2.debug.simMatched') }}</span></p>
            <p class="dbg-sim-route-name" data-testid="dbg-sim-route-name">
              {{ sim?.route?.route_name }}
              <span class="dbg-badge" data-testid="dbg-sim-route-type">{{ sim?.route?.route_type }}</span>
              <span v-if="sim?.route?.candidate" class="dbg-badge is-candidate" data-testid="dbg-sim-candidate">
                {{ t('v2.debug.candidateBadge') }}
              </span>
            </p>
            <p class="dbg-sim-route-path" data-testid="dbg-sim-route-path">{{ sim?.route?.path || '—' }}</p>
            <!-- DISPATCH 命中显示 resolved_target（分发路由自身不转发）；BACKEND 显上游 -->
            <p v-if="isDispatchWinner && dispatchTarget" class="dbg-sim-upstream" data-testid="dbg-dispatch-target">
              <span>{{ t('v2.debug.dispatchTarget') }}</span>
              <b>{{ dispatchTarget.route_name }}</b>
              <span v-if="dispatchTarget.path" class="dbg-mono">{{ dispatchTarget.path }}</span>
            </p>
            <p v-else-if="sim?.route?.upstream_url" class="dbg-sim-upstream" data-testid="dbg-sim-route-upstream">
              <span>{{ t('v2.detail.chainUpstream') }}</span>
              <b class="dbg-mono">{{ sim?.route?.upstream_url }}</b>
            </p>
          </template>
          <p v-else class="dbg-sim-unmatched" data-testid="dbg-sim-unmatched" role="status">
            {{ t('v2.debug.simUnmatched') }}
          </p>
          <!-- S23-U3: simulated chain = ONE ordered list (backend plugins array order =
               outer-to-inner execution; no client-side bucket merge or re-sort); each item
               carries a catalog stages badge (v2.debug.stage* words); empty/missing stages
               render no badge slot; non-array (legacy bucket shape) → empty chain, no throw -->
          <p class="dbg-sim-plugins" data-testid="dbg-sim-plugins">
            <span>{{ t('v2.debug.simPlugins') }}</span>
            <span class="dbg-sim-counts">{{ simChainItems.length }}</span>
          </p>
          <ol v-if="simChainItems.length" class="dbg-sim-chain" data-testid="dbg-sim-chain">
            <li
              v-for="(p, i) in simChainItems"
              :key="`${p.plugin_id ?? p.id ?? 'x'}-${i}`"
              class="dbg-sim-chain-item"
              :class="{ 'is-open': simCfgOpen(i) }"
              :data-testid="`dbg-sim-chain-item-${i}`"
            >
              <!-- S24-U3: each item expands (click / aria-expanded, dbg-truth recipe) to the
                   position's binding_config + effective_config (dbg-sim-item-cfg-{plugin_id});
                   backend order stays the single source (shared first, route after) -->
              <button type="button" class="dbg-sim-chain-head" :data-testid="`dbg-sim-chain-toggle-${i}`"
                :aria-expanded="simCfgOpen(i) ? 'true' : 'false'" @click="toggleSimCfg(i)">
                <FcIcon :name="simCfgOpen(i) ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="13" />
                <span class="dbg-sim-chain-idx">{{ i + 1 }}</span>
                <span class="dbg-sim-chain-name">{{ p.plugin_name || p.plugin_id }}</span>
                <span v-if="simStageBadge(p.stages)" class="dbg-sim-chain-stage" :data-testid="`dbg-sim-chain-stage-${i}`">{{ simStageBadge(p.stages) }}</span>
              </button>
              <div v-if="simCfgOpen(i)" class="dbg-sim-item-cfg" :data-testid="`dbg-sim-item-cfg-${simItemCfgKey(p)}`">
                <p><span class="dbg-kv-label">{{ t('v2.debug.simItemBinding') }}</span><code class="dbg-mono">{{ p.binding_config ?? '{}' }}</code></p>
                <p><span class="dbg-kv-label">{{ t('v2.debug.simItemEffective') }}</span><code class="dbg-mono">{{ p.effective_config ?? '—' }}</code></p>
              </div>
            </li>
          </ol>
          <!-- S24-U3: top-level overridden (shared-segment positions replaced by this route's
               route-segment positions) — one honest line under the chain; empty/missing = no render -->
          <p v-if="simOverriddenNames" class="dbg-sim-overridden" data-testid="dbg-sim-overridden" role="note">
            {{ t('v2.debug.simOverridden', { names: simOverriddenNames }) }}
          </p>

          <!-- 逐路由真值表（引擎顺序；行 = dbg-truth-{route_id|candidate}，行头可点展开/收起） -->
          <div class="dbg-truth" data-testid="dbg-truth">
            <b class="dbg-kv-label">{{ t('v2.debug.truthTitle') }}</b>
            <div v-for="ev in sim?.evaluated ?? []" :key="truthKey(ev)" class="dbg-truth-row"
              :class="{ 'is-matched': ev.matched }" :data-matched="ev.matched ? 'true' : 'false'"
              :data-testid="`dbg-truth-${truthKey(ev)}`">
              <button type="button" class="dbg-truth-head" :data-testid="`dbg-truth-toggle-${truthKey(ev)}`"
                :aria-expanded="truthExpanded(ev) ? 'true' : 'false'" @click="toggleTruth(ev)">
                <FcIcon :name="truthExpanded(ev) ? 'ri-arrow-down-s-line' : 'ri-arrow-right-s-line'" :size="14" />
                <b class="dbg-truth-name">{{ ev.route_name }}</b>
                <span class="dbg-badge">{{ ev.route_type }}</span>
                <span v-if="ev.candidate" class="dbg-badge is-candidate">{{ t('v2.debug.candidateBadge') }}</span>
                <span v-if="ev.registered === false" class="dbg-badge">{{ t('v2.debug.truthNotRegistered') }}</span>
                <!-- 收起态也可见的紧凑真值：每谓词一枚 ✓/✗（明细展开看定义串与 note） -->
                <span v-if="(ev.predicates ?? []).length > 0" class="dbg-truth-marks">
                  <span v-for="(p, pi) in ev.predicates ?? []" :key="pi" class="dbg-truth-mark"
                    :class="p.matched ? 'is-hit' : 'is-miss'">{{ markChar(p.matched) }}</span>
                </span>
                <span v-if="ev.matched" class="dbg-truth-hit">{{ truthHitLabel }}</span>
              </button>
              <div v-if="truthExpanded(ev)" class="dbg-truth-body">
                <p v-if="ev.registered === false && ev.note" class="dbg-truth-note" role="note">{{ ev.note }}</p>
                <ul v-if="(ev.predicates ?? []).length > 0" class="dbg-truth-preds">
                  <b class="dbg-kv-label">{{ t('v2.debug.truthPredicates') }}</b>
                  <li v-for="(p, pi) in ev.predicates ?? []" :key="pi" class="dbg-truth-pred">
                    <span class="dbg-truth-mark" :class="p.matched ? 'is-hit' : 'is-miss'">{{ markChar(p.matched) }}</span>
                    <code class="dbg-mono">{{ p.definition }}</code>
                    <span v-if="p.status === 'INVALID'" class="dbg-badge is-band-other">{{ p.status }}</span>
                    <span v-if="p.note" class="dbg-truth-pred-note">{{ p.note }}</span>
                  </li>
                </ul>
                <p v-if="ev.reason" class="dbg-truth-reason"><span>{{ t('v2.debug.truthReason') }}</span>{{ ev.reason }}</p>
              </div>
            </div>
          </div>

          <!-- 转发预览（BACKEND 命中且已注册：地址 / 终止 / 无三态；DISPATCH 命中：S17-U2 S-5 分支落点） -->
          <div class="dbg-forward" data-testid="dbg-forward">
            <b class="dbg-kv-label">{{ t('v2.debug.forwardTitle') }}</b>
            <!-- S17-U2 S-5: dispatch branch preview — hit branch → target + resolvability
                 (unregistered would 502, matching the real S17-B2 error), no hit → would 404 -->
            <p
              v-if="dispatchBranchPreview"
              class="dbg-forward-branch"
              :class="{ 'is-warn': dispatchBranchPreview.warn }"
              data-testid="dbg-forward-preview"
              role="status"
            >
              <span>{{ dispatchBranchPreview.text }}</span>
            </p>
            <template v-else-if="sim?.forward_preview">
              <p v-if="sim.forward_preview.terminated_by" class="dbg-forward-terminated" data-testid="dbg-forward-terminated">
                <span>{{ t('v2.debug.forwardTerminated') }}</span>
                <code class="dbg-mono">{{ sim.forward_preview.terminated_by }}</code>
                <span v-if="sim.forward_preview.status != null" class="dbg-badge is-band-4xx">{{ sim.forward_preview.status }}</span>
                <span v-if="sim.forward_preview.location" class="dbg-mono">{{ sim.forward_preview.location }}</span>
              </p>
              <p v-else class="dbg-forward-target" data-testid="dbg-forward-target">
                <span>{{ t('v2.debug.forwardTarget') }}</span>
                <code class="dbg-mono">{{ sim.forward_preview.target_url || '—' }}</code>
              </p>
              <p v-if="sim.forward_preview.note" class="dbg-truth-note" role="note">{{ sim.forward_preview.note }}</p>
              <p class="dbg-forward-filters" data-testid="dbg-forward-filters">
                <span>{{ t('v2.debug.forwardApplied') }}</span>
                <span class="dbg-mono">{{ joinFilters(sim.forward_preview.applied_filters) }}</span>
              </p>
              <p class="dbg-forward-filters" data-testid="dbg-forward-skipped">
                <span>{{ t('v2.debug.forwardSkipped') }}</span>
                <span class="dbg-mono">{{ joinFilters(sim.forward_preview.skipped_filters) }}</span>
              </p>
            </template>
            <p v-else class="dbg-forward-none" data-testid="dbg-forward-none" role="status">{{ forwardNoneReason }}</p>
          </div>
        </div>
      </FcSection>

      <!-- 响应查看器（首次成功后渲染） -->
      <FcSection v-if="result">
        <div data-testid="dbg-result">
          <h2 class="dbg-card-title">{{ t('v2.debug.responseTitle') }}</h2>
          <div class="dbg-resp-meta">
            <span class="dbg-badge" :class="bandClass" data-testid="dbg-status-badge" :data-band="bandOf(result?.status)">
              {{ result?.status ?? '—' }}
            </span>
            <span class="dbg-latency" data-testid="dbg-latency">
              {{ t('v2.debug.latency') }} <b>{{ result?.latency_ms ?? '—' }} {{ t('v2.debug.unitMs') }}</b>
            </span>
          </div>
          <div class="dbg-resp-headers" data-testid="dbg-resp-headers">
            <b class="dbg-kv-label">{{ t('v2.debug.respHeaders') }}</b>
            <p v-if="respHeaderRows.length === 0" class="dbg-empty-line">{{ t('v2.debug.emptyDash') }}</p>
            <div v-for="h in respHeaderRows" :key="h.name" class="dbg-resp-hdr-row" data-testid="dbg-resp-hdr-row">
              <code>{{ h.name }}</code>
              <span>{{ h.value }}</span>
            </div>
          </div>
          <div class="dbg-resp-body-wrap">
            <b class="dbg-kv-label">{{ t('v2.debug.respBody') }}</b>
            <p v-if="isTruncated" class="dbg-truncated" data-testid="dbg-truncated" role="note">
              <FcIcon name="ri-scissors-cut-line" :size="13" />
              <span>{{ t('v2.debug.truncated') }}</span>
            </p>
            <pre v-if="result?.body != null" class="dbg-resp-body" data-testid="dbg-resp-body">{{ result?.body }}</pre>
            <p v-else class="dbg-resp-body is-empty" data-testid="dbg-resp-body">{{ t('v2.debug.emptyBody') }}</p>
          </div>
        </div>
      </FcSection>

      <!-- 两段阶段时间线（预测段无耗时数字，转发段墙钟 = latency_ms） -->
      <FcSection v-if="result">
        <div data-testid="dbg-timeline">
          <h2 class="dbg-card-title">{{ t('v2.debug.timelineTitle') }}</h2>
          <div class="dbg-phases">
            <div class="dbg-phase" data-testid="dbg-phase-sim">
              <b>{{ t('v2.debug.phaseSimulate') }}</b>
              <p>{{ t('v2.debug.phaseSimHint') }}</p>
            </div>
            <div class="dbg-phase" data-testid="dbg-phase-fwd">
              <b>{{ t('v2.debug.phaseForward') }}</b>
              <p>{{ t('v2.debug.phaseForwardHint') }}</p>
              <span class="dbg-phase-ms">{{ result?.latency_ms ?? '—' }} {{ t('v2.debug.unitMs') }}</span>
            </div>
          </div>
        </div>
      </FcSection>

      <!-- 调试历史：仅内存最近 10 条，FIFO，点击全量回填表单 -->
      <FcSection>
        <div data-testid="dbg-history">
          <div class="dbg-kv-head">
            <h2 class="dbg-card-title">{{ t('v2.debug.historyTitle') }}</h2>
            <p class="dbg-history-hint">{{ t('v2.debug.historyHint') }}</p>
            <!-- S12-C4: in-memory session is low risk — default confirm variant -->
            <FcButton variant="text" size="sm" data-testid="dbg-clear-history" @click="clearHistory">
              <FcIcon name="ri-delete-bin-line" :size="13" />
              <span>{{ t('v2.debug.clearHistory') }}</span>
            </FcButton>
          </div>
          <p v-if="history.length === 0" class="dbg-history-empty" data-testid="dbg-history-empty" role="status">
            {{ t('v2.debug.historyEmpty') }}
          </p>
          <ul v-else class="dbg-history-list">
            <li v-for="h in history" :key="h.seq">
              <button type="button" class="dbg-history-item" :data-testid="`dbg-history-item-${h.seq}`"
                @click="restoreHistory(h)">
                <span class="dbg-h-method">{{ h.method }}</span>
                <span class="dbg-h-path">{{ h.path }}</span>
                <span class="dbg-badge" :class="`is-band-${bandOf(h.status)}`">{{ h.status }}</span>
              </button>
            </li>
          </ul>
        </div>
      </FcSection>
    </template>
  </div>
</template>

<script setup lang="ts">
/**
 * S11b：调试台（契约 docs/ui-v2/实施契约.md §4 S11 行 S11b，裁决 ⑦~⑩）。
 * 影子回放真实触达上游（S11a baa8bc7）——副作用靠常驻警示横幅声明，不做二次确认；
 * 影子请求跳过统计 → 无逐插件耗时数据源，缺口不造数，时间线只呈现「预测段 + 转发墙钟」两段。
 *
 * S13-U6：「试一试」只预测模式（契约 §11 S13-B4/U6）——
 * - 模式二选一：sim（POST /v1/monitor/route-simulate 直连，零流量）/ replay（既有回放）。
 *   ?mode=sim 进入默认只预测，否则缺省 replay（既有用例零改动的含义）；切换同步 query.mode（可分享）。
 * - 命中预测卡两模式共用渲染：赢家摘要 + 逐路由真值表（evaluated[] 缺省展开赢家与候选）
 *   + 转发预览三态；replay 的 simulate 段与直连 simulate 同形状（四参入口委托六参实现）。
 * - query 预填 mode/path/method/route_id/candidate（JSON）/headers（JSON）；候选解析失败显式报错
 *   且不带入请求；routeSimulate 经动态 import 获取（既有冻结 mock 面不含该成员——访问即抛，
 *   走 try/catch 降级为可重试错误条）。
 * - 模拟预测不进调试历史（历史语义 = 真实回放记录，预测无真实 status 可显）。
 */
import { computed, onMounted, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { FcButton, FcIcon, FcInput, FcSection, toast } from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import { debugReplay, type DebugReplayPayload, type DebugReplayResult, type DebugSimulate, type RouteCandidate, type RouteSimulatePayload, type SimulateEvaluatedRoute, type SimulatePluginItem } from '@/api/debug'
import { listRoutes, type RouteNode } from '@/api/routes'
import { BusinessError } from '@/api/http'
import { usePermission } from '@/composables/usePermission'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { GATEWAY_BASE_URL } from '@/config/gateway'

const { t } = useI18n()
const { canEdit } = usePermission()
const { confirm } = useFcConfirm()
const route = useRoute()
const router = useRouter()
const canWrite = computed(() => canEdit('route'))

const METHODS = ['GET', 'POST', 'PUT', 'DELETE'] as const

// ── S13-U6：模式态（S17-U2 D-8：缺省 = 只预测——首屏随手发送不再触达上游；
//    ?mode=sim / ?mode=replay 显式指定都照办，URL 即配置不记忆选择）─────────────
const mode = ref<'sim' | 'replay'>('sim')
const isSim = computed(() => mode.value === 'sim')
const sendLabel = computed(() => {
  if (sending.value) return isSim.value ? t('v2.debug.predicting') : t('v2.debug.sending')
  return isSim.value ? t('v2.debug.predictSend') : t('v2.debug.send')
})
/** 切模式 = 换上下文：清掉另一模式的展示面，同屏不出现「旧回放响应 + 新预测」混排。
 *  S17-U2 D-8：切到真实回放先过一次性确认（取消 → 留在只预测；确认 → 进回放）。
 *  切回只预测无副作用，不设确认。 */
async function switchMode(next: 'sim' | 'replay') {
  if (mode.value === next || sending.value) return
  if (next === 'replay') {
    const ok = await confirm({
      title: t('v2.debug.replayConfirmTitle'),
      content: t('v2.debug.replayConfirmText'),
      testid: 'dbg-replay-confirm'
    })
    if (!ok) return
  }
  mode.value = next
  errorState.value = null
  pathError.value = ''
  if (next === 'sim') result.value = null
  else simResult.value = null
  try {
    await router.replace({ query: { ...route.query, mode: next } })
  } catch {
    // 导航守卫拒绝（极少）：模式态已生效，URL 同步失败不阻断
  }
}

// ── 表单态 ────────────────────────────────────────────────────────────────
interface KvRow { key: string; value: string }
const method = ref<string>('GET')
const path = ref('')
const pathError = ref('')
const body = ref('')
const headerRows = ref<KvRow[]>([{ key: '', value: '' }])
const queryRows = ref<KvRow[]>([{ key: '', value: '' }])
/** 只预测：来源地址（RemoteAddr 谓词 / DISPATCH REMOTE_ADDR 条件求值输入） */
const remoteAddress = ref('')

function addKvRow(rows: KvRow[]) {
  rows.push({ key: '', value: '' })
}
function delKvRow(rows: KvRow[], i: number) {
  rows.splice(i, 1)
  if (rows.length === 0) rows.push({ key: '', value: '' })
}
/** 键 trim 后非空才收（值允许空串）；行序即键序 */
function collectKv(rows: KvRow[]): Record<string, string> {
  const out: Record<string, string> = {}
  for (const r of rows) {
    const k = r.key.trim()
    if (k !== '') out[k] = r.value
  }
  return out
}
function rowsFromMap(m?: Record<string, unknown> | null): KvRow[] {
  const rows = Object.entries(m ?? {}).map(([key, value]) => ({ key, value: String(value ?? '') }))
  return rows.length > 0 ? rows : [{ key: '', value: '' }]
}

// ── 路由选择器（裁决⑩：回填 path 一次，不锁输入；回填剥尾部 glob）──────────
const routeList = ref<RouteNode[]>([])
const routesFailed = ref(false)
const routeSearch = ref('')
const selectedRouteId = ref<string | null>(null)
/** S13-U6 预填：query.route_id（路由清单异步到达后落地）；query.path 是否已给（决定回填否） */
const pendingRouteId = ref<string | null>(null)
const prefilledPath = ref(false)

/** S17-U1 D-4：选择器选项 = 树全展平（父在前、子紧随父后）。子路由带链名「父 › 子」与
 *  层深（缩进用）——分发路由的后置子路由从此可选作回放/预测目标。 */
interface DebugRouteOption extends RouteNode {
  /** 子路由的链名（「父 › 子」，多层逐级拼接）；顶层 undefined */
  chainLabel?: string
  /** 树深（顶层 0，子 1…缩进用） */
  depth: number
}

const routeOptions = computed<DebugRouteOption[]>(() => {
  const out: DebugRouteOption[] = []
  const walk = (nodes: RouteNode[], ancestors: string[], depth: number) => {
    for (const n of nodes) {
      const label = n.route_name ?? ''
      out.push({ ...n, depth, chainLabel: ancestors.length ? [...ancestors, label].join(' › ') : undefined })
      walk(n.children ?? [], [...ancestors, label], depth + 1)
    }
  }
  walk(routeList.value, [], 0)
  return out
})

onMounted(() => {
  if (canWrite.value) void loadRoutes()
  applyQueryPrefill()
})

async function loadRoutes() {
  routesFailed.value = false
  try {
    routeList.value = (await listRoutes()) ?? []
    // ?route_id= 预填：清单到达后选中；无 query.path 时按该路由 path 回填（剥尾 glob）。
    // S17-U1 D-4：在展平选项里找——子路由 id 的深链同样落地。
    const wanted = pendingRouteId.value
    if (wanted) {
      pendingRouteId.value = null
      const node = routeOptions.value.find((r) => r.id === wanted)
      if (node) {
        selectedRouteId.value = node.id
        if (!prefilledPath.value && node.path) path.value = stripTrailingGlob(node.path)
      }
    }
  } catch {
    routesFailed.value = true
    routeList.value = []
  }
}

// ── S13-U6：query 预填（URL 即配置，可分享）。只认合法值，坏值显式报错不清表单 ──
const candidateDraft = ref<RouteCandidate | null>(null)
const candidateError = ref('')
const candidateName = computed(() => {
  const n = candidateDraft.value?.route_name
  return n != null && String(n).trim() !== '' ? String(n).trim() : candidateDraft.value ? '—' : null
})

/** 清除候选：胶囊退场，后续预测请求不再带 candidate；URL query.candidate 一并摘除 */
async function clearCandidate() {
  candidateDraft.value = null
  candidateError.value = ''
  const rest = { ...route.query }
  delete rest.candidate
  try {
    await router.replace({ query: rest })
  } catch {
    // 同 switchMode：态已生效，URL 同步失败不阻断
  }
}

function applyQueryPrefill() {
  const q = route.query
  // S17-U2 D-8：缺省已是 sim；URL 显式给的两种模式都认（分享链接即显式意图）
  if (q.mode === 'sim') mode.value = 'sim'
  else if (q.mode === 'replay') mode.value = 'replay'
  const qPath = typeof q.path === 'string' ? q.path : ''
  if (qPath !== '') {
    path.value = qPath
    prefilledPath.value = true
  }
  const qMethod = typeof q.method === 'string' ? q.method.trim().toUpperCase() : ''
  if ((METHODS as readonly string[]).includes(qMethod)) method.value = qMethod
  const qRouteId = typeof q.route_id === 'string' ? q.route_id.trim() : ''
  if (qRouteId !== '') pendingRouteId.value = qRouteId
  const qHeaders = typeof q.headers === 'string' ? parseJsonObject(q.headers) : null
  if (qHeaders) headerRows.value = rowsFromMap(qHeaders)
  const qCandidate = typeof q.candidate === 'string' && q.candidate.trim() !== '' ? q.candidate : ''
  if (qCandidate !== '') {
    const parsed = parseJsonObject(qCandidate)
    if (parsed) {
      candidateDraft.value = parsed as RouteCandidate
      candidateError.value = ''
    } else {
      candidateDraft.value = null
      candidateError.value = t('v2.debug.candidateInvalid')
    }
  }
}

/** JSON 对象解析：非对象/非法 JSON → null（headers/candidate 共用；失败要显式，不静默吞） */
function parseJsonObject(raw: string): Record<string, unknown> | null {
  if (raw.trim() === '') return null
  try {
    const parsed: unknown = JSON.parse(raw)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) return parsed as Record<string, unknown>
    return null
  } catch {
    return null
  }
}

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

/** S17-U2 D-9：回放模式目标路由必选——未选时发送钮 disabled + 内联提示（不发请求、
 *  不等后端回「缺少必要参数」）；只预测按路径走网关决策，不受影响 */
const replayRouteMissing = computed(() => !isSim.value && !selectedRouteId.value)

/** 路由 path 尾部 glob 段（1~2 个星号）是网关匹配谓词，不是可发送 URL —— 回填前剥掉，
 *  glob 前的 '/' 保留，方便直接续写尾段（V 轮实播评审缺陷②：'/e2e/x/**' 字面上行致网关
 *  500）。仅剥结尾处，无 glob 的精确 path 原样回填；回填仍只是辅助起点，用户可手改。 */
function stripTrailingGlob(routePath: string): string {
  return routePath.replace(/\*{1,2}$/, '')
}

function selectRoute(id: string) {
  selectedRouteId.value = id
  // S17-U1 D-4：在展平选项里找——点子路由也能回填其 path（剥尾 glob）
  const node = routeOptions.value.find((r) => r.id === id)
  if (node?.path) path.value = stripTrailingGlob(node.path)
}
/** 只清选中态（route_id 回 null），不清已回填/手改的 path */
function clearRoute() {
  selectedRouteId.value = null
}

// ── 发送 / 重试 ──────────────────────────────────────────────────────────
const sending = ref(false)
const errorState = ref<ErrorState | null>(null)
const result = ref<DebugReplayResult | null>(null)
/** 只预测的独立结果面（与回放 result 分离；两模式各自渲染自己的卡） */
const simResult = ref<DebugSimulate | null>(null)
/** 上次发送的完整实参（重试复用，实参完全相同；kind 记通道防串线） */
let lastRequest: { routeId: string | null; payload: DebugReplayPayload } | null = null
let lastSimPayload: RouteSimulatePayload | null = null

interface ErrorState { kind: 'route' | 'gateway' | 'generic'; message: string }

function toErrorState(e: unknown): ErrorState {
  if (e instanceof BusinessError) {
    if (e.code === 10601) return { kind: 'route', message: e.message }
    if (e.code === 10607) return { kind: 'gateway', message: e.message }
  }
  return { kind: 'generic', message: e instanceof Error ? e.message : String(e) }
}

const errorText = computed(() => {
  const e = errorState.value
  if (!e) return ''
  if (e.kind === 'route') return t('v2.debug.errRouteNotPublished')
  if (e.kind === 'gateway') return t('v2.debug.errGatewayUnreachable')
  return `${t('v2.debug.errGeneric')}：${e.message}`
})

function buildPayload(): DebugReplayPayload {
  return {
    path: path.value,
    method: method.value,
    headers: collectKv(headerRows.value),
    query: collectKv(queryRows.value),
    body: body.value.trim() === '' ? null : body.value
  }
}

/** 只预测 payload：同源 collectKv；remote_address/candidate 只在非空时携带（可选项不凑数） */
function buildSimulatePayload(): RouteSimulatePayload {
  const payload: RouteSimulatePayload = {
    path: path.value,
    method: method.value,
    headers: collectKv(headerRows.value),
    query: collectKv(queryRows.value)
  }
  const ra = remoteAddress.value.trim()
  if (ra !== '') payload.remote_address = ra
  if (candidateDraft.value) payload.candidate = candidateDraft.value
  return payload
}

/** routeSimulate 走动态 import：既有冻结测试的 @/api/debug mock 只导出 debugReplay，
 *  静态 import 该成员会让 mock 面访问即抛；动态 + try/catch → 可重试错误条（失败要显式）。 */
async function callSimulate(payload: RouteSimulatePayload): Promise<DebugSimulate> {
  const mod = (await import('@/api/debug')) as typeof import('@/api/debug')
  if (typeof mod.routeSimulate !== 'function') {
    throw new Error('route-simulate api unavailable')
  }
  return mod.routeSimulate(payload)
}

async function execute(routeId: string | null, payload: DebugReplayPayload) {
  lastRequest = { routeId, payload }
  sending.value = true
  errorState.value = null
  try {
    const data = await debugReplay(routeId, payload)
    result.value = data
    pushHistory(payload, data.status)
  } catch (e) {
    errorState.value = toErrorState(e)
  } finally {
    sending.value = false
  }
}

async function sendReplay() {
  if (sending.value) return
  if (!validatePath()) return
  // S17-U2 D-9：回放必选路由（钮已 disabled，此处双保险——绝不发 route_id 缺失的回放）
  if (!selectedRouteId.value) return
  await execute(selectedRouteId.value, buildPayload())
}

/** 只预测：直连 route-simulate（零流量）；不进调试历史、不出真实响应查看器 */
async function sendSimulate() {
  if (sending.value) return
  if (!validatePath()) return
  const payload = buildSimulatePayload()
  lastSimPayload = payload
  sending.value = true
  errorState.value = null
  try {
    simResult.value = await callSimulate(payload)
  } catch (e) {
    errorState.value = toErrorState(e)
  } finally {
    sending.value = false
  }
}

function validatePath(): boolean {
  if (path.value.trim() === '') {
    pathError.value = t('v2.debug.pathRequired')
    return false
  }
  pathError.value = ''
  return true
}

function onSend() {
  if (isSim.value) void sendSimulate()
  else void sendReplay()
}

/** 以上次完全相同的实参、同通道重发（回放重放回放、预测重放预测，不串线） */
async function retryLast() {
  if (sending.value) return
  if (isSim.value) {
    if (!lastSimPayload) return
    sending.value = true
    errorState.value = null
    try {
      simResult.value = await callSimulate(lastSimPayload)
    } catch (e) {
      errorState.value = toErrorState(e)
    } finally {
      sending.value = false
    }
    return
  }
  if (!lastRequest) return
  await execute(lastRequest.routeId, lastRequest.payload)
}

// ── S12-C4：复制为 curl（恒带 -X；query encodeURIComponent '&' 连接；-H 每头一行；
//    --data 仅 body 非空。头/query 与发送 payload 同源同序 = collectKv）──────────
// S13-U6：base 恒为网关数据面地址（src/config/gateway 常量；口径 = DebugReplayService 的
// gateway4j.debug.gateway-base-url 缺省 http://127.0.0.1:9300 的 localhost 同义名）——
// curl 是流量入口复现，绝不能打管理端 9301 / 前端 9302。
function buildCurl(): string {
  const parts: string[] = [`curl -X ${method.value}`]
  const query = Object.entries(collectKv(queryRows.value))
    .map(([k, v]) => `${encodeURIComponent(k)}=${encodeURIComponent(v)}`)
    .join('&')
  parts.push(`'${GATEWAY_BASE_URL}${path.value}${query === '' ? '' : `?${query}`}'`)
  for (const [k, v] of Object.entries(collectKv(headerRows.value))) {
    parts.push(`-H '${k}: ${v}'`)
  }
  if (body.value.trim() !== '') parts.push(`--data '${body.value}'`)
  return parts.join(' ')
}

/** 写剪贴板 + 成功 toast；降级（API 缺失 / writeText 拒绝）→ 静默不抛、无成功 toast */
async function copyCurl() {
  try {
    if (!navigator.clipboard?.writeText) return
    await navigator.clipboard.writeText(buildCurl())
    toast.success(t('v2.debug.curlCopied'))
  } catch {
    // 降级路径：不抛、不 toast（curlCopyFailed 文案备位）
  }
}

// ── 响应查看器 ───────────────────────────────────────────────────────────
const respHeaderRows = computed(() =>
  Object.entries(result.value?.headers ?? {}).map(([name, value]) => ({ name, value: String(value ?? '') }))
)
/** 截断唯一诚实信号 = body 长度（后端 >64KB 截为 65536 字符前缀，无截断标记字段） */
const isTruncated = computed(() => typeof result.value?.body === 'string' && result.value.body.length >= 65536)

function bandOf(status: unknown): string {
  const n = typeof status === 'number' ? status : Number(status)
  if (!Number.isFinite(n)) return 'other'
  if (n >= 200 && n < 300) return '2xx'
  if (n >= 400 && n < 500) return '4xx'
  if (n >= 500 && n < 600) return '5xx'
  return 'other'
}
const bandClass = computed(() => `is-band-${bandOf(result.value?.status)}`)

// ── 命中预测卡（S13-U6：两模式共用。sim = 只预测直连结果；replay = 回放内嵌 simulate 段，
//    后端四参入口委托六参实现 → 与直连同形状。matched=false 时命中字段退场）─────────
const sim = computed<DebugSimulate | null>(() => (isSim.value ? simResult.value : result.value?.simulate ?? null))
const simMatched = computed(() => !!(sim.value && sim.value.matched && sim.value.route))
const isDispatchWinner = computed(() => simMatched.value && sim.value?.route?.route_type === 'DISPATCH')
const dispatchTarget = computed(() => {
  const target = sim.value?.dispatch?.resolved_target
  return target && typeof target === 'object' ? target : null
})
// ── S23-U3：模拟链路单条有序链（后端 plugins 数组原序 = 执行外→内）+ 目录 stages 徽章 ──
/** 契约不做兼容：非数组（过渡期旧后端的三段桶对象 / 老快照缺失）→ 空链不抛错，不拼桶不重排 */
const simChainItems = computed<SimulatePluginItem[]>(() => {
  const p = sim.value?.plugins
  return Array.isArray(p) ? p : []
})

// ── S24-U3（契约 §16.7）：链项配置区（位置覆盖 / 生效配置）+ 顶层被覆盖行 ──────
/** 展开态按项序号记（结果刷新即换链，无需按 plugin_id 持久）；缺省全部收起 */
const simCfgOpens = ref<Record<number, boolean>>({})
function simCfgOpen(i: number): boolean {
  return simCfgOpens.value[i] === true
}
function toggleSimCfg(i: number) {
  simCfgOpens.value = { ...simCfgOpens.value, [i]: !simCfgOpen(i) }
}
/** 配置区 testid 尾段 = plugin_id（契约 dbg-sim-item-cfg-{plugin_id}）；缺 id（旧后端）退 id/index */
function simItemCfgKey(p: SimulatePluginItem): string {
  return String(p.plugin_id ?? p.id ?? 'x')
}
/** 顶层 overridden → 「被本路由覆盖：A、B」名字串；空/缺省（旧后端）→ '' = 行不渲染 */
const simOverriddenNames = computed(() => {
  const list = sim.value?.overridden
  if (!Array.isArray(list) || list.length === 0) return ''
  return list.map((o) => String(o.plugin_name ?? o.plugin_id ?? '')).filter((s) => s !== '').join('、')
})

/** 目录 stages → 徽章文案（["PRE"]前置 / ["POST"]后置 / 双向前后）；空/缺失/形态异常 → null 不渲染。
 *  徽章三词走 v2.debug.*（裁决⑧：本页 i18n 只用 v2.debug 树，不复用 v2.chain.*） */
function simStageBadge(stages: unknown): string | null {
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.debug.stageAround')
  return hasPre ? t('v2.debug.stagePre') : t('v2.debug.stagePost')
}

// ── 真值表（行缺省只展开赢家与候选；手动展开/收起记 override，赢家态随结果刷新）──
/** 候选胶囊文案（'：' 在 script 侧拼装，模板不落裸文本） */
const candidateLine = computed(() => `${t('v2.debug.candidateTag')}：${candidateName.value ?? ''}`)
/** 谓词真值符（✓/✗ 在 script 侧产出，模板不落裸文本） */
function markChar(hit: boolean): string {
  return hit ? '✓' : '✗'
}
const truthHitLabel = computed(() => `✓ ${t('v2.debug.simMatched')}`)
/** 行键 = testid 尾段：route_id，候选无 id → candidate（票面 dbg-truth-{route_id|candidate}） */
function truthKey(ev: SimulateEvaluatedRoute): string {
  return ev.route_id != null && String(ev.route_id) !== '' ? String(ev.route_id) : 'candidate'
}
const truthOverrides = ref<Record<string, boolean>>({})
function truthExpanded(ev: SimulateEvaluatedRoute): boolean {
  const key = truthKey(ev)
  const o = truthOverrides.value[key]
  if (o !== undefined) return o
  return ev.matched === true || ev.candidate === true
}
function toggleTruth(ev: SimulateEvaluatedRoute) {
  const key = truthKey(ev)
  truthOverrides.value = { ...truthOverrides.value, [key]: !truthExpanded(ev) }
}

// ── 转发预览三态（有 preview：地址/终止；null：一句原因，理由按引擎事实分支）────
function joinFilters(list?: string[]): string {
  return (list ?? []).length > 0 ? (list ?? []).join(' · ') : '—'
}

/**
 * S17-U2 S-5：分发路由的「转发」落点预览——用 simulate 的逐分支真值讲人话：
 * 命中分支 → 目标名 + 可解析性（target_resolvable=false →「未注册，实际会 502」，与
 * S17-B2 的真实 502 信封同口径）；全不命中 →「无匹配分支，实际会 404」。
 * 只在 dispatch 段存在且赢家不是候选草稿时渲染（候选壳后端走 emptyDispatch，分支真值
 * 不可知 → 落回 forwardNoneDispatch 的通用说明，不造数）。
 */
interface DispatchBranchPreview {
  text: string
  /** true = 结果对用户不利（502/404），染警示色 */
  warn: boolean
}

const dispatchBranchPreview = computed<DispatchBranchPreview | null>(() => {
  if (!isDispatchWinner.value || sim.value?.route?.candidate === true) return null
  const section = sim.value?.dispatch
  if (!section || typeof section !== 'object') return null
  const conditions = Array.isArray(section.conditions) ? section.conditions : []
  const hit = conditions.find((c) => c && typeof c === 'object' && (c as { matched?: unknown }).matched === true) as
    | { condition_value?: unknown; condition_key?: unknown; condition_type?: unknown; target_route_name?: unknown; target_resolvable?: unknown }
    | undefined
  if (hit) {
    const cond = [hit.condition_value, hit.condition_key, hit.condition_type]
      .map((v) => String(v ?? '').trim())
      .find((v) => v !== '') ?? '—'
    const target = String(hit.target_route_name ?? '').trim() || '—'
    if (hit.target_resolvable === false) {
      return { warn: true, text: t('v2.debug.forwardPreviewBranchUnresolved', { cond, target }) }
    }
    return { warn: false, text: t('v2.debug.forwardPreviewBranchHit', { cond, target }) }
  }
  return { warn: true, text: t('v2.debug.forwardPreviewNoBranch') }
})

const forwardNoneReason = computed(() => {
  if (!sim.value) return ''
  if (sim.value.matched && sim.value.route?.route_type === 'DISPATCH') return t('v2.debug.forwardNoneDispatch')
  if (sim.value.matched) {
    const bad = (sim.value.evaluated ?? []).find((ev) => ev.matched && ev.registered === false)
    if (bad?.note) return `${t('v2.debug.forwardNoneUnregistered')}：${bad.note}`
    return t('v2.debug.forwardNoneUnregistered')
  }
  return t('v2.debug.forwardNoneUnmatched')
})

// ── 调试历史（裁决⑨：仅内存，最近 10 条 FIFO；失败不进）─────────────────────
interface HistoryEntry {
  seq: number
  method: string
  path: string
  status: unknown
  payload: DebugReplayPayload
}
const history = ref<HistoryEntry[]>([])
let historySeq = 0

function pushHistory(payload: DebugReplayPayload, status: unknown) {
  historySeq += 1
  history.value = [{ seq: historySeq, method: payload.method, path: payload.path, status, payload }, ...history.value]
  if (history.value.length > 10) history.value = history.value.slice(0, 10)
}

/** 点击历史行全量回填表单（method/path/headers/query/body） */
function restoreHistory(entry: HistoryEntry) {
  method.value = entry.payload.method
  path.value = entry.payload.path
  body.value = entry.payload.body ?? ''
  headerRows.value = rowsFromMap(entry.payload.headers)
  queryRows.value = rowsFromMap(entry.payload.query)
  pathError.value = ''
}

/** S12-C4：清空调试历史（仅内存低风险，confirm 默认变体；取消则原样保留） */
async function clearHistory() {
  const ok = await confirm({ title: t('v2.debug.clearHistoryConfirm') })
  if (ok) history.value = []
}
</script>

<style scoped lang="scss">
/* token-only 配色；焦点环统一兜底；无自绘动画（PRM 降级见文件尾） */
.v2-debug {
  display: flex;
  flex-direction: column;
  gap: 14px;
  min-width: 0;
}
.v2-debug :deep(:focus-visible) {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

/* —— 副作用警示横幅（常驻） —— */
.dbg-warning {
  display: flex;
  align-items: baseline;
  gap: 8px;
  padding: 10px 14px;
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 45%, var(--app-border-extra-light));
  border-radius: var(--app-radius-md);
  background: color-mix(in srgb, var(--app-color-warning) 10%, var(--app-bg-card));
  color: var(--app-text);
  font-size: 13px;
  line-height: 1.55;
  b { color: var(--app-color-warning-text); font-weight: 600; white-space: nowrap; }
}

/* —— 卡内标题 / 行布局 —— */
.dbg-card-title { margin: 0; font-size: 14px; font-weight: 600; color: var(--app-text); }
.dbg-form, .dbg-simulate { display: flex; flex-direction: column; gap: 12px; }
.dbg-form-head { display: flex; align-items: center; gap: 8px; margin-bottom: 10px; }
.dbg-form-head .dbg-card-title { margin-right: auto; }

/* —— S13-U6：模式切换（分段控件语义，aria-pressed 钉激活态） —— */
.dbg-mode {
  display: inline-flex; padding: 2px; gap: 2px;
  border: 1px solid var(--app-border); border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
}
.dbg-mode-btn {
  padding: 4px 12px; cursor: pointer; font-size: 12.5px; font-weight: 500;
  border: 1px solid transparent; border-radius: var(--app-radius-sm);
  background: transparent; color: var(--app-text-secondary);
  &:hover:not(:disabled) { color: var(--app-text); }
  &.is-active {
    background: var(--app-bg-card); border-color: var(--app-border-strong);
    color: var(--app-text); font-weight: 600;
  }
}

/* —— S13-U6：只预测说明条（与警示横幅同位互斥） —— */
.dbg-sim-note {
  display: flex; align-items: baseline; gap: 8px;
  padding: 10px 14px;
  border: 1px solid color-mix(in srgb, var(--app-color-info, var(--app-primary)) 35%, var(--app-border-extra-light));
  border-radius: var(--app-radius-md);
  background: color-mix(in srgb, var(--app-color-info, var(--app-primary)) 8%, var(--app-bg-card));
  color: var(--app-text); font-size: 13px; line-height: 1.55;
  b { font-weight: 600; white-space: nowrap; }
}

/* —— S13-U6：候选草稿胶囊 / 坏 JSON 行内提示 —— */
.dbg-candidate {
  display: flex; align-items: center; gap: 8px; margin: 0; padding: 6px 10px;
  border: 1px dashed var(--app-border-strong); border-radius: var(--app-radius-md);
  background: var(--app-bg-muted); font-size: 12.5px; color: var(--app-text);
  span:first-of-type { margin-right: auto; }
}
.dbg-candidate-clear {
  display: inline-flex; align-items: center; gap: 4px; padding: 3px 8px; cursor: pointer;
  border: 1px solid var(--app-border); border-radius: var(--app-radius-sm);
  background: var(--app-bg-card); font-size: 12px; color: var(--app-text-secondary);
  &:hover { border-color: var(--app-border-strong); color: var(--app-text); }
}
.dbg-candidate-error {
  margin: 0; padding: 6px 10px; font-size: 12.5px;
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 40%, var(--app-border-extra-light));
  border-radius: var(--app-radius-md);
  background: color-mix(in srgb, var(--app-color-danger) 8%, var(--app-bg-card));
  color: var(--app-color-danger-text);
}

/* —— 等宽工具类（转发地址 / 定义串 / 分发目标 path） —— */
.dbg-mono { font-family: var(--app-font-mono, monospace); font-size: 11.5px; word-break: break-all; }

.dbg-line { display: flex; align-items: flex-start; gap: 8px; }
.dbg-path-wrap { flex: 1; min-width: 0; }
.dbg-path-error, .dbg-rp-note { margin: 4px 0 0; font-size: 12px; color: var(--app-text-secondary); }
.dbg-path-error { color: var(--app-color-danger-text); }

/* —— method 原生 select（el-select 弹层 jsdom/自动化不可驱动，钉原生） —— */
.dbg-method {
  min-width: 96px; padding: 5px 8px; cursor: pointer;
  border: 1px solid var(--app-border); border-radius: var(--app-radius-sm);
  background: var(--app-bg-card); color: var(--app-text); font-size: 13px; font-weight: 500;
}

/* —— 路由选择器 —— */
.dbg-route-picker {
  display: flex; flex-direction: column; gap: 6px; padding: 10px;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
}
.dbg-rp-label { font-size: 12px; font-weight: 600; color: var(--app-text-secondary); }
.dbg-rp-list { display: flex; flex-direction: column; gap: 4px; max-height: 168px; overflow-y: auto; }
/* S17-U2 D-9：回放未选路由的内联必选提示（警示色，区别于只预测的中性说明） */
.dbg-rp-note.is-required {
  color: var(--app-color-warning-text-on-tint);
  font-weight: 600;
}

.dbg-rp-opt {
  display: flex; align-items: baseline; gap: 8px; padding: 6px 10px; cursor: pointer;
  border: 1px solid transparent; border-radius: var(--app-radius-sm); background: var(--app-bg-card);
  text-align: left; font-size: 12px; color: var(--app-text-secondary);
  &:hover { border-color: var(--app-border-strong); }
  &[data-selected='true'] { border-color: var(--app-primary); color: var(--app-text); }
  /* S17-U1 D-4：子路由选项缩进一档（链名「父 › 子」已表达从属，缩进强化层级感） */
  &.is-child { padding-left: 24px; }
}
.dbg-rp-name { font-weight: 600; color: inherit; }
.dbg-rp-path { font-family: var(--app-font-mono, monospace); font-size: 11.5px; color: var(--app-text-tertiary); }

/* S17-U2 S-5：分发分支落点预览（命中可解析 = 普通行；未注册/无命中 = 警示色） */
.dbg-forward-branch {
  margin: 0; font-size: 12px; color: var(--app-text);
  &.is-warn { color: var(--app-color-warning-text-on-tint); }
}

/* —— KV 行 —— */
.dbg-kv, .dbg-body-wrap, .dbg-resp-headers, .dbg-resp-body-wrap { display: flex; flex-direction: column; gap: 6px; }
.dbg-kv-head, .dbg-actions { display: flex; align-items: center; gap: 8px; }
.dbg-kv-head b, .dbg-kv-label { font-size: 12px; font-weight: 600; color: var(--app-text-secondary); }
.dbg-kv-head :first-child { margin-right: auto; }
.dbg-kv-row { display: grid; grid-template-columns: minmax(0, 1fr) minmax(0, 1fr) auto; gap: 6px; align-items: center; }
.dbg-actions { margin-top: 2px; }
.dbg-actions :first-child { margin-left: auto; }

/* —— 状态徽标（data-band 徽色契约；文本色走 token 保证 ≥4.5 对比） —— */
.dbg-badge {
  display: inline-flex; align-items: center; padding: 1px 8px; font-size: 11.5px; font-weight: 600;
  border: 1px solid var(--app-border); border-radius: var(--app-radius-full);
  background: var(--app-bg-muted); color: var(--app-text-secondary); font-variant-numeric: tabular-nums;
  &.is-candidate {
    border-color: color-mix(in srgb, var(--app-color-info, var(--app-primary)) 40%, var(--app-border));
    background: color-mix(in srgb, var(--app-color-info, var(--app-primary)) 10%, var(--app-bg-card));
    color: var(--app-text);
  }
  &.is-band-2xx {
    border-color: color-mix(in srgb, var(--app-color-success) 40%, var(--app-border));
    background: color-mix(in srgb, var(--app-color-success) 12%, var(--app-bg-card));
    color: var(--app-color-success-text); }
  &.is-band-4xx {
    border-color: color-mix(in srgb, var(--app-color-warning) 45%, var(--app-border));
    background: color-mix(in srgb, var(--app-color-warning) 12%, var(--app-bg-card));
    color: var(--app-color-warning-text); }
  &.is-band-5xx, &.is-band-other {
    border-color: color-mix(in srgb, var(--app-color-danger) 40%, var(--app-border));
    background: color-mix(in srgb, var(--app-color-danger) 10%, var(--app-bg-card));
    color: var(--app-color-danger-text); }
}

/* —— 错误条 —— */
.dbg-error {
  display: flex; align-items: center; gap: 8px; padding: 10px 14px; font-size: 13px; color: var(--app-text);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 40%, var(--app-border-extra-light));
  border-radius: var(--app-radius-md);
  background: color-mix(in srgb, var(--app-color-danger) 8%, var(--app-bg-card));
  span:first-of-type { flex: 1; min-width: 0; }
}

/* —— 响应查看器 —— */
.dbg-resp-meta { display: flex; align-items: center; gap: 14px; font-size: 13px; color: var(--app-text-secondary); }
.dbg-latency b { color: var(--app-text); font-variant-numeric: tabular-nums; }
.dbg-resp-hdr-row {
  display: flex; align-items: baseline; gap: 10px; padding: 3px 0; font-size: 12px;
  border-bottom: 1px dashed var(--app-border-extra-light);
  code { color: var(--app-text); font-size: 11.5px; }
  span { color: var(--app-text-secondary); word-break: break-all; }
}
.dbg-empty-line { margin: 0; color: var(--app-text-tertiary); font-size: 12px; }
.dbg-truncated { display: flex; align-items: baseline; gap: 6px; margin: 0; font-size: 12px; color: var(--app-color-warning-text); }
.dbg-resp-body {
  margin: 0; padding: 10px; max-height: 320px; overflow: auto; font-size: 12px; line-height: 1.6;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-sm);
  background: var(--app-bg-muted); color: var(--app-text);
  white-space: pre-wrap; word-break: break-all; font-family: var(--app-font-mono, monospace);
  &.is-empty { color: var(--app-text-tertiary); }
}

/* —— 两段阶段时间线（预测段 + 转发墙钟） —— */
.dbg-phases { display: flex; flex-direction: column; gap: 8px; }
.dbg-phase {
  display: flex; align-items: baseline; gap: 10px; padding: 8px 12px; font-size: 13px;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-md);
  background: var(--app-bg-muted);
  b { color: var(--app-text); font-weight: 600; }
  p { margin: 0; flex: 1; font-size: 12px; color: var(--app-text-tertiary); }
}
.dbg-phase-ms { font-size: 12.5px; font-weight: 600; color: var(--app-text); font-variant-numeric: tabular-nums; }

/* —— S13-U6：命中预测卡升级面（赢家上游/分发目标、真值表、转发预览） —— */
.dbg-sim-upstream {
  display: flex; align-items: baseline; gap: 8px; margin: 0; font-size: 12.5px; color: var(--app-text-secondary);
  b { color: var(--app-text); font-weight: 600; }
}
/* S23-U2：模拟链路单条有序链（序号 + 名字 + 目录 stages 徽章；token only） */
.dbg-sim-chain {
  margin: 0; padding: 0; list-style: none;
  display: flex; flex-direction: column; gap: 4px;
}
/* S24-U3：项改为可展开（dbg-truth-head 同配方：head 按钮 + 配置体；缺省收起） */
.dbg-sim-chain-item {
  display: flex; flex-direction: column; gap: 2px;
  font-size: 12px; color: var(--app-text-secondary);
}
.dbg-sim-chain-head {
  display: flex; align-items: center; gap: 8px; width: 100%; padding: 2px 4px; cursor: pointer;
  border: 0; background: transparent; text-align: left; font-size: 12px; color: inherit;
  &:hover .dbg-sim-chain-name { color: var(--app-primary); }
}
.dbg-sim-item-cfg {
  display: flex; flex-direction: column; gap: 2px; margin: 0 0 4px 30px; padding: 4px 8px;
  font-size: 11.5px; background: var(--app-bg-muted); border-radius: var(--app-radius-sm);
  p { margin: 0; display: flex; gap: 8px; align-items: baseline; min-width: 0; }
  code { word-break: break-all; color: var(--app-text); }
}
/* S24-U3：顶层被覆盖行（琥珀虚线胶囊，配方同 dtl-chain-disabled 标注位） */
.dbg-sim-overridden {
  margin: 4px 0 0; padding: 6px 10px; font-size: 12px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
  border: 1px dashed color-mix(in srgb, var(--app-color-warning) 45%, transparent);
  border-radius: var(--app-radius-sm);
}
.dbg-sim-chain-idx {
  flex: none; display: inline-flex; align-items: center; justify-content: center;
  width: 18px; height: 18px; border-radius: 50%; font-size: 11px;
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  color: var(--app-text);
}
.dbg-sim-chain-name { font-weight: 600; color: var(--app-text); }
.dbg-sim-chain-stage {
  flex: none; padding: 1px 8px; font-size: 11px; font-weight: 600;
  color: var(--app-primary);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 30%, transparent);
  border-radius: var(--app-radius-sm);
}
.dbg-truth, .dbg-forward { display: flex; flex-direction: column; gap: 6px; padding-top: 4px; border-top: 1px dashed var(--app-border-extra-light); }
.dbg-truth-row {
  display: flex; flex-direction: column;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-sm);
  background: var(--app-bg-card);
  &[data-matched='true'] { border-color: color-mix(in srgb, var(--app-color-success) 40%, var(--app-border)); }
}
.dbg-truth-head {
  display: flex; align-items: center; gap: 8px; width: 100%; padding: 6px 10px; cursor: pointer;
  border: 0; background: transparent; text-align: left; font-size: 12.5px; color: var(--app-text-secondary);
  &:hover { color: var(--app-text); }
}
.dbg-truth-name { font-weight: 600; color: var(--app-text); }
.dbg-truth-marks { display: inline-flex; align-items: center; gap: 1px; font-variant-numeric: tabular-nums; }
.dbg-truth-hit { margin-left: auto; font-weight: 600; color: var(--app-color-success-text); }
.dbg-truth-body { display: flex; flex-direction: column; gap: 6px; padding: 2px 10px 8px 30px; }
.dbg-truth-note { margin: 0; font-size: 12px; color: var(--app-color-warning-text); }
.dbg-truth-preds { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 3px; }
.dbg-truth-pred {
  display: flex; align-items: baseline; gap: 8px; font-size: 12px; color: var(--app-text-secondary);
  code { color: var(--app-text); }
}
.dbg-truth-mark {
  font-weight: 700; font-variant-numeric: tabular-nums;
  &.is-hit { color: var(--app-color-success-text); }
  &.is-miss { color: var(--app-color-danger-text); }
}
.dbg-truth-pred-note { flex: 1; min-width: 0; font-size: 11.5px; color: var(--app-text-tertiary); }
.dbg-truth-reason { margin: 0; font-size: 12px; color: var(--app-text-tertiary); span { margin-right: 6px; font-weight: 600; } }
.dbg-forward-terminated {
  display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; margin: 0; font-size: 12.5px;
  color: var(--app-color-warning-text);
}
.dbg-forward-target {
  display: flex; align-items: baseline; gap: 8px; margin: 0; font-size: 12.5px; color: var(--app-text-secondary);
  code { padding: 2px 6px; border-radius: var(--app-radius-sm); background: var(--app-bg-muted); color: var(--app-text); }
}
.dbg-forward-filters {
  display: flex; align-items: baseline; gap: 8px; margin: 0; font-size: 12px; color: var(--app-text-secondary);
  span:first-of-type { flex: none; font-weight: 600; }
}
.dbg-forward-none { margin: 0; font-size: 12.5px; color: var(--app-text-tertiary); }

/* —— 历史 —— */
.dbg-history-hint {
  margin: 0; flex: 1; min-width: 0; overflow: hidden;
  text-overflow: ellipsis; white-space: nowrap;
  font-size: 12px; color: var(--app-text-tertiary);
}
.dbg-history-empty { margin: 4px 0 0; font-size: 12px; color: var(--app-text-tertiary); }
.dbg-history-list { list-style: none; margin: 0; padding: 0; display: flex; flex-direction: column; gap: 4px; }
.dbg-history-item {
  display: flex; align-items: center; gap: 10px; width: 100%; padding: 6px 10px; cursor: pointer;
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-sm);
  background: var(--app-bg-card); font-size: 12px; color: var(--app-text-secondary); text-align: left;
  &:hover { border-color: var(--app-border-strong); }
}
.dbg-h-method {
  padding: 0 6px; font-weight: 600; font-size: 11px;
  border-radius: var(--app-radius-chip); background: var(--app-bg-muted); color: var(--app-text);
}
.dbg-h-path {
  flex: 1; min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap;
  font-family: var(--app-font-mono, monospace);
}

/* —— 只读态 —— */
.dbg-readonly { display: flex; align-items: baseline; gap: 8px; margin: 0; font-size: 13px; color: var(--app-text-secondary); }

/* —— 动效降级（PRM） —— */
@media (prefers-reduced-motion: reduce) {
  .v2-debug :deep(*) { transition: none !important; }
}
</style>
