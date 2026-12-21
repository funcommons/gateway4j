<template>
  <div ref="pageEl" class="ped-page" data-testid="ped-page">
    <FcSectionHeader
      :title="isEdit ? t('v2.plugins.editTitle') : t('v2.plugins.createTitle')"
      :back="true"
      @back="cancel"
    >
      <template #actions>
        <FcTag v-if="titleStageBadge" color="primary" size="sm" :data-testid="`ped-stage-${form.plugin_id}`">{{ titleStageBadge }}</FcTag>
      </template>
    </FcSectionHeader>

    <!-- Load failed: i18n headline + raw server message; tabs stay unmounted -->
    <div v-if="loadError" class="hint-banner is-error ped-banner" data-testid="ped-load-error" role="alert">
      <FcIcon name="ri-error-warning-line" :size="14" />
      <span>{{ t('v2.plugins.loadFailed') }}</span>
      <span class="ped-banner-msg">{{ loadError }}</span>
    </div>

    <!-- Edit fetch pending: skeleton instead of tabs; create mode never loads -->
    <FcSkeleton v-else-if="loading" variant="text" :rows="5" data-testid="ped-skeleton" />

    <FcSection v-else>
      <!-- Single-pane editor: the basic tab is the full form and is permanently the active tab;
           the type tabs are section quick-nav (click scrolls to the section, no pane swap) -->
      <FcTabsPanel :model-value="'basic'" :tabs="tabs" data-testid="ped-tabs" @tab-click="scrollToSection">
        <template #tab-basic>
          <div class="ped-form">
            <div class="ped-field">
              <label class="ped-label" for="ped-name">{{ t('v2.plugins.fieldName') }}</label>
              <el-input class="fc-input" id="ped-name" v-model="form.plugin_name" maxlength="50" :disabled="isEdit" data-testid="ped-f-name" />
              <p v-if="errors.plugin_name" class="ped-err" data-testid="ped-err-plugin_name" role="alert">{{ errors.plugin_name }}</p>
            </div>
            <div class="ped-field">
              <label class="ped-label" for="ped-plugin-id">{{ t('v2.plugins.fieldId') }}</label>
              <el-input class="fc-input" id="ped-plugin-id" v-model="form.plugin_id" maxlength="50" :disabled="isEdit" data-testid="ped-f-plugin-id" />
              <p v-if="errors.plugin_id" class="ped-err" data-testid="ped-err-plugin_id" role="alert">{{ errors.plugin_id }}</p>
            </div>
            <div class="ped-field">
              <span class="ped-label">{{ t('v2.plugins.fieldType') }}</span>
              <FcSegmented v-model="form.plugin_type" :options="typeOpts" :disabled="isEdit" data-testid="ped-f-type" />
            </div>
            <div class="ped-field">
              <span class="ped-label">{{ t('v2.plugins.fieldPlacement') }}</span>
              <p class="ped-hint" data-testid="ped-placement" role="status">
                <template v-if="isEdit">{{ placementSummaryText(placementShared, placementRouteCount, t) }}</template>
                <template v-else>
                  {{ t('v2.plugins.placementCreateHint') }}
                  <button type="button" class="ped-place-link" data-testid="ped-placement-link" @click="goChainPage">
                    {{ t('v2.plugins.placementChainLink') }}
                  </button>
                </template>
              </p>
            </div>
            <div class="ped-field ped-field--wide">
              <div class="ped-config-head">
                <label class="ped-label" for="ped-config">{{ t('v2.plugins.fieldConfig') }}</label>
                <!-- S13-U3: form/JSON dual mode switch, rendered only when the builtin schema is
                     available (markup = ScgRoutesForm scg-view-btn twin, per-option testids).
                     Default is the form mode (point-and-pick over hand-typing); the choice lives
                     for the page lifetime only. -->
                <button
                  type="button"
                  class="ped-guide-link"
                  data-testid="ped-config-guide"
                  @click="guideOpen = true"
                >
                  <FcIcon name="ri-book-open-line" :size="13" />
                  <span>{{ t('v2.plugins.configGuide') }}</span>
                </button>
                <div
                  v-if="hasConfigSchema"
                  class="ped-config-modes"
                  role="group"
                  :aria-label="t('v2.plugins.configModeLabel')"
                  data-testid="ped-config-mode"
                >
                  <button
                    type="button"
                    class="ped-mode-btn"
                    data-testid="ped-config-mode-form"
                    :class="{ 'is-on': configMode === 'form' }"
                    :aria-pressed="configMode === 'form' ? 'true' : 'false'"
                    @click="onConfigModeFormClick"
                  >
                    <span>{{ t('v2.plugins.configModeForm') }}</span>
                  </button>
                  <button
                    type="button"
                    class="ped-mode-btn"
                    data-testid="ped-config-mode-json"
                    :class="{ 'is-on': configMode === 'json' }"
                    :aria-pressed="configMode === 'json' ? 'true' : 'false'"
                    @click="onConfigModeJsonClick"
                  >
                    <span>{{ t('v2.plugins.configModeJson') }}</span>
                  </button>
                </div>
              </div>
              <!-- S13-U3: schema fetch failure is NOT "no schema" — retryable bar (U1 style);
                   404 (10608/10400) and schema without properties are the honest "no structure" -->
              <LoadErrorBar
                v-if="schemaState === 'error'"
                testid="ped-config-schema-error"
                :message="schemaError"
                @retry="fetchConfigSchema"
              />
              <p v-else-if="schemaState === 'no-schema'" class="ped-hint" data-testid="ped-config-no-schema">
                {{ t('v2.plugins.configNoSchema') }}
              </p>
              <p v-if="switchError" class="ped-err" data-testid="ped-config-switch-error" role="alert">
                {{ t('v2.plugins.configSwitchInvalid') }}
              </p>
              <!-- S13-U3: form mode renders the shared PluginDynamicForm with a MOUNT-TIME seed ref
                   (stable identity: re-emitting a fresh object per update would re-trigger the
                   child's deep prop watch → copy → emit recursion, see file head). Every child
                   emit lands in onFormModel which serializes back into form.config (a JSON STRING
                   — the submit path is untouched; server-side validateConfig stays the authority). -->
              <div
                v-if="configMode === 'form' && hasConfigSchema"
                :key="`cfg-${form.plugin_id}:${seedEpoch}`"
                class="ped-config-form"
                data-testid="ped-config-form"
              >
                <p v-if="unknownKeyCount > 0" class="ped-hint" data-testid="ped-config-unknown-keys">
                  {{ t('v2.plugins.configUnknownKeys', { n: unknownKeyCount }) }}
                </p>
                <PluginDynamicForm :plugin-id="form.plugin_id" :model-value="formSeed" @update:model-value="onFormModel" />
              </div>
              <!-- OPT-5: config JSON editor upgraded to FcCodeEditor (CodeMirror 6 wrapper, lazily
                   imported so CodeMirror never enters the main bundle). While the editor chunk is
                   in flight, an interim plain textarea takes the SAME cde-content slot with the
                   same v-model, so DOM-baseline dirty tracking never misses (and the swap is a
                   same-slot same-value replacement). Label association rides the id passthrough;
                   cde-content aria-label is the 2nd belt. -->
              <FcCodeEditor
                v-else-if="editorChunkReady"
                id="ped-config"
                v-model="form.config"
                :maxlength="10000"
                :aria-label="t('v2.plugins.codeEditorAria')"
              />
              <el-input class="fc-input"
                v-else
                id="ped-config"
                v-model="form.config"
                type="textarea"
                :rows="6"
                :maxlength="10000"
                data-testid="cde-content"
              />
              <p v-if="errors.config" class="ped-err" data-testid="ped-err-config" role="alert">{{ errors.config }}</p>
            </div>
            <div class="ped-field ped-field--wide">
              <BypassRulesEditor :model-value="editorBypassRules" @update:model-value="onEditorBypassRulesUpdate" />
            </div>
            <div class="ped-field ped-field--wide">
              <label class="ped-label" for="ped-remark">{{ t('v2.plugins.fieldRemark') }}</label>
              <el-input class="fc-input" id="ped-remark" v-model="form.remark" type="textarea" :rows="3" maxlength="200" data-testid="ped-f-remark" />
              <p v-if="errors.remark" class="ped-err" data-testid="ped-err-remark" role="alert">{{ errors.remark }}</p>
            </div>

            <!-- GROOVY script section -->
            <div v-if="form.plugin_type === 'GROOVY'" class="ped-field ped-field--wide" data-section="groovy">
              <label class="ped-label" for="ped-script">{{ t('v2.plugins.fieldScript') }}</label>
              <el-input class="fc-input"
                id="ped-script"
                v-model="form.script_content"
                type="textarea"
                :rows="14"
                :maxlength="65536"
                placeholder="def x = 1; return true"
                data-testid="ped-f-script"
              />
              <div class="ped-groovy-bar">
                <FcButton variant="secondary" size="sm" data-testid="ped-groovy-validate" @click="validateScript">
                  {{ t('v2.plugins.validateScript') }}
                </FcButton>
                <p
                  v-if="groovyResult"
                  class="ped-hint"
                  :class="{ 'is-error': groovyFailed }"
                  data-testid="ped-groovy-result"
                  role="status"
                >{{ groovyResult }}</p>
              </div>
            </div>

            <!-- JAR upload section -->
            <div v-if="form.plugin_type === 'JAR'" class="ped-field ped-field--wide" data-section="jar">
              <span class="ped-label">{{ t('v2.plugins.fieldJar') }}</span>
              <FcDropZone
                accept=".jar"
                :max-size="MAX_JAR_SIZE"
                :multiple="false"
                data-testid="ped-jar-dropzone"
                @drop="onJar"
                @reject="onJarReject"
              >
                <span class="ped-drop-hint">{{ t('v2.plugins.jarDropHint') }}</span>
              </FcDropZone>
              <p v-if="form.jar_file" class="ped-hint" data-testid="ped-jar-file">{{ t('v2.plugins.jarSelected') }}{{ form.jar_file.name }}</p>
            </div>

            <!-- GROUP members section -->
            <div v-if="form.plugin_type === 'GROUP'" class="ped-field ped-field--wide" data-section="group">
              <span class="ped-label">{{ t('v2.plugins.fieldGroupMembers') }}</span>
              <FcSelect v-model="form.group_member_ids" :options="memberOptions" multiple filterable data-testid="ped-f-group-members" />
            </div>
          </div>
        </template>
      </FcTabsPanel>

      <div class="ped-footer">
        <p v-if="saveError" class="ped-err ped-save-error" data-testid="ped-save-error" role="alert">{{ saveError }}</p>
        <div class="ped-actions">
          <FcButton variant="secondary" data-testid="ped-cancel" @click="cancel">{{ t('common.cancel') }}</FcButton>
          <FcButton
            v-if="canEdit('plugin')"
            variant="primary"
            :loading="saving"
            data-testid="ped-save"
            @click="save"
          >{{ t('common.save') }}</FcButton>
        </div>
      </div>
    </FcSection>
    <PluginGuideDrawer v-model:open="guideOpen" :plugin-type-id="form.plugin_id" />
  </div>
</template>

<script setup lang="ts">
/**
 * S24-U1（契约 §16.7 插件位置模型，2026-12-08）：scope 分段控件与排序号输入（含其错误条）
 * 随行模型删除（gw_plugin 去 scope/sort_order，顺序只属于位置）；创建/编辑 payload
 * （JSON 与 FormData 两条路径）不再携带二者；新增只读位置摘要 ped-placement
 * （编辑态读详情派生 in_shared_chain/route_count，文案与列表 plg-placement 同源 =
 * utils/pluginPlacement.ts；创建态提示「创建后到链路页放置」+ /v2/plugins/chain 链接）。
 * 下文涉及 scope/sort_order 的历史裁决自本票起失效（保留存档）。
 *
 * P4a-1-C：v2 插件编辑器页（契约 docs/archive/ui-v2/实施契约.md §4 P4 表 P4a 行①，2026-11-07）。
 * 移植自旧 src/views/plugins/Editor.vue（旧树零改动，语义随迁），裁决与收紧点：
 * - 路由 /v2/plugins/editor/:id?（V2PluginEditor）：:id 缺省或保留字 'new' = create 模式（不发
 *   getPlugin）；其余 id = edit 模式，getPlugin 用【gw_plugin 行主键】（Chain 市场管理钮深链）。
 * - create 模式下 query.type ∈ {BUILTIN,JAR,GROOVY,GROUP} 时预选该类型（市场区深链
 *   /v2/plugins/editor/new?type=JAR|GROOVY 依赖此语义）；非法/缺省 → GROOVY。
 * - 编辑模式收紧（相对旧 UI）：name/id/type/scope 禁改（disabled）。scope 为 F 步修正
 *   （V 轮实播实证：PATCH /v1/plugins/{id} 对 scope 变更静默忽略 —— 返回 200 但记录仍
 *   ROUTE；edit 可改 scope = 保存成功假象，UX 欺骗，故禁改；payload 仍随迁 scope 现值，
 *   与后端静默忽略语义兼容）。name/id/type 禁改且 updatePlugin 的 payload ——
 *   JSON 与 FormData 一并 ——【不回传 plugin_name/plugin_id/plugin_type】（旧 FormData 曾回传
 *   plugin_name：字段既已禁改，回传即说谎，v2 一律剔除）。禁改字段同时跳过客户端校验
 *   （name 2-50 位字母数字下划线规则只在 create 生效，edit 回填值不受 create 规则追溯）。
 * - create 成功 → toast.success + 跳 /v2/plugins/chain（P4a-1 时点唯一已注册的 v2 插件落点，
 *   /v2/plugins 列表页归 P4a-2）；edit 成功 → toast + 停留本页 + getPlugin 重拉 + dirty 清零。
 * - 校验走【手写 Wizard 模式】（routes/Wizard.vue 先例，不用 el-form）：save 前置 validateAll，
 *   逐字段产出 errors[prop] 渲染到 ped-err-<prop>；后端 BusinessError.errors 经 mapFieldErrors
 *   合并注入同一位置（后端原文直出，不走 i18n）。
 * - sort_order 数字输入走 FcInput type="number" :min/:max（EP ElInputNumber 的 data-testid 只落
 *   包裹 div、到不了原生 input —— 测试按 input[data-testid] 取值，见微裁决）；上限 1-9999 由
 *   min/max 属性 + 校验层共同把守。
 * - tab 结构：basic = 全量表单视图，恒为激活 tab（契约「BASIC 恒为初始激活」）；类型 tab 作
 *   区块快导航（点击滚动定位到对应区块，content pane 与 basic 内区块同源同 testid，同一时刻
 *   只挂载一个 pane，不会重复）。tab 集 = basic 恒在 + groovy/jar/group 按 plugin_type 条件。
 * - 64KB Blob 上限（GROOVY 脚本）、50MB .jar 单文件（FcDropZone max-size，reject 兜底
 *   jarSizeExceeded 文案）。
 * - OPT-5（2026-11-10，v2 优化建议 #4）：config 字段 FcInput textarea → FcCodeEditor
 *   （CodeMirror 6 封装，对标 APISIX 表单/JSON 双模）。defineAsyncComponent 动态 import
 *   懒加载（CodeMirror 不进主 bundle）；v-model 链路（form.config）与提交校验链路零改动
 *   （validateAll 的 JSON.parse 前置门原样保留）；契约与组件行为见
 *   src/views-v2/plugins/__tests__/Editor.code-editor.test.ts 与
 *   src/components-v2/editor/__tests__/FcCodeEditor.test.ts 头注。
 * - 横切全随迁：loadEpoch 竞态防护 / 骨架 / 错误态 / 脏离开 confirm({variant:'danger'})；
 *   dirtyTracking 在 load 完成的 nextTick 之后才开启，避免回填被误标脏。
 * - 脏离开守卫用 router.beforeEach（按路由 name 圈定、onUnmounted 解绑）而不是
 *   onBeforeRouteLeave：后者依赖 <router-view> 注入的 matchedRouteKey，在无 RouterView 的挂载
 *   环境（单测直挂）不注册。另配 DOM 基线兜底：VTU 对带 disabled 属性的输入不派发事件，
 *   禁改字段的 DOM 直改进不了响应式 dirty 通道 —— 离开时对比表单 DOM 值与 load 后基线；
 *   create 成功跳转前清空基线（保存成功不算脏）。
 * - S13-U3 返工（V 实播抓到的既有缺陷）：守卫只覆盖站内 pushState 导航 —— router.back() 在
 *   跨文档历史（刷新/直达/站外）是跨文档遍历不进守卫，脏改动静默丢失。双修：
 *   ① cancel() 改为站内 push（有站内来路回了路，来路仍是编辑器或无来路去插件列表）；
 *   ② 注册 beforeunload（脏时 preventDefault，浏览器原生提示覆盖刷新/关标签/站外跳转），
 *      handler 动态读 dirty/domDrifted，保存成功/重拉后自动放行，挂载即注册卸载才移除。
 * - SDK only（无 el-* 直用）；template 块零 CJK（文案一律 t()）；颜色 token-only。
 *
 * S13-U3（2026-11-27，契约 §11 票面 A）：配置字段「表单 ⇄ JSON」双模式。
 * - 有内置 schema（getBuiltinSchema(pluginId) 成功且 config_schema.properties 非空）→ 出
 *   模式切换（markup = ScgRoutesForm scg-view-btn 同款双钮，testid ped-config-mode /
 *   -form / -json）；缺省进表单模式（能点选就不手敲），选择页面生命周期内记忆（ref）。
 * - 表单模式渲染【既有共享组件 PluginDynamicForm】（:plugin-id + :model-value 对象）；
 *   其 update:modelValue → JSON.stringify 写回 form.config —— 提交仍发 JSON 字符串，
 *   服务端 validateConfig 仍是权威（Editor.code-editor.test.ts 措辞裁决不违背，页面不直调）。
 *   【死循环侦察实证】：parent 若对每次 emit 换新对象回传（{...v}），child 的
 *   props.modelValue deep watch 会重拷 model → 再 emit → Vue「Maximum recursive updates
 *   exceeded」熔断（探针 102 次 emit 实录）。故 model-value 用【装载期一次性 seed】的稳定
 *   引用（formSeed 只在进表单/换插件/重拉时重新赋值），child emit 单向流入 form.config。
 * - JSON 模式 = OPT-5 现状逐字保留（FcCodeEditor / 过渡 textarea 同 testid 同 v-model，
 *   DOM 基线 dirty 通道不变）；json → form 拒切语义：当前串不是合法 JSON 对象（解析失败 /
 *   数组 / 标量）→ 停留 JSON + ped-config-switch-error 行内提示，用户文本不清空。
 * - 取数时序：plugin_id 变化 → 防抖 400ms 再取（新建模式用户手输，不每击键发请求）。
 *   失败显式：BusinessError 10608（PLUGIN_NOT_FOUND）/10400（NOT_FOUND 兼容）= 404 族 →
 *   「没有结构」说明（ped-config-no-schema）；其它错误（5xx/10001）→ 可重试失败条
 *   （LoadErrorBar，ped-config-schema-error）—— 失败 ≠ 没结构（U1 口径）。plugin_id 空 =
 *   取数未发生 = 不出任何说明。
 * - 未知字段不丢：PluginDynamicForm 的 model 是 {...modelValue} 整对象拷贝，schema 之外
 *   的键跟着走（表单改字段再切 JSON，未知键仍在，测试钉住）；表单上方出计数说明
 *   （ped-config-unknown-keys）。
 * - 默认值回填不误标脏：PluginDynamicForm 装载 schema 后给缺省 key 填默认值并 emit —— 该
 *   次 emit（与一切「只新增 schema 缺省值」的 emit）不写回 form.config、不置脏
 *   （onFormModel 的 isDefaultsFill 判定，规则镜像 child 回填逻辑）；只有用户真正改表单
 *   字段才写回 + dirty。进页面什么都不动 → 离开不弹「未保存」（测试钉住）。
 * - DOM 基线：配置区形态变化（模式切换 / schema 状态 / 编辑器 chunk 换装）后重取基线
 *   （configAreaShape watcher），否则 cde-content 出入 DOM 会让 domDrifted() 假阳性。
 */
import { computed, defineAsyncComponent, nextTick, onMounted, onUnmounted, ref, watch, type Component } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { useFcConfirm } from '@/composables/useFcConfirm'
import { usePermission } from '@/composables/usePermission'
import {
  FcButton, FcDropZone, FcIcon, FcSection, FcSectionHeader, FcSegmented, FcSelect, FcSkeleton, FcTabsPanel, FcTag, toast
} from '@/components'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'
import PluginDynamicForm from '@/components/PluginDynamicForm.vue'
import PluginGuideDrawer from '@/views-v2/plugins/components/PluginGuideDrawer.vue'
import BypassRulesEditor, { type BypassRuleItem } from '@/components/BypassRulesEditor.vue'
import { createPlugin, getPlugin, getBuiltinSchema, listBuiltinTypes, listPlugins, updatePlugin, validateGroovy, type BuiltinTypeMeta, type PluginItem } from '@/api/plugins'
import { stageBadgeText } from '@/utils/pluginStages'
import { placementSummaryText } from '@/utils/pluginPlacement'
import { BusinessError, mapFieldErrors } from '@/api/http'

const { t } = useI18n()
const { confirm } = useFcConfirm()
const { canEdit } = usePermission()
const route = useRoute()
const router = useRouter()
const guideOpen = ref(false)

// ── OPT-5：config 字段封装编辑器（CodeMirror 6 封装）——必须【动态 import】懒加载
//    （CodeMirror 体量禁止进主 bundle，构建已有 1.36MB chunk advisory）；fs 边界契约
//    见 src/views-v2/plugins/__tests__/Editor.code-editor.test.ts：全仓 CodeMirror import
//    只允许出现在 src/components-v2/editor/**，本页零直引。校验语义零改动：save() 仍前置
//    validateAll()（JSON.parse(f.config) + configJsonInvalid）门槛，编辑器即时解析只是
//    反馈，提交权威仍是服务端 validateConfig。
//    模块作用域即起 import（仍是动态 import = 独立 chunk，主 bundle 不含）：Editor 页模块
//    加载时就开始拉取编辑器 chunk，把 fs/网络成本前移到挂载之前。chunk 就绪前的过渡期渲染
//    同 testid 同 v-model 的原生 textarea（editorChunkReady 分支）：collectDomValues 的 DOM
//    基线从首帧起就覆盖 config 编辑区，chunk 到位后的换装是同位同值替换 → 脏离开零假阳性；
//    loader 显式取 .default（等 await import 写法，契约允许）：vi.mock 工厂产出的 mock 命名
//    空间不带 __esModule/toStringTag('Module')，Vue 异步壳无法自动抽取（探针实证）。 ────
const fcCodeEditorModule = import('@/components-v2/editor/FcCodeEditor.vue')
const editorChunkReady = ref(false)
/** S13-U3：editorChunkReady 翻起后异步壳（defineAsyncComponent）还要再一拍才把 cde-content
 *  渲回 DOM —— 中间存在「过渡 textarea 已卸载、壳未渲染」的输入数凹陷窗口；DOM 基线若落在
 *  窗口内，domDrifted() 恒真（脏离开假阳性）。此位在壳渲染稳定后翻起，纳入 configAreaShape
 *  触发基线重取（探针实证：Editor.test.ts「表单未改 → 不弹确认」因此假阳性）。 */
const configShellSettled = ref(false)
void fcCodeEditorModule.then(async () => {
  editorChunkReady.value = true
  await nextTick()
  await nextTick()
  configShellSettled.value = true
}).catch(() => {
  /* chunk 失败：停留过渡期 textarea（降级语义同组件内 fallback），无窗口可言 */
  configShellSettled.value = true
})
const FcCodeEditor = defineAsyncComponent(async () => {
  const mod: { default: Component } = await fcCodeEditorModule
  return mod.default
})

const TYPE_SET = new Set<string>(['BUILTIN', 'JAR', 'GROOVY', 'GROUP'])
const NAME_RE = /^[a-zA-Z0-9_]{2,50}$/
const MAX_JAR_SIZE = 50 * 1024 * 1024 // 50MB
const MAX_SCRIPT_SIZE = 64 * 1024 // 64KB

type PluginRow = PluginItem & { script_content?: string | null; group_member_ids?: string[] | null }

interface EditorForm {
  plugin_name: string
  plugin_id: string
  plugin_type: string
  config: string
  script_content: string
  jar_file: File | null
  remark: string
  group_member_ids: string[]
}

// ── S24-U1：位置摘要数据源（详情派生 in_shared_chain/route_count；创建态恒 false/0）──
const placementShared = ref(false)
const placementRouteCount = ref(0)
function goChainPage() {
  void router.push('/v2/routes/topology')
}

// ── 模式判定（:id 缺省 / 'new' = create；query.type 预选）──────────────────
const routeParam = computed(() => {
  const v = route.params.id
  return Array.isArray(v) ? String(v[0] ?? '') : String(v ?? '')
})
const editId = computed(() => (routeParam.value === '' || routeParam.value === 'new' ? '' : routeParam.value))
const isEdit = computed(() => editId.value !== '')

function blankForm(): EditorForm {
  const qt = String(route.query.type ?? '')
  return {
    plugin_name: '',
    plugin_id: '',
    plugin_type: TYPE_SET.has(qt) ? qt : 'GROOVY',
    config: '{}',
    script_content: '',
    jar_file: null,
    remark: '',
    group_member_ids: []
  }
}

const form = ref<EditorForm>(blankForm())
const tab = ref('basic')
const pageEl = ref<HTMLElement | null>(null)
const loading = ref(false)
const loadError = ref('')
const saving = ref(false)
const saveError = ref('')
const errors = ref<Record<string, string>>({})
const groovyResult = ref('')
const groovyFailed = ref(false)
const dirty = ref(false)
let dirtyTracking = false
let loadEpoch = 0

// ── S13-U3：配置字段「表单 ⇄ JSON」双模式状态（详细裁决见文件头注）─────────
type ConfigSchemaState = 'idle' | 'loading' | 'ready' | 'no-schema' | 'error'
/** 404 族判定码：10608 PLUGIN_NOT_FOUND（主，BuiltinPluginTypeService.getSchema）+ 10400（framework4j ApiCode.NOT_FOUND 兼容，Detail.vue/DecisionTree.vue 同口径） */
const SCHEMA_NOT_FOUND_CODES = [10608, 10400]
const SCHEMA_FETCH_DEBOUNCE_MS = 400

const schemaState = ref<ConfigSchemaState>('idle')
const builtinSchema = ref<any>(null)
const schemaError = ref('')
/** 用户选的配置模式（页面生命周期内记忆；实际渲染 = configMode + hasConfigSchema 双门） */
const configMode = ref<'form' | 'json'>('json')
/** 表单模式 seed：装载期一次性赋值的稳定引用（换新对象回传 = 回环，见头注）；epoch 驱动 remount */
const formSeed = ref<Record<string, unknown>>({})
const seedEpoch = ref(0)
/** json 拒切提示（ped-config-switch-error） */
const switchError = ref(false)
// 非响应式通道（避免多余渲染/回环；测试经 DOM 行为断言）
let jsonTouched = false
let formTouched = false
let lastFormObj: Record<string, unknown> = {}
let configWriteGuard = false
let schemaTimer: ReturnType<typeof setTimeout> | null = null

/** 合法 JSON 对象解析：空/纯空白 = 空对象（validateAll 同口径「空配置合法」）；数组/标量/坏串 = 拒 */
function tryParseJsonObject(text: string): { ok: boolean; value: Record<string, unknown> } {
  const raw = String(text ?? '').trim()
  if (raw === '') return { ok: true, value: {} }
  try {
    const parsed: unknown = JSON.parse(raw)
    if (parsed && typeof parsed === 'object' && !Array.isArray(parsed)) {
      return { ok: true, value: parsed as Record<string, unknown> }
    }
    return { ok: false, value: {} }
  } catch {
    return { ok: false, value: {} }
  }
}

const schemaProperties = computed<Record<string, any>>(() => builtinSchema.value?.config_schema?.properties ?? {})
const hasConfigSchema = computed(() => schemaState.value === 'ready' && Object.keys(schemaProperties.value).length > 0)

/** schema 之外的字段数（表单模式上方计数说明；直接读 form.config，两模式口径一致） */
const unknownKeyCount = computed(() => {
  if (!hasConfigSchema.value) return 0
  const parsed = tryParseJsonObject(form.value.config)
  if (!parsed.ok) return 0
  const props = schemaProperties.value
  return Object.keys(parsed.value).filter((k) => !(k in props)).length
})

/** 进表单模式：重置 seed（新对象 + epoch++ 触发 :key remount）并记忆用户选择 */
function enterFormMode(seed: Record<string, unknown>) {
  formSeed.value = seed
  seedEpoch.value++
  lastFormObj = seed
  configMode.value = 'form'
  switchError.value = false
}

const editorBypassRules = computed<BypassRuleItem[]>(() => {
  const parsed = tryParseJsonObject(form.value.config)
  if (!parsed.ok || !Array.isArray(parsed.value.bypassRules)) return []
  return parsed.value.bypassRules as BypassRuleItem[]
})

function onEditorBypassRulesUpdate(nextRules: BypassRuleItem[]) {
  const parsed = tryParseJsonObject(form.value.config)
  const obj: Record<string, any> = parsed.ok ? { ...parsed.value } : {}
  if (nextRules.length > 0) {
    obj.bypassRules = nextRules
  } else {
    delete obj.bypassRules
  }
  form.value.config = JSON.stringify(obj, null, 2)
  formSeed.value = { ...obj }
  if (dirtyTracking) dirty.value = true
}

/** schema 取数（防抖后调用；plugin_id 空 = 取数未发生，不出任何说明） */
async function fetchConfigSchema() {
  const pid = form.value.plugin_id.trim()
  if (!pid) {
    schemaState.value = 'idle'
    builtinSchema.value = null
    return
  }
  schemaState.value = 'loading'
  schemaError.value = ''
  try {
    const meta: any = await getBuiltinSchema(pid)
    builtinSchema.value = meta ?? null
    if (Object.keys(schemaProperties.value).length > 0) {
      schemaState.value = 'ready'
      const parsed = tryParseJsonObject(form.value.config)
      if (configMode.value === 'form') {
        // 换插件/重拉后回到就绪：用当前 config 重置 seed（:key 变化 remount 表单）
        enterFormMode(parsed.ok ? parsed.value : {})
      } else if (!jsonTouched && parsed.ok) {
        // 缺省进表单模式（能点选就不手敲）：用户没动过 JSON 且当前串是合法 JSON 对象才自动切
        enterFormMode(parsed.value)
      }
    } else {
      schemaState.value = 'no-schema'
    }
  } catch (e: any) {
    builtinSchema.value = null
    if (e instanceof BusinessError && SCHEMA_NOT_FOUND_CODES.includes(e.code)) {
      // 404 族 = 该插件没有内置结构（自定义 JAR/Groovy 或未知名），不是「失败」
      schemaState.value = 'no-schema'
    } else {
      schemaState.value = 'error'
      schemaError.value = e?.message || t('v2.plugins.configSchemaLoadFailed')
    }
  }
}

/** plugin_id 变化 → 防抖取 schema（新建模式用户手输；edit 装载同通道，延迟无感） */
watch(() => form.value.plugin_id, () => {
  if (schemaTimer) clearTimeout(schemaTimer)
  if (!form.value.plugin_id.trim()) {
    schemaState.value = 'idle'
    builtinSchema.value = null
    return
  }
  schemaTimer = setTimeout(() => {
    schemaTimer = null
    void fetchConfigSchema()
  }, SCHEMA_FETCH_DEBOUNCE_MS)
})

/** 用户在 JSON 编辑器里动过文本（决定 schema 就绪时是否自动进表单 + 清拒切提示） */
watch(() => form.value.config, () => {
  if (configWriteGuard) return
  switchError.value = false
  if (dirtyTracking && configMode.value === 'json') jsonTouched = true
})

/** 配置区形态变化（模式切换/schema 状态/编辑器 chunk 换装与异步壳渲染稳）→ DOM 基线重取
 *  （防 domDrifted 假阳性；两拍 nextTick 等 defineAsyncComponent 壳把 cde-content 渲回） */
const configAreaShape = computed(() =>
  `${configMode.value}|${schemaState.value}|${editorChunkReady.value ? 'cde' : 'ta'}|${configShellSettled.value ? 'ok' : 'load'}`
)
watch(configAreaShape, async () => {
  await nextTick()
  await nextTick()
  if (domBaseline !== null) snapshotDomBaseline()
})

/** 程序性写回（表单→JSON 的缺省物化）：守卫住 dirty 与 jsonTouched 通道，不清既有脏 */
function writeConfigProgrammatic(next: string) {
  configWriteGuard = true
  form.value.config = next
  void nextTick(() => {
    configWriteGuard = false
  })
}

/** 表单钮：当前串必须是合法 JSON 对象才放行；拒切 = 停留 JSON + 行内提示（用户文本不动） */
function onConfigModeFormClick() {
  if (configMode.value === 'form') return
  const parsed = tryParseJsonObject(form.value.config)
  if (!parsed.ok) {
    switchError.value = true
    return
  }
  enterFormMode(parsed.value)
}

/** JSON 钮：恒放行，表单当前对象 2 空格缩进序列化进 form.config（守卫写回，不制造脏） */
function onConfigModeJsonClick() {
  if (configMode.value === 'json') return
  switchError.value = false
  writeConfigProgrammatic(JSON.stringify(lastFormObj ?? {}, null, 2))
  configMode.value = 'json'
}

/** 该 emit 是否只是「补齐 schema 缺省 key 的回填」（镜像 PluginDynamicForm 回填规则）：
 *  既有键全不变 + 新增键 ∈ schema 且值 = prop.default 或该类型缺省 → 不算用户编辑 */
function isDefaultsFill(prev: Record<string, unknown>, next: Record<string, unknown>): boolean {
  const props = schemaProperties.value
  for (const k of Object.keys(prev)) {
    if (JSON.stringify(prev[k]) !== JSON.stringify(next[k])) return false
  }
  const TYPE_FALLBACKS: Record<string, unknown> = { integer: 0, number: 0, boolean: false, array: [], object: '{}' }
  for (const k of Object.keys(next)) {
    if (k in prev) continue
    const prop = props[k]
    if (!prop) return false
    const expected = prop.default !== undefined ? prop.default : (TYPE_FALLBACKS[prop.type] ?? '')
    if (JSON.stringify(next[k]) !== JSON.stringify(expected)) return false
  }
  return true
}

/** 表单 emit 单向流入：缺省回填不写回不置脏（开页不误标脏）；用户真实编辑 → JSON 串写回 + 脏。
 *  【快照裁决】child emit 传的是其内部 model 对象本尊（后续原地深改）——lastFormObj 必须存
 *  独立快照，否则 prev===next（同一引用）→ isDefaultsFill 恒真 → 用户编辑被当回填吞掉。 */
function onFormModel(v: unknown) {
  if (!v || typeof v !== 'object' || Array.isArray(v)) return
  const obj = v as Record<string, unknown>
  const snapshot = JSON.parse(JSON.stringify(obj)) as Record<string, unknown>
  if (!formTouched) {
    if (isDefaultsFill(lastFormObj, snapshot)) {
      lastFormObj = snapshot
      return
    }
    formTouched = true
  }
  lastFormObj = snapshot
  form.value.config = JSON.stringify(obj, null, 2)
}

const tabs = computed(() => {
  const list = [{ value: 'basic', label: t('v2.plugins.tabBasic') }]
  if (form.value.plugin_type === 'GROOVY') list.push({ value: 'groovy', label: t('v2.plugins.tabGroovy') })
  if (form.value.plugin_type === 'JAR') list.push({ value: 'jar', label: t('v2.plugins.tabJar') })
  if (form.value.plugin_type === 'GROUP') list.push({ value: 'group', label: t('v2.plugins.tabGroup') })
  return list
})
const typeOpts = computed(() => [
  { value: 'BUILTIN', label: t('v2.plugins.typeBuiltin') },
  { value: 'JAR', label: t('v2.plugins.typeJar') },
  { value: 'GROOVY', label: t('v2.plugins.typeGroovy') },
  { value: 'GROUP', label: t('v2.plugins.typeGroup') }
])
// ── S23-U2：标题处只读阶段徽章（目录 stages 派生；BUILTIN 且目录可查才渲染）────
const builtinTypes = ref<BuiltinTypeMeta[]>([])
const titleStageBadge = computed(() => {
  if (form.value.plugin_type !== 'BUILTIN') return null
  const item = builtinTypes.value.find((b) => b.plugin_id === form.value.plugin_id)
  return stageBadgeText(item?.stages, t)
})

/** 类型 tab = 区块快导航：滚动定位（即时滚动，无动画 —— PRM 安全），激活 tab 恒为 basic */
function scrollToSection(value: string) {
  if (value === 'basic') return
  const el = pageEl.value?.querySelector(`[data-section="${value}"]`)
  if (el && typeof el.scrollIntoView === 'function') el.scrollIntoView()
}

// ── GROUP 成员候选（旧语义随迁：首页 200 条全量拉取）─────────────────────────
const memberOptions = ref<{ value: string; label: string }[]>([])

async function loadMemberOptions() {
  try {
    const page = await listPlugins({ page: 1, pageSize: 200 })
    memberOptions.value = (page?.records ?? []).map((p) => ({ value: String(p.id), label: String(p.plugin_name ?? p.id) }))
  } catch {
    memberOptions.value = []
  }
}

// ── 加载（loadEpoch 竞态防护；dirtyTracking 在 nextTick 后开启防回填误标脏）──
function applyRow(row: PluginRow) {
  const type = String(row.plugin_type ?? 'GROOVY')
  form.value = {
    plugin_name: String(row.plugin_name ?? ''),
    plugin_id: String(row.plugin_id ?? ''),
    plugin_type: TYPE_SET.has(type) ? type : 'GROOVY',
    config: typeof row.config === 'string' ? row.config : JSON.stringify(row.config ?? {}),
    script_content: String(row.script_content ?? ''),
    jar_file: null,
    remark: String(row.remark ?? ''),
    group_member_ids: Array.isArray(row.group_member_ids) ? row.group_member_ids.map(String) : []
  }
  // S24-U1：位置摘要数据源（派生字段旧后端缺失 → false/0 = 「未放置」）
  placementShared.value = !!row.in_shared_chain
  placementRouteCount.value = Number(row.route_count ?? 0)
  tab.value = 'basic'
}

/** 表单 DOM 值快照（脏离开兜底比对用，见文件头注） */
function collectDomValues(): string[] {
  const root = pageEl.value
  if (!root) return []
  return Array.from(root.querySelectorAll<HTMLInputElement | HTMLTextAreaElement>('input[data-testid], textarea[data-testid]'))
    .map((el) => el.value)
}

let domBaseline: string | null = null

function snapshotDomBaseline() {
  domBaseline = JSON.stringify(collectDomValues())
}

/** 等配置区 DOM 形态稳定（chunk 到位 + defineAsyncComponent 壳把 cde-content 渲回）再取
 *  DOM 基线：load 收尾若落在「过渡 textarea 已卸载、壳未渲染」的凹陷窗口，基线少一个输入
 *  → domDrifted() 恒真（脏离开假阳性，探针实证）。chunk 失败分支 settled 恒真，立即返回。 */
function waitConfigAreaStable(): Promise<void> {
  if (configShellSettled.value) return Promise.resolve()
  return new Promise((resolve) => {
    const stop = watch(configShellSettled, () => {
      stop()
      resolve()
    })
  })
}

function domDrifted(): boolean {
  if (domBaseline === null) return false
  return JSON.stringify(collectDomValues()) !== domBaseline
}

/** S13-U3：装载/重拉时重置配置双模式的一次性状态（configMode = 用户选择，跨重拉记忆） */
function resetConfigEditorState() {
  jsonTouched = false
  formTouched = false
  lastFormObj = {}
  switchError.value = false
}

/** 表单就位后：若表单模式在场（用户选过表单 + schema 就绪），用新 config 重置 seed 重挂表单 */
function reseedFormModeIfActive() {
  if (configMode.value === 'form' && hasConfigSchema.value) {
    const parsed = tryParseJsonObject(form.value.config)
    enterFormMode(parsed.ok ? parsed.value : {})
  }
}

async function load() {
  dirtyTracking = false
  dirty.value = false
  errors.value = {}
  saveError.value = ''
  groovyResult.value = ''
  groovyFailed.value = false
  resetConfigEditorState()
  if (!isEdit.value) {
    loadError.value = ''
    loading.value = false
    form.value = blankForm()
    placementShared.value = false
    placementRouteCount.value = 0
    tab.value = 'basic'
    reseedFormModeIfActive()
    await nextTick()
    dirtyTracking = true
    await waitConfigAreaStable()
    await nextTick()
    snapshotDomBaseline()
    return
  }
  const my = ++loadEpoch
  loading.value = true
  loadError.value = ''
  try {
    const row = (await getPlugin(editId.value)) as PluginRow
    if (my !== loadEpoch) return
    applyRow(row)
    reseedFormModeIfActive()
  } catch (e: any) {
    if (my !== loadEpoch) return
    loadError.value = e?.message || t('v2.plugins.loadFailed')
  } finally {
    if (my === loadEpoch) {
      loading.value = false
      await nextTick()
      // 复位装载期残脏必须在武装 dirtyTracking 之前、且在等 chunk 稳定【之前】——
      // 等待窗口内用户的真实编辑产生的 dirty 不能被这里抹掉（慢网络可触发，实测抓到）
      dirty.value = false
      dirtyTracking = true
      await waitConfigAreaStable()
      await nextTick()
      snapshotDomBaseline()
    }
  }
}

watch(routeParam, () => {
  tab.value = 'basic'
  void load()
})

/** S23-U2：目录（标题阶段徽章数据源）；失败静默 → 无徽章（缺口不造数） */
async function loadBuiltinTypes() {
  try {
    const list = await listBuiltinTypes()
    builtinTypes.value = Array.isArray(list) ? list : []
  } catch {
    builtinTypes.value = []
  }
}

onMounted(() => {
  void load()
  void loadMemberOptions()
  void loadBuiltinTypes()
  window.addEventListener('beforeunload', onWindowBeforeUnload)
})

watch(form, () => {
  if (configWriteGuard) return
  if (dirtyTracking) dirty.value = true
}, { deep: true })

// ── 手写校验（Wizard 模式）：任一字段不过 → 阻断 + ped-err-<prop> ───────────
// name/id 是 edit 禁改字段：规则只在 create 生效
function validateAll(): boolean {
  const f = form.value
  const errs: Record<string, string> = {}
  if (!isEdit.value) {
    if (!f.plugin_name) errs.plugin_name = t('v2.plugins.nameRequired')
    else if (!NAME_RE.test(f.plugin_name)) errs.plugin_name = t('v2.plugins.namePattern')
    if (!f.plugin_id) errs.plugin_id = t('v2.plugins.idRequired')
  }
  if (f.config && f.config.trim()) {
    try {
      JSON.parse(f.config)
    } catch {
      errs.config = t('v2.plugins.configJsonInvalid')
    }
  }
  // S24-U1：sort_order 校验随行模型删除（顺序只属于位置，段内顺序在链路页调）
  errors.value = errs
  return Object.keys(errs).length === 0
}

// ── payload 组装（edit 不回传禁改字段 name/id/type —— JSON 与 FormData 一并）─
function buildJsonEditPayload(f: EditorForm): Record<string, unknown> {
  // S24-U1：payload 不带 scope/sort_order（行模型删除；后端给了也忽略）
  const payload: Record<string, unknown> = {
    config: f.config,
    remark: f.remark
  }
  if (f.plugin_type === 'GROOVY') payload.script_content = f.script_content
  if (f.plugin_type === 'GROUP') payload.group_member_ids = [...f.group_member_ids]
  return payload
}

function buildJarForm(f: EditorForm, includeIdentity: boolean): FormData {
  const fd = new FormData()
  if (includeIdentity) {
    fd.append('plugin_name', f.plugin_name)
    fd.append('plugin_id', f.plugin_id)
    fd.append('plugin_type', f.plugin_type)
  }
  // S24-U1：scope/sort_order 不随 FormData 发送（行模型删除）
  fd.append('config', f.config)
  fd.append('remark', f.remark || '')
  fd.append('jar_file', f.jar_file as File)
  return fd
}

async function save() {
  if (!canEdit('plugin')) return
  if (loading.value || saving.value) return
  saveError.value = ''
  if (!validateAll()) return
  const f = form.value
  if (f.plugin_type === 'GROOVY' && new Blob([f.script_content]).size > MAX_SCRIPT_SIZE) {
    saveError.value = t('v2.plugins.scriptSizeExceeded')
    return
  }
  if (!isEdit.value && f.plugin_type === 'JAR' && !f.jar_file) {
    saveError.value = t('v2.plugins.jarRequired')
    return
  }
  saving.value = true
  try {
    if (isEdit.value) {
      if (f.plugin_type === 'JAR' && f.jar_file) {
        await updatePlugin(editId.value, buildJarForm(f, false))
      } else {
        await updatePlugin(editId.value, buildJsonEditPayload(f))
      }
      toast.success(t('v2.plugins.saveSuccess'))
      dirty.value = false
      await load()
    } else {
      if (f.plugin_type === 'JAR' && f.jar_file) {
        await createPlugin(buildJarForm(f, true))
      } else {
        // S24-U1：payload 不带 scope/sort_order（行模型删除；后端给了也忽略）
        const payload: Record<string, unknown> = {
          plugin_name: f.plugin_name,
          plugin_id: f.plugin_id,
          plugin_type: f.plugin_type,
          config: f.config,
          remark: f.remark
        }
        if (f.plugin_type === 'GROOVY') payload.script_content = f.script_content
        if (f.plugin_type === 'GROUP') payload.group_member_ids = [...f.group_member_ids]
        await createPlugin(payload)
      }
      toast.success(t('v2.plugins.saveSuccess'))
      dirty.value = false
      // create 成功后的跳转是保存的一部分，不算脏离开（清基线，守卫直接放行）
      domBaseline = null
      await router.push('/v2/plugins')
    }
  } catch (e: any) {
    const fieldErrs = mapFieldErrors(e)
    if (Object.keys(fieldErrs).length > 0) errors.value = { ...errors.value, ...fieldErrs }
    saveError.value = e?.message || t('v2.plugins.saveFailed')
  } finally {
    saving.value = false
  }
}

// ── Groovy 校验（脚本空 → 不发请求；reject → validateFailed 兜底）───────────
async function validateScript() {
  const script = form.value.script_content ?? ''
  if (!script) {
    groovyResult.value = t('v2.plugins.scriptRequired')
    groovyFailed.value = true
    return
  }
  try {
    const r = await validateGroovy(script)
    groovyFailed.value = !r?.is_valid
    groovyResult.value = r?.is_valid
      ? t('v2.plugins.groovyValid')
      : `${t('v2.plugins.groovyInvalid')}: ${r?.error_message ?? ''}`
  } catch {
    groovyFailed.value = true
    groovyResult.value = t('v2.plugins.validateFailed')
  }
}

// ── JAR 上传（FcDropZone 已过滤超限；reject 兜底文案）──────────────────────
function onJar(files: File[]) {
  const file = files?.[0]
  if (!file) return
  form.value.jar_file = file
  saveError.value = ''
}

function onJarReject() {
  saveError.value = t('v2.plugins.jarSizeExceeded')
}

/** S13-U3 返工（V 实播抓到的既有缺陷）：取消 = 【站内导航】，不再 router.back()。
 *  跨文档历史场景（刷新后的自己 / 直达链接 / 站外）里，上一个历史条目是另一个文档，
 *  back() = history.go(-1) 跨文档遍历，vue-router 的 beforeEach 守卫根本不执行
 *  → 脏改动静默丢失（实测：刷新编辑页 → 改备注 → 取消 → 无确认直接离开）。
 *  push() 是同文档 pushState 导航，守卫照常跑。目标：有站内来路（history.state.back）
 *  回去了路；来路仍是编辑器（编辑器之间跳转的 back 指向）或无来路（直达/刷新后
 *  state.back 为空）→ 去插件列表。 */
async function cancel() {
  const state = router.options.history.state as { back?: unknown } | null
  const back = String(state?.back ?? '')
  const target = back !== '' && !back.startsWith('/v2/plugins/editor') ? back : '/v2/plugins'
  await router.push(target)
}

/** S13-U3 返工：beforeunload 兜底 —— 刷新 / 关标签 / 站外跳转是跨文档遍历，不走 vue-router
 *  守卫，脏改动原本静默丢失（实播复现）。脏（响应式通道或 DOM 基线漂移）时按浏览器原生
 *  语义拦截；handler 每次动态读 dirty/domDrifted —— 保存成功与重拉后 dirty=false 自动放行、
 *  未脏零打扰，故挂载即注册、卸载才移除，无需随脏状态增删监听。 */
function onWindowBeforeUnload(e: BeforeUnloadEvent) {
  if (dirty.value || domDrifted()) {
    e.preventDefault()
    e.returnValue = ''
  }
}

// ── 脏离开确认（router.beforeEach 按 name 圈定 + DOM 基线兜底，见文件头注）───
const removeLeaveGuard = router.beforeEach(async (to, from) => {
  if (String(from.name ?? '') !== 'V2PluginEditor' || String(to.name ?? '') === 'V2PluginEditor') return
  if (saving.value) return
  const dirtyNow = dirty.value || domDrifted()
  if (!dirtyNow) return
  const ok = await confirm({ variant: 'danger', title: t('v2.plugins.unsavedChanges') })
  if (!ok) return false
})

onUnmounted(() => {
  removeLeaveGuard()
  if (schemaTimer) clearTimeout(schemaTimer)
  window.removeEventListener('beforeunload', onWindowBeforeUnload)
})
</script>

<style scoped>
.ped-page {
  min-width: 0;
}

.ped-page :deep(:focus-visible) {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.ped-title {
  margin: 0 0 12px;
  font-size: 18px;
  font-weight: 700;
  letter-spacing: -0.01em;
  color: var(--app-text);
}

/* 提示条（加载失败），与 v2 页配方一致 */
.ped-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 12px;
  border-radius: var(--app-radius-md);
}

.ped-banner.is-error {
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-danger) 30%, transparent);
}

