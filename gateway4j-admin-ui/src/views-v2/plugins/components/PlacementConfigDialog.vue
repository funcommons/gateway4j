<script setup lang="ts">
defineOptions({ name: 'V2PlacementConfigDialog' })
/**
 * S25-F2a：位置配置弹窗共用组件（自 Chain.vue 抽出；纯展示 + 输入校验，编排归父组件）。
 * 历史脉络：S24-U2 (A/B) 建弹窗（chn-placecfg-*）→ S24-U3b 输入即校验 → S25-F2a 抽共用
 * （链页与 S25-F2b 拓扑侧栏共用一份实现）。
 *
 * 职责边界：本组件只管 文本框 + 输入即校验 + 生效配置只读区 + 错误位合成 + save 事件；
 * 打开哪个位置、保存调哪个接口（updateGlobalPlacement / updateBinding）、保存后回读重拉归父
 * 组件：save(value) → 父写接口 → 成功回填 bindingConfig（本组件文本跟随），失败把 e.message
 * 落 saveError（本组件展示）。
 *
 * ── props / emits 契约（S25-F2b 按此使用；行为由 components/__tests__ 与 Chain.test.ts 钉）──
 * props: { open: boolean; name: string（标题里的插件名）; bindingConfig: string（当前位置
 *          覆盖配置文本）; effectiveConfig: string; saving: boolean; saveError: string
 *          （父组件写接口失败的信息，'' = 无）; testidPrefix?: string（缺省 'chn'） }
 * emits: update:open(boolean)；save(value: string) —— 只在文本合法时发出
 *        （空文本发 '{}'，其余发 trim 后的原文）
 *
 * 行为要点：1) open false→true 文本与错误从 props 重置；2) 输入即校验（S24-U3b）：空 = '{}'
 * 合法，其余须 JSON.parse 出普通对象，非法立刻报、改回合法即清除；3) saveError 粘性：到达即
 * 展示，只在文本真实变化时被覆盖；4) open 期间父组件回填 bindingConfig → 文本跟随；5) 复用
 * 既有 i18n key（v2.chain.placeCfg*、common.cancel/common.save）；6) testid 全带前缀：
 * {prefix}-placecfg-dialog / -input / -error / -effective / -cancel / -save。
 * DOM 结构与原内联模板一致（E2E / axe 依赖）；样式 .placecfg-* / .cfg-body / .cfg-error /
 * .hint-banner.is-error 随迁（scoped；Chain.vue 侧同名类仍服务 chn-cfg-dialog 与页级提示条）。
 */
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcInput } from '@/components'
import { parsePlacementConfig } from '@/utils/pluginPlacement'

interface Props {
  /** 弹窗开关（v-model:open） */
  open: boolean
  /** 标题里的插件名（placeCfgTitle 的 {name} 插值） */
  name: string
  /** 当前位置覆盖配置文本（打开时回填；保存成功回读后更新 → 文本跟随） */
  bindingConfig: string
  /** 生效配置只读区（后端合并结果 effective_config） */
  effectiveConfig: string
  /** 父组件写接口在途（保存钮 loading） */
  saving: boolean
  /** 父组件写接口失败的信息（'' = 无）；只在文本变化时被覆盖 */
  saveError: string
  /** testid 前缀（缺省 'chn'，S25-F2b 侧栏传自己的前缀） */
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), {
  testidPrefix: 'chn'
})

const emit = defineEmits<{
  'update:open': [boolean]
  /** 只在文本合法时发出（空文本发 '{}'，其余发 trim 后的原文） */
  save: [value: string]
}>()

const { t } = useI18n()

/** tid：testidPrefix → 完整 testid / id */
const tid = (suffix: string) => `${props.testidPrefix}-placecfg-${suffix}`

/** 输入文本（内部态；打开重置 + 回读跟随，见 watch） */
const text = ref('')
/** 父组件 saveError 是否已被文本变化覆盖（到达即复活，文本一变即置旧） */
const saveErrorStale = ref(true)

