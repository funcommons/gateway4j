<!--
  S4-C：v2 新建路由向导（原型 prototype-v2/03-route-wizard.html）。
  五步：模板 → 匹配 → 目标 → 插件 → 发布；右栏「实时预览 + 配置进度」（纯 CSS 形状，颜色/圆角/阴影全走 token）。

  定位（S13-U10 回填）：本页不再是创建主入口（主入口 = /v2/routes/new 纯 SCG 单页，S12-4 裁决），
  而是「新建分发路由」的次级入口目标——列表页 route-create-dispatch 按钮、⌘K create-dispatch-route
  动作与本页页头链接 scg-go-wizard 都指向这里。

  数据契约（S13-U10 追改复核，仍以 src/api/routes.ts createRoute 真实签名为准；后端
  gateway4j-admin RouteController @PostMapping 无路径 = POST /v1/routes 仍在）：
    route_name ^[a-zA-Z0-9_]{2,50}$；path ^\/[^\s]+$；upstream_url ^https?:\/\/\S+$（仅 BACKEND 必填，
    DISPATCH 不传）；plugin_ids: string[]；environment 不带（后端缺省 default）；
    DISPATCH 额外带 conditions[1 条首分支] = { condition_type:'PATH'|'HEADER'|'QUERY', operator,
    condition_key, condition_value, target_route_id, priority:1 }（PATH 时 key=value 同值，照种子
    api_gateway 行；BACKEND 模板不带 conditions 键）。

  后端能力与约束（S13-U10 追改，S4-T 头注的「能力缺口 1」已由首分支表单闭合）：
    1. DISPATCH 创建即须 ≥1 条件且 target 非空（RouteService#validateRequiredFields +
      gw_route_condition.target_route_id NOT NULL）→「分发路由」模板第 3 步收 1 条首分支
      （wizard-branch-* 真表单），随父路由一并创建；更多分支在创建后到决策树（画布）继续添加
      ——/v2/routes/new 走 POST /v1/routes/batch（无 parent_route_id/conditions），建不了
      分发父子关系，画布只编辑已有树。
    2. 灰度模板后端无专用权重/Header 切流字段、「复制」模板需要先选源路由（向导 v1 无源路由选择器）→
      canary/copy 渲染卡片但创建语义同 basic（BACKEND 单服务），能力补齐后接入。

  草稿：sessionStorage 'v2-wizard-draft'，JSON { step, template, form: { route_name, path, upstream_url, plugins } }；
  底部条手动保存（toast 提示），mount 自动恢复（静默，draftRestored 文案备用）。

  S27-P4 追加：?parent=<routeId> 预选父路由（getRoute 核验命中 → 页顶 wizard-parent-hint 提示
  + payload 带 parent_route_id，建成分发路由的子路由；未命中/失败 → 忽略走原流程）；
  ?from=<返回路径>（只认 /v2/ 开头站内相对路径，拒收 . / .. 穿越段）创建成功回
  `<from>?select=<新路由 id>`（select 拼在 #fragment 前，hash 保留），优先于原
  DISPATCH→画布 / BACKEND→列表 跳转。接线契约详见 __tests__/Wizard.parent-from.test.ts 头注。

  S28-U4a 追加：?type=DISPATCH|BACKEND 预选模板（显式传值压过草稿模板，非法/缺省忽略）；
  带 ?parent 且父路由是 DISPATCH → 创建成功后自动「挂载」：先读父路由现有条件
  （GET /v1/v2/routes/{id}/decision-tree 只读接口；已有指向新路由的条件 = 幂等当成功），
  再 addCondition(PATH CONTAINS，key=value=P，target=新路由，priority=现有最大+1；
  S28-F4a：读失败 = 不挂载——不带 priority 会按后端缺省 0 排到所有已有分支前面抢流量)。
  P = 新路由路径去掉末尾一段通配（/** 或 /*），无通配用路径本身；创建成功那一刻冻结，
  重试挂载只用冻结值。拓扑连线 / 实际分发都来自 gw_route_condition（parent_route_id 只建
  树嵌套）——不挂载 = 新路由是拓扑孤立根、父分发不分给它。挂载失败不跳转不静默：
  wizard-attach-error（原因 + 重试挂载[幂等] + 离开出口），挂载态再点完成创建不会重复建
  路由（按钮同步 disabled）。创建响应缺 id → 无法挂载也不静默（toast.warning 明示）。
  父路由在路由树层数 ≥ MAX_DISPATCH_DEPTH(5) → wizard-parent-depth-warn 警示（后端
  create/addCondition 均不查深度，超深链要等发布预检才拒，故只警示不阻断）。
  挂载契约详见 __tests__/Wizard.attach.test.ts 头注。
-->
<template>
  <div class="wiz-page">
    <!-- 无权限：整页 forbidden，不渲染步骤条与表单 -->
    <div v-if="!canEdit('route')" class="wiz-forbidden" data-testid="wizard-forbidden">
      <FcIcon name="ri-lock-line" :size="28" />
      <p class="wiz-forbidden-text">{{ t('v2.wizard.forbidden') }}</p>
    </div>

    <template v-else>
      <!-- S27-P4: parent preselected via ?parent=<routeId> (resolved route only)。
           S28-U4a：父路由是分发路由时，把「创建后自动挂载」计划写明（PATH CONTAINS <P>） -->
      <p v-if="parentRoute" class="wiz-intro" data-testid="wizard-parent-hint">
        <FcIcon name="ri-git-branch-line" :size="14" />
        <span>{{ attachPlanText || t('v2.wizard.parentHint', { name: parentRoute.name }) }}</span>
      </p>
      <!-- S28-U4a：父路由已在最大嵌套深度的警示（后端 create/addCondition 均不查深度，
           超深链要等发布预检才拒——这里明示，不阻断） -->
      <p v-if="parentAtMaxDepth" class="wiz-intro is-warn" data-testid="wizard-parent-depth-warn" role="alert">
        <FcIcon name="ri-alert-line" :size="14" />
        <span>{{ t('v2.wizard.parentDepthWarn', { max: MAX_DISPATCH_DEPTH }) }}</span>
      </p>
      <!-- S13-U10：页面定位说明（本页 = 分发路由次级入口；父路由建好后子路由在决策树挂，
           不是在 /v2/routes/new——batch 接口无 parent_route_id，文案与 wizard-branch 第 3 步同口径） -->
      <p class="wiz-intro" data-testid="wizard-intro">
        <FcIcon name="ri-git-merge-line" :size="14" />
        <span>{{ t('v2.wizard.intro') }}</span>
      </p>
      <!-- 步骤条：当前步 aria-current="step"，完成态打勾 -->
      <nav class="wiz-steps" :aria-label="t('v2.page.wizard')">
        <template v-for="st in STEPS" :key="st.n">
          <span v-if="st.n > 1" class="wiz-steps-line" aria-hidden="true" />
          <div
            class="wiz-step"
            :class="{ 'is-cur': step === st.n, 'is-done': stepDone(st.n) }"
            :data-testid="`wizard-step-${st.n}`"
            :aria-current="step === st.n ? 'step' : undefined"
          >
            <span class="wiz-step-no">
              <FcIcon v-if="stepDone(st.n) && step !== st.n" name="ri-check-line" :size="12" />
              <template v-else>{{ st.n }}</template>
            </span>
            <span class="wiz-step-label">{{ t(st.key) }}</span>
          </div>
        </template>
      </nav>

      <div class="wiz-grid">
        <div class="wiz-main">
          <!-- 第 1 步：模板卡。原生 button 承载可选卡片语义（List.vue 语义化表格同款 SDK 惯例分支），aria-pressed 同步选中态 -->
          <section v-if="step === 1" class="wiz-pane">
            <h2 class="wiz-pane-title">{{ t('v2.wizard.stepTemplate') }}</h2>
            <div class="wiz-cards">
              <button
                v-for="tpl in TEMPLATES"
                :key="tpl.id"
                type="button"
                class="wiz-card"
                :class="{ 'is-selected': templateId === tpl.id, 'is-wide': tpl.shape === 'blank' }"
                :data-testid="`wizard-template-${tpl.id}`"
                :aria-pressed="templateId === tpl.id ? 'true' : 'false'"
                @click="templateId = tpl.id"
              >
                <b class="wiz-card-title">{{ t(tpl.titleKey) }}</b>
                <span class="wiz-card-desc">{{ t(tpl.descKey) }}</span>
                <!-- 迷你示意：入口点 → 主形态，纯形状无文字，装饰性 -->
                <span class="wiz-diagram" aria-hidden="true">
                  <i class="dg-dot" /><i class="dg-line" />
                  <template v-if="tpl.shape === 'single' || tpl.shape === 'blank'">
                    <i class="dg-box" :class="{ 'is-dashed': tpl.shape === 'blank' }" />
                  </template>
                  <template v-else-if="tpl.shape === 'branch'">
                    <i class="dg-diamond" /><i class="dg-line" />
                    <span class="dg-stack"><i /><i /><i /></span>
                  </template>
                  <template v-else-if="tpl.shape === 'split'">
                    <i class="dg-box" />
                    <span class="dg-split"><i class="is-major" /><i class="is-minor" /></span>
                  </template>
                  <template v-else>
                    <span class="dg-copy"><i /><i /></span>
                  </template>
                </span>
              </button>
            </div>
          </section>

          <!-- 第 2 步：匹配条件（沿用 RouteBasicForm 语义） -->
          <section v-else-if="step === 2" class="wiz-pane">
            <h2 class="wiz-pane-title">{{ t('v2.wizard.stepMatch') }}</h2>
            <div class="wiz-field">
              <label class="wiz-label" for="wiz-route-name">{{ t('v2.wizard.labelName') }}</label>
              <FcInput id="wiz-route-name" v-model="form.route_name" data-testid="route-name" />
            </div>
            <div class="wiz-field">
              <label class="wiz-label" for="wiz-route-path">{{ t('v2.wizard.labelPath') }}</label>
              <FcInput id="wiz-route-path" v-model="form.path" data-testid="route-path" />
            </div>
          </section>

          <!-- 第 3 步：转发目标 -->
          <section v-else-if="step === 3" class="wiz-pane">
            <h2 class="wiz-pane-title">{{ t('v2.wizard.stepTarget') }}</h2>
            <!-- DISPATCH：首分支真表单（S13-U10 追改。后端约束 1：DISPATCH 创建即须 ≥1 条件且
                 target 非空，RouteService#validateRequiredFields + 列 NOT NULL——旧「仅说明文字」
                 形态从上线起就建不出路由）。更多分支创建后到决策树（画布）继续添加 -->
            <div v-if="isDispatch" class="wiz-branch" data-testid="wizard-branch">
              <p class="wiz-branch-title">
                <FcIcon name="ri-share-forward-line" :size="14" />
                <span>{{ t('v2.wizard.branchTitle') }}</span>
              </p>
              <p class="wiz-branch-desc">{{ t('v2.wizard.branchFirst') }}</p>
              <div class="wiz-diagram" aria-hidden="true">
                <i class="dg-dot" /><i class="dg-line" /><i class="dg-diamond" /><i class="dg-line" />
                <span class="dg-stack"><i /><i /><i /></span>
              </div>
              <div class="wiz-branch-form" data-testid="wizard-branch-form">
                <div class="wiz-field">
                  <label class="wiz-label" for="wizard-branch-type">{{ t('v2.wizard.branchType') }}</label>
                  <FcSelect id="wizard-branch-type" v-model="branchForm.condition_type" :options="branchTypeOptions" data-testid="wizard-branch-type" />
                </div>
                <div class="wiz-field">
                  <label class="wiz-label" for="wizard-branch-operator">{{ t('v2.wizard.branchOperator') }}</label>
                  <FcSelect id="wizard-branch-operator" v-model="branchForm.operator" :options="branchOperatorOptions" data-testid="wizard-branch-operator" />
                </div>
                <div class="wiz-field">
                  <label class="wiz-label" for="wizard-branch-key">{{ t('v2.wizard.branchKey') }}</label>
                  <FcInput
                    id="wizard-branch-key"
                    v-model="branchForm.condition_key"
                    :disabled="branchForm.condition_type === 'PATH'"
                    :placeholder="t('v2.wizard.branchKeyPlaceholder')"
                    data-testid="wizard-branch-key"
                  />
                </div>
                <div class="wiz-field">
                  <label class="wiz-label" for="wizard-branch-value">{{ t('v2.wizard.branchValue') }}</label>
                  <FcInput
                    id="wizard-branch-value"
                    v-model="branchForm.condition_value"
                    :placeholder="branchValuePlaceholder"
                    data-testid="wizard-branch-value"
                  />
                </div>
                <div class="wiz-field">
                  <label class="wiz-label" for="wizard-branch-target">{{ t('v2.wizard.branchTarget') }}</label>
                  <FcSelect
                    id="wizard-branch-target"
                    v-model="branchForm.target_route_id"
                    :options="targetOptions"
                    :loading="targetsLoading"
                    data-testid="wizard-branch-target"
                  />
                  <!-- 目标取数失败显式化（失败 ≠ 空态，U1 口径）：候选为空 + 行内可重试 -->
                  <div v-if="targetsFailed" class="wiz-branch-err" data-testid="wizard-branch-target-error" role="alert">
                    <FcIcon name="ri-error-warning-line" :size="13" />
                    <span>{{ t('v2.wizard.branchTargetLoadFailed') }}</span>
                    <FcButton variant="text" size="sm" data-testid="wizard-branch-target-retry" @click="loadTargets">
                      {{ t('v2.wizard.branchTargetRetry') }}
                    </FcButton>
                  </div>
                </div>
              </div>
            </div>
            <div v-else class="wiz-field">
              <label class="wiz-label" for="wiz-route-upstream">{{ t('v2.wizard.labelUpstream') }}</label>
              <FcInput id="wiz-route-upstream" v-model="form.upstream_url" data-testid="route-upstream" />
            </div>
          </section>

          <!-- 第 4 步：插件链（可跳过：默认继承全局） -->
          <section v-else-if="step === 4" class="wiz-pane">
            <h2 class="wiz-pane-title">{{ t('v2.wizard.stepPlugins') }}</h2>
            <p class="wiz-hint">
              <FcIcon name="ri-information-line" :size="13" />
              <span>{{ t('v2.wizard.pluginsInheritGlobal') }}</span>
            </p>
            <div class="wiz-chips">
              <FcButton
                v-for="p in plugins"
                :key="p.plugin_id"
                variant="secondary"
                size="sm"
                class="wiz-chip"
                :class="{ 'is-on': selectedPlugins.includes(p.plugin_id) }"
                :data-testid="`wizard-plugin-${p.plugin_id}`"
                :aria-pressed="selectedPlugins.includes(p.plugin_id) ? 'true' : 'false'"
                @click="togglePlugin(p.plugin_id)"
              >
                {{ p.plugin_name }}
              </FcButton>
              <span v-if="!plugins.length" class="wiz-chips-empty">{{ t('v2.wizard.placeholder') }}</span>
            </div>
          </section>

          <!-- 第 5 步：发布生效（汇总 + 创建） -->
          <section v-else class="wiz-pane">
            <h2 class="wiz-pane-title">{{ t('v2.wizard.stepPublish') }}</h2>
            <div class="wiz-summary" data-testid="wizard-summary">
              <p class="wiz-summary-title">{{ t('v2.wizard.summaryTitle') }}</p>
              <dl class="wiz-summary-rows">
                <div class="wiz-sum-row">
                  <dt>{{ t('v2.wizard.summaryTemplate') }}</dt>
                  <dd>{{ templateTitle }}</dd>
                </div>
                <div class="wiz-sum-row">
                  <dt>{{ t('v2.wizard.summaryPath') }}</dt>
                  <dd class="wiz-mono">{{ form.path.trim() || '—' }}</dd>
                </div>
                <div class="wiz-sum-row">
                  <dt>{{ t('v2.wizard.summaryUpstream') }}</dt>
                  <dd class="wiz-mono">{{ isDispatch ? t('v2.wizard.placeholder') : form.upstream_url.trim() || '—' }}</dd>
                </div>
                <!-- S13-U10 追改：DISPATCH 首分支行（「PATH CONTAINS /api/user → user_service」，
                     目标显示路由名；箭头在 script 侧 branchSummaryLine 产出，模板不落裸文本） -->
                <div v-if="isDispatch" class="wiz-sum-row">
                  <dt>{{ t('v2.wizard.summaryBranch') }}</dt>
                  <dd class="wiz-mono">{{ branchSummaryLine }}</dd>
                </div>
                <!-- S28-U4a：挂载行（创建后自动挂到父分发 + 条件一句话，与页顶提示同一句） -->
                <div v-if="attachApplicable" class="wiz-sum-row" data-testid="wizard-summary-attach">
                  <dt>{{ t('v2.wizard.summaryAttach') }}</dt>
                  <dd class="wiz-mono">{{ attachPlanText }}</dd>
                </div>
                <div class="wiz-sum-row">
                  <dt>{{ t('v2.wizard.summaryPlugins') }}</dt>
                  <dd>{{ selectedPlugins.length }}</dd>
                </div>
              </dl>
            </div>
          </section>

          <!-- 步内校验错误条（当前步阻断原因） -->
          <div v-if="stepError" class="wiz-banner is-error" data-testid="wizard-step-error" role="alert">
            <FcIcon name="ri-error-warning-line" :size="14" />
            <span>{{ stepError }}</span>
          </div>
        </div>

        <!-- 右栏：实时预览 + 配置进度 -->
        <aside class="wiz-rail">
          <FcSectionCard padding="sm" shadow="sm">
            <p class="wiz-rail-title">{{ t('v2.wizard.previewTitle') }}</p>
            <div class="wiz-preview">
              <div class="pv-node">
                <span class="pv-key">{{ t('v2.wizard.stepMatch') }}</span>
                <span class="pv-value wiz-mono" :class="{ 'is-pending': !form.path.trim() }">{{ form.path.trim() || '—' }}</span>
              </div>
              <span class="pv-link" aria-hidden="true" />
              <div class="pv-node">
                <span class="pv-key">{{ t('v2.wizard.stepTarget') }}</span>
                <span class="pv-value wiz-mono" :class="{ 'is-pending': isDispatch || !form.upstream_url.trim() }">
                  {{ isDispatch ? t('v2.wizard.branchTitle') : form.upstream_url.trim() || '—' }}
                </span>
              </div>
              <span class="pv-link" aria-hidden="true" />
              <div class="pv-node">
                <span class="pv-key">{{ t('v2.wizard.stepPlugins') }}</span>
                <span class="pv-value" :class="{ 'is-pending': !selectedPlugins.length }">{{ selectedPlugins.length || '—' }}</span>
              </div>
            </div>
          </FcSectionCard>
          <FcSectionCard padding="sm" shadow="sm">
            <p class="wiz-rail-title">{{ t('v2.wizard.progressTitle') }}</p>
            <ol class="wiz-progress">
              <li v-for="st in STEPS" :key="st.n" :class="{ 'is-done': stepDone(st.n) }">
                <FcIcon :name="stepDone(st.n) ? 'ri-check-line' : 'ri-time-line'" :size="13" />
                <span>{{ t(st.key) }}</span>
              </li>
            </ol>
          </FcSectionCard>
        </aside>
      </div>

      <!-- 创建失败错误条（可重试：停留当前步，submit 不禁用） -->
      <div v-if="submitError" class="wiz-banner is-error" data-testid="wizard-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ t('v2.wizard.createFailed') }}{{ t('v2.wizard.summarySep') }} {{ submitError }}</span>
      </div>

      <!-- S28-U4a：挂载失败错误条（创建已成功 → 不跳转不静默：重试挂载（幂等）或离开出口 -->
      <div v-if="attachFailed" class="wiz-banner is-error" data-testid="wizard-attach-error" role="alert">
        <FcIcon name="ri-error-warning-line" :size="14" />
        <span>{{ t('v2.wizard.attachFailed', { reason: attachFailed.reason }) }}</span>
        <FcButton variant="text" size="sm" :disabled="attaching" data-testid="wizard-attach-retry" @click="retryAttach">
          {{ t('v2.wizard.attachRetry') }}
        </FcButton>
        <FcButton variant="text" size="sm" data-testid="wizard-attach-skip" @click="skipAttach">
          {{ t('v2.wizard.attachSkip') }}
        </FcButton>
      </div>

      <!-- 底部操作条 -->
      <div class="wiz-actions">
        <FcButton variant="secondary" size="sm" data-testid="wizard-draft" @click="saveDraft">
          <FcIcon name="ri-edit-line" :size="13" />
          <span>{{ t('v2.wizard.saveDraft') }}</span>
        </FcButton>
        <div class="wiz-actions-main">
          <FcButton variant="secondary" :disabled="step === 1" data-testid="wizard-prev" @click="prev">
            <FcIcon name="ri-arrow-left-s-line" :size="14" />
            <span>{{ t('v2.wizard.prev') }}</span>
          </FcButton>
          <FcButton v-if="step < 5" variant="primary" :disabled="step === 1 && !templateId" data-testid="wizard-next" @click="next">
            <span>{{ t('v2.wizard.next') }}</span>
            <FcIcon name="ri-arrow-right-s-line" :size="14" />
          </FcButton>
          <FcButton v-else variant="primary" :disabled="submitting || attachFailed != null" data-testid="wizard-submit" @click="submit">
            <span>{{ t('v2.wizard.submit') }}</span>
          </FcButton>
        </div>
      </div>
    </template>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, reactive, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { useRoute, useRouter } from 'vue-router'
import { FcButton, FcIcon, FcInput, FcSectionCard, FcSelect, toast } from '@/components'
import { addCondition, createRoute, getRoute, listRoutes } from '@/api/routes'
import type { RouteConditionDto, RouteNode } from '@/api/routes'
import { fetchDecisionTree } from '@/api/v2'
import { listPlugins, type PluginItem } from '@/api/plugins'
import { usePermission } from '@/composables/usePermission'
// S28-U4a：分发嵌套深度上限常量复用画布校验模块（同源 GatewayConstants.MAX_DISPATCH_DEPTH = 5）
import { MAX_DISPATCH_DEPTH } from '../canvas/composables/useCanvasValidation'

/** 模板 id（草稿 template 字段与 payload route_type 的映射见文件头缺口声明） */
type TemplateId = 'basic' | 'dispatch' | 'canary' | 'copy' | 'blank'
/** 模板卡迷你示意形态 */
type DiagramShape = 'single' | 'branch' | 'split' | 'copy' | 'blank'

