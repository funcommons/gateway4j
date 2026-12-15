<template>
  <div v-if="visible" class="fc-draft-banner" role="status">
    <FcIcon name="ri-error-warning-line" :size="14" />
    <span class="fc-draft-banner__text">{{ t('sdk.formDraft.unsaved') }}</span>
    <FcButton variant="text" size="sm" @click="emit('discard')">
      {{ t('sdk.formDraft.discard') }}
    </FcButton>
  </div>
</template>

<script setup lang="ts">
defineOptions({ name: 'FcFormDraftBanner' })
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon } from '@/components/sdk'

defineProps<{ visible: boolean }>()
const emit = defineEmits<{ discard: [] }>()
const { t } = useI18n()
</script>

<style scoped lang="scss">
.fc-draft-banner {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  margin-bottom: 12px;
  font-size: 12px;
  color: var(--app-color-warning-text);
  background: color-mix(in srgb, var(--app-color-warning) 10%, transparent);
  border: 1px solid color-mix(in srgb, var(--app-color-warning) 30%, transparent);
  border-radius: var(--app-radius-md);
}
.fc-draft-banner__text {
  flex: 1;
}
</style>
