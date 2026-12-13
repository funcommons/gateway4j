/**
 * S28-U4b：挂到父分发的独立模块（口径与 Wizard.vue 的内联实现一致；向导改用本模块归后续票，
 * 本票不动 Wizard）。为什么必须挂载：parent_route_id 只建树嵌套，拓扑连线与实际分发都来自
 * gw_route_condition —— 不加条件 = 拓扑孤立根 + 父分发不分流量。
 *
 * 口径（票面钉死，与 Wizard 一致）：
 * - 挂载条件 = PATH CONTAINS P（key=value=P，P = 新路由路径去掉末尾一段通配，无通配用路径本身）；
 * - priority = 父路由现有条件最大 priority + 1；读不到现有条件就不挂（抛带原因的错误）——
 *   后端对缺 priority 的条件按 0 落库会排到所有已有分支前面抢流量（S28-F4a 结论）；
 * - 幂等：父路由已有指向新路由的条件 = 已挂上（不再 POST）。
 */
import { addCondition, type RouteConditionDto } from '@/api/routes'
import { fetchDecisionTree } from '@/api/v2'

/** 挂载条件值 P：路径去末尾一段通配（/** 或 /*），去完为空回退原路径；多段通配只去末尾一段；
 *  首尾空白不参与匹配（trim 后判断）。 */
export function deriveAttachPrefix(rawPath: string): string {
  const path = rawPath.trim()
  if (path.endsWith('/**')) {
    const stripped = path.slice(0, -3)
    return stripped === '' ? path : stripped
  }
  if (path.endsWith('/*')) {
    const stripped = path.slice(0, -2)
    return stripped === '' ? path : stripped
  }
  return path
}

/** attachRouteToParent 的调用方选项：读现有条件失败的文案由调用方给 i18n（模块不写死文案） */
export interface AttachToParentOpts {
  /** GET decision-tree 失败时抛错的消息（明确原因，不是「挂载失败」泛话） */
  readFailedMessage: string
}

/**
 * 挂到父分发（幂等）。流程 = 读父路由现有条件（fetchDecisionTree 的 children = 该路由条件边、
 * 带 priority）→ 已有指向 newRouteId 的条件直接返回（重试防重复 POST）→ 否则 addCondition
 * (PATH CONTAINS，key=value=prefix，priority = 现有最大 + 1)。
 * 读失败 = 不挂载：抛 Error(opts.readFailedMessage)（调用方按挂载失败处理，可重试）；
 * addCondition 失败原样上抛。
 */
export async function attachRouteToParent(
  parentId: string,
  newRouteId: string,
  prefix: string,
  opts: AttachToParentOpts
): Promise<void> {
  let maxPriority: number
  try {
    const tree = await fetchDecisionTree(parentId)
    const branches = Array.isArray(tree?.children) ? tree.children : []
    if (branches.some((b) => String(b?.target_route_id ?? '') === newRouteId)) return
    maxPriority = branches.reduce((m, b) => Math.max(m, Number(b?.priority ?? 0) || 0), 0)
  } catch {
    throw new Error(opts.readFailedMessage)
  }
  const condition: RouteConditionDto = {
    condition_type: 'PATH',
    operator: 'CONTAINS',
    condition_key: prefix,
    condition_value: prefix,
    target_route_id: newRouteId,
    priority: maxPriority + 1
  }
  await addCondition(parentId, condition)
}