interface WizardDraftForm {
  route_name?: string
  path?: string
  upstream_url?: string
  plugins?: unknown[]
}

interface WizardDraft {
  step?: number
  template?: TemplateId | null
  form?: WizardDraftForm
}

/** createRoute 入参子集（DISPATCH 不带 upstream_url、带 1 条首分支 conditions，见文件头契约）；
 *  S27-P4：?parent 命中时追加 parent_route_id（建成分发路由的子路由） */
interface WizardCreatePayload {
  route_name: string
  route_type: 'DISPATCH' | 'BACKEND'
  path: string
  upstream_url?: string
  parent_route_id?: string
  plugin_ids: string[]
  conditions?: RouteConditionDto[]
}

/** S13-U10 追改：DISPATCH 首分支表单（三类型 = RouteEditForm 条件词汇的 PATH/HEADER/QUERY 子集；
 *  七算子全套同源。PATH 默认 CONTAINS——种子 api_gateway 行同款） */
type BranchCondType = 'PATH' | 'HEADER' | 'QUERY'
const BRANCH_TYPES: BranchCondType[] = ['PATH', 'HEADER', 'QUERY']
const OPERATORS: RouteConditionDto['operator'][] = ['EQ', 'NE', 'CONTAINS', 'REGEX', 'EXISTS', 'GT', 'LT']
const OPERATOR_KEY: Record<string, string> = {
  EQ: 'operatorEq',
  NE: 'operatorNe',
  CONTAINS: 'operatorContains',
  REGEX: 'operatorRegex',
  EXISTS: 'operatorExists',
  GT: 'operatorGt',
  LT: 'operatorLt'
}

