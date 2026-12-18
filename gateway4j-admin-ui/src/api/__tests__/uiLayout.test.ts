/**
 * S27-P3-T：UI 布局服务端存储 API 客户端契约测试（RED 先行，C 步落 src/api/uiLayout.ts）。
 *
 * 契约（docs/reference/api-contract.md §22 + /tmp/s27/ticket-p3-server-store.md，勿私改）：
 *  - GET    /v1/ui/layouts/{key} → 读布局（缺记录 = 空记录 version "0"，不报错）
 *  - PATCH  /v1/ui/layouts/{key}，body { positions: { <nodeKey>: {x,y} | null } }（合并写）
 *  - DELETE /v1/ui/layouts/{key} → 重置（幂等，回空记录）
 *  - 统一 ApiResponse 信封经 envelope 解包（code!==0 抛 BusinessError）；version 是字符串。
 *  - layout_key 拼路径前做本地校验（^[a-z0-9][a-z0-9_-]{0,39}$，与后端同一正则），
 *    不合法直接抛错、不发任何请求。
 */
import { describe, it, expect, vi, beforeEach } from 'vitest'
import { BusinessError } from '@/api/http'

const mocks = vi.hoisted(() => {
  const get = vi.fn()
  const patch = vi.fn()
  const del = vi.fn()
  return { get, patch, del }
})

// 只替换 http 的三个方法，envelope 保留真实现 —— 信封解包行为属于本票契约
vi.mock('@/api/http', async (importOriginal) => {
  const mod = await importOriginal<typeof import('@/api/http')>()
  return { ...mod, http: { get: mocks.get, patch: mocks.patch, delete: mocks.del } }
})

import { getUiLayout, patchUiLayout, resetUiLayout } from '@/api/uiLayout'
import type { UiLayoutRecord } from '@/api/uiLayout'

/** 服务端记录夹具（§22.1 形状；version 字符串） */
function recordOf(version = '1'): UiLayoutRecord {
  return {
    layout_key: 'route-topology',
    layout: { v: 1, positions: { gw: { x: 1, y: 2 } } },
    version,
    updated_by: 'alice',
    updated_at: '2026-12-10T00:00:00Z'
  }
}

beforeEach(() => {
  mocks.get.mockReset().mockResolvedValue({ code: 0, data: recordOf() })
  mocks.patch.mockReset().mockResolvedValue({ code: 0, data: recordOf('2') })
  mocks.del.mockReset().mockResolvedValue({ code: 0, data: recordOf('0') })
})

describe('getUiLayout — GET /v1/ui/layouts/{key}', () => {
  it('GET 正确路径，信封解包出 data', async () => {
    await expect(getUiLayout('route-topology')).resolves.toEqual(recordOf())
    expect(mocks.get).toHaveBeenCalledWith('/v1/ui/layouts/route-topology')
  })

  it('version 保持字符串（不被数值归一改写）', async () => {
    const rec = await getUiLayout('route-topology')
    expect(rec.version).toBe('1')
    expect(typeof rec.version).toBe('string')
  })

  it('失败信封（code 10100）→ 抛 BusinessError', async () => {
    mocks.get.mockResolvedValue({ code: 10100, message: 'layout_key 非法', data: null })
    await expect(getUiLayout('route-topology')).rejects.toBeInstanceOf(BusinessError)
  })
})

describe('patchUiLayout — PATCH 合并写', () => {
  it('PATCH 正确路径，body = { positions }（null 条目原样透传）', async () => {
    const positions = { gw: { x: 1, y: 2 }, gone: null }
    await expect(patchUiLayout('route-topology', positions)).resolves.toEqual(recordOf('2'))
    expect(mocks.patch).toHaveBeenCalledWith('/v1/ui/layouts/route-topology', { positions })
  })
})

describe('resetUiLayout — DELETE 重置', () => {
  it('DELETE 正确路径，解包出空记录', async () => {
    const empty: UiLayoutRecord = {
      layout_key: 'route-topology',
      layout: { v: 1, positions: {} },
      version: '0',
      updated_by: null,
      updated_at: null
    }
    mocks.del.mockResolvedValue({ code: 0, data: empty })
    await expect(resetUiLayout('route-topology')).resolves.toEqual(empty)
    expect(mocks.del).toHaveBeenCalledWith('/v1/ui/layouts/route-topology')
  })
})

describe('layout_key 本地校验 — 不合法抛错不发请求', () => {
  it('非法 key 一律 rejects 且三个 http 方法都未被调用', async () => {
    const bads = ['', 'Route', '-abc', '_abc', 'a b', 'a/b', 'a.b', 'a'.repeat(41)]
    for (const key of bads) {
      await expect(getUiLayout(key), `key=${key} 应拒`).rejects.toThrow(/layout_key/)
      await expect(patchUiLayout(key, {})).rejects.toThrow(/layout_key/)
      await expect(resetUiLayout(key)).rejects.toThrow(/layout_key/)
    }
    expect(mocks.get).not.toHaveBeenCalled()
    expect(mocks.patch).not.toHaveBeenCalled()
    expect(mocks.del).not.toHaveBeenCalled()
  })

  it('边界：40 字符合法、下划线 / 中划线 / 数字开头合法（大写不合法）', async () => {
    await getUiLayout('a'.repeat(40))
    await getUiLayout('a-b_9')
    await getUiLayout('0topology')
    expect(mocks.get).toHaveBeenCalledTimes(3)
  })
})
