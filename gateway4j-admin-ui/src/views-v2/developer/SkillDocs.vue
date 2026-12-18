<script setup lang="ts">
defineOptions({ name: 'V2DeveloperSkill' })
import { computed, ref } from 'vue'
import { FcButton, FcIcon, FcSegmented } from '@/components/sdk'
import { toast } from '@/components'
import { renderGuideMarkdown } from '@/utils/pluginGuides'
import rawSkillMd from '@/docs/developer/SKILL.md?raw'

const viewMode = ref<'preview' | 'raw'>('preview')

const adminUrl = computed(() => window.location.origin)
const skillContent = computed(() => rawSkillMd.replaceAll('{{ADMIN_URL}}', adminUrl.value))
const renderedHtml = computed(() => renderGuideMarkdown(skillContent.value))

const installPaths = [
  { tool: 'Claude Code', path: '~/.claude/skills/gateway4j/SKILL.md' },
  { tool: 'Antigravity / Gemini', path: '~/.gemini/config/skills/gateway4j/SKILL.md' },
  { tool: 'Cursor', path: '.cursor/rules/gateway4j.mdc' }
]

async function copySkill() {
  await navigator.clipboard.writeText(skillContent.value)
  toast.success('已复制 SKILL.md 内容')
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
    <header class="sk-head">
      <div class="sk-head-left">
        <h1 class="sk-title">AI Agent SKILL</h1>
        <span class="sk-chip">SKILL.md</span>
        <span class="sk-sub">让 Claude Code / Antigravity / Cursor 直接通过 Admin API 管理本网关</span>
      </div>
      <div class="sk-head-acts">
        <FcSegmented
          v-model="viewMode"
          size="sm"
          :options="[
            { label: '预览', value: 'preview' },
            { label: '源码', value: 'raw' }
          ]"
        />
        <FcButton size="sm" variant="secondary" data-testid="skill-copy" @click="copySkill">
          <FcIcon name="ri-file-copy-line" :size="13" />
          复制 SKILL.md
        </FcButton>
        <FcButton size="sm" variant="primary" data-testid="skill-download" @click="downloadSkill">
          <FcIcon name="ri-download-2-line" :size="13" />
          下载 SKILL.md
        </FcButton>
      </div>
    </header>

    <section class="sk-install">
      <div v-for="item in installPaths" :key="item.tool" class="sk-install-item">
        <span class="sk-install-tool">{{ item.tool }}</span>
        <code class="sk-install-path">{{ item.path }}</code>
      </div>
    </section>

    <section class="sk-card">
      <!-- eslint-disable-next-line vue/no-v-html -->
      <article v-if="viewMode === 'preview'" class="sk-md" v-html="renderedHtml" />
      <pre v-else class="sk-raw">{{ skillContent }}</pre>
    </section>
  </div>
</template>

<style scoped lang="scss">
.sk-page {
  display: flex;
  flex-direction: column;
  gap: 12px;
  max-width: 1080px;
  margin: 0 auto;
}

.sk-head {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  justify-content: space-between;
  gap: 10px;
}

.sk-head-left {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
}

.sk-title {
  margin: 0;
  font-size: 16px;
  font-weight: 700;
  color: var(--app-text-primary);
}

.sk-chip {
  padding: 2px 8px;
  font-size: 11.5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-accent-text);
  background: color-mix(in srgb, var(--app-primary) 12%, transparent);
  border-radius: 999px;
}

.sk-sub {
  font-size: 12.5px;
  color: var(--app-text-secondary);
}

.sk-head-acts {
  display: flex;
  align-items: center;
  gap: 8px;
}

.sk-install {
  display: grid;
  grid-template-columns: repeat(auto-fit, minmax(260px, 1fr));
  gap: 8px;
}

.sk-install-item {
  display: flex;
  flex-direction: column;
  gap: 4px;
  padding: 10px 12px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}

.sk-install-tool {
  font-size: 12px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.sk-install-path {
  font-size: 11.5px;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  color: var(--app-text-secondary);
  word-break: break-all;
}

.sk-card {
  padding: 20px 24px;
  background: var(--app-bg-card);
  border: 1px solid var(--app-border-extra-light);
  border-radius: var(--app-radius-md);
}

.sk-raw {
  margin: 0;
  white-space: pre-wrap;
  word-break: break-word;
  font-size: 12.5px;
  line-height: 1.6;
  font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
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
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
  }

  :deep(code) {
    font-family: ui-monospace, SFMono-Regular, Menlo, monospace;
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