interface BranchForm {
  condition_type: BranchCondType
  operator: RouteConditionDto['operator']
  condition_key: string
  condition_value: string
  target_route_id: string
}

const { t } = useI18n()
const router = useRouter()
const route = useRoute()
const { canEdit } = usePermission()

/* ── S27-P4：?parent=<routeId> 预选父路由 / ?from=<返回路径> 创建后回来源页 ────────
 * query 进页一次性读取；parent 经 getRoute 核验存在（失败 / 不存在 → 忽略参数走原流程，
 * 不报错不崩）；from 只接受站内 /v2/ 开头相对路径，其它值忽略。
 * S28-U4a 追加 ?type=DISPATCH|BACKEND 预选模板：显式传值压过草稿模板，非法/缺省忽略。 */
const parentParam = typeof route.query.parent === 'string' ? route.query.parent.trim() : ''
/** 命中的父路由（null = 参数缺失或核验未过 → 走原流程） */
const parentRoute = ref<{ id: string; name: string; dispatch: boolean } | null>(null)
const fromParam = typeof route.query.from === 'string' ? route.query.from.trim() : ''
/** S28-U4a：?type 预选映射（仅这两个值合法；非法/缺省 = 忽略，行为不变） */
const TYPE_TEMPLATE: Record<string, TemplateId> = { DISPATCH: 'dispatch', BACKEND: 'basic' }
const typeParam = typeof route.query.type === 'string' ? route.query.type.trim().toUpperCase() : ''

