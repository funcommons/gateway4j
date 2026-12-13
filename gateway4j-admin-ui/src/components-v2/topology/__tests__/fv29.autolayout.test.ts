/**
 * S29-F1 独立测试（另起文件）：分层树布局的评审补钉——
 *  1. 大图（200 节点）单次计算耗时有宽松上限（防退化；不钉具体毫秒级性能）。
 *  2. 自指边（source === target）与重复边：不死循环、坐标有限（既有 B7 组只钉了双节点环与缺父）。
 *  3. 同列两个以上分发（≥3 棵同列子树）各有子节点：子树区间互不交错 + 各自父居中（票面独立测试项）。
 *  4. 环 + 部分可达混合：可达子树按树布局、环成员兜底占行，两轮 place 收敛后无键缺坐标。
 * 算法本体契约（B1–B8）钉在 useTopologyLayout.test.ts 的 S29-U1 组，本文件不重复。
 */
import { describe, it, expect } from 'vitest'
import { ref } from 'vue'
import { createI18n } from 'vue-i18n'
import zhCN from '@/locales/zh-CN'
import enUS from '@/locales/en-US'
import { useTopologyLayout, type LaidNode, type TopologyRouteInfo } from '@/components-v2/topology/useTopologyLayout'
import type { TopologyNode, TopologyEdge } from '@/api/misc'

const i18n = createI18n({ legacy: false, locale: 'zh-CN', fallbackLocale: 'en-US', messages: { 'zh-CN': zhCN, 'en-US': enUS } })
const text = (k: string) => i18n.global.t(k)

const byKey = (ns: LaidNode[], k: string) => {
  const n = ns.find((x) => x.key === k)
  expect(n, `节点 ${k} 存在`).toBeDefined()
  return n!
}
const boxDisjoint = (a: LaidNode, b: LaidNode): boolean =>
  a.x + a.w <= b.x || b.x + b.w <= a.x || a.y + a.h <= b.y || b.y + b.h <= a.y

/** 固定种子的 200 节点随机树（mulberry32；深 ≤7，扇出无硬限，含 20% 新根成林） */
function mulberry32(seed: number) {
  let a = seed >>> 0
  return () => {
    a |= 0; a = (a + 0x6d2b79f5) | 0
    let t = Math.imul(a ^ (a >>> 15), 1 | a)
    t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t
    return ((t ^ (t >>> 14)) >>> 0) / 4294967296
  }
}
function bigTree(count = 200) {
  const rnd = mulberry32(20261213)
  const topoNodes: TopologyNode[] = [{ id: 'n0', name: 'n0', type: 'DISPATCH', status: 'HEALTHY' }]
  const topoEdges: TopologyEdge[] = []
  const depths = new Map<string, number>([['n0', 2]])
  for (let i = 1; i < count; i++) {
    const id = `n${i}`
    if (rnd() < 0.08) {
      depths.set(id, 2)
    } else {
      const pid = `n${Math.floor(rnd() * i)}`
      depths.set(id, Math.min((depths.get(pid) ?? 2) + 1, 7))
      topoEdges.push({ source_id: pid, target_id: id, condition: '' })
    }
    topoNodes.push({ id, name: id, type: rnd() < 0.35 ? 'DISPATCH' : 'BACKEND', status: 'HEALTHY' })
  }
  return { topoNodes, topoEdges }
}

