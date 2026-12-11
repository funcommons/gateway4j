import type { Locator, Page } from '@playwright/test'
import { test, expect, loginV2, v2Confirm, writeEvidence, uniq, apiCall } from './helpers'

// ── S23（契约 §16.6）钉的取数 / 取序助手 ──────────────────────────────────

/** listBindings 行集（S23 契约形状 {binding_id, route_id, plugin_id, plugin_name, sort_order, binding_config}） */
function bindingsOf(res: { status: number; ok: boolean; payload: any }): any[] {
  const data = res.payload?.data ?? res.payload
  return Array.isArray(data) ? data : Array.isArray(data?.records) ? data.records : []
}

/** 按 sort_order 升序（S23：绑定 sort_order 即权威执行序） */
function orderBySort(rows: any[]): any[] {
  return [...rows].sort((a, b) => Number(a.sort_order ?? 0) - Number(b.sort_order ?? 0))
}

/** 绑定泳道卡序：chn-lane-route 内 chn-card-* 的 data-testid 顺序（外→内） */
async function cardOrder(lane: Locator): Promise<string[]> {
  return lane
    .locator('[data-testid^="chn-card-"]')
    .evaluateAll((els) => els.map((e) => String(e.getAttribute('data-testid'))))
}

/**
 * BL-06 插件管理（v2 迁移版，P4e 步 2）
 * 覆盖：列表加载、类型/状态筛选、搜索、列表/分组视图切换、
 *       新建入口、后端创建能力、编辑器校验、Groovy 脚本校验、启用/禁用、删除、
 *       内置插件目录（v2 市场区）与配置弹窗。
 *
 * v2 页面事实（2026-11-09 核源码实播）：
 *   - /v2/plugins（plg-*）：语义表格 .plg-table，行 testid plg-row-{id}，
 *     行内动作直排 FcButton（plg-act-edit/enable/disable/delete-{id}，不再是「更多」下拉），
 *     筛选 keyword=FcInput(300ms 防抖自动触发)、type/status/placement=FcSegmented(radio)
 *     （S24 起 scope 筛选/列退役 → 位置列 plg-placement-{id}：共享段 / N 条路由 /
 *     共享段 · N 条路由 / 未放置，S24-U1）。
 *   - 新建/编辑：/v2/plugins/editor/new 与 /v2/plugins/editor/{行主键 id}（ped-*），
 *     手写校验 Wizard 模式 → ped-err-{prop}；Groovy 脚本区随类型 GROOVY 显示（默认类型即 GROOVY）；
 *     S24 起建行 = 纯定义（无 scope / sort_order，后端给了也忽略），位置由放置 / 绑定决定。
 *   - 内置插件目录：/v2/plugins/chain 市场区（chn-market / chn-mkt-{plugin_id}）。
 *     S14-1（2026-11-30）起市场是目录：安装钮拆除（无 chn-mkt-install-*），已安装内置
 *     显示「已安装」tag（chn-mkt-installed-{id}），「配置」保留（chn-mkt-config-{id}）；
 *     全局安装入口移至插件链全局泳道选择器（chn-add-global → chn-add-picker）。
 *   - S23-U1/U2（2026-12-07 契约 §16.6 单链化）：泳道 chn-lane-global → chn-lane-route
 *     （仅路由视图，全局泳道锁定 chn-lane-locked-global）→ chn-lane-forward；卡片阶段徽章
 *     chn-stage-{id}；列表相位列 plg-phase-* 改阶段徽章列 plg-stage-{id}（目录 stages 派生，
 *     JAR/Groovy/GROUP 显示「—」），相位过滤控件随行模型去相位删除。
 *
 * 旧缺陷在 v2 的去向：
 *   D2 列表「新建插件」入口不渲染 —— v2 已修复（plg-create）
 *   D6 后端忽略 keyword 过滤参数 —— keyword 已修复（06-03 严格断言 0 行）；
 *     类型过滤同根缺陷（UI 发 snake_case plugin_type，Controller 曾绑 camelCase 形参 →
 *     静默忽略、多类型查询同页）已由 ca4bb0f（2026-11-09）修复，
 *     curl 实测 plugin_type=GROOVY → total 只回 Groovy 行 → 06-04 恢复从严断言
 *     （自建夹具，不再依赖 06-07 残留行；status/scope 为单词参数不受影响，06-05 仍严格断言；
 *     S23 后「阶段」不再是行字段、相位过滤已删，阶段语义由 S23-06a 按只读徽章列钉住）
 *   06-04 时序 flake（S14-U4 已修）：点击筛选后的固定 2s 等待慢环境等不到重载落地 →
 *       改锚定筛选请求 + expect 轮询等行渲染（见 06-04 用例内注）
 *   D21 config_schema 回 JSON 字符串致动态表单恒空 —— 后端已修复（parseSchema 放 JSON 对象）→ 06-13 断言动态控件
 *   06-12 旧全局插件列表页 —— c 类注释保留（旧 /plugins/global 随 v2 裁决不迁移，Chain 全局泳道全量覆盖，契约 §4.5）
 */
