import { test, expect, loginV2, v2Confirm, writeEvidence, uniq, apiCall } from './helpers'

/**
 * BL-06 插件管理（v2 迁移版，P4e 步 2）
 * 覆盖：列表加载、类型/状态筛选、搜索、列表/分组视图切换、
 *       新建入口、后端创建能力、编辑器校验、Groovy 脚本校验、启用/禁用、删除、
 *       内置插件目录（v2 市场区）与配置弹窗。
 *
 * v2 页面事实（2026-11-09 核源码实播）：
 *   - /v2/plugins（plg-*）：语义表格 .plg-table，行 testid plg-row-{id}，
 *     行内动作直排 FcButton（plg-act-edit/enable/disable/delete-{id}，不再是「更多」下拉），
 *     筛选 keyword=FcInput(300ms 防抖自动触发)、type/status/scope=FcSegmented(radio)。
 *   - 新建/编辑：/v2/plugins/editor/new 与 /v2/plugins/editor/{行主键 id}（ped-*），
 *     手写校验 Wizard 模式 → ped-err-{prop}；Groovy 脚本区随类型 GROOVY 显示（默认类型即 GROOVY）。
 *   - 内置插件目录：/v2/plugins/chain 市场区（chn-market / chn-mkt-{plugin_id}）。
 *     S14-1（2026-11-30）起市场是目录：安装钮拆除（无 chn-mkt-install-*），已安装内置
 *     显示「已安装」tag（chn-mkt-installed-{id}），「配置」保留（chn-mkt-config-{id}）；
 *     全局安装入口移至插件链全局泳道选择器（chn-add-pre-global → chn-add-picker）。
 *
 * 旧缺陷在 v2 的去向：
 *   D2 列表「新建插件」入口不渲染 —— v2 已修复（plg-create）
 *   D6 后端忽略 keyword 过滤参数 —— keyword 已修复（06-03 严格断言 0 行）；
 *     类型/阶段过滤同根缺陷（UI 发 snake_case plugin_type/plugin_phase，Controller 曾绑
 *     camelCase 形参 → 静默忽略、三类型查询同页）已由 ca4bb0f（2026-11-09）修复，
 *     curl 实测 plugin_type=GROOVY → total 只回 Groovy 行 → 06-04 恢复从严断言
 *     （自建夹具，不再依赖 06-07 残留行；status/scope 为单词参数不受影响，06-05 仍严格断言）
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

  test('06-01 插件列表加载：语义表格渲染且含名称/类型/阶段/作用域/状态列', async ({ page, shot, diag }) => {
    await expect(page.getByTestId('plg-table-view')).toBeVisible({ timeout: 20_000 })
    const heads = await page.locator('.plg-table thead th').allInnerTexts()
    const rows = page.locator('[data-testid^="plg-row-"]')
    const n = await rows.count()
    const firstCells = n > 0
      ? await rows.first().locator('[data-testid^="plg-name-"], [data-testid^="plg-type-"], [data-testid^="plg-phase-"], [data-testid^="plg-scope-"], [data-testid^="plg-status-"]').count()
      : 0
    await shot('plugins', '06-01-plugin-list')
    expect(n, '插件列表应至少渲染 1 行').toBeGreaterThan(0)
    expect(firstCells, '首行应含名称/类型/阶段/作用域/状态单元格').toBeGreaterThanOrEqual(5)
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
        plugin_phase: 'PRE',
        scope: 'ROUTE',
        sort_order: 1,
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
        plugin_type: 'GROOVY',
        plugin_phase: 'PRE',
        scope: 'ROUTE',
        sort_order: 1,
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
        plugin_name: id, plugin_id: id, plugin_type: 'GROOVY', plugin_phase: 'PRE',
        scope: 'ROUTE', sort_order: 1, config: '{}', script_content: 'def x = 1; return true',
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

  // ── c 类注释保留（旧 /plugins/global 随 v2 裁决不迁移，契约 §4.5）────────
  // Chain 页（/v2/plugins/chain）全局泳道 chn-lane-pre/post + chn-switch-{id} 全量覆盖
  // 旧 global 列表的 PRE/POST 编排语义，且 06-13/06-14 已改打同页市场区。
  //
  // test('06-12 全局插件：PRE/POST 两个阶段 Tab 与插件开关', async ({ page, shot, diag }) => {
  //   await page.goto('/plugins/global')
  //   const tabs = await page.locator('.fc-tab').count()
  //   const post = page.locator('.fc-tab', { hasText: '后置' }).first()
  //   ...
  // })
})
