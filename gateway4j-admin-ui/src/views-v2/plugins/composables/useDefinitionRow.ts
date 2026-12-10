/**
 * S25-F2a：定义行存取共用 composable（自 Chain.vue 抽出；链页与 S25-F2b 拓扑侧栏共用）。
 * defByPluginId / ensureDefinitionRow 语义随迁一字不改（见函数注释；入参 = 定义行列表的
 * Ref<PluginItem[]> 与重拉函数）。
 */
import { useI18n } from 'vue-i18n'
import type { Ref } from 'vue'
import { createPlugin, type BuiltinTypeMeta, type PluginItem } from '@/api/plugins'

export function useDefinitionRow(rows: Ref<PluginItem[]>, reloadRows: () => Promise<void>) {
  const { t } = useI18n()

  /** 按目录类型键（gw_plugin.plugin_id）找定义行 */
  function defByPluginId(typeId: string) {
    return rows.value.find((r) => r.plugin_id === typeId)
  }

  /**
   * 确保定义行存在并返回其行主键：已有定义直接用；无定义先 createPlugin（S24-U2：请求体不带
   * scope/sort_order——scope 退场，位置由 placeGlobal/bindPlugin 决定）。createPlugin 返回经
   * axios 信封归一，行 id 取 res.data.id（兜底 res.id；再兜底重拉后按 plugin_id 找定义行）。
   */
  async function ensureDefinitionRow(item: BuiltinTypeMeta): Promise<string> {
    const existing = defByPluginId(item.plugin_id)
    if (existing) return existing.id
    const res: any = await createPlugin({
      plugin_id: item.plugin_id,
      plugin_name: item.plugin_name,
      plugin_type: 'BUILTIN',
      status: 'ENABLED',
      config: '{}'
    })
    const newId = res?.data?.id ?? res?.id
    if (newId) return String(newId)
    // 返回形状未知：重拉全量定义行按 plugin_id 兜底定位
    await reloadRows()
    const row = defByPluginId(item.plugin_id)
    if (!row) throw new Error(t('v2.chain.actionFailed'))
    return row.id
  }

  return { defByPluginId, ensureDefinitionRow }
}
