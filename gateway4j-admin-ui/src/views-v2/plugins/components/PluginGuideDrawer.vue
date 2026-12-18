<script setup lang="ts">
defineOptions({ name: 'V2PluginGuideDrawer' })
import { computed, ref, watch } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcDrawer } from '@/components/sdk'
import { getPluginGuideMarkdown, listPluginGuides, renderGuideMarkdown } from '@/utils/pluginGuides'

const props = defineProps<{
  open: boolean
  pluginTypeId?: string | null
}>()

const emit = defineEmits<{
  'update:open': [boolean]
}>()

const { t } = useI18n()

const allGuides = listPluginGuides()
const activeId = ref<string>('')

watch(
  () => [props.open, props.pluginTypeId] as const,
  ([open, pid]) => {
    if (open) {
      activeId.value = (pid ?? '').trim()
    }
  },
  { immediate: true }
)

const resolved = computed(() => getPluginGuideMarkdown(activeId.value))
const html = computed(() => renderGuideMarkdown(resolved.value.markdown))
</script>

<template>
  <FcDrawer
    :open="open"
    :title="t('v2.plugins.configGuideTitle')"
    size="560px"
    @update:open="(v: boolean) => emit('update:open', v)"
  >
    <div class="pg-drawer" data-testid="plugin-guide-drawer">
      <div class="pg-tabs">
        <button
          v-for="g in allGuides"
          :key="g.id"
          type="button"
          class="pg-tab fc-button-ghost"
          :class="{ 'is-active': resolved.matchedId === g.id }"
          @click="activeId = g.id"
        >
          {{ g.id }}
        </button>
        <button
          type="button"
          class="pg-tab fc-button-ghost"
          :class="{ 'is-active': resolved.matchedId === '_default' }"
          @click="activeId = '_default'"
        >
          {{ t('v2.plugins.configGuideGeneral') }}
        </button>
      </div>
      <!-- eslint-disable-next-line vue/no-v-html -->
      <article class="pg-content" v-html="html" />
    </div>
  </FcDrawer>
</template>

<style scoped lang="scss">
.pg-drawer {
  display: flex;
  flex-direction: column;
  gap: 12px;
}

.pg-tabs {
  display: flex;
  flex-wrap: wrap;
  gap: 6px;
  padding-bottom: 10px;
  border-bottom: 1px solid var(--app-border-extra-light);
}

.pg-tab {
  padding: 3px 9px;
  font-size: 11.5px;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  color: var(--app-text-secondary);
  background: var(--app-bg-muted);
  border: 1px solid var(--app-border-extra-light);
  border-radius: 999px;
  cursor: pointer;

  &:hover {
    color: var(--app-text);
  }

  &.is-active {
    color: var(--app-color-primary);
    border-color: var(--app-color-primary);
    background: color-mix(in srgb, var(--app-color-primary) 10%, transparent);
    font-weight: 600;
  }
}

.pg-content {
  font-size: 13px;
  line-height: 1.65;
  color: var(--app-text);

  :deep(h1) {
    margin: 0 0 10px;
    font-size: 17px;
    font-weight: 700;
  }

  :deep(h2) {
    margin: 18px 0 8px;
    font-size: 14.5px;
    font-weight: 700;
    padding-bottom: 4px;
    border-bottom: 1px solid var(--app-border-extra-light);
  }

  :deep(h3) {
    margin: 12px 0 6px;
    font-size: 13.5px;
    font-weight: 600;
  }

  :deep(p) {
    margin: 0 0 8px;
    color: var(--app-text-secondary);
  }

  :deep(ul),
  :deep(ol) {
    margin: 0 0 10px;
    padding-left: 18px;
    color: var(--app-text-secondary);
  }

  :deep(li) {
    margin-bottom: 4px;
  }

  :deep(code) {
    padding: 1px 5px;
    font-size: 12px;
    font-family: var(--app-font-mono, ui-monospace, monospace);
    background: var(--app-bg-muted);
    border-radius: 4px;
    color: var(--app-text);
  }

  :deep(pre.pg-code) {
    margin: 8px 0 12px;
    padding: 10px 12px;
    overflow-x: auto;
    background: var(--app-bg-muted);
    border: 1px solid var(--app-border-extra-light);
    border-radius: 8px;

    code {
      padding: 0;
      background: transparent;
      font-size: 12px;
      line-height: 1.55;
      white-space: pre;
    }
  }

  :deep(blockquote) {
    margin: 8px 0 10px;
    padding: 8px 12px;
    border-left: 3px solid var(--app-color-primary);
    background: var(--app-bg-muted);
    border-radius: 0 6px 6px 0;
    font-size: 12.5px;
    color: var(--app-text-secondary);
  }

  :deep(.pg-table-wrap) {
    overflow-x: auto;
    margin: 8px 0 12px;
  }

  :deep(table) {
    width: 100%;
    border-collapse: collapse;
    font-size: 12px;
  }

  :deep(th),
  :deep(td) {
    padding: 6px 8px;
    text-align: left;
    border: 1px solid var(--app-border-extra-light);
  }

  :deep(th) {
    background: var(--app-bg-muted);
    font-weight: 600;
  }
}
</style>