/** S27-FV-e：来源页白名单（'' = 无 / 非法 → 走原跳转）。/v2/ 开头站内相对路径之外一律忽略；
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

/** 父路由存在性核验：getRoute 命中 → 记录 id + 名 + 是否分发（提示 / payload / 挂载用）；失败 → 忽略参数 */
async function resolveParent() {
  if (parentParam === '') return
  try {
    const detail = await getRoute(parentParam)
    const id = String(detail?.id ?? '').trim()
    if (id === '') return
    parentRoute.value = {
      id,
      name: String(detail?.route_name ?? '').trim() || id,
      dispatch: String(detail?.route_type ?? '') === 'DISPATCH'
    }
  } catch {
    parentRoute.value = null
  }
}

/** 校验正则（对齐 createRoute 后端契约） */
const NAME_RE = /^[a-zA-Z0-9_]{2,50}$/
const PATH_RE = /^\/[^\s]+$/
const UPSTREAM_RE = /^https?:\/\/\S+$/

const DRAFT_KEY = 'v2-wizard-draft'

const STEPS = [
  { n: 1, key: 'v2.wizard.stepTemplate' },
  { n: 2, key: 'v2.wizard.stepMatch' },
  { n: 3, key: 'v2.wizard.stepTarget' },
  { n: 4, key: 'v2.wizard.stepPlugins' },
  { n: 5, key: 'v2.wizard.stepPublish' }
] as const

const TEMPLATES: Array<{ id: TemplateId; titleKey: string; descKey: string; shape: DiagramShape }> = [
  { id: 'basic', titleKey: 'v2.wizard.tplBasic', descKey: 'v2.wizard.tplBasicDesc', shape: 'single' },
  { id: 'dispatch', titleKey: 'v2.wizard.tplDispatch', descKey: 'v2.wizard.tplDispatchDesc', shape: 'branch' },
  { id: 'canary', titleKey: 'v2.wizard.tplCanary', descKey: 'v2.wizard.tplCanaryDesc', shape: 'split' },
  { id: 'copy', titleKey: 'v2.wizard.tplCopy', descKey: 'v2.wizard.tplCopyDesc', shape: 'copy' },
  { id: 'blank', titleKey: 'v2.wizard.tplBlank', descKey: 'v2.wizard.tplBlankDesc', shape: 'blank' }
]
const TEMPLATE_IDS: TemplateId[] = TEMPLATES.map((tpl) => tpl.id)

const step = ref(1)
const templateId = ref<TemplateId | null>(null)
const form = reactive({ route_name: '', path: '', upstream_url: '' })
const selectedPlugins = ref<string[]>([])
const plugins = ref<PluginItem[]>([])
const stepError = ref('')
const submitError = ref('')
const submitting = ref(false)

// —— S13-U10 追改：DISPATCH 首分支（随父路由一并创建；空则后端 10605 拒绝）——
const branchForm = reactive<BranchForm>({
  condition_type: 'PATH',
  operator: 'CONTAINS',
  condition_key: '',
  condition_value: '',
  target_route_id: ''
})