describe('S29-F1 独立钉 — 分层树布局评审补钉', () => {
  it('大图 200 节点：单次计算 nodes+edges 在宽松上限内完成（≤ 200ms，防退化不钉性能），且包围盒两两不相交', () => {
    const { topoNodes, topoEdges } = bigTree(200)
    const routeInfo = ref(new Map(topoNodes.map((n) => [n.id, { path: `/${n.id}/**` } as TopologyRouteInfo])))
    const t0 = performance.now()
    const { nodes, edges } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo, origin: 'gateway', compact: true })
    const elapsed = performance.now() - t0
    expect(nodes.value.length).toBe(200 + 1) // 动态 200 + 固定网关
    // 真实边一条不少（另有每根一条 gw→根合成边，key 前缀 topo-edge-gw-）
    const real = edges.value.filter((e) => !e.key.startsWith('topo-edge-gw-'))
    expect(real.length).toBe(topoEdges.length)
    expect(elapsed, `200 节点计算耗时 ${elapsed.toFixed(1)}ms ≤ 200ms`).toBeLessThanOrEqual(200)
    for (let i = 0; i < nodes.value.length; i++) {
      for (let j = i + 1; j < nodes.value.length; j++) {
        if (!boxDisjoint(nodes.value[i], nodes.value[j])) throw new Error(`包围盒相交：${nodes.value[i].key} × ${nodes.value[j].key}`)
      }
    }
  })

  it('自指边（source===target）与重复边：不死循环、坐标有限且非负', () => {
    const topoNodes: TopologyNode[] = [
      { id: 'a', name: 'a', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'b', name: 'b', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [
      { source_id: 'a', target_id: 'a', condition: '' }, // 自指
      { source_id: 'a', target_id: 'b', condition: '' },
      { source_id: 'a', target_id: 'b', condition: 'PATH CONTAINS /dup' } // 重复边（父表后写胜出仍同父）
    ]
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo: ref(new Map()), origin: 'gateway', compact: true })
    expect(nodes.value.length).toBe(3)
    for (const n of nodes.value) {
      expect(Number.isFinite(n.x) && Number.isFinite(n.y), `${n.key} 有限坐标`).toBe(true)
      expect(n.y).toBeGreaterThanOrEqual(0)
    }
  })

  it('同列三个分发各有子节点：三棵子树行带互不交错 + 各自父对准首尾子中点', () => {
    const topoNodes: TopologyNode[] = []
    const topoEdges: TopologyEdge[] = []
    for (let r = 1; r <= 3; r++) topoNodes.push({ id: `r${r}`, name: `r${r}`, type: 'DISPATCH', status: 'HEALTHY' })
    for (let r = 1; r <= 3; r++) {
      for (let c = 1; c <= 2; c++) {
        topoNodes.push({ id: `r${r}c${c}`, name: `r${r}c${c}`, type: 'BACKEND', status: 'HEALTHY' })
        topoEdges.push({ source_id: `r${r}`, target_id: `r${r}c${c}`, condition: '' })
      }
    }
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo: ref(new Map()), origin: 'gateway', compact: true })
    const centers = (k: string) => {
      const n = byKey(nodes.value, k)
      return n.y + n.h / 2
    }
    for (let r = 1; r <= 3; r++) {
      const c1 = centers(`backend-r${r}c1`)
      const c2 = centers(`backend-r${r}c2`)
      expect(centers(`dispatch-r${r}`), `r${r} 对准两子中点`).toBe((c1 + c2) / 2)
    }
    // 子树行带不交错：r1 子树整体 ≤ r2 子树整体 ≤ r3 子树整体（按 max 中心递增，间距 ≥ 行距）
    const maxCenter = (r: number) => Math.max(centers(`backend-r${r}c1`), centers(`backend-r${r}c2`))
    const minCenter = (r: number) => Math.min(centers(`backend-r${r}c1`), centers(`backend-r${r}c2`))
    for (let r = 1; r < 3; r++) expect(minCenter(r + 1) - maxCenter(r), `子树 r${r + 1} 在 r${r} 之后且间距 ≥ 行带`).toBeGreaterThanOrEqual(92)
  })

  it('环 + 可达混合：可达子树按树布局、环成员兜底占行且坐标有限（两轮 place 收敛无键缺坐标）', () => {
    const topoNodes: TopologyNode[] = [
      { id: 'root', name: 'root', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'kid', name: 'kid', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'x', name: 'x', type: 'DISPATCH', status: 'HEALTHY' },
      { id: 'y', name: 'y', type: 'BACKEND', status: 'HEALTHY' },
      { id: 'z', name: 'z', type: 'BACKEND', status: 'HEALTHY' }
    ]
    const topoEdges: TopologyEdge[] = [
      { source_id: 'root', target_id: 'kid', condition: '' },
      { source_id: 'x', target_id: 'y', condition: '' },
      { source_id: 'y', target_id: 'z', condition: '' },
      { source_id: 'z', target_id: 'x', condition: '' } // x→y→z→x 三节点环（无根可达）
    ]
    const { nodes } = useTopologyLayout({ topoNodes: ref(topoNodes), topoEdges: ref(topoEdges), text, routeInfo: ref(new Map()), origin: 'gateway', compact: true })
    const dyn = nodes.value.filter((n) => n.routeId != null)
    expect(dyn.length).toBe(5)
    for (const n of nodes.value) {
      expect(Number.isFinite(n.y), `${n.key} 有限`).toBe(true)
      expect(n.y).toBeGreaterThanOrEqual(0)
    }
    // 可达子树：kid 是 root 唯一子 → root 对准 kid 中心（父居中在环外仍成立）
    expect(byKey(nodes.value, 'dispatch-root').y + byKey(nodes.value, 'dispatch-root').h / 2).toBe(byKey(nodes.value, 'backend-kid').y + byKey(nodes.value, 'backend-kid').h / 2)
  })
})
