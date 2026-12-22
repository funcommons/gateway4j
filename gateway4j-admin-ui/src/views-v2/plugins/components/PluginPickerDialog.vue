<script lang="ts">
export interface PickerPluginItem {
  plugin_id: string
  plugin_name: string
  plugin_type?: string
  description?: string
  /** none = 可添加 / added = 已在本段（置灰无钮）/ override = 共享段定义未绑本路由（绑定即覆盖，可点） */
  state: 'none' | 'added' | 'override'
}
</script>

<script setup lang="ts">
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { Search } from '@element-plus/icons-vue'
import { FcButton, FcDialog, FcIcon, FcTooltip } from '@/components'

defineOptions({ name: 'V2PluginPickerDialog' })

interface Props {
  open: boolean
  title: string
  items: PickerPluginItem[]
  busy: boolean
  testidPrefix?: string
}

const props = withDefaults(defineProps<Props>(), {
  testidPrefix: 'chn'
})

const emit = defineEmits<{
  'update:open': [boolean]
  add: [pluginId: string]
}>()

const { t } = useI18n()
const keyword = ref('')

watch(
  () => props.open,
  (v) => {
    if (v) keyword.value = ''
  }
)

const filteredItems = computed(() => {
  const q = keyword.value.trim().toLowerCase()
  if (!q) return props.items
  return props.items.filter((item) => {
    const hay = `${item.plugin_name} ${item.plugin_id} ${item.plugin_type ?? ''} ${item.description ?? ''}`.toLowerCase()
    return hay.includes(q)
  })
})

const tid = (suffix: string) => `${props.testidPrefix}-${suffix}`

function onCancel() {
  emit('update:open', false)
}
</script>

<template>
  <FcDialog :open="open" :title="title" width="460px" @update:open="onCancel">
    <div v-if="open" class="picker-body" :data-testid="tid('add-picker')">
      <el-input
        v-model="keyword"
        class="fc-input picker-search"
        :placeholder="t('common.search')"
        :prefix-icon="Search"
        clearable
        :data-testid="tid('picker-search')"
      />

      <p v-if="filteredItems.length === 0" class="picker-empty" role="status">
        {{ t('v2.chain.pickerEmpty') }}
      </p>

      <div v-else class="picker-list">
        <div
          v-for="item in filteredItems"
          :key="item.plugin_id"
          class="picker-row"
          :class="{ 'is-muted': item.state === 'added' }"
          :title="item.description || item.plugin_name"
        >
          <FcTooltip
            v-if="item.description"
            :content="item.description"
            placement="top"
          >
            <div class="picker-main">
              <span class="picker-name">{{ item.plugin_name }}</span>
              <FcIcon name="ri-information-line" :size="13" class="picker-info-icon" />
            </div>
          </FcTooltip>
          <div v-else class="picker-main">
            <span class="picker-name">{{ item.plugin_name }}</span>
          </div>

          <div class="picker-right">
            <span v-if="item.plugin_type && item.plugin_type !== 'BUILTIN'" class="pick-flag">
              {{ item.plugin_type }}
            </span>
            <span v-if="item.state === 'override'" class="pick-flag is-warn" :data-testid="tid(`pick-override-${item.plugin_id}`)">
              <FcIcon name="ri-git-branch-line" :size="12" />
              <span>{{ t('v2.chain.pickOverrideTag') }}</span>
            </span>
            <span v-else-if="item.state === 'added'" class="pick-flag" :data-testid="tid(`pick-added-${item.plugin_id}`)">
              <FcIcon name="ri-check-line" :size="12" />
              <span>{{ t('v2.chain.pickAdded') }}</span>
            </span>
            <FcButton
              v-if="item.state !== 'added'"
              variant="secondary"
              size="sm"
              :disabled="busy"
              :data-testid="tid(`pick-${item.plugin_id}`)"
              @click="emit('add', item.plugin_id)"
            >
              {{ item.state === 'override' ? t('v2.chain.pickOverrideAdd') : t('v2.chain.pickAdd') }}
            </FcButton>
          </div>
        </div>
      </div>
    </div>
    <template #footer>
      <FcButton variant="secondary" :data-testid="tid('picker-cancel')" @click="onCancel">
        {{ t('common.cancel') }}
      </FcButton>
    </template>
  </FcDialog>
</template>

<style scoped lang="scss">
.picker-body {
  display: flex;
  flex-direction: column;
  gap: 10px;
  min-height: 120px;
}

.picker-search {
  width: 100%;
}

.picker-list {
  display: flex;
  flex-direction: column;
  gap: 2px;
  max-height: 360px;
  overflow-y: auto;
}

.picker-row {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
  padding: 7px 10px;
  border-radius: var(--app-radius-md);
  transition: background-color 0.12s ease;

  &:hover {
    background: var(--app-bg-muted);
  }

  &.is-muted {
    opacity: 0.6;
  }
}

.picker-main {
  display: inline-flex;
  align-items: center;
  gap: 5px;
  min-width: 0;
  flex: 1;
  cursor: default;
}

.picker-name {
  min-width: 0;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
  font-size: 13px;
  font-weight: 500;
  color: var(--app-text);
}

.picker-info-icon {
  flex: none;
  color: var(--app-text-quaternary);
  transition: color 0.12s ease;

  .picker-row:hover & {
    color: var(--app-text-secondary);
  }
}

.picker-right {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 6px;
}

.pick-flag {
  flex: none;
  display: inline-flex;
  align-items: center;
  gap: 3px;
  padding: 1px 7px;
  font-size: 11px;
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border-radius: var(--app-radius-full);
  white-space: nowrap;

  &.is-warn {
    color: var(--app-color-warning-text, var(--app-text-secondary));
    background: color-mix(in srgb, var(--app-color-warning) 14%, var(--app-bg-muted));
  }
}

.picker-empty {
  margin: 0;
  padding: 24px 12px;
  font-size: 12px;
  color: var(--app-text-tertiary);
  text-align: center;
}
</style>