// 目标候选数据面（复用第 4 步 listPlugins 的 mount 取数 + 失败显式化口径）：
// listRoutes() 树拍平 → 仅 BACKEND × default 环境（向导不带 environment，后端归一 default）
const targets = ref<RouteNode[]>([])
const targetsLoading = ref(false)
const targetsFailed = ref(false)

function flattenRoutes(nodes: RouteNode[] | undefined, acc: RouteNode[] = []): RouteNode[] {
  for (const n of nodes ?? []) {
    acc.push(n)
    if (n.children?.length) flattenRoutes(n.children, acc)
  }
  return acc
}

async function loadTargets() {
  targetsLoading.value = true
  try {
    const tree = await listRoutes()
    routeTree.value = tree ?? []
    targets.value = flattenRoutes(tree).filter((r) => r.route_type === 'BACKEND' && (r.environment ?? 'default') === 'default')
    targetsFailed.value = false
  } catch {
    // 失败 ≠ 空态：候选清空但亮行内失败条（wizard-branch-target-error），可重试
    routeTree.value = []
    targets.value = []
    targetsFailed.value = true
  } finally {
    targetsLoading.value = false
  }
}

const branchTypeOptions = computed(() => BRANCH_TYPES.map((v) => ({ value: v, label: v })))
const branchOperatorOptions = computed(() => OPERATORS.map((op) => ({ value: op, label: t(`v2.edit.${OPERATOR_KEY[op]}`) })))
const branchValuePlaceholder = computed(() =>
  t(branchForm.condition_type === 'PATH' ? 'v2.wizard.branchValuePathPlaceholder' : 'v2.wizard.branchValueGenericPlaceholder')
)
const targetOptions = computed(() => [
  { value: '', label: t('v2.wizard.branchTargetEmpty') },
  ...targets.value.map((r) => ({ value: r.id, label: `${r.route_name}（${r.path ?? ''}）` }))
])
/** 汇总行首分支串（目标显示路由名；箭头在 script 侧产出，模板不落裸文本——Debug.vue markChar 先例） */
const branchSummaryLine = computed(() => {
  const targetName = targets.value.find((r) => r.id === branchForm.target_route_id)?.route_name ?? branchForm.target_route_id
  return `${branchForm.condition_type} ${branchForm.operator} ${branchForm.condition_value.trim() || '—'} → ${targetName}`
})

const isDispatch = computed(() => templateId.value === 'dispatch')
/** 创建语义：v1 仅 dispatch 模板产出 DISPATCH 父路由；canary/copy 同 basic（文件头缺口 2） */
const routeType = computed<'DISPATCH' | 'BACKEND'>(() => (isDispatch.value ? 'DISPATCH' : 'BACKEND'))
const templateTitle = computed(() => {
  const tpl = TEMPLATES.find((item) => item.id === templateId.value)
  return tpl ? t(tpl.titleKey) : '—'
})

/* ── S28-U4a：带父路由创建成功后自动挂载（补 S27-P4 缺口：parent_route_id 只建树嵌套，
 *   拓扑连线与实际分发都来自 gw_route_condition —— 不加条件 = 拓扑孤立根 + 父不分发）── */

/** 挂载适用 = 父路由核验命中且是 DISPATCH（条件挂在 BACKEND 上无分发语义，不写脏行） */
const attachApplicable = computed(() => parentRoute.value?.dispatch === true)

/** 挂载条件值 P：新路由路径去掉末尾一段通配（/** 或 /*），无通配用路径本身；
 *  去完为空（整个路径就是通配，如 /**）回退原路径；多段通配只去末尾一段；查询串不属通配。 */
function deriveAttachPrefix(rawPath: string): string {
  const path = rawPath.trim()
  if (path.endsWith('/**')) {
    const stripped = path.slice(0, -3)
    return stripped === '' ? path : stripped
  }
  if (path.endsWith('/*')) {
    const stripped = path.slice(0, -2)
    return stripped === '' ? path : stripped
  }
  return path
}

/** P 的实时推导（页顶提示与第 5 步汇总共用；路径未填时显示占位） */
const attachPrefix = computed(() => deriveAttachPrefix(form.path))

/** 挂载条件一句话（PATH CONTAINS P + 可在决策树修改），hint 与汇总行同一句 */
const attachPlanText = computed(() =>
  attachApplicable.value ? t('v2.wizard.parentAttachPlan', { name: parentRoute.value?.name ?? '', cond: attachPrefix.value || '—' }) : ''
)

/** listRoutes 原始树（targets 只留拍平结果；深度警示要按嵌套算层数） */
const routeTree = ref<RouteNode[]>([])

/** 父路由在路由树里的层数（根 = 1；树里找不到 / 未命中父路由 → null） */
const parentDepth = computed<number | null>(() => {
  const pid = parentRoute.value?.id
  if (!pid) return null
  const walk = (nodes: RouteNode[] | undefined, depth: number): number | null => {
    for (const n of nodes ?? []) {
      if (String(n.id) === pid) return depth
      const found = walk(n.children, depth + 1)
      if (found != null) return found
    }
    return null
  }
  return walk(routeTree.value, 1)
})

/** 父路由已在最大深度：再挂一层必超 MAX_DISPATCH_DEPTH。后端 create / addCondition 都不查深度
 *  （只有发布预检 /validate 与导入包拒），故这里只警示不阻断，明示「超深链要等发布预检才拒」 */
const parentAtMaxDepth = computed(() => parentDepth.value != null && parentDepth.value >= MAX_DISPATCH_DEPTH)

/** 挂载失败态（null = 无；非空 = 创建已成功但 addCondition 失败，不跳转、可重试可离开；
 *  prefix = 创建成功那一刻冻结的挂载条件值——重试只用冻结值，不取表单现值，防失败态
 *  改路径后把别的前缀挂到已建成的路由上） */
const attachFailed = ref<{ id: string; prefix: string; reason: string } | null>(null)
const attaching = ref(false)

function isTemplateId(v: unknown): v is TemplateId {
  return typeof v === 'string' && TEMPLATE_IDS.some((id) => id === v)
}

function togglePlugin(pluginId: string) {
  selectedPlugins.value = selectedPlugins.value.includes(pluginId)
    ? selectedPlugins.value.filter((id) => id !== pluginId)
    : [...selectedPlugins.value, pluginId]
}

/** 当前步校验：null = 通过（name/path 未填或格式不合 → 同一条必填文案，key 值内含格式提示） */
function validateStep(n: number): string | null {
  if (n === 2) {
    if (!NAME_RE.test(form.route_name.trim())) return t('v2.wizard.nameRequired')
    if (!PATH_RE.test(form.path.trim())) return t('v2.wizard.pathRequired')
  }
  if (n === 3) {
    // S13-U10 追改：DISPATCH 首分支必填（value 非空、PATH 以 / 开头、target 已选），
    // 放行空分支 = 后端 10605「分发路由必须包含至少一个条件」
    if (isDispatch.value) {
      const value = branchForm.condition_value.trim()
      if (!value) return t('v2.wizard.branchValueRequired')
      if (branchForm.condition_type === 'PATH' && !value.startsWith('/')) return t('v2.wizard.branchPathFormat')
      if (!branchForm.target_route_id) return t('v2.wizard.branchTargetRequired')
      return null
    }
    const upstream = form.upstream_url.trim()
    if (!upstream) return t('v2.wizard.upstreamRequired')
    if (!UPSTREAM_RE.test(upstream)) return t('v2.wizard.upstreamFormat')
  }
  return null
}