// open 由 false → true：文本与错误从 props 重置（原 openPlaceCfg 语义随迁；
// immediate 覆盖 mount 即开形态）
watch(
  () => props.open,
  (v) => {
    if (!v) return
    text.value = props.bindingConfig ?? ''
    saveErrorStale.value = true
  },
  { immediate: true }
)

// open 期间父组件回读 bindingConfig（保存成功后）→ 文本跟随换成落库后的值（原
// savePlaceCfg 的 placeCfgText = fresh.binding 随迁）
watch(
  () => props.bindingConfig,
  (v) => {
    if (props.open) text.value = v ?? ''
  }
)

// 文本任何一次真实变化（用户输入或回读）→ 旧 saveError 视为已被覆盖
watch(text, () => {
  saveErrorStale.value = true
})

// 父组件写接口失败信息到达 → 以当前文本为基准重新展示（改文本才覆盖）
watch(
  () => props.saveError,
  () => {
    saveErrorStale.value = false
  }
)

/** 输入即校验（S24-U3b 随迁）：非法立刻报，合法（含空）即清除 */
const invalidMsg = computed(() => (parsePlacementConfig(text.value).ok ? '' : t('v2.chain.placeCfgInvalid')))

/** 错误位合成：校验错误优先；其次未被文本变化覆盖的 saveError */
const displayError = computed(() => invalidMsg.value || (saveErrorStale.value ? '' : props.saveError))

/** 取消：只关弹窗（状态清理由父组件 v-model 接住） */
function onCancel() {
  emit('update:open', false)
}

/** 保存：校验先行（非法不 emit，错误位已由输入即校验展示 —— 原 savePlaceCfg 守卫随迁） */
function onSave() {
  const parsed = parsePlacementConfig(text.value)
  if (!parsed.ok) return
  emit('save', parsed.value)
}
</script>

<template>
  <!-- S24-U2 (A/B) placecfg dialog moved verbatim from Chain.vue (S25-F2a). Edits the
       POSITION's binding_config ({} = use the definition config as-is); the read-only
       block shows the backend-merged effective_config (SDK components only). -->
  <FcDialog :open="open" :title="t('v2.chain.placeCfgTitle', { name })" width="640px" @update:open="onCancel">
    <div v-if="open" class="cfg-body" :data-testid="tid('dialog')">
      <p class="placecfg-hint" role="note">{{ t('v2.chain.placeCfgHint') }}</p>
      <label class="placecfg-label" :for="tid('input')">{{ t('v2.chain.placeCfgInput') }}</label>
      <FcInput
        v-model="text"
        :id="tid('input')"
        :data-testid="tid('input')"
        type="textarea"
        :rows="6"
        :placeholder="t('v2.chain.placeCfgHint')"
      />
      <p v-if="displayError" class="hint-banner is-error cfg-error" :data-testid="tid('error')" role="alert">{{ displayError }}</p>
      <div class="placecfg-effective">
        <b class="placecfg-effective-h">{{ t('v2.chain.placeCfgEffective') }}</b>
        <pre class="placecfg-effective-pre" :data-testid="tid('effective')">{{ effectiveConfig }}</pre>
      </div>
    </div>
    <template #footer>
      <FcButton variant="secondary" :data-testid="tid('cancel')" @click="onCancel">{{ t('common.cancel') }}</FcButton>
      <FcButton variant="primary" :loading="saving" :data-testid="tid('save')" @click="onSave">{{ t('common.save') }}</FcButton>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
/* —— S25-F2a 自 Chain.vue 随迁：位置配置弹窗（覆盖配置 JSON + 生效配置只读，同 cfg-body 配方）
      （scoped 副本；Chain.vue 侧同名类仍服务 chn-cfg-dialog 与页级提示条）—— */
.cfg-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
}

.cfg-error {
  margin: 0;
}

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
</style>