.ped-banner-msg {
  opacity: 0.85;
}

.ped-form {
  display: grid;
  grid-template-columns: repeat(2, minmax(0, 1fr));
  gap: 14px 18px;
  padding: 6px 2px 12px;
}

.ped-field {
  display: flex;
  flex-direction: column;
  gap: 6px;
  min-width: 0;
}

.ped-field--wide {
  grid-column: 1 / -1;
}

.ped-label {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text);
}

/* S13-U3：模式切换（ScgRoutesForm scg-views/scg-view-btn 同款配方，token-only） */
.ped-config-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  flex-wrap: wrap;
}

.ped-config-modes {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px;
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border);
  border-radius: var(--app-radius-md);
}

.ped-mode-btn {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 4px 12px;
  font-size: 12px;
  font-weight: 500;
  color: var(--app-text-secondary);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--app-radius-button);
  cursor: pointer;
}

.ped-mode-btn:hover {
  color: var(--app-text);
}

.ped-mode-btn:focus-visible {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.ped-mode-btn.is-on {
  color: var(--app-text);
  font-weight: 600;
  background: var(--app-bg-card);
  border-color: var(--app-border);
  box-shadow: 0 1px 2px color-mix(in srgb, var(--app-shadow) 12%, transparent);
}

.ped-config-form {
  min-width: 0;
}

.ped-err {
  margin: 0;
  font-size: 12px;
  line-height: 1.4;
  color: var(--app-color-danger);
}

.ped-hint {
  margin: 0;
  padding: 8px 12px;
  font-size: 12px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-sm);
}