function next() {
  if (step.value === 1 && !templateId.value) return
  const err = validateStep(step.value)
  if (err) {
    stepError.value = err
    return
  }
  stepError.value = ''
  if (step.value < 5) step.value++
}

/** 上一步：仅回退步骤，已填值全部保留 */
function prev() {
  if (step.value > 1) {
    stepError.value = ''
    step.value--
  }
}

/** 右栏进度清单：该步是否已完成（打勾） */
function stepDone(n: number): boolean {
  switch (n) {
    case 1:
      return templateId.value != null
    case 2:
      return NAME_RE.test(form.route_name.trim()) && PATH_RE.test(form.path.trim())
    case 3:
      // S17-U2 S-7：分发模板不是「选中即完成」——第 3 步完成 = 首分支 value + target 都已填
      // （与下一步放行条件同口径）；BACKEND 仍是合法 upstream
      return isDispatch.value
        ? branchForm.condition_value.trim() !== '' && String(branchForm.target_route_id ?? '').trim() !== ''
        : UPSTREAM_RE.test(form.upstream_url.trim())
    case 4:
      // 插件步可选（默认继承全局）：走过即算完成
      return step.value > 4
    default:
      return false
  }
}

onMounted(() => {
  restoreDraft()
  // S28-U4a：?type=DISPATCH|BACKEND 显式预选模板，压过草稿里恢复出来的 template；
  // 非法/缺省 = 忽略（草稿恢复等其余行为不变）
  if (TYPE_TEMPLATE[typeParam]) templateId.value = TYPE_TEMPLATE[typeParam]
  void loadPlugins()
  void loadTargets()
  // S27-P4：?parent 核验（异步；未命中前不出提示、payload 不携带）
  void resolveParent()
})

/** 插件数据源：listPlugins 首页全量拉取。
 *  S24-U1（契约 §16.7 位置模型）：作用域退场，候选只按 ENABLED 过滤 —— 任何定义（含共享段）
 *  都可绑到路由（绑共享段定义 = 覆盖，配置与位置以路由段为准）。 */
async function loadPlugins() {
  try {
    const res = await listPlugins({ page: 1, pageSize: 100 })
    plugins.value = (res?.records ?? []).filter((p) => p.status === 'ENABLED')
  } catch {
    // 插件列表失败降级为空：第 4 步仍可跳过（默认继承全局）
    plugins.value = []
  }
}

function saveDraft() {
  try {
    window.sessionStorage.setItem(
      DRAFT_KEY,
      JSON.stringify({
        step: step.value,
        template: templateId.value,
        form: {
          route_name: form.route_name,
          path: form.path,
          upstream_url: form.upstream_url,
          plugins: [...selectedPlugins.value]
        }
      } satisfies WizardDraft)
    )
    toast.success(t('v2.wizard.draftSaved'))
  } catch {
    // sessionStorage 不可用（隐私模式等）：静默
  }
}

/** mount 自动恢复：回到上次步骤 + 值还原；静默（draftRestored 文案备用，v1 不弹 toast） */
function restoreDraft() {
  try {
    const raw = window.sessionStorage.getItem(DRAFT_KEY)
    if (!raw) return
    const draft = JSON.parse(raw) as WizardDraft
    if (!draft || typeof draft !== 'object') return
    if (isTemplateId(draft.template)) templateId.value = draft.template
    if (typeof draft.step === 'number' && Number.isFinite(draft.step)) {
      step.value = Math.min(5, Math.max(1, Math.round(draft.step)))
    }
    const f = draft.form
    if (f && typeof f === 'object') {
      if (typeof f.route_name === 'string') form.route_name = f.route_name
      if (typeof f.path === 'string') form.path = f.path
      if (typeof f.upstream_url === 'string') form.upstream_url = f.upstream_url
      if (Array.isArray(f.plugins)) {
        selectedPlugins.value = f.plugins.filter((id): id is string => typeof id === 'string')
      }
    }
  } catch {
    // 脏草稿直接忽略
  }
}

function clearDraft() {
  try {
    window.sessionStorage.removeItem(DRAFT_KEY)
  } catch {
    // 忽略
  }
}

/** 创建成功后的统一出口：带合法 ?from → 回来源页并 select 新路由（优先）；否则沿用原跳转
 *  （DISPATCH → 画布决策树页 / BACKEND → 列表，S15-U4-2 口径）；id 缺失 → 回 from 不带 select。 */
async function navigateAfterCreate(newId: string) {
  if (fromTarget) {
    await router.push(appendSelect(fromTarget, newId || undefined))
    return
  }
  if (routeType.value === 'DISPATCH' && newId) {
    await router.push(`/v2/routes/canvas/${newId}`)
  } else {
    await router.push('/v2/routes')
  }
}

/** S28-U4a：挂到父分发（幂等）。先读父路由现有条件（GET /v1/v2/routes/{id}/decision-tree，
 *  root.children = 该路由条件边、带 priority）：已有指向新路由的条件 = 已挂上（重试防重复
 *  POST，直接当成功）；否则 addCondition(PATH CONTAINS，key=value=P，target=新路由，
 *  priority = 现有最大 priority + 1)。S28-F4a：读失败 = 不挂载（按挂载失败处理，可重试）——
 *  不带 priority 落库会按后端缺省 0 排到所有已有分支前面，新子路由路径宽时抢走原分支流量；
 *  条件分发按 priority 升序求值（RouteDecisionTreeService：组内 priority 升序 = 求值序）。 */
async function attachToParent(newId: string, prefix: string) {
  const parent = parentRoute.value
  if (!parent) return
  let maxPriority: number
  try {
    const tree = await fetchDecisionTree(parent.id)
    const branches = Array.isArray(tree?.children) ? tree.children : []
    if (branches.some((b) => String(b?.target_route_id ?? '') === newId)) return
    maxPriority = branches.reduce((m, b) => Math.max(m, Number(b?.priority ?? 0) || 0), 0)
  } catch {
    throw new Error(t('v2.wizard.attachReadFailed'))
  }
  await addCondition(parent.id, {
    condition_type: 'PATH',
    operator: 'CONTAINS',
    condition_key: prefix,
    condition_value: prefix,
    target_route_id: newId,
    priority: maxPriority + 1
  })
}

/** 挂载失败后的「重试挂载」：幂等闸在 attachToParent（已有指向新路由的条件 = 成功不再 POST）；
 *  前缀用失败态里冻结的值（不取表单现值） */
async function retryAttach() {
  const failed = attachFailed.value
  if (!failed || attaching.value) return
  attaching.value = true
  try {
    await attachToParent(failed.id, failed.prefix)
    attachFailed.value = null
    toast.success(t('v2.wizard.createSuccess'))
    await navigateAfterCreate(failed.id)
  } catch (e) {
    attachFailed.value = { id: failed.id, prefix: failed.prefix, reason: e instanceof Error && e.message ? e.message : String(e) }
  } finally {
    attaching.value = false
  }
}

