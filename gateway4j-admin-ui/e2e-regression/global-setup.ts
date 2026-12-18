/**
 * S15-1 E2E 套件自清理 —— globalSetup（契约 docs/archive/ui-v2/实施契约.md §13 S15-1）。
 *
 * 职责：跑批开始前把 gw_import_snapshot 现存快照 id 集合记录到
 * REPORT_ROOT/snapshots-before.json，供 global-teardown 做「只删本轮新增」的差集清理。
 *
 * SQL 原句（docker exec -i pg-17 psql -U admin -d gateway4j -t -A -c，执行前必须
 * `docker ps --format '{{.Names}}'` 里恰有 pg-17，不在则记 null 并 WARN）：
 *   select id from gw_import_snapshot order by id
 *
 * REPORT_ROOT 同目录保证（S15-1 票面要求 setup 与各用例算出同一目录）：
 *   - playwright 主进程加载 config 时已把 helpers 的 REPORT_ROOT（首个未占用的
 *     test-report/<日期>-NN）算好；globalSetup hook 由 loadGlobalHook 在同一主进程
 *     内加载执行，import 到的是模块缓存里的同一个常量。
 *   - 但本 hook 会把该目录真实创建（写 snapshots-before.json），之后各 worker 进程
 *     里 helpers 的「首个未占用序号」推导会跳到下一个空目录 —— 这里把已锁定的
 *     目录写回 process.env.GW_REPORT_DIR：runner 源码（playwright 1.61.1
 *     lib/runner/index.js）证实 globalSetup 先于 worker fork 执行，worker 的
 *     env = { ...process.env, ...extraEnv } 天然继承该值，globalTeardown 也在同一
 *     主进程执行；resolveReportRoot() 的 GW_REPORT_DIR 分支由此保证
 *     setup / 用例 / teardown 落到同一目录。
 *
 * 本 hook 任何失败只 console.warn，绝不让跑批变红；teardown 侧拿不到有效基线
 * （文件缺失或 snapshot_ids=null）会自动跳过快照差集清理。
 */
import * as child_process from 'child_process'
import * as fs from 'fs'
import * as path from 'path'
import { REPORT_ROOT } from './helpers'

// PG 容器名：缺省 = 本机开发容器 pg-17；CI（ci.yml e2e job）经 GW_PG_CONTAINER 覆盖。
// 拿不到容器时按设计降级（WARN + teardown 跳过快照清理），绝不让跑批变红。
const PG_CONTAINER = process.env.GW_PG_CONTAINER || 'pg-17'
const PSQL_ARGS = ['exec', '-i', PG_CONTAINER, 'psql', '-U', 'admin', '-d', 'gateway4j', '-t', '-A', '-c']

function pgContainerUp(): boolean {
  try {
    const out = child_process.execFileSync('docker', ['ps', '--format', '{{.Names}}'], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
    return out.split('\n').some((n) => n.trim() === PG_CONTAINER)
  } catch (e) {
    console.warn(`[gateway4j-e2e][global-setup] docker ps 探测失败（${PG_CONTAINER} 守卫按不可达处理）: ${e}`)
    return false
  }
}

/** select 现存快照 id；容器不可达 / SQL 失败返回 null（= 基线未知，teardown 跳过快照清理） */
function selectSnapshotIds(): number[] | null {
  if (!pgContainerUp()) {
    console.warn(`[gateway4j-e2e][global-setup] 容器 ${PG_CONTAINER} 不在运行，无法记录快照基线，teardown 将跳过快照清理`)
    return null
  }
  try {
    const out = child_process.execFileSync('docker', [...PSQL_ARGS, 'select id from gw_import_snapshot order by id'], {
      encoding: 'utf8',
      stdio: ['ignore', 'pipe', 'ignore'],
    })
    return out
      .split('\n')
      .map((s) => s.trim())
      .filter((s) => /^\d+$/.test(s))
      .map((s) => Number(s))
  } catch (e) {
    console.warn(`[gateway4j-e2e][global-setup] 读取 gw_import_snapshot 失败，teardown 将跳过快照清理: ${e}`)
    return null
  }
}

export default async function globalSetup(): Promise<void> {
  // 目录锁定：见文件头注释。必须在对 REPORT_ROOT 做任何写操作（创建目录）之前设置。
  process.env.GW_REPORT_DIR = REPORT_ROOT
  try {
    const ids = selectSnapshotIds()
    fs.mkdirSync(REPORT_ROOT, { recursive: true })
    const file = path.join(REPORT_ROOT, 'snapshots-before.json')
    fs.writeFileSync(
      file,
      JSON.stringify(
        { recorded_at: new Date().toISOString(), report_root: REPORT_ROOT, snapshot_ids: ids },
        null,
        2
      ) + '\n',
      'utf8'
    )
    console.log(
      `[gateway4j-e2e][global-setup] REPORT_ROOT=${REPORT_ROOT}；跑前快照基线 ${
        ids === null ? '未知（pg-17 不可达）' : `${ids.length} 条`
      } → snapshots-before.json`
    )
  } catch (e) {
    console.warn(`[gateway4j-e2e][global-setup] 快照基线记录失败（teardown 将跳过快照清理）: ${e}`)
  }
}
