import { describe, it, expect } from 'vitest'
import { createI18n } from 'vue-i18n'
import { mount } from '@vue/test-utils'
import ElementPlus from 'element-plus'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import LoadErrorBar from '@/components-v2/feedback/LoadErrorBar.vue'

/**
 * S13-U1-T：行内「加载失败 + 重试」共享组件（契约 §11 S13-U1：行内错误提示 + 重试按钮）。
 * 二选一裁决：组件而非 composable —— 全站 10+ 失败条共用同一段 markup（图标+文案+重试钮），
 * 组件集中收口 testid 规则（`${testid}` / `${testid}-retry`）与 role=alert；失败旗标本身
 * 每页各不相同，抽 composable 只是把同样三行搬个地方。
 */

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })

type LoadErrorBarProps = InstanceType<typeof LoadErrorBar>['$props']

function mountBar(props: Partial<LoadErrorBarProps> & { testid: string }) {
  return mount(LoadErrorBar, {
    props,
    global: { plugins: [ElementPlus, i18n] }
  })
}

describe('LoadErrorBar — 行内加载失败条（S13-U1 共享组件）', () => {
  it('i18n key common.retry 双语存在', () => {
    expect(String((zhCN as any).common.retry)).toBe('重试')
    expect(String((enUS as any).common.retry)).toBe('Retry')
  })

  it('messageKey 渲染文案：根元素带 testid + role=alert + 重试钮（`${testid}-retry`）', async () => {
    const w = mountBar({ messageKey: 'v2.overview.loadFailed', testid: 'demo-error' })
    const root = w.find('[data-testid="demo-error"]')
    expect(root.exists()).toBe(true)
    expect(root.attributes('role')).toBe('alert')
    expect(root.text()).toContain('流量指标加载失败')
    const retry = w.find('[data-testid="demo-error-retry"]')
    expect(retry.exists(), '缺重试按钮').toBe(true)
    expect(retry.text()).toContain('重试')
  })

  it('点击重试钮 emit retry', async () => {
    const w = mountBar({ messageKey: 'v2.overview.loadFailed', testid: 'demo-error' })
    await w.find('[data-testid="demo-error-retry"]').trigger('click')
    expect(w.emitted('retry')).toHaveLength(1)
  })

  it('message prop 优先于 messageKey（携带动态错误详情的调用方用）', () => {
    const w = mountBar({ message: '路由加载失败: db down', messageKey: 'v2.overview.loadFailed', testid: 'demo-error' })
    expect(w.text()).toContain('db down')
    expect(w.text()).not.toContain('流量指标加载失败')
  })

  it('retryable=false 不渲染重试钮（纯提示条场景）', () => {
    const w = mountBar({ messageKey: 'v2.overview.loadFailed', testid: 'demo-error', retryable: false })
    expect(w.find('[data-testid="demo-error-retry"]').exists()).toBe(false)
  })
})
