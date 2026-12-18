/**
 * S23-U2：目录 stages → 阶段徽章文案（插件链单链化后的阶段展示统一口径）。
 *
 * stages 取值（GET /v1/plugins/builtin-types，契约 docs/archive/ui-v2/实施契约.md §16.6）：
 *   ["PRE"] → 前置 / ["POST"] → 后置 / ["PRE","POST"] → 前后（双向）。
 * 缺口不造数：目录缺失、空数组、非 PRE/POST 形态（如异常下发 ["AROUND"]）一律返回 null，
 * 调用方不渲染徽章 —— 与 Chain.vue 的 stageBadge 同口径（三词复用 v2.chain.stage* 键）。
 */

/** stages → 徽章文案；null = 不渲染徽章（自定义插件 / 目录缺失 / 形态异常） */
export function stageBadgeText(stages: unknown, t: (key: string) => string): string | null {
  if (!Array.isArray(stages) || stages.length === 0) return null
  const hasPre = stages.includes('PRE')
  const hasPost = stages.includes('POST')
  if (!hasPre && !hasPost) return null
  if (hasPre && hasPost) return t('v2.chain.stageAround')
  return hasPre ? t('v2.chain.stagePre') : t('v2.chain.stagePost')
}