test.describe('BL-06 插件管理', () => {
  test.beforeEach(async ({ page }) => {
    await loginV2(page, '/v2/plugins')
    // 条件等待：语义表格视图渲染即列表就绪（替代固定 1200ms；06-02 切视图前后均成立）
    await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 20_000 })
  })

  test('06-01 插件列表加载：语义表格渲染且含名称/类型/阶段/位置/状态列', async ({ page, shot, diag }) => {
    await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 20_000 })
    const heads = await page.locator('.plg-table thead th').allInnerTexts()
    const rows = page.locator('[data-testid^="plg-row-"]')
    const n = await rows.count()
    // S24（契约 §16.7）：作用域列退役 → 位置列 plg-placement-{id}（testid 换轨，列语义 = 位置摘要）
    const firstCells = n > 0
      ? await rows.first().locator('[data-testid^="plg-name-"], [data-testid^="plg-type-"], [data-testid^="plg-stage-"], [data-testid^="plg-placement-"], [data-testid^="plg-status-"]').count()
      : 0
    await shot('plugins', '06-01-plugin-list')
    expect(n, '插件列表应至少渲染 1 行').toBeGreaterThan(0)
    expect(firstCells, '首行应含名称/类型/阶段/位置/状态单元格').toBeGreaterThanOrEqual(5)
    writeEvidence('plugins', '06-01-plugin-list', diag, `行数=${n}, 表头=${heads.join(' | ')}`)
  })

  test('06-02 列表/分组视图切换可用', async ({ page, shot, diag }) => {
    const toggle = page.getByTestId('plg-view-toggle')
    await expect(toggle).toBeVisible({ timeout: 10_000 })
    await toggle.click()
    await expect(page.getByTestId('plg-grouped-view')).toBeVisible({ timeout: 10_000 })
    const groups = await page.locator('[data-testid^="plg-group-"]').count()
    await shot('plugins', '06-02-grouped-view')
    await toggle.click()
    await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 10_000 })
    await shot('plugins', '06-02-table-view-back')
    writeEvidence('plugins', '06-02-grouped-view', diag, `分组数=${groups}`)
    expect(groups, '分组视图应按类型分组渲染').toBeGreaterThan(0)
  })

  test('06-03 按插件名搜索应过滤结果', async ({ page, shot, diag }) => {
    // 旧 D6（后端忽略 keyword）已修复：v2 搜索词随 API 下发，严格断言空结果
    await page.getByTestId('plg-f-keyword').fill('__no_such_plugin__')
    // 条件等待：keyword 300ms 防抖 + 后端查询后渲染空态（替代固定 2000ms）
    await expect(page.getByTestId('plg-empty'), '搜索不存在的插件名应过滤为空结果').toBeVisible({ timeout: 15_000 })
    const rows = await page.locator('[data-testid^="plg-row-"]').count()
    const empty = await page.getByTestId('plg-empty').count()
    await shot('plugins', '06-03-search-filter-empty')
    const api = await apiCall(page, 'GET', '/v1/plugins?page=1&page_size=20&keyword=__no_such_plugin__')
    const apiCount = api.payload?.records?.length ?? api.payload?.data?.records?.length
    writeEvidence('plugins', '06-03-search-filter-empty', diag, `UI 行数=${rows}, 空态=${empty}, 后端带 keyword 返回=${apiCount}`)
    expect(rows, '搜索不存在的插件名应过滤为空结果').toBe(0)
    expect(empty, '空结果应渲染空态组件').toBeGreaterThan(0)
  })

  test('06-04 类型筛选应生效', async ({ page, shot, diag }) => {
    // S14-U5 自建夹具：不再依赖 06-07 留下的 e2e_gvy_* 行（清理基线后两轮全量 06-04 都首败，
    // --last-failed 复跑能过只因 06-07 残留还在）。开头经 API 自建一条 Groovy 插件行
    // （payload 同 06-07；PluginCreateRequest 无 status 字段 → 库默认 DISABLED，可直接删），
    // finally 里 DELETE 兜底清理（若处于 ENABLED 先禁用再删——后端拒绝删启用中插件）。
    // 断言从严：ca4bb0f（2026-11-09）修复了 plugin_type 参数绑定后，筛选 Groovy 应
    // 全表同类型且含夹具行；「容忍掺杂」的降级断言随之废弃。
    // FcSegmented：testid 落 radiogroup 根，选项为 role=radio 按钮。
    // S14-U4：锚定筛选请求 + expect 自动重试等表格重载完成（骨架退场、行渲染），
    // 不用固定 waitForTimeout（保留）。
    const id = uniq('e2e_gvy')
    let rowPk: number | null = null
    try {
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: id,
        plugin_type: 'GROOVY',
        // S23（契约 §16.6）去相位 + S24（契约 §16.7）去 scope/sort_order：建行 = 纯定义
        config: '{}',
        script_content: 'def x = 1; return true',
      })
      rowPk = created.payload?.data?.id ?? created.payload?.id ?? null
      expect(created.ok, '夹具：预置 Groovy 插件行应创建成功').toBe(true)
      expect(rowPk, '夹具：创建响应应回主键 id 供清理').toBeTruthy()

      const filtered = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes('plugin_type=GROOVY'))
      await page.getByTestId('plg-f-type').getByRole('radio', { name: 'Groovy' }).click()
      await filtered
      await expect(page.getByTestId('plg-skeleton')).toBeHidden({ timeout: 20_000 })
      await expect(page.locator('[data-testid^="plg-row-"]').first()).toBeVisible({ timeout: 20_000 })
      const n = await page.locator('[data-testid^="plg-row-"]').count()
      const types = (await page.locator('[data-testid^="plg-type-"]').allInnerTexts()).map(s => s.trim())
      const polluted = types.filter(t => t !== 'Groovy')
      const mine = page.locator('[data-testid^="plg-row-"]').filter({ hasText: id })
      await expect(mine, '筛选结果应含自建夹具行（按 plugin_id 定位）').toHaveCount(1)
      await shot('plugins', '06-04-type-filter')
      writeEvidence('plugins', '06-04-type-filter', diag,
        `夹具 plugin_id=${id} (pk=${rowPk}); 选中类型=Groovy; UI 行数=${n}; 混入非 Groovy 行=[${polluted.join('/')}]`)
      expect(n, '类型筛选后应有结果').toBeGreaterThanOrEqual(1)
      expect(polluted, '筛选 Groovy 后所有可见行类型都应为 Groovy（plugin_type 过滤已由 ca4bb0f 修复）')
        .toEqual([])
    } finally {
      // 兜底清理（best-effort，不掩盖用例本身的失败断言）：新建行缺省 DISABLED 可直接删；
      // 若已 ENABLED 则先禁用再删（后端对启用中插件拒绝 DELETE）。
      if (rowPk != null) {
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          // 页面/上下文已不可用时放弃清理，靠跑后 DB 残留检查兜底
        }
      }
    }
  })

  test('06-05 状态筛选应生效', async ({ page, shot, diag }) => {
    // 种子 8 条内置插件均为 DISABLED（已停用），断言有结果且全为已停用
    await page.getByTestId('plg-f-status').getByRole('radio', { name: '已停用' }).click()
    // 条件等待：筛选请求往返后行渲染（替代固定 2000ms；行渲染后状态列文本才有读数意义）
    await expect(page.locator('[data-testid^="plg-row-"]').first()).toBeVisible({ timeout: 15_000 })
    const rows = page.locator('[data-testid^="plg-row-"]')
    const n = await rows.count()
    const statuses = await page.locator('[data-testid^="plg-status-"]').allInnerTexts()
    const allDisabled = statuses.every(s => s.trim() === '已停用')
    await shot('plugins', '06-05-status-filter')
    writeEvidence('plugins', '06-05-status-filter', diag, `选中状态=已停用; UI 行数=${n}; 状态列=${statuses.slice(0, 5).join('/')}`)
    expect(n, '按状态「已停用」筛选后应有结果').toBeGreaterThan(0)
    expect(allDisabled, '筛选后所有行状态应为已停用').toBe(true)
  })

  test('06-06 插件列表应提供「新建插件」主操作入口', async ({ page, shot, diag }) => {
    // 旧 D2（入口不渲染）在 v2 已修复
    const create = page.getByTestId('plg-create')
    await expect(create, '插件列表应提供「新建插件」主操作按钮').toBeVisible({ timeout: 10_000 })
    await shot('plugins', '06-06-create-plugin-entry')
    writeEvidence('plugins', '06-06-create-plugin-entry', diag)
  })

  test('06-07 新建插件：后端创建能力（POST /v1/plugins）正常', async ({ page, shot, diag }) => {
    // S14-U5：用例末尾自清理——此前用例末尾不删，每轮全量都泄漏一条 e2e_gvy_* 行
    // （曾间接充当 06-04 的依赖数据，06-04 自建夹具后不再需要）。
    const id = uniq('e2e_gvy')
    let rowPk: number | null = null
    try {
      const res = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: id,
        plugin_type: 'GROOVY', // S23 去相位 + S24（契约 §16.7）去 scope/sort_order：建行 = 纯定义
        config: '{}',
        script_content: 'def x = 1; return true',
      })
      rowPk = res.payload?.data?.id ?? res.payload?.id ?? null
      await shot('plugins', '06-07-plugin-create-api')
      writeEvidence('plugins', '06-07-plugin-create-api', diag,
        `POST /v1/plugins status=${res.status} pk=${rowPk} payload=${JSON.stringify(res.payload).slice(0, 250)}`)
      expect(res.ok, '后端应能创建 Groovy 插件').toBe(true)
      expect(rowPk, '创建响应应回主键 id 供清理').toBeTruthy()
    } finally {
      // 新建行缺省 DISABLED 可直接删；若已 ENABLED 则先禁用再删（后端拒绝删启用中插件）
      if (rowPk != null) {
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          // 页面/上下文已不可用时放弃清理，靠跑后 DB 残留检查兜底
        }
      }
    }
  })

  test('06-08 新建插件：必填与格式校验提示', async ({ page, shot, diag }) => {
    // v2 编辑器手写校验（Wizard 模式）：空表单保存 → ped-err-{prop} 逐字段提示
    await page.goto('/v2/plugins/editor/new')
    // 条件等待：编辑器骨架就绪（保存按钮渲染），替代固定 1500ms
    await expect(page.getByTestId('ped-save')).toBeVisible({ timeout: 15_000 })
    await page.getByTestId('ped-save').click()
    // 条件等待：空表单校验错误条渲染（替代固定 800ms）
    await expect(page.locator('[data-testid^="ped-err-"]').first(), '空表单保存应触发必填校验').toBeVisible({ timeout: 10_000 })
    const errs = await page.locator('[data-testid^="ped-err-"]').count()
    const nameErr = await page.getByTestId('ped-err-plugin_name').count()
    const idErr = await page.getByTestId('ped-err-plugin_id').count()
    await shot('plugins', '06-08-plugin-create-validation', true)
    expect(errs, '空表单保存应触发必填校验').toBeGreaterThan(0)
    expect(nameErr + idErr, '名称/标识为空应有对应字段错误提示').toBe(2)
    writeEvidence('plugins', '06-08-plugin-create-validation', diag,
      `校验错误条数: ${errs}（plugin_name=${nameErr}, plugin_id=${idErr}）`)
  })

  test('06-09 Groovy 插件：脚本校验按钮返回校验结果', async ({ page, shot, diag }) => {
    const id = uniq('e2e_gvyv')
    await page.goto('/v2/plugins/editor/new')
    // 条件等待：编辑器骨架就绪（保存按钮渲染），替代固定 1500ms
    await expect(page.getByTestId('ped-save')).toBeVisible({ timeout: 15_000 })
    // FcInput 的 testid 落原生 input，直接 fill；类型默认 GROOVY → 脚本区常显
    await page.getByTestId('ped-f-name').fill(id)
    await page.getByTestId('ped-f-plugin-id').fill(id)
    await page.getByTestId('ped-f-script').fill('def x = 1; return true')
    await page.getByTestId('ped-groovy-validate').click()
    // 结果条可见断言即条件等待（校验请求往返），固定 500ms 已删
    await expect(page.getByTestId('ped-groovy-result')).toBeVisible({ timeout: 15_000 })
    const hint = (await page.getByTestId('ped-groovy-result').innerText().catch(() => '')).trim()
    await shot('plugins', '06-09-groovy-script-validate')
    writeEvidence('plugins', '06-09-groovy-script-validate', diag, `校验反馈: "${hint}"`)
    expect(hint.length, '脚本校验后应给出结果反馈').toBeGreaterThan(0)
  })

  test('06-10 插件启用/禁用：状态真的变更', async ({ page, shot, diag }) => {
    // v2：行内动作直排（plg-act-enable/disable-{id}），禁用需过 FcConfirm 确认
    const enableBtn = page.locator('[data-testid^="plg-act-enable-"]').first()
    await expect(enableBtn).toBeVisible({ timeout: 15_000 })
    const testid = (await enableBtn.getAttribute('data-testid')) ?? ''
    const rowId = testid.replace('plg-act-enable-', '')
    const statusLoc = page.locator(`[data-testid="plg-row-${rowId}"]`).locator('[data-testid^="plg-status-"]')
    const before = (await statusLoc.innerText()).trim()
    await enableBtn.click()
    // 条件等待：轮询行状态文本翻转为「已启用」（启用 API 往返 + 列表刷新），替代固定 2500ms
    await expect(statusLoc, '启用后行状态应变为已启用').toHaveText('已启用', { timeout: 15_000 })
    const enabled = (await statusLoc.innerText()).trim()
    await shot('plugins', '06-10-plugin-enabled-verified')
    writeEvidence('plugins', '06-10-plugin-enabled-verified', diag,
      `行 id=${rowId}; 启用前="${before}" / 启用后="${enabled}"`)
    expect(enabled, '启用后行状态应变为已启用').toBe('已启用')
    // 禁用回滚（恢复共享种子状态），需确认弹窗
    await page.locator(`[data-testid="plg-act-disable-${rowId}"]`).click()
    await v2Confirm(page).click()
    // 条件等待：轮询行状态文本回到「已停用」（禁用 API 往返 + 列表刷新），替代固定 2500ms
    await expect(statusLoc, '确认禁用后行状态应回到已停用').toHaveText('已停用', { timeout: 15_000 })
    const restored = (await statusLoc.innerText()).trim()
    await shot('plugins', '06-10-plugin-disabled-restored')
    expect(restored, '确认禁用后行状态应回到已停用').toBe('已停用')
  })

  test('06-11 插件删除：确认后从列表消失', async ({ page, shot, diag }) => {
    // S15-1：条件式清理改 try/finally —— 此前只有「删除入口可见」才清，断言失败
    // （删除后行仍在 / 删除入口没渲染）时自建的 e2e_delgvy_* 行直接泄漏；现在无论
    // 断言成败都在 finally 里按创建响应的主键兜底删（删除已成功时软删行查不到，
    // DELETE 报错即结束，零操作）。残留兜底由 global-teardown ③ 物理清理。
    const id = uniq('e2e_delgvy')
    let rowPk: number | null = null
    try {
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id, plugin_id: id, plugin_type: 'GROOVY', // S23 去相位 + S24 去 scope/sort_order
        config: '{}', script_content: 'def x = 1; return true',
      })
      rowPk = created.payload?.data?.id ?? created.payload?.id ?? null
      await page.reload()
      // 条件等待：刷新后表格视图渲染（列表数据就绪），替代固定 2000ms
      await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 20_000 })
      // 条件等待：keyword 300ms 防抖 + 筛选请求往返（同 06-04 锚定请求口径），替代固定 2000ms
      const filtered = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes(`keyword=${id}`))
      await page.getByTestId('plg-f-keyword').fill(id)
      await filtered
      await expect(page.locator('[data-testid^="plg-row-"]').first()).toBeVisible({ timeout: 15_000 })
      const del = page.locator('[data-testid^="plg-act-delete-"]').first()
      const visible = await del.isVisible().catch(() => false)
      if (visible) {
        await del.click()
        // 条件等待：确认弹窗渲染完成（替代固定 800ms）——先钉证据截图再点确认
        await expect(v2Confirm(page), '删除应弹 danger 确认弹窗').toBeVisible({ timeout: 10_000 })
        await shot('plugins', '06-11-plugin-delete-confirm')
        await v2Confirm(page).click()
        // 条件等待：轮询直到该插件名从页面消失（删除 + 列表刷新），替代固定 3000ms；
        // 断言语义不变（删除后不再出现）
        await expect(page.getByText(id), '删除后列表中不应再出现该插件').toHaveCount(0, { timeout: 15_000 })
      }
      await shot('plugins', '06-11-plugin-delete-result')
      const still = await page.getByText(id).count()
      writeEvidence('plugins', '06-11-plugin-delete-result', diag, `删除入口可见=${visible}; 删除后仍可见次数=${still}`)
      expect(still, '删除后列表中不应再出现该插件').toBe(0)
    } finally {
      // 兜底清理（best-effort，不掩盖用例本身的失败断言）：行已删（软删）时 DELETE
      // 报错即结束；仍活着则直接删，ENABLED 先禁用再删（后端拒绝删启用中插件）。
      if (rowPk != null) {
        try {
          const del2 = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del2.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          // 页面/上下文已不可用时放弃清理，靠 global-teardown 兜底
        }
      }
    }
  })

  test('06-13 内置插件市场：目录卡片渲染且配置弹窗渲染 schema 动态表单', async ({ page, shot, diag }) => {
    // 旧 /plugins/builtin 目录页 → v2 收敛进 /v2/plugins/chain 市场区；
    // 旧 D21（config_schema 字符串致动态表单恒空）后端已修复 → 断言动态控件真实渲染。
    // S14-1：种子已有内置安装（security 等 GLOBAL 行）→ 已安装卡直接带「配置」，
    // 原先「无可配置项先安装」的兜底随安装钮拆除一并删除。
    await page.goto('/v2/plugins/chain')
    // 条件等待：市场区渲染（同 06-14 口径），替代固定 2500ms
    await expect(page.getByTestId('chn-market')).toBeVisible({ timeout: 20_000 })
    // 容器先于卡片可见（实播：容器 75ms、首卡 +42ms，数据来自 /v1/plugins/builtin-types）
    await expect(page.locator('[data-testid^="chn-mkt-"]').first()).toBeVisible({ timeout: 20_000 })
    const cards = await page.locator('[data-testid^="chn-mkt-"]').count()
    await shot('plugins', '06-13-builtin-market', true)
    expect(cards, '市场区应渲染内置插件卡片').toBeGreaterThan(0)
    const cfg = page.locator('[data-testid^="chn-mkt-config-"]').first()
    await expect(cfg, '已安装内置卡片应提供「配置」按钮').toBeVisible({ timeout: 10_000 })
    await cfg.click()
    await expect(page.getByTestId('chn-cfg-dialog')).toBeVisible({ timeout: 10_000 })
    // 条件等待：schema 动态表单项渲染（替代固定 1500ms）
    await expect(page.getByTestId('chn-cfg-dialog').locator('.fc-form-item').first()).toBeVisible({ timeout: 10_000 })
    const fields = await page.getByTestId('chn-cfg-dialog').locator('.fc-form-item').count()
    const controls = await page.getByTestId('chn-cfg-dialog').locator('input, textarea, .el-select').count()
    await shot('plugins', '06-13-builtin-config-dialog', false)
    const schema = await apiCall(page, 'GET', '/v1/plugins/builtin-types/security/schema')
    const raw = schema.payload?.config_schema ?? schema.payload?.data?.config_schema
    const propCount = raw && typeof raw === 'object' ? Object.keys(raw.properties ?? {}).length : -1
    writeEvidence('plugins', '06-13-builtin-config-dialog', diag,
      `市场卡片数=${cards}; 弹窗表单项=${fields}, 控件=${controls}; 后端 schema 类型=${typeof raw}, 属性数=${propCount}`)
    expect(fields, '配置弹窗应按 JSON Schema 渲染动态表单项（D21 已修复）').toBeGreaterThan(0)
    await page.keyboard.press('Escape')
    // 弹层收起仅为页面收尾，后续无断言依赖（原固定 600ms 已删）
    writeEvidence('plugins', '06-13-builtin-market', diag, `内置插件市场卡片数: ${cards}`)
  })

  test('06-14 内置插件市场：目录语义（无安装钮、已安装内置带「已安装」标识、配置入口在）', async ({ page, shot, diag }) => {
    // 旧 06-14 打 builtin 目录搜索过滤；v2 市场区无搜索框，改打「目录语义」。
    // S14-1（2026-11-30）：市场只拆「安装」钮留作目录——security 为种子安装的内置插件
    // （gw_plugin id=-1）→ 带 chn-mkt-installed-security「已安装」tag，「配置」保留，
    // 全市场不应再有任何 chn-mkt-install-*。
    await page.goto('/v2/plugins/chain')
    const market = page.getByTestId('chn-market')
    // 市场区可见断言自带 10s 重试（覆盖页面装载），固定等待已删
    await expect(market).toBeVisible({ timeout: 10_000 })
    // 容器先于卡片可见（实播：容器 75ms、首卡 +42ms）——等首卡再计数
    await expect(page.locator('[data-testid^="chn-mkt-"]').first()).toBeVisible({ timeout: 20_000 })
    const cats = await page.locator('[data-testid^="chn-market-cat-"]').count()
    const cards = await page.locator('[data-testid^="chn-mkt-"]').count()
    const installs = await page.locator('[data-testid^="chn-mkt-install-"]').count()
    const installedTag = page.getByTestId('chn-mkt-installed-security')
    await expect(installedTag, '已安装内置应带「已安装」标识 tag').toBeVisible({ timeout: 10_000 })
    const tagText = (await installedTag.innerText()).trim()
    const cfgSecurity = page.getByTestId('chn-mkt-config-security')
    await expect(cfgSecurity, '已安装内置应保留「配置」入口').toBeVisible({ timeout: 10_000 })
    await shot('plugins', '06-14-builtin-market-catalog', true)
    writeEvidence('plugins', '06-14-builtin-market-catalog', diag,
      `目录分组=${cats}, 卡片=${cards}; 安装钮=${installs}; security tag="${tagText}"`)
    expect(cats, '市场区应按分类分组渲染').toBeGreaterThan(0)
    expect(cards, '市场区应渲染内置插件卡片').toBeGreaterThan(0)
    expect(installs, 'S14-1：市场不应再有安装钮（chn-mkt-install-*）').toBe(0)
    expect(tagText, '已安装内置的标识文案应为「已安装」').toBe('已安装')
  })

  // ── S23（契约 §16.6 插件链单链化批）端到端钉 ──────────────────────────────

  test('S23-06a (S23钉) 插件列表阶段列：内置行徽章按目录 stages（security=前置）、自定义 Groovy 行「—」', async ({ page, shot, diag }) => {
    // S23-U2：列表相位列 plg-phase-* 改阶段徽章列 plg-stage-{id} —— 文案由
    // GET /v1/plugins/builtin-types 的 stages 派生（["PRE"]=前置 / ["POST"]=后置 /
    // ["PRE","POST"]=前后），JAR/Groovy/GROUP 与目录缺失行显示「—」（缺口不造数）。
    // 夹具同 06-04：自建 Groovy 行，finally 兜底清理。
    const id = uniq('e2e_stage')
    let rowPk: number | null = null
    try {
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: id,
        plugin_type: 'GROOVY',
        config: '{}', // S23 去相位 + S24（契约 §16.7）去 scope/sort_order：建行 = 纯定义
        script_content: 'def x = 1; return true',
      })
      rowPk = created.payload?.data?.id ?? created.payload?.id ?? null
      expect(created.ok, '夹具：预置 Groovy 插件行应创建成功').toBe(true)

      // 1) 自定义行：keyword 过滤到夹具行 → 阶段位是「—」占位（无徽章 tag）
      const kwHit = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes(`keyword=${id}`))
      await page.getByTestId('plg-f-keyword').fill(id)
      await kwHit
      await expect(page.getByTestId('plg-skeleton')).toBeHidden({ timeout: 20_000 })
      const mine = page.locator('[data-testid^="plg-row-"]').filter({ hasText: id })
      await expect(mine, '夹具行应按 keyword 过滤命中').toHaveCount(1)
      const mineStage = mine.locator('[data-testid^="plg-stage-"]')
      await expect(mineStage, '自定义 Groovy 行阶段位应为「—」（S23 后无相位字段，徽章不造数）').toHaveText('—')
      await shot('plugins', 'S23-06a-custom-stage-em-dash')

      // 2) 内置行：清 keyword → 类型筛选 BUILTIN（锚定筛选请求，同 06-04 口径）
      await page.getByTestId('plg-f-keyword').fill('')
      const filtered = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes('plugin_type=BUILTIN'))
      await page.getByTestId('plg-f-type').getByRole('radio', { name: '内置' }).click()
      await filtered
      await expect(page.getByTestId('plg-skeleton')).toBeHidden({ timeout: 20_000 })
      await expect(page.locator('[data-testid^="plg-row-"]').first()).toBeVisible({ timeout: 20_000 })
      const secRow = page.locator('[data-testid^="plg-row-"]').filter({ hasText: 'security' })
      await expect(secRow, 'BUILTIN 筛选后应含 security 种子行').toHaveCount(1)
      const secStage = (await secRow.locator('[data-testid^="plg-stage-"]').innerText()).trim()
      // security 目录 stages=["PRE"]（SecurityPlugin phase=PRE）→ 前置
      expect(secStage, 'security 内置行阶段徽章应为「前置」').toBe('前置')
      const stageTexts = (await page.locator('[data-testid^="plg-stage-"]').allInnerTexts()).map((s) => s.trim())
      const valid = ['前置', '后置', '前后', '—']
      await shot('plugins', 'S23-06a-builtin-stage-badges')
      writeEvidence('plugins', 'S23-06a-stage-column', diag,
        `夹具=${id}(pk=${rowPk}) 阶段=「—」; security 阶段=${secStage}; BUILTIN 行阶段集合=[${stageTexts.join('/')}]`)
      expect(stageTexts.length, '内置筛选后每行阶段位都有读数').toBeGreaterThan(0)
      expect(
        stageTexts.every((t) => valid.includes(t)),
        `阶段徽章只能是 前置/后置/前后/— 四种，实际 [${stageTexts.join('/')}]（旧行应随迁移消失，不应出现 PRE/POST 原文）`,
      ).toBe(true)
    } finally {
      if (rowPk != null) {
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          // 页面/上下文已不可用时放弃清理，靠跑后 DB 残留检查兜底
        }
      }
    }
  })

  test('S23-06b (S23钉) 链路页路由视图拖拽排序：刷新后顺序保持，listBindings 的 sort_order 与界面一致', async ({ page, shot, diag }) => {
    // S23-U1 + S23-B1：绑定泳道卡序 = binding sort_order 升序（权威序，停用不沉尾），
    // 拖拽 → PUT /v1/routes/{id}/plugins/sort {binding_ids} 即时落库并推送网关（不再
    // 依赖「之后顺手 enable」的无关变更触发 reload）。钉三点：① 拖拽后本地序即时翻转；
    // ② 刷新重进路由视图顺序保持（持久化）；③ GET /v1/routes/{id}/plugins 按 sort_order
    // 升序与界面一致（S23 契约行形状 {binding_id, route_id, plugin_id, …}）。
    const id = uniq('e2e_chain')
    // 雪花 id 必须“全程字符串”：后端信使把 id 以字符串返回（防 JS 精度丢失），这里若
    // Number(pk) 会在 2^53 外静默失真（213…3561 → 213…3600）→ 绑定 10608「插件未找到」
    // 还裹在 HTTP 200 里（apiCall.ok 只看 HTTP 状态），套件表现为「夹具无绑定行」。
    const pluginPks: string[] = []
    let routeId: string | null = null
    let boundInOrder: string[] = [] // [首绑, 次绑] 的 binding_id（按 sort_order 升序）
    try {
      // 夹具：两条 GROOVY 插件行 + 一条 DRAFT 路由，依次绑定（binding sort_order = 绑定序）
      for (const label of ['a', 'b']) {
        const name = `${id}_${label}`
        const created = await apiCall(page, 'POST', '/v1/plugins', {
          plugin_name: name,
          plugin_id: name,
          plugin_type: 'GROOVY',
          config: '{}', // S23 去相位 + S24（契约 §16.7）去 scope/sort_order：建行 = 纯定义
          script_content: 'def x = 1; return true',
        })
        const pk = created.payload?.data?.id ?? created.payload?.id ?? null
        expect(pk, `夹具插件 ${name} 应创建成功`).toBeTruthy()
        pluginPks.push(String(pk))
      }
      const route = await apiCall(page, 'POST', '/v1/routes', {
        route_name: id,
        route_type: 'BACKEND',
        path: `/e2e/chain/${id}/**`,
        upstream_url: 'http://127.0.0.1:19001',
        sort_order: 1,
      })
      routeId = String(route.payload?.data?.id ?? route.payload?.id ?? '')
      expect(routeId, '夹具路由应创建成功').toBeTruthy()
      for (const pk of pluginPks) {
        const b = await apiCall(page, 'POST', `/v1/routes/${routeId}/plugins`, { plugin_id: pk, binding_config: '{}' })
        expect(b.ok, `绑定插件行 ${pk} 应成功（DRAFT 路由可绑，S23-B1 bind 即推送）`).toBe(true)
      }
      const rows0 = bindingsOf(await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`))
      boundInOrder = orderBySort(rows0).map((r) => String(r.binding_id))
      expect(boundInOrder, '夹具应有两行绑定且行带 binding_id').toHaveLength(2)
      const [first, second] = boundInOrder // 首绑 first 在前；拖它到次绑位置 → [second, first]

      // 链路页 → 路由级视图 → 搜索并选中夹具路由
      await page.goto('/v2/plugins/chain')
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-scope-route').click()
      await expect(page.getByTestId('chn-route-picker')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-route-search').fill(id)
      const opt = page.getByTestId(`chn-route-opt-${routeId}`)
      await expect(opt, '路由选择器应按名称过滤出夹具路由').toBeVisible({ timeout: 20_000 })
      await opt.click()
      const lane = page.getByTestId('chn-lane-route')
      await expect(lane, '路由视图应渲染绑定泳道').toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${first}`)).toBeVisible({ timeout: 20_000 })
      expect(await cardOrder(lane), '初始卡序应为绑定序 [first, second]').toEqual([
        `chn-card-${first}`,
        `chn-card-${second}`,
      ])

      // 拖拽：first 卡拖到 second 卡位置（HTML5 DnD）→ PUT sort + 本地序即时翻转
      const sortPut = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && r.url().includes(`/v1/routes/${routeId}/plugins/sort`),
        { timeout: 20_000 },
      )
      await page.getByTestId(`chn-card-${first}`).dragTo(page.getByTestId(`chn-card-${second}`))
      const sortRes = await sortPut
      expect(sortRes.status(), `拖拽应触发 PUT /plugins/sort（body {binding_ids}）且成功，实际 http=${sortRes.status()}`).toBe(200)
      expect(await cardOrder(lane), '拖拽后卡序应即时翻转为 [second, first]').toEqual([
        `chn-card-${second}`,
        `chn-card-${first}`,
      ])

      // 刷新后重进路由视图：顺序保持（sort_order 已持久化，非前端内存态）
      await page.reload()
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-scope-route').click()
      await expect(page.getByTestId('chn-route-picker')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-route-search').fill(id)
      await expect(page.getByTestId(`chn-route-opt-${routeId}`)).toBeVisible({ timeout: 20_000 })
      await page.getByTestId(`chn-route-opt-${routeId}`).click()
      const laneAfter = page.getByTestId('chn-lane-route')
      await expect(laneAfter).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${second}`)).toBeVisible({ timeout: 20_000 })
      expect(await cardOrder(laneAfter), '刷新后卡序应保持 [second, first]').toEqual([
        `chn-card-${second}`,
        `chn-card-${first}`,
      ])

      // API 对账：listBindings 按 sort_order 升序 = 界面顺序
      const rows1 = bindingsOf(await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`))
      const apiOrder = orderBySort(rows1).map((r) => String(r.binding_id))
      await shot('plugins', 'S23-06b-chain-route-view-after-reload', true)
      writeEvidence('plugins', 'S23-06b-chain-route-drag-sort', diag,
        `route=${id}(${routeId}); 拖拽后 API 序=[${apiOrder.join(' -> ')}]; 界面序=[chn-card-${second} -> chn-card-${first}]; sort PUT http=${sortRes.status()}`)
      expect(apiOrder, 'listBindings 按 sort_order 升序应与界面一致').toEqual([second, first])
    } finally {
      // 清理：解绑 → 删路由（DRAFT 可直删）→ 删插件行（DISABLED 可直删，启用中先禁再删）
      if (routeId) {
        // 断言失败可能发生在「读到绑定清单」之前：finally 里重拉一次，避免孤儿绑定残留
        if (boundInOrder.length === 0) {
          try {
            boundInOrder = orderBySort(bindingsOf(await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`)))
              .map((r) => String(r.binding_id))
          } catch {
            /* best-effort：拉不到就按已记录的清 */
          }
        }
        for (const bid of boundInOrder) {
          try {
            await apiCall(page, 'DELETE', `/v1/routes/${routeId}/plugins/${bid}`)
          } catch {
            /* best-effort */
          }
        }
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}`)
        } catch {
          /* best-effort */
        }
      }
      for (const pk of pluginPks) {
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${pk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${pk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${pk}`)
          }
        } catch {
          // 页面/上下文已不可用时放弃清理，靠跑后 DB 残留检查兜底
        }
      }
    }
  })

  // ── S24（契约 §16.7 插件位置模型批）端到端钉 ──────────────────────────────
  //
  // 共享段 = gw_plugin 定义在 gw_route_plugin_binding 里的 route_id IS NULL 位置行（至多一条，
  // 对所有路由生效）；卡片 testid 仍按定义行主键（chn-card-{rowId}），写操作参数是位置行
  // binding_id。夹具一律 GROOVY 定义行（可 API 删除）且保持 DISABLED——引擎只编排 ENABLED
  // 定义，禁用夹具让全部 UI 钉都对数据面零影响。共享段位置不随定义行删除自动消失
  // （deletePlugin 级联删绑定），但 finally 里仍显式 DELETE global-chain/{bindingId} 双保险。
  // 共享段视图拖拽排序会以「整条泳道 binding_ids 全量」提交（PUT global-chain/sort 按 0..n
  // 重排），会波及基线共享段位置的 sort_order（条数随库，不写死）—— finally 里按跑前捕获的
  // 基线序回写还原。

  /** listGlobalChain 的 chain 数组（信封兼容），按 sort_order 升序 */
  async function sharedChain(page: Page): Promise<any[]> {
    const res = await apiCall(page, 'GET', '/v1/plugins/global-chain')
    const data = res.payload?.data ?? res.payload
    const chain: any[] = Array.isArray(data?.chain) ? data.chain : []
    return [...chain].sort((a, b) => Number(a.sort_order ?? 0) - Number(b.sort_order ?? 0))
  }

  /** 按 plugin_id（定义行主键）找共享段位置行 */
  function placementOf(chain: any[], rowPk: string): any | null {
    return chain.find((i) => String(i.plugin_id) === String(rowPk)) ?? null
  }

  /** 移出共享段位置（幂等：不在段内即零操作） */
  async function removeSharedPlacement(page: Page, rowPk: string): Promise<void> {
    const mine = placementOf(await sharedChain(page), rowPk)
    if (mine) await apiCall(page, 'DELETE', `/v1/plugins/global-chain/${mine.binding_id}`)
  }

  test('S24-06a (S24钉) 共享段拖拽排序：PUT global-chain/sort 即时生效、刷新后保持、API sort_order 对账一致', async ({ page, shot, diag }) => {
    // S24-U2：共享段泳道卡序 = 位置 sort_order 升序（DISABLED 置灰沉尾，桶内仍按 sort）。
    // 钉四点：① 页签文案已换轨（共享段 / 按路由）；② 拖拽触发 PUT /v1/plugins/global-chain/sort
    // 且本地序即时翻转；③ 刷新重进共享段视图顺序保持（持久化，非前端内存态）；④ GET
    // global-chain 按 sort_order 升序与界面一致。夹具两张 DISABLED Groovy 卡沉尾、只在其
    // 间拖动 —— 基线共享段位置的相对序不变，finally 里再按跑前捕获序回写还原 sort_order。
    const id = uniq('e2e_shr')
    const pluginPks: string[] = []
    let baselineBindingIds: string[] = [] // 跑前共享段基线序（还原用）
    const myBindingIds = (): Promise<string[]> =>
      sharedChain(page).then((chain) =>
        chain.filter((i) => pluginPks.includes(String(i.plugin_id))).map((i) => String(i.binding_id)),
      )
    try {
      // 夹具：两条 GROOVY 定义行（DISABLED），依次放入共享段（段尾追加，sort 沉尾）；
      // 跑前先取共享段基线（GET /v1/plugins/global-chain 的 chain 全量）——基线条数运行时
      // 取数不写死（开发库共享段随用户操作增减，12-09 起为 8 条），泳道对账 = 基线 + 2 夹具。
      baselineBindingIds = (await sharedChain(page)).map((i) => String(i.binding_id))
      for (const label of ['a', 'b']) {
        const name = `${id}_${label}`
        const created = await apiCall(page, 'POST', '/v1/plugins', {
          plugin_name: name,
          plugin_id: name,
          plugin_type: 'GROOVY',
          config: '{}',
          script_content: 'def x = 1; return true',
        })
        const pk = String(created.payload?.data?.id ?? created.payload?.id ?? '')
        expect(pk, `夹具插件 ${name} 应创建成功`).toBeTruthy()
        pluginPks.push(pk)
        const placed = await apiCall(page, 'POST', '/v1/plugins/global-chain', { plugin_id: pk })
        expect(placed.ok, `夹具插件 ${name} 应成功放入共享段`).toBe(true)
      }
      const [pkA, pkB] = pluginPks
      const [bindingA] = await myBindingIds()

      // 共享段视图（默认）泳道渲染；页签文案 S24 换轨：共享段 / 按路由
      await page.goto('/v2/plugins/chain')
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('chn-scope-global')).toContainText('共享段')
      await expect(page.getByTestId('chn-scope-route')).toContainText('按路由')
      const lane = page.getByTestId('chn-lane-global')
      await expect(lane, '共享段视图应渲染共享段泳道').toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${pkA}`)).toBeVisible({ timeout: 20_000 })
      const order0 = await cardOrder(lane)
      expect(order0.slice(-2), '两张 DISABLED 夹具卡应沉尾且按放置序 [pkA, pkB]').toEqual([
        `chn-card-${pkA}`,
        `chn-card-${pkB}`,
      ])
      expect(
        order0.length,
        `共享段泳道应含跑前基线位置 ${baselineBindingIds.length} 条 + 2 条夹具位置`,
      ).toBe(baselineBindingIds.length + 2)

      // 拖拽：pkA 拖到 pkB 位置 → PUT sort（binding_ids 全泳道）+ 本地序即时翻转
      const sortPut = page.waitForResponse(
        (r) => r.request().method() === 'PUT' && r.url().includes('/v1/plugins/global-chain/sort'),
        { timeout: 20_000 },
      )
      await page.getByTestId(`chn-card-${pkA}`).dragTo(page.getByTestId(`chn-card-${pkB}`))
      const sortRes = await sortPut
      expect(sortRes.status(), `拖拽应触发 PUT global-chain/sort 且成功，实际 http=${sortRes.status()}`).toBe(200)
      expect((await cardOrder(lane)).slice(-2), '拖拽后夹具卡序应即时翻转为 [pkB, pkA]').toEqual([
        `chn-card-${pkB}`,
        `chn-card-${pkA}`,
      ])

      // 刷新后重进共享段视图：顺序保持（sort_order 已持久化）
      await page.reload()
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      const laneAfter = page.getByTestId('chn-lane-global')
      await expect(laneAfter).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${pkB}`)).toBeVisible({ timeout: 20_000 })
      expect((await cardOrder(laneAfter)).slice(-2), '刷新后夹具卡序应保持 [pkB, pkA]').toEqual([
        `chn-card-${pkB}`,
        `chn-card-${pkA}`,
      ])

      // API 对账：GET global-chain 按 sort_order 升序，夹具两位置的序 = 界面序（pkB 在前）
      const chainAfter = await sharedChain(page)
      const mineAfter = chainAfter.filter((i) => pluginPks.includes(String(i.plugin_id)))
      await shot('plugins', 'S24-06a-shared-chain-after-reload', true)
      writeEvidence('plugins', 'S24-06a-shared-chain-drag-sort', diag,
        `route-夹具=${id}; 基线位置数=${baselineBindingIds.length}; PUT sort http=${sortRes.status()}; ` +
        `夹具位置序=[${mineAfter.map((i) => i.plugin_id).join(' -> ')}]（期望 ${pkB} -> ${pkA}）`)
      expect(mineAfter.map((i) => String(i.plugin_id)), 'listGlobalChain 按 sort_order 升序应与界面一致').toEqual([
        pkB,
        pkA,
      ])
      expect(bindingA, '夹具应持有共享段位置 binding_id').toBeTruthy()
    } finally {
      // 还原三步：移出夹具位置 → 基线序回写（拖拽的全量重排会动基线 sort_order）→ 删夹具行
      for (const pk of pluginPks) {
        try {
          await removeSharedPlacement(page, pk)
        } catch {
          /* best-effort */
        }
      }
      if (baselineBindingIds.length > 0) {
        try {
          await apiCall(page, 'PUT', '/v1/plugins/global-chain/sort', { binding_ids: baselineBindingIds })
        } catch {
          /* best-effort */
        }
      }
      for (const pk of pluginPks) {
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${pk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${pk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${pk}`)
          }
        } catch {
          /* 页面/上下文已不可用时放弃清理，靠 global-teardown 兜底 */
        }
      }
    }
  })

  test('S25-06a (S25钉) 链页拖拽落点粗横线：dragover 后 chn-drop-line-{id} 出现且 data-pos 与真实落点一致，dragend 清除且零排序写', async ({ page, shot, diag }) => {
    // S25-F1：拖动插件卡时目标位置显示粗横线（chn-drop-line-{id}，data-pos=before/after，
    // 与 onDrop 的真实落点一致：线在哪松手就落哪）。钉三点（全程 dispatchEvent 合成 DnD，
    // 只 dragover / dragend、不 drop → 不产生真实排序写）：① 下拖 0→2 线挂目标卡下沿
    // data-pos=after + 原卡 data-dragging=true / is-dragging；② dragend（含 Esc 取消同路径）
    // 后线消失、拖拽态清除；③ 上拖 3→1 线挂目标卡上沿 data-pos=before。用共享段基线卡
    // 只读驱动（无夹具、finally 无需清理），并全程监听 PUT */sort 断言零排序请求。
    await page.goto('/v2/plugins/chain')
    await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
    const lane = page.getByTestId('chn-lane-global')
    await expect(lane, '共享段视图应渲染共享段泳道').toBeVisible({ timeout: 20_000 })
    const ids = (await cardOrder(lane)).map((tid) => tid.replace('chn-card-', ''))
    expect(ids.length, '基线共享段应有至少 4 张卡驱动下拖 / 上拖两组断言').toBeGreaterThanOrEqual(4)

    const sortPuts: string[] = []
    page.on('request', (r) => {
      if (r.method() === 'PUT' && r.url().includes('/sort')) sortPuts.push(r.url())
    })

    // ① 下拖：卡 0 悬停卡 2 → 线挂卡 2 下沿 + 原卡拖拽态同步
    await page.getByTestId(`chn-card-${ids[0]}`).dispatchEvent('dragstart')
    await expect(page.getByTestId(`chn-card-${ids[0]}`)).toHaveAttribute('data-dragging', 'true')
    await expect(page.getByTestId(`chn-card-${ids[0]}`)).toHaveClass(/is-dragging/)
    await page.getByTestId(`chn-card-${ids[2]}`).dispatchEvent('dragover')
    const lineDown = page.getByTestId(`chn-drop-line-${ids[2]}`)
    await expect(lineDown, '下拖 0→2 落点线应挂在目标卡').toBeVisible()
    await expect(lineDown).toHaveAttribute('data-pos', 'after')

    // ② dragend（Esc 取消同路径）：线消失、拖拽态清除
    await page.getByTestId(`chn-card-${ids[0]}`).dispatchEvent('dragend')
    await expect(page.getByTestId(`chn-drop-line-${ids[2]}`)).toHaveCount(0)
    await expect(page.getByTestId(`chn-card-${ids[0]}`)).not.toHaveAttribute('data-dragging', 'true')

    // ③ 上拖：卡 3 悬停卡 1 → 线挂卡 1 上沿
    await page.getByTestId(`chn-card-${ids[3]}`).dispatchEvent('dragstart')
    await page.getByTestId(`chn-card-${ids[1]}`).dispatchEvent('dragover')
    const lineUp = page.getByTestId(`chn-drop-line-${ids[1]}`)
    await expect(lineUp, '上拖 3→1 落点线应挂在目标卡').toBeVisible()
    await expect(lineUp).toHaveAttribute('data-pos', 'before')
    await page.getByTestId(`chn-card-${ids[3]}`).dispatchEvent('dragend')
    await expect(page.getByTestId(`chn-drop-line-${ids[1]}`)).toHaveCount(0)

    // 零排序写：合成 DnD 不 drop，全程不应有任何 PUT */sort 请求
    await shot('plugins', 'S25-06a-chain-drop-line', true)
    writeEvidence('plugins', 'S25-06a-chain-drop-line', diag,
      `基线共享段卡数=${ids.length}; 下拖 0→2 data-pos=after（chn-drop-line-${ids[2]}）; ` +
      `上拖 3→1 data-pos=before（chn-drop-line-${ids[1]}）; dragend 后线消失; PUT sort 请求数=${sortPuts.length}`)
    expect(sortPuts, '合成拖拽不应产生任何排序写（drop 未触发）').toHaveLength(0)
  })

  test('S24-06b (S24钉) 共享段位置配置弹窗：非法覆盖被守卫报错，合法覆盖保存后生效配置回显（定义配置浅合并）', async ({ page, shot, diag }) => {
    // S24-U2 (A/B)：chn-placecfg-{rowId} 打开 chn-placecfg-dialog —— 编辑位置的 binding_config
    // （覆盖配置），只读区 chn-placecfg-effective 显示后端合并的生效配置。反面：非 JSON 对象
    // （数组 / 烂 JSON）→ 输入即报 chn-placecfg-error、保存守卫不落库；正面：合法覆盖保存后
    // 弹窗保持并按重拉结果刷新生效配置（定义配置键 + 覆盖键同屏 = 浅合并可见）。
    const id = uniq('e2e_pcfg')
    let rowPk: string | null = null
    try {
      // 定义配置带一个键：生效配置 = 定义配置 ‖ 位置覆盖配置（同名键覆盖、其余保留）
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: id,
        plugin_type: 'GROOVY',
        config: JSON.stringify({ e2e_def_key: 'def' }),
        script_content: 'def x = 1; return true',
      })
      rowPk = String(created.payload?.data?.id ?? created.payload?.id ?? '')
      expect(rowPk, '夹具 Groovy 定义行应创建成功').toBeTruthy()
      const placed = await apiCall(page, 'POST', '/v1/plugins/global-chain', { plugin_id: rowPk })
      expect(placed.ok, '夹具定义应成功放入共享段').toBe(true)

      await page.goto('/v2/plugins/chain')
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      const card = page.getByTestId(`chn-card-${rowPk}`)
      await expect(card).toBeVisible({ timeout: 20_000 })
      await page.getByTestId(`chn-placecfg-${rowPk}`).click()
      const dialog = page.getByTestId('chn-placecfg-dialog')
      await expect(dialog, '位置配置弹窗应打开').toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('chn-placecfg-effective')).toContainText('e2e_def_key')

      // 反面 1：数组不是 JSON 对象 → 输入即报错（S24-U3b 输入即校验）
      await page.getByTestId('chn-placecfg-input').fill('[1,2]')
      await expect(page.getByTestId('chn-placecfg-error'), '数组覆盖应报 placecfg-error').toBeVisible({ timeout: 10_000 })
      // 保存守卫：错误态点保存不落库（弹窗保持、生效配置不变）
      await page.getByTestId('chn-placecfg-save').click()
      await expect(dialog, '非法覆盖保存被守卫，弹窗应保持打开').toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId('chn-placecfg-effective')).toContainText('e2e_def_key')
      const badStill = await sharedChain(page)
      expect(
        String((placementOf(badStill, rowPk!) as any)?.binding_config ?? ''),
        '非法覆盖不应落库（binding_config 仍为 {}）',
      ).toBe('{}')
      // 反面 2：烂 JSON 同样报错
      await page.getByTestId('chn-placecfg-input').fill('{not-json')
      await expect(page.getByTestId('chn-placecfg-error')).toBeVisible({ timeout: 10_000 })

      // 正面：合法覆盖 → 错误条退场、保存后生效配置回显（定义键 + 覆盖键同屏）
      await page.getByTestId('chn-placecfg-input').fill('{"e2e_marker":"s24"}')
      await expect(page.getByTestId('chn-placecfg-error')).toBeHidden({ timeout: 10_000 })
      await page.getByTestId('chn-placecfg-save').click()
      await expect(page.getByTestId('chn-placecfg-effective'), '保存后生效配置应回显覆盖键').toContainText('e2e_marker', { timeout: 15_000 })
      await expect(page.getByTestId('chn-placecfg-effective'), '生效配置应保留定义配置键（浅合并非整串替换）').toContainText('e2e_def_key')
      await shot('plugins', 'S24-06b-placecfg-effective', false)

      // API 对账：位置行 binding_config = 覆盖串、effective_config 含两键
      const mine: any = placementOf(await sharedChain(page), rowPk!)
      writeEvidence('plugins', 'S24-06b-placecfg-dialog', diag,
        `夹具=${id}(pk=${rowPk}); binding_config=${mine?.binding_config}; effective_config=${mine?.effective_config}`)
      expect(String(mine?.binding_config ?? ''), '位置行 binding_config 应持久化覆盖配置').toContain('e2e_marker')
      expect(String(mine?.effective_config ?? ''), '生效配置应同时含定义键与覆盖键').toContain('e2e_def_key')
      expect(String(mine?.effective_config ?? '')).toContain('e2e_marker')
    } finally {
      if (rowPk) {
        try {
          await removeSharedPlacement(page, rowPk)
        } catch {
          /* best-effort */
        }
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          /* 靠 global-teardown 兜底 */
        }
      }
    }
  })

  test('S24-06c (S24钉) 移出共享段：卡消失、定义保留且列表位置列变「未放置」', async ({ page, shot, diag }) => {
    // S24-U2 (A)：chn-remove-{rowId} = confirm(danger) → DELETE global-chain/{bindingId}，
    // 只删位置不动定义。钉三点：① 移出确认后共享段卡消失；② 定义行仍在（列表 keyword 命中）；
    // ③ 位置列 plg-placement-{id} 文案按 S24 四态换轨——放置时「共享段」、移出后「未放置」。
    const id = uniq('e2e_rmsh')
    let rowPk: string | null = null
    try {
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: id,
        plugin_type: 'GROOVY',
        config: '{}',
        script_content: 'def x = 1; return true',
      })
      rowPk = String(created.payload?.data?.id ?? created.payload?.id ?? '')
      expect(rowPk, '夹具 Groovy 定义行应创建成功').toBeTruthy()
      expect((await apiCall(page, 'POST', '/v1/plugins/global-chain', { plugin_id: rowPk })).ok, '夹具应成功放入共享段').toBe(true)

      // 放置态：列表位置列 = 「共享段」（S24-U1 四态文案钉之一）
      const kwHit = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes(`keyword=${id}`))
      await page.getByTestId('plg-f-keyword').fill(id)
      await kwHit
      await expect(page.locator(`[data-testid="plg-row-${rowPk}"]`)).toBeVisible({ timeout: 15_000 })
      await expect(page.getByTestId(`plg-placement-${rowPk}`), '放置后位置列应为「共享段」').toHaveText('共享段')

      // 链路页共享段视图 → 移出（danger 确认）
      await page.goto('/v2/plugins/chain')
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${rowPk}`)).toBeVisible({ timeout: 20_000 })
      await page.getByTestId(`chn-remove-${rowPk}`).click()
      await expect(v2Confirm(page), '移出共享段应弹 danger 确认弹窗').toBeVisible({ timeout: 10_000 })
      await v2Confirm(page).click()
      await expect(page.getByTestId(`chn-card-${rowPk}`), '确认移出后共享段卡应消失').toHaveCount(0, { timeout: 15_000 })
      await shot('plugins', 'S24-06c-after-remove', true)

      // 定义保留：列表 keyword 仍命中、位置列变「未放置」
      const kwHit2 = page.waitForResponse((r) => r.url().includes('/v1/plugins') && r.url().includes(`keyword=${id}`))
      await page.goto('/v2/plugins')
      await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('plg-f-keyword').fill(id)
      await kwHit2
      const row = page.locator(`[data-testid="plg-row-${rowPk}"]`)
      await expect(row, '移出只删位置，定义行应仍在列表').toBeVisible({ timeout: 15_000 })
      await expect(page.getByTestId(`plg-placement-${rowPk}`), '移出后位置列应为「未放置」').toHaveText('未放置')

      // API 对账：派生字段 in_shared_chain=false / route_count=0
      const list = await apiCall(page, 'GET', `/v1/plugins?page=1&page_size=20&keyword=${id}`)
      const records: any[] = list.payload?.data?.records ?? list.payload?.records ?? []
      const mine = records.find((r) => String(r.id) === rowPk)
      writeEvidence('plugins', 'S24-06c-remove-shared', diag,
        `夹具=${id}(pk=${rowPk}); in_shared_chain=${mine?.in_shared_chain}; route_count=${mine?.route_count}`)
      expect(mine?.in_shared_chain, '移出后 in_shared_chain 应为 false').toBe(false)
      expect(mine?.route_count, '移出后 route_count 应为 0').toBe(0)
    } finally {
      if (rowPk) {
        // 位置已在用例内移出；幂等兜底一次再删行（DISABLED 可直删）
        try {
          await removeSharedPlacement(page, rowPk)
        } catch {
          /* best-effort */
        }
        try {
          const del = await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          if (!del.ok) {
            await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
            await apiCall(page, 'DELETE', `/v1/plugins/${rowPk}`)
          }
        } catch {
          /* 靠 global-teardown 兜底 */
        }
      }
    }
  })

  test('S24-06d (S24钉) 路由视图绑定共享段定义 = 覆盖：选择器「绑定即覆盖」态、共享段卡被覆盖标记', async ({ page, shot, diag }) => {
    // S24-U2 (C/D)：路由段泳道选择器对「已在共享段且未绑本路由」的定义显示 chn-pick-override-
    // {plugin_id}（绑定即覆盖）；点击后 bindPlugin 落路由段位置，锁定共享段泳道的同名卡带
    // chn-overridden-{rowId} + data-overridden="true"。夹具用 BUILTIN 定义行（plugin_id 必须
    // 等于内置类型键 param-mapping 才会出现在选择器目录里）；BUILTIN 行 API 不可删，
    // 跑后物理清理由 global-teardown 的 e2e_ 前缀插件行清扫兜底。路由夹具保持 DRAFT（不发布，
    // 对数据面零影响）。路由段绑定不落 binding_config（{} = 全用定义配置），本用例只钉 UI 契约。
    const id = uniq('e2e_ovr')
    const TYPE_KEY = 'param-mapping' // 内置目录键：当前库无同 id 定义行，选它不撞 10617
    let rowPk: string | null = null
    let routeId: string | null = null
    let bindingId: string | null = null
    try {
      const created = await apiCall(page, 'POST', '/v1/plugins', {
        plugin_name: id,
        plugin_id: TYPE_KEY,
        plugin_type: 'BUILTIN',
        config: '{}',
      })
      rowPk = String(created.payload?.data?.id ?? created.payload?.id ?? '')
      expect(rowPk, `夹具 BUILTIN 定义行（plugin_id=${TYPE_KEY}）应创建成功`).toBeTruthy()
      expect((await apiCall(page, 'POST', '/v1/plugins/global-chain', { plugin_id: rowPk })).ok, '夹具定义应成功放入共享段').toBe(true)
      const route = await apiCall(page, 'POST', '/v1/routes', {
        route_name: id,
        route_type: 'BACKEND',
        path: `/e2e/ovr/${id}/**`,
        upstream_url: 'http://127.0.0.1:19001',
        sort_order: 1,
      })
      routeId = String(route.payload?.data?.id ?? route.payload?.id ?? '')
      expect(routeId, '夹具路由应创建成功').toBeTruthy()

      // 路由视图 → 选中夹具路由 → 路由段泳道「从市场添加」选择器
      await page.goto('/v2/plugins/chain')
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-scope-route').click()
      await expect(page.getByTestId('chn-route-picker')).toBeVisible({ timeout: 20_000 })
      await page.getByTestId('chn-route-search').fill(id)
      await expect(page.getByTestId(`chn-route-opt-${routeId}`)).toBeVisible({ timeout: 20_000 })
      await page.getByTestId(`chn-route-opt-${routeId}`).click()
      await expect(page.getByTestId('chn-lane-route'), '路由视图应渲染路由段泳道').toBeVisible({ timeout: 20_000 })
      // 路由视图下共享段泳道锁定（只读）+ 夹具卡在场
      await expect(page.getByTestId('chn-lane-locked-global'), '路由视图共享段泳道应带锁定标').toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-card-${rowPk}`)).toBeVisible({ timeout: 20_000 })

      await page.getByTestId('chn-add-route').click()
      await expect(page.getByTestId('chn-add-picker'), '选择器应打开').toBeVisible({ timeout: 10_000 })
      // 覆盖态：定义在共享段、未绑本路由 → 「绑定即覆盖」标记（原 chn-pick-global- 态已废）
      const overrideFlag = page.getByTestId(`chn-pick-override-${TYPE_KEY}`)
      await expect(overrideFlag, '已在共享段的定义在选择器应显示「绑定即覆盖」态').toBeVisible({ timeout: 10_000 })
      await expect(page.getByTestId(`chn-pick-${TYPE_KEY}`)).toContainText('绑定（覆盖共享段）')
      await shot('plugins', 'S24-06d-pick-override', false)
      await page.getByTestId(`chn-pick-${TYPE_KEY}`).click()
      await expect(page.getByTestId('chn-add-picker'), '绑定成功后选择器应关闭').toBeHidden({ timeout: 15_000 })

      // 路由段卡出现（按 binding_id）+ 共享段锁定卡带被覆盖标记
      const bindingsRes = await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`)
      const data = bindingsRes.payload?.data ?? bindingsRes.payload
      const list: any[] = Array.isArray(data) ? data : Array.isArray(data?.records) ? data.records : []
      bindingId = list.map((b) => String(b.binding_id ?? b.id ?? '')).find(Boolean) ?? null
      expect(bindingId, 'listBindings 应回夹具绑定行').toBeTruthy()
      await expect(page.getByTestId(`chn-lane-route`).getByTestId(`chn-card-${bindingId}`), '路由段泳道应出现夹具绑定卡').toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-overridden-${rowPk}`), '共享段锁定卡应带「被本路由覆盖」标记').toBeVisible({ timeout: 20_000 })
      await expect(page.locator(`[data-testid="chn-card-${rowPk}"]`), '共享段卡应带 data-overridden=true').toHaveAttribute('data-overridden', 'true')
      await shot('plugins', 'S24-06d-overridden-tag', true)
      writeEvidence('plugins', 'S24-06d-bind-overrides-shared', diag,
        `夹具=${id}(pk=${rowPk}, type=${TYPE_KEY}); route=${routeId}; binding=${bindingId}; overridden 标记已渲染`)
    } finally {
      // 清理序：解绑 → 移出共享段位置 → 删路由（DRAFT 直删）→ 删定义行（BUILTIN 拒删即放弃，
      // e2e_ 前缀行由 global-teardown 物理清扫兜底）
      if (routeId && bindingId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}/plugins/${bindingId}`)
        } catch {
          /* best-effort */
        }
      }
      if (rowPk) {
        try {
          await removeSharedPlacement(page, rowPk)
        } catch {
          /* best-effort */
        }
      }
      if (routeId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}`)
        } catch {
          /* best-effort */
        }
      }
      if (rowPk) {
        try {
          await apiCall(page, 'POST', `/v1/plugins/${rowPk}/disable`)
        } catch {
          /* best-effort */
        }
      }
    }
  })

  // S25-F2b（S25钉）链页深链：拓扑侧栏「在插件链页打开」→ /v2/plugins/chain?scope=route&route=<id>
  // —— 进页即路由视图页签激活、该路由选项 data-selected、绑定卡直接装配（等效手点页签 +
  // 路由选项）。夹具：DRAFT 路由（不发布零数据面影响）+ 复用库内已有 BUILTIN 定义行（不建
  // 新行）+ API 直绑一条路由段绑定（binding_config '{}' = 全用定义配置），收尾解绑删路由。
  test('S25-F2b (S25钉) 链页深链 scope=route&route=<id>：路由视图激活、路由选中、绑定卡出现', async ({ page, shot, diag }) => {
    const id = uniq('e2e_deep')
    let routeId: string | null = null
    let rowPk: string | null = null
    let bindingId: string | null = null
    try {
      const pageRes = await apiCall(page, 'GET', '/v1/plugins?page=1&page_size=200')
      const pdata = pageRes.payload?.data ?? pageRes.payload
      const rows: any[] = Array.isArray(pdata) ? pdata : pdata?.records ?? []
      const builtin = rows.find((r) => r.plugin_type === 'BUILTIN')
      rowPk = String(builtin?.id ?? '')
      expect(rowPk, '库里应有可复用的 BUILTIN 定义行').toBeTruthy()

      const route = await apiCall(page, 'POST', '/v1/routes', {
        route_name: id,
        route_type: 'BACKEND',
        path: `/e2e/deep/${id}/**`,
        upstream_url: 'http://127.0.0.1:19001',
        sort_order: 1,
      })
      routeId = String(route.payload?.data?.id ?? route.payload?.id ?? '')
      expect(routeId, '夹具路由应创建成功').toBeTruthy()
      const bound = await apiCall(page, 'POST', `/v1/routes/${routeId}/plugins`, { plugin_id: rowPk, binding_config: '{}' })
      expect(bound.ok, '夹具绑定应成功').toBe(true)
      const listRes = await apiCall(page, 'GET', `/v1/routes/${routeId}/plugins`)
      const ldata = listRes.payload?.data ?? listRes.payload
      const lrows: any[] = Array.isArray(ldata) ? ldata : ldata?.records ?? []
      bindingId = lrows.map((b) => String(b.binding_id ?? '')).find(Boolean) ?? null
      expect(bindingId, 'listBindings 应回夹具绑定行').toBeTruthy()

      await page.goto(`/v2/plugins/chain?scope=route&route=${routeId}`)
      await expect(page.getByTestId('chn-scope-tabs')).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('chn-scope-route')).toHaveAttribute('data-active', 'true', { timeout: 10_000 })
      await expect(page.getByTestId(`chn-route-opt-${routeId}`)).toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId(`chn-route-opt-${routeId}`)).toHaveAttribute('data-selected', 'true')
      await expect(page.getByTestId('chn-lane-route'), '路由视图应渲染路由段泳道').toBeVisible({ timeout: 20_000 })
      await expect(page.getByTestId('chn-lane-route').getByTestId(`chn-card-${bindingId}`), '绑定卡应随深链直接装配').toBeVisible({ timeout: 20_000 })
      await shot('plugins', 'S25-F2b-chain-deeplink', true)
      writeEvidence('plugins', 'S25-F2b-chain-deeplink', diag,
        `夹具=${id}; route=${routeId}; rowPk=${rowPk}; binding=${bindingId}`)
    } finally {
      if (routeId && bindingId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}/plugins/${bindingId}`)
        } catch {
          /* best-effort */
        }
      }
      if (routeId) {
        try {
          await apiCall(page, 'DELETE', `/v1/routes/${routeId}`)
        } catch {
          /* best-effort */
        }
      }
    }
  })

  // ── c 类注释保留（旧 /plugins/global 随 v2 裁决不迁移，契约 §4.5）────────
  // Chain 页（/v2/plugins/chain）泳道全量覆盖旧 global 列表的编排语义，且 06-13/06-14
  // 已改打同页市场区。S23-U1 单链化（契约 §16.6）后泳道为 chn-lane-global（全局，外→内）
  // → chn-lane-route（路由绑定，仅路由视图；全局泳道锁定为 chn-lane-locked-global）
  // → chn-lane-forward，卡片阶段徽章 chn-stage-{id}；阶段语义由 S23-06a（列表阶段列）、
  // S23-06b（路由视图拖拽排序持久化）钉住。
  //
  // test('06-12 全局插件：PRE/POST 两个阶段 Tab 与插件开关', async ({ page, shot, diag }) => {
  //   await page.goto('/plugins/global')
  //   ...（归档：旧 /plugins/global 页与 PRE/POST 双段编排随 S23 单链化一并退役）
  // })
})
