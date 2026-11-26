import { describe, it, expect } from 'vitest'
import { createI18n } from 'vue-i18n'
import { mount, flushPromises } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import MetricSourceBadge from '@/components-v2/feedback/MetricSourceBadge.vue'

/**
 * S13-U1-T：指标源未接入「状态点」（契约 §11 S13-U1）。
 * 原 4 页全宽黄色横幅（「Prometheus 暂不可用，部分路由展示快照兜底数据」）收成紧凑状态标识，
 * hover/点击展开一句说明与接入指引。仓库无可链接的文档锚点（Prometheus 只出现在
 * TECHNICAL_DESIGN 的架构图与 API_CONTRACT 的可选 env 提及），故只给文字指引、不造链接。
 */

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

function dig(obj: unknown, dotPath: string): unknown {
  return dotPath.split('.').reduce<any>((acc, k) => (acc == null ? undefined : acc[k]), obj)
}
const t = (key: string) => String(dig(zhCN, key))

function mountBadge(testid = 'src-badge') {
  return mount(MetricSourceBadge, {
    props: { testid },
    global: { plugins: [ElementPlus, i18n] }
  })
}

describe('MetricSourceBadge — 指标源未接入状态点（S13-U1）', () => {
  it('i18n key v2.metrics.* 双语存在', () => {
    for (const k of ['sourceBadge', 'sourceTitle', 'sourceDesc', 'sourceGuide']) {
      expect(dig(zhCN, `v2.metrics.${k}`), `zh-CN 缺 v2.metrics.${k}`).toBeDefined()
      expect(dig(enUS, `v2.metrics.${k}`), `en-US 缺 v2.metrics.${k}`).toBeDefined()
    }
  })

  it('紧凑触发器：testid 命中 + sourceBadge 文案，不再是全宽横幅（无 hint-banner 类）', () => {
    const w = mountBadge('demo-source-hint')
    const trigger = w.find('[data-testid="demo-source-hint"]')
    expect(trigger.exists()).toBe(true)
    expect(trigger.text()).toContain(t('v2.metrics.sourceBadge'))
    expect(trigger.classes()).not.toContain('hint-banner')
  })

  it('点击展开说明与接入指引（teleport 到 body）', async () => {
    const w = mountBadge('demo-source-hint')
    await w.find('[data-testid="demo-source-hint"]').trigger('click')
    await flushPromises()
    const bodyText = document.body.textContent ?? ''
    expect(bodyText).toContain(t('v2.metrics.sourceDesc'))
    expect(bodyText).toContain(t('v2.metrics.sourceGuide'))
  })

  it('键盘可达：Enter 展开说明', async () => {
    const w = mountBadge('demo-source-hint')
    await w.find('[data-testid="demo-source-hint"]').trigger('keydown.enter')
    await flushPromises()
    expect(document.body.textContent ?? '').toContain(t('v2.metrics.sourceDesc'))
  })
})