.ped-place-link {
  margin-left: 6px;
  padding: 0;
  font-size: 12px;
  color: var(--app-color-brand, var(--app-text));
  background: transparent;
  border: none;
  cursor: pointer;
  text-decoration: underline;
}
.ped-place-link:focus-visible {
  outline: 2px solid var(--app-focus-ring);
  outline-offset: 2px;
}

.ped-hint.is-error {
  color: var(--app-color-danger-text-on-tint);
  background: color-mix(in srgb, var(--app-color-danger) 12%, transparent);
}

.ped-drop-hint {
  padding: 14px;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.ped-groovy-bar {
  display: flex;
  align-items: center;
  gap: 10px;
  margin-top: 10px;
  flex-wrap: wrap;
}

.ped-footer {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.ped-actions {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}

.ped-guide-link {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  padding: 3px 8px;
  margin-left: auto;
  font-size: 12px;
  font-weight: 500;
  color: var(--app-color-primary);
  background: transparent;
  border: 1px solid transparent;
  border-radius: var(--app-radius-md);
  cursor: pointer;

  &:hover {
    background: color-mix(in srgb, var(--app-color-primary) 10%, transparent);
  }
}

.ped-save-error {
  margin: 0;
}

@media (max-width: 768px) {
  .ped-form {
    grid-template-columns: 1fr;
  }
}
</style>
