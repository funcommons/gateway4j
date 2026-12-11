import { describe, it, expect } from 'vitest'
import fs from 'fs'
import path from 'path'

describe('router/index.ts — 404 catch-all route', () => {
  it('has a catch-all route that redirects unknown paths', () => {
    const source = fs.readFileSync(
      path.resolve(__dirname, 'index.ts'),
      'utf-8'
    )
    // Should have a catch-all route (path: '/:pathMatch(.*)*' or similar)
    expect(source).toMatch(/pathMatch|:pathMatch|catchAll|404|not.found/i)
  })

  // S27-FV-X2 追加裁决：.notfound-page 用 min-height:100% 铺满 .v2-page 内容盒并居中 404 卡，
  // 必须是 border-box —— 默认 content-box 把上下 24px padding 排在 100% 之外（811+48=859），
  // 底边 932 超出视口 32px，短内容凭空多一条纵向滚动条（2026-12-11 真浏览器 1440×900 实测）。
  // 源文本断言（jsdom 无布局量不出来），照 src/styles/themes.test.ts 的既有模式。
  it('NotFound.vue .notfound-page 是 border-box（S27-FV-X2，100% 含 padding）', () => {
    const source = fs.readFileSync(
      path.resolve(__dirname, '../views-v2/error/NotFound.vue'),
      'utf-8'
    )
    const rule = source.match(/\.notfound-page\s*\{([^}]*)\}/)
    expect(rule, '.notfound-page 规则应存在').toBeTruthy()
    expect(rule![1]).toMatch(/min-height:\s*100%/)
    expect(rule![1]).toMatch(/box-sizing:\s*border-box/)
  })
})
