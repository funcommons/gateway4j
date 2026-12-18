/**
 * 轻量零依赖 YAML 序列化器（用于将路由拓扑导出包渲染为可读 YML）。
 */
function formatScalar(val: unknown): string {
  if (val === null || val === undefined) return 'null'
  if (typeof val === 'boolean' || typeof val === 'number') return String(val)
  const s = String(val)
  if (s === '') return '""'
  // 含换行、前导/尾随空白、YAML 保留字或特殊标点时加双引号转义
  const needsQuote =
    /^\s|\s$/.test(s) ||
    /^(true|false|null|yes|no|on|off|~)$/i.test(s) ||
    /^[-+]?(\d+(\.\d+)?|0x[0-9a-f]+)$/i.test(s) ||
    /[:#[\]{},&*?|>!%@`'"\\\n\r\t]/.test(s) ||
    s.startsWith('-')
  return needsQuote ? JSON.stringify(s) : s
}

function dumpNode(val: unknown, indent: number): string {
  const pad = ' '.repeat(indent)
  if (val === null || val === undefined || typeof val !== 'object') {
    return formatScalar(val)
  }
  if (Array.isArray(val)) {
    if (val.length === 0) return '[]'
    return val
      .map((item) => {
        if (item !== null && typeof item === 'object') {
          if (Array.isArray(item)) {
            return item.length === 0
              ? `${pad}- []`
              : `${pad}-\n${dumpNode(item, indent + 2)}`
          }
          const entries = Object.entries(item as Record<string, unknown>).filter(([, v]) => v !== undefined)
          if (entries.length === 0) return `${pad}- {}`
          const [firstK, firstV] = entries[0]
          const firstLine =
            firstV !== null && typeof firstV === 'object' && (!Array.isArray(firstV) ? Object.keys(firstV).length > 0 : firstV.length > 0)
              ? `${pad}- ${formatScalar(firstK)}:\n${dumpNode(firstV, indent + 4)}`
              : `${pad}- ${formatScalar(firstK)}: ${dumpNode(firstV, indent + 4)}`
          const restLines = entries.slice(1).map(([k, v]) => {
            const p2 = ' '.repeat(indent + 2)
            if (v !== null && typeof v === 'object' && (!Array.isArray(v) ? Object.keys(v).length > 0 : v.length > 0)) {
              return `${p2}${formatScalar(k)}:\n${dumpNode(v, indent + 4)}`
            }
            return `${p2}${formatScalar(k)}: ${dumpNode(v, indent + 4)}`
          })
          return [firstLine, ...restLines].join('\n')
        }
        return `${pad}- ${formatScalar(item)}`
      })
      .join('\n')
  }

  const entries = Object.entries(val as Record<string, unknown>).filter(([, v]) => v !== undefined)
  if (entries.length === 0) return '{}'
  return entries
    .map(([k, v]) => {
      if (v !== null && typeof v === 'object' && (!Array.isArray(v) ? Object.keys(v).length > 0 : v.length > 0)) {
        return `${pad}${formatScalar(k)}:\n${dumpNode(v, indent + 2)}`
      }
      return `${pad}${formatScalar(k)}: ${dumpNode(v, indent + 2)}`
    })
    .join('\n')
}

export function toYaml(value: unknown): string {
  return `${dumpNode(value, 0)}\n`
}
