<script setup lang="ts">
defineOptions({ name: 'V2DeveloperSkill' })
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon, FcSection, FcSectionCard, FcSectionHeader, FcSegmented, FcTag } from '@/components/sdk'
import { toast } from '@/components'
import { renderGuideMarkdown } from '@/utils/pluginGuides'
import rawSkillMd from '@/docs/developer/SKILL.md?raw'

const { t } = useI18n()
const viewMode = ref<'preview' | 'raw'>('preview')

const adminUrl = computed(() => window.location.origin)
const skillContent = computed(() => rawSkillMd.replaceAll('{{ADMIN_URL}}', adminUrl.value))
const renderedHtml = computed(() => {
  const withoutFrontmatter = skillContent.value.replace(/^---\r?\n[\s\S]*?\r?\n---\r?\n*/, '')
  return renderGuideMarkdown(withoutFrontmatter)
})

const modeOptions = computed(() => [
  { label: t('v2.developer.modePreview'), value: 'preview' },
  { label: t('v2.developer.modeRaw'), value: 'raw' }
])

const installPaths = [
  { tool: 'Claude Code', path: '~/.claude/skills/gateway4j/SKILL.md' },
  { tool: 'Antigravity / Gemini', path: '~/.gemini/config/skills/gateway4j/SKILL.md' },
  { tool: 'Cursor', path: '.cursor/rules/gateway4j.mdc' }
]

async function copySkill() {
  await navigator.clipboard.writeText(skillContent.value)
  toast.success(t('v2.developer.skillCopied'))
}

function downloadSkill() {
  const blob = new Blob([skillContent.value], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = 'SKILL.md'
  a.click()
  URL.revokeObjectURL(url)
}
</script>

<template>
  <div class="sk-page" data-testid="developer-skill">
    <FcSectionHeader
      :title="t('v2.developer.skillTitle')"
      :subtitle="t('v2.developer.skillSubtitle')"
    >
      <template #actions>
        <FcTag size="sm" color="primary">{{ t('v2.developer.skillBadge') }}</FcTag>
        <FcSegmented v-model="viewMode" size="sm" :options="modeOptions" />
        <FcButton size="sm" variant="secondary" data-testid="skill-copy" @click="copySkill">
          <FcIcon name="ri-file-copy-line" :size="13" />
          {{ t('v2.developer.copySkill') }}
        </FcButton>
        <FcButton size="sm" variant="primary" data-testid="skill-download" @click="downloadSkill">
          <FcIcon name="ri-download-2-line" :size="13" />
          {{ t('v2.developer.downloadSkill') }}
        </FcButton>
      </template>
    </FcSectionHeader>

    <section class="sk-install">
      <FcSectionCard v-for="item in installPaths" :key="item.tool" padding="sm" shadow="sm" hover>
        <div class="sk-install-item">
          <span class="sk-install-tool">{{ item.tool }}</span>
          <code class="sk-install-path">{{ item.path }}</code>
        </div>
      </FcSectionCard>
    </section>

    <FcSection>
      <!-- eslint-disable-next-line vue/no-v-html -->
      <article v-if="viewMode === 'preview'" class="sk-md" v-html="renderedHtml" />
      <pre v-else class="sk-raw">{{ skillContent }}</pre>
    </FcSection>
  </div>
</template>

<style scoped lang="scss">
.sk-page {
  display: flex;
  flex-direction: column;
  gap: var(--app-block-mb, 16px);
  width: 100%;
}

.sk-install {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: var(--app-block-mb, 16px);
}

.sk-install-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
}

.sk-install-tool {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.sk-install-path {
  font-size: 11.5px;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  color: var(--app-text-secondary);
  word-break: break-all;
}

.sk-raw {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12.5px;
  line-height: 1.6;
  font-family: var(--app-font-mono, ui-monospace, monospace);
  color: var(--app-text-primary);
}

.sk-md {
  font-size: 13.5px;
  line-height: 1.7;
  color: var(--app-text-primary);

  :deep(h1) {
    margin: 0 0 12px;
    font-size: 18px;
    font-weight: 700;
  }

  :deep(h2) {
    margin: 20px 0 8px;
    font-size: 15px;
    font-weight: 600;
    padding-bottom: 4px;
    border-bottom: 1px solid var(--app-border-extra-light);
  }

  :deep(h3) {
    margin: 14px 0 6px;
    font-size: 13.5px;
    font-weight: 600;
  }

  :deep(pre) {
    margin: 8px 0 12px;
    padding: 12px;
    overflow-x: auto;
    border-radius: var(--app-radius-sm);
    background: var(--app-bg-muted);
    border: 1px solid var(--app-border-extra-light);
    font-size: 12px;
    line-height: 1.55;
    font-family: var(--app-font-mono, ui-monospace, monospace);
  }

  :deep(code) {
    font-family: var(--app-font-mono, ui-monospace, monospace);
    font-size: 12px;
    padding: 1px 5px;
    border-radius: 4px;
    background: var(--app-bg-muted);
  }

  :deep(pre code) {
    padding: 0;
    background: transparent;
  }

  :deep(table) {
    width: 100%;
    border-collapse: collapse;
    margin: 8px 0 12px;
    font-size: 12.5px;
  }

  :deep(th),
  :deep(td) {
    padding: 7px 10px;
    border: 1px solid var(--app-border-extra-light);
    text-align: left;
  }

  :deep(th) {
    background: var(--app-bg-muted);
    font-weight: 600;
  }

  :deep(blockquote) {
    margin: 8px 0 12px;
    padding: 8px 12px;
    border-left: 3px solid var(--app-primary);
    background: var(--app-bg-muted);
    border-radius: 0 var(--app-radius-sm) var(--app-radius-sm) 0;
    color: var(--app-text-secondary);
  }
}
</style>
