<script lang="ts">
/**
 * S25-F2a：泳道「从市场添加」选择器共用组件的目录项契约（导出给 Chain.vue 与
 * S25-F2b 拓扑侧栏复用；state 判态由父组件按位置模型算好传入，本组件纯展示）。
 */
export interface PickerPluginItem {
  plugin_id: string
  plugin_name: string
  description?: string
  /** none = 可添加 / added = 已在本段（置灰无钮）/ override = 共享段定义未绑本路由（绑定即覆盖，可点） */
  state: 'none' | 'added' | 'override'
}
</script>

<script setup lang="ts">
/**
 * S25-F2a：泳道「从市场添加」选择器共用组件（自 Chain.vue 抽出；纯展示，判态 / 落位编排归父组件）。
 * 历史脉络：S14-1 建选择器 → S24-U2 (D) 位置模型三态改写 → S25-F2a 抽共用。
 * 职责边界：本组件只管 目录行渲染（名称 / 描述 / 三态标记 / 添加钮）+ busy 禁用 +
 * add / update:open 事件；目录来源（listBuiltinTypes）、三态判定、「添加」后的
 * ensureDefinitionRow → placeGlobal / bindPlugin 编排归父组件。
 *
 * ── props / emits 契约（S25-F2b 按此使用；行为由 components/__tests__ 与 Chain.test.ts 钉）──
 * props: { open: boolean; title: string（父组件拼好传入，如「共享段 · 添加插件」）;
 *          items: PickerPluginItem[]; busy: boolean; testidPrefix?: string（缺省 'chn'） }
 * emits: update:open(boolean)；add(pluginId: string)
 *
 * 行为要点：1) 行三态——added → 置灰行 + {prefix}-pick-added-{id} 标记、无添加钮；override →
 * {prefix}-pick-override-{id} 覆盖标记 + 钮文案 pickOverrideAdd；none → 钮文案 pickAdd；
 * 2) 目录空 → pickerEmpty 空态、无任何 pick 行；3) 添加钮 busy 期间禁用、点按 emit
 * add(plugin_id)；4) 复用既有 i18n key（v2.chain.pickScopeNote / pickerEmpty / pickOverrideTag /
 * pickAdded / pickAdd / pickOverrideAdd、common.cancel），不新增文案；5) testid 全带前缀。
 * DOM 结构与原内联模板一致（E2E / axe 依赖）；样式 .picker-* / .pick-flag 随迁（scoped）。
 * 废除的互斥 scope 两态（chn-pick-global- / chn-pick-route-）绝不渲染（S24-U2-D 契约）。
 */
import { useI18n } from 'vue-i18n'
import { FcButton, FcDialog, FcIcon } from '@/components'

defineOptions({ name: 'V2PluginPickerDialog' })

interface Props {
  /** 弹窗开关（v-model:open） */
  open: boolean
  /** 弹窗标题（父组件拼好传入，如「共享段 · 添加插件」） */
  title: string
  /** 目录项（父组件算好三态） */
  items: PickerPluginItem[]
  /** 添加在途（父组件写接口忙，所有添加钮禁用） */
  busy: boolean
  /** testid 前缀（缺省 'chn'，S25-F2b 侧栏传自己的前缀） */
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), {
  testidPrefix: 'chn'
})

const emit = defineEmits<{
  'update:open': [boolean]
  /** 点「添加」→ 交父组件编排（建定义行 + 落位） */
  add: [pluginId: string]
}>()

const { t } = useI18n()

/** tid：testidPrefix → 完整 testid */
const tid = (suffix: string) => `${props.testidPrefix}-${suffix}`

function onCancel() {
  emit('update:open', false)
}
</script>

<template>
  <!-- S24-U2 (D) lane add picker moved verbatim from Chain.vue (S25-F2a). Per-item states
       follow the placement model (a definition can hold a shared-segment position AND
       route-segment positions at the same time); state is computed by the parent.
       The abolished mutual-exclusive scope states (chn-pick-global- / chn-pick-route-)
       must never render. -->
  <FcDialog :open="open" :title="title" width="520px" @update:open="onCancel">
    <div v-if="open" class="picker-body" :data-testid="tid('add-picker')">
      <!-- S24-U2: placement semantics + the fresh-row-is-disabled fact (POST /v1/plugins ignores
           the request status, new rows land DISABLED — enable them from the card) -->
      <p class="picker-scope-note" role="note">{{ t('v2.chain.pickScopeNote') }}</p>
      <p v-if="items.length === 0" class="picker-empty" role="status">{{ t('v2.chain.pickerEmpty') }}</p>
      <div v-else class="picker-list">
        <div
          v-for="item in items"
          :key="item.plugin_id"
          class="picker-row"
          :class="{ 'is-muted': item.state === 'added' }"
        >
          <div class="picker-main">
            <b class="picker-name" :title="item.plugin_name">{{ item.plugin_name }}</b>
            <span v-if="item.state === 'override'" class="pick-flag is-warn" :data-testid="tid(`pick-override-${item.plugin_id}`)">
              <FcIcon name="ri-git-branch-line" :size="12" />
              <span>{{ t('v2.chain.pickOverrideTag') }}</span>
            </span>
            <span v-else-if="item.state === 'added'" class="pick-flag" :data-testid="tid(`pick-added-${item.plugin_id}`)">
              <FcIcon name="ri-check-line" :size="12" />
              <span>{{ t('v2.chain.pickAdded') }}</span>
            </span>
          </div>
          <p v-if="item.description" class="picker-desc">{{ item.description }}</p>
          <div class="picker-act">
            <FcButton
              v-if="item.state !== 'added'"
              variant="secondary"
              size="sm"
              :disabled="busy"
              :data-testid="tid(`pick-${item.plugin_id}`)"
              @click="emit('add', item.plugin_id)"
            >{{ item.state === 'override' ? t('v2.chain.pickOverrideAdd') : t('v2.chain.pickAdd') }}</FcButton>
          </div>
        </div>
      </div>
    </div>
    <template #footer>
      <FcButton variant="secondary" :data-testid="tid('picker-cancel')" @click="onCancel">{{ t('common.cancel') }}</FcButton>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
/* —— S25-F2a 自 Chain.vue 随迁：泳道选择器（chn-add-picker，S14-1 建 / S24-U2 三态改写）—— */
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
</style>