/** 挂载失败的离开出口：不再挂载，按 ?from 规则回去并选中已创建的新路由 */
async function skipAttach() {
  const failed = attachFailed.value
  if (!failed) return
  attachFailed.value = null
  toast.success(t('v2.wizard.createSuccess'))
  await navigateAfterCreate(failed.id)
}

/** 创建：payload 对齐 createRoute 真实契约；失败停留当前步展示 e.message，可重试 */
async function submit() {
  // S28-U4a：挂载失败态走「重试挂载 / 离开」出口，不许再点完成创建重复建路由
  if (submitting.value || attachFailed.value) return
  submitError.value = ''
  submitting.value = true
  try {
    const payload: WizardCreatePayload = {
      route_name: form.route_name.trim(),
      route_type: routeType.value,
      path: form.path.trim(),
      plugin_ids: [...selectedPlugins.value]
    }
    // S27-P4：?parent 预选父路由 → payload 携带 parent_route_id（建成分发路由的子路由；
    // 嵌套深度上限护栏在后端；未核验过 = 不携带，逐字节保持原 payload 形状）
    if (parentRoute.value) payload.parent_route_id = parentRoute.value.id
    // DISPATCH 不带 upstream_url（createRoute 契约），带 1 条首分支 conditions：
    // PATH 时 key=value 同值（照种子 api_gateway 行）；HEADER/QUERY 时 key=头名/参数名。
    // priority 恒 1（首分支）。BACKEND 模板 payload 不含 conditions 键（逐字节不变）。
    if (!isDispatch.value) {
      payload.upstream_url = form.upstream_url.trim()
    } else {
      payload.conditions = [
        {
          condition_type: branchForm.condition_type,
          operator: branchForm.operator,
          condition_key: branchForm.condition_type === 'PATH' ? branchForm.condition_value.trim() : branchForm.condition_key.trim(),
          condition_value: branchForm.condition_value.trim(),
          target_route_id: branchForm.target_route_id,
          priority: 1
        }
      ]
    }
    const created = await createRoute(payload)
    const newId = created?.id ? String(created.id) : ''
    clearDraft()
    // S28-U4a：带父路由（DISPATCH）→ 创建成功后追加「挂载」；失败不许静默也不许丢：
    // 不跳转，亮 wizard-attach-error（原因 + 重试挂载 + 离开出口），成功 toast 移到挂载有了结局再弹。
    // S28-F4a：挂载条件值 P 在创建成功那一刻冻结进失败态（重试只用冻结值）；响应缺 id →
    // 无法挂载也不许静默（路由已建成，toast.warning 明示去决策树手动加条件）。
    if (attachApplicable.value) {
      if (!newId) {
        // 缺 id：warning 已含「路由已创建」，不再叠成功 toast 掩盖问题；照常按出口跳转（无 select 可带）
        toast.warning(t('v2.wizard.attachNoIdWarn'))
        await navigateAfterCreate(newId)
        return
      }
      const prefix = deriveAttachPrefix(form.path)
      try {
        await attachToParent(newId, prefix)
      } catch (e) {
        attachFailed.value = { id: newId, prefix, reason: e instanceof Error && e.message ? e.message : String(e) }
        return
      }
    }
    toast.success(t('v2.wizard.createSuccess'))
    await navigateAfterCreate(newId)
  } catch (e) {
    submitError.value = e instanceof Error && e.message ? e.message : String(e)
  } finally {
    submitting.value = false
  }
}

// vm 通道（jsdom 无法驱动 FcSelect 交互面，RouteEditForm.test.ts ⑥ 先例）：
// 首分支表单状态与目标候选供测试经 wrapper.vm 驱动/断言（S28-U4a 增 templateId 读 ?type 预选）
defineExpose({ branchForm, targetOptions, targetsFailed, loadTargets, templateId })
</script>

<style scoped lang="scss">
/* 颜色/圆角/阴影全部走 --app-* token；布局类（flex/grid/尺寸）按 SDK 边界允许手写。
   短规则压成单行以守住单步 ≤700 行预算。 */
.wiz-page { display: flex; flex-direction: column; gap: 14px; }

.wiz-forbidden {
  display: flex; flex-direction: column; align-items: center; justify-content: center; gap: 10px;
  min-height: 320px; color: var(--app-text-secondary);
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-lg);
  .wiz-forbidden-text { margin: 0; font-size: 13px; }
}

.wiz-steps {
  display: flex; align-items: center; gap: 10px; padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-lg);
}

.wiz-step {
  display: flex; align-items: center; gap: 6px; font-size: 13px; color: var(--app-text-secondary); white-space: nowrap;
  .wiz-step-no {
    display: inline-flex; align-items: center; justify-content: center; width: 20px; height: 20px;
    font-size: 12px; color: var(--app-text-secondary); background: var(--app-bg-muted); border-radius: var(--app-radius-full);
  }
  &.is-cur {
    color: var(--app-text); font-weight: 600;
    .wiz-step-no { color: var(--app-on-primary); background: var(--app-primary); }
  }
  &.is-done .wiz-step-no {
    color: var(--app-color-success-text);
    background: color-mix(in srgb, var(--app-color-success) 14%, transparent);
  }
}

.wiz-steps-line { flex: 1; min-width: 16px; height: 1px; background: var(--app-separator); }

.wiz-grid { display: grid; grid-template-columns: minmax(0, 1fr) 320px; gap: 14px; align-items: start; }

.wiz-main {
  display: flex; flex-direction: column; gap: 12px; min-width: 0; padding: 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-lg);
}

.wiz-rail { display: flex; flex-direction: column; gap: 14px; min-width: 0; }

.wiz-pane { display: flex; flex-direction: column; gap: 14px; }
.wiz-pane-title { margin: 0; font-size: 14px; font-weight: 600; color: var(--app-text); }
.wiz-field { display: flex; flex-direction: column; gap: 6px; max-width: 420px; }
.wiz-label { font-size: 12px; color: var(--app-text-secondary); }

.wiz-hint {
  display: flex; align-items: center; gap: 6px; margin: 0; font-size: 12px; color: var(--app-text-secondary);
}

/* S13-U10：页顶定位说明（与 wiz-hint 同配方；文字跨行时图标对齐首行） */
.wiz-intro {
  display: flex; align-items: flex-start; gap: 6px; margin: 0; padding: 10px 16px; font-size: 12px;
  color: var(--app-text-secondary); background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-lg);
  .el-icon, svg { flex-shrink: 0; margin-top: 1px; }
  /* S28-U4a：深度警示态（警示黄，配方同 wiz-banner.is-error 换 warning token） */
  &.is-warn {
    color: var(--app-color-warning-text-on-tint);
    background: color-mix(in srgb, var(--app-color-warning) 12%, transparent);
    border-color: color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  }
}

/* 错误条（步内校验 / 创建失败）——与 List.vue hint-banner 同一 token 配方 */
.wiz-banner {
  display: flex; align-items: center; gap: 8px; padding: 8px 12px; font-size: 12px; border-radius: var(--app-radius-md);
  &.is-error {
    color: var(--app-color-danger-text-on-tint);
    background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
    border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
  }
}

.wiz-cards { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 12px; }

.wiz-card {
  display: flex; flex-direction: column; gap: 4px; padding: 14px; text-align: left; cursor: pointer;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light); border-radius: var(--app-radius-lg);
  transition: border-color 0.15s ease, box-shadow 0.15s ease;
  &:hover { border-color: var(--app-border-strong); box-shadow: var(--app-shadow-sm); }
  &.is-selected {
    border-color: var(--app-primary);
    box-shadow: inset 0 0 0 1px var(--app-primary);
    background: color-mix(in srgb, var(--app-primary) 5%, var(--app-bg-card));
  }
  &:focus-visible { outline: 2px solid var(--app-focus-ring); outline-offset: 2px; }
  /* 空白自建：整行横条形态 */
  &.is-wide {
    grid-column: 1 / -1; flex-direction: row; align-items: center; gap: 12px;
    .wiz-diagram { margin-top: 0; margin-left: auto; }
  }
}

.wiz-card-title { font-size: 14px; color: var(--app-text); }
.wiz-card-desc { font-size: 12px; color: var(--app-text-secondary); }

/* —— 迷你示意（纯形状 token 上色；无对应语义 token 的色相向主题前景混色，light/dark 自动翻转）—— */
.wiz-diagram { display: flex; align-items: center; gap: 6px; margin-top: 8px; }
.dg-dot { width: 8px; height: 8px; background: var(--app-text-quaternary); border-radius: var(--app-radius-full); }
.dg-line { width: 16px; height: 1.5px; background: var(--app-text-quaternary); }

.dg-box {
  width: 34px; height: 16px; border-radius: var(--app-radius-sm);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-primary) 35%, transparent);
  &.is-dashed { background: transparent; border-style: dashed; border-color: var(--app-text-quaternary); }
}

.dg-diamond {
  width: 11px; height: 11px; border-radius: var(--app-radius-sm); transform: rotate(45deg);
  background: color-mix(in srgb, var(--app-color-warning) 20%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 45%, transparent);
}

.dg-stack {
  display: flex; flex-direction: column; gap: 3px;
  i { width: 26px; height: 8px; border-radius: var(--app-radius-sm); background: color-mix(in srgb, var(--app-color-success) 16%, transparent); }
}

.dg-split {
  display: flex; flex-direction: column; gap: 3px;
  i {
    height: 7px; border-radius: var(--app-radius-sm);
    &.is-major { width: 48px; background: color-mix(in srgb, var(--app-primary) 16%, transparent); }
    &.is-minor { width: 20px; background: color-mix(in srgb, var(--app-color-warning) 22%, transparent); }
  }
}

.dg-copy {
  display: flex; flex-direction: column; gap: 4px;
  i { width: 40px; height: 10px; border: 1px solid var(--app-separator); border-radius: var(--app-radius-sm); &:last-child { opacity: 0.55; } }
}

/* —— 第 3 步：DISPATCH 分支简化形态 —— */
.wiz-branch {
  display: flex; flex-direction: column; gap: 8px; padding: 14px; border-radius: var(--app-radius-lg);
  background: color-mix(in srgb, var(--app-primary) 5%, var(--app-bg-card));
  border: 1px dashed color-mix(in srgb, var(--app-primary) 35%, transparent);
  .wiz-branch-title { display: flex; align-items: center; gap: 6px; margin: 0; font-size: 13px; font-weight: 600; color: var(--app-text); }
  .wiz-branch-desc { margin: 0; font-size: 12px; line-height: 1.7; color: var(--app-text-secondary); }
  .wiz-diagram { margin-top: 0; }
}

/* S13-U10 追改：首分支真表单（两列网格，375 宽降单列；字段样式复用 wiz-field/wiz-label） */
.wiz-branch-form {
  display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 10px; margin-top: 4px;
  .wiz-field { max-width: none; }
  @media (max-width: 480px) { grid-template-columns: 1fr; }
}

.wiz-branch-err {
  display: flex; align-items: center; gap: 6px; margin-top: 2px; font-size: 12px;
  color: var(--app-color-danger-text-on-tint);
}

/* —— 第 4 步：插件 chips —— */
.wiz-chips { display: flex; flex-wrap: wrap; gap: 8px; }
.wiz-chips-empty { font-size: 13px; color: var(--app-text-quaternary); }

/* 两级类名压过 FcButton 自身同特异性样式，保证选中态可见 */
.wiz-chips .wiz-chip.is-on {
  color: var(--app-primary); border-color: var(--app-primary);
  background: color-mix(in srgb, var(--app-primary) 10%, transparent);
}
.wiz-chip:focus-visible { outline: 2px solid var(--app-focus-ring); outline-offset: 2px; }

/* —— 第 5 步：汇总 —— */
.wiz-summary {
  display: flex; flex-direction: column; gap: 10px; padding: 14px;
  background: var(--app-bg-muted); border-radius: var(--app-radius-lg);
  .wiz-summary-title { margin: 0; font-size: 13px; font-weight: 600; color: var(--app-text); }
}

.wiz-summary-rows { display: flex; flex-direction: column; gap: 8px; margin: 0; }
.wiz-sum-row {
  display: flex; gap: 12px; font-size: 13px;
  dt { flex: 0 0 72px; color: var(--app-text-secondary); }
  dd { flex: 1; margin: 0; color: var(--app-text); word-break: break-all; }
}

.wiz-mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }

/* —— 右栏：实时预览 —— */
.wiz-rail-title { margin: 0 0 10px; font-size: 13px; font-weight: 600; color: var(--app-text); }
.wiz-preview { display: flex; flex-direction: column; gap: 4px; }
.pv-node {
  display: flex; align-items: baseline; gap: 8px; padding: 7px 10px; font-size: 12px;
  background: var(--app-bg-muted); border-radius: var(--app-radius-md);
}
.pv-key { flex: 0 0 auto; color: var(--app-text-secondary); }
.pv-value {
  min-width: 0; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; color: var(--app-text);
  &.is-pending { color: var(--app-text-quaternary); }
}
.pv-link { width: 1.5px; height: 12px; margin-left: 20px; background: var(--app-text-quaternary); }

/* —— 右栏：配置进度 —— */
.wiz-progress {
  display: flex; flex-direction: column; gap: 8px; margin: 0; padding: 0; list-style: none;
  li {
    display: flex; align-items: center; gap: 8px; font-size: 12px; color: var(--app-text-secondary);
    &.is-done { color: var(--app-text); .fc-icon { color: var(--app-color-success); } }
  }
}

/* —— 底部操作条 —— */
.wiz-actions {
  position: sticky; bottom: 0; z-index: 5; display: flex; align-items: center; gap: 10px; padding: 12px 16px;
  background: var(--app-bg-card); border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-lg); box-shadow: var(--app-shadow-sm);
}
.wiz-actions-main { display: flex; align-items: center; gap: 8px; margin-left: auto; }

/* —— 响应式 / PRM —— */
@media (max-width: 1023px) {
  .wiz-grid { grid-template-columns: 1fr; }
}
@media (max-width: 767px) {
  .wiz-cards { grid-template-columns: 1fr; }
  .wiz-steps {
    flex-wrap: wrap;
    .wiz-steps-line { display: none; }
  }
}
@media (prefers-reduced-motion: reduce) {
  .wiz-card { transition: none; }
}
</style>
