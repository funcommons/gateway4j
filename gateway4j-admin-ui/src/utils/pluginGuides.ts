/**
 * 内置插件 Markdown 配置指南加载器与安全渲染器（零三方依赖，兼容 VitePress 标准 .md）。
 * 所有指南存放在 src/docs/plugins/<pluginId>.md，缺失时自动回落 _default.md。
 */

const rawModules = import.meta.glob('@/docs/plugins/*.md', {
  query: '?raw',
  import: 'default',
  eager: true
}) as Record<string, string>

const guideMap = new Map<string, string>()
for (const [path, content] of Object.entries(rawModules)) {
  const match = path.match(/\/([^/]+)\.md$/)
  if (match && typeof content === 'string') {
    guideMap.set(match[1], content)
  }
}

export interface PluginGuideSummary {
  id: string
  title: string
}

/** 获取指定插件类型的原始 Markdown 内容，未单独编写时回落通用指南。 */
export function getPluginGuideMarkdown(pluginTypeId?: string | null): {
  matchedId: string
  markdown: string
} {
  const key = (pluginTypeId ?? '').trim()
  if (key && guideMap.has(key)) {
    return { matchedId: key, markdown: guideMap.get(key)! }
  }
  return { matchedId: '_default', markdown: guideMap.get('_default') ?? '' }
}

/** 列出所有已收录的专题指南（用于抽屉快捷切换）。 */
export function listPluginGuides(): PluginGuideSummary[] {
  const list: PluginGuideSummary[] = []
  for (const [id, md] of guideMap.entries()) {
    if (id === '_default') continue
    const h1 = md.match(/^#\s+(.+)$/m)?.[1]?.trim() ?? id
    list.push({ id, title: h1.replace(/配置指南$/, '').trim() })
  }
  return list.sort((a, b) => a.id.localeCompare(b.id))
}

function escapeHtml(s: string): string {
  return s
    .replace(/&/g, '&amp;')
    .replace(/</g, '&lt;')
    .replace(/>/g, '&gt;')
    .replace(/"/g, '&quot;')
}

function renderInline(raw: string): string {
  const codeSpans: string[] = []
  let s = escapeHtml(raw)
  s = s.replace(/`([^`]+)`/g, (_m, code: string) => {
    const idx = codeSpans.push(`<code>${code}</code>`) - 1
    return `\u0000CODE${idx}\u0000`
  })
  s = s.replace(/\*\*([^*]+)\*\*/g, '<strong>$1</strong>')
  s = s.replace(/\u0000CODE(\d+)\u0000/g, (_m, idx: string) => codeSpans[Number(idx)] ?? '')
  return s
}

/** 轻量安全 Markdown → HTML（仅渲染仓库静态 .md，全部文本先转义，绝不透传原始 HTML）。 */
export function renderGuideMarkdown(markdown: string): string {
  const lines = markdown.replace(/\r\n/g, '\n').split('\n')
  const out: string[] = []
  let i = 0

  while (i < lines.length) {
    const line = lines[i]
    const trimmed = line.trim()

    if (!trimmed) {
      i++
      continue
    }

    // 围栏代码块
    if (trimmed.startsWith('```')) {
      const lang = escapeHtml(trimmed.slice(3).trim())
      const codeLines: string[] = []
      i++
      while (i < lines.length && !lines[i].trim().startsWith('```')) {
        codeLines.push(lines[i])
        i++
      }
      if (i < lines.length) i++
      out.push(
        `<pre class="pg-code" data-lang="${lang}"><code>${escapeHtml(codeLines.join('\n'))}</code></pre>`
      )
      continue
    }

    // 标题
    const heading = trimmed.match(/^(#{1,3})\s+(.+)$/)
    if (heading) {
      const lvl = heading[1].length
      out.push(`<h${lvl}>${renderInline(heading[2])}</h${lvl}>`)
      i++
      continue
    }

    // 引用
    if (trimmed.startsWith('>')) {
      const quoteLines: string[] = []
      while (i < lines.length && lines[i].trim().startsWith('>')) {
        quoteLines.push(lines[i].trim().replace(/^>\s?/, ''))
        i++
      }
      out.push(`<blockquote>${quoteLines.map(renderInline).join('<br />')}</blockquote>`)
      continue
    }

    // 表格
    if (trimmed.includes('|') && i + 1 < lines.length && /^\|?[\s:-]+\|[\s|:-]+$/.test(lines[i + 1].trim())) {
      const splitRow = (r: string) =>
        r
          .trim()
          .replace(/^\|/, '')
          .replace(/\|$/, '')
          .split('|')
          .map((c) => c.trim())
      const headers = splitRow(trimmed)
      i += 2
      const rows: string[][] = []
      while (i < lines.length && lines[i].trim().includes('|')) {
        rows.push(splitRow(lines[i]))
        i++
      }
      const thead = `<thead><tr>${headers.map((h) => `<th>${renderInline(h)}</th>`).join('')}</tr></thead>`
      const tbody = `<tbody>${rows
        .map((r) => `<tr>${r.map((c) => `<td>${renderInline(c)}</td>`).join('')}</tr>`)
        .join('')}</tbody>`
      out.push(`<div class="pg-table-wrap"><table>${thead}${tbody}</table></div>`)
      continue
    }

    // 无序列表
    if (/^[-*]\s+/.test(trimmed)) {
      const items: string[] = []
      while (i < lines.length && /^[-*]\s+/.test(lines[i].trim())) {
        items.push(`<li>${renderInline(lines[i].trim().replace(/^[-*]\s+/, ''))}</li>`)
        i++
      }
      out.push(`<ul>${items.join('')}</ul>`)
      continue
    }

    // 有序列表
    if (/^\d+\.\s+/.test(trimmed)) {
      const items: string[] = []
      while (i < lines.length && /^\d+\.\s+/.test(lines[i].trim())) {
        items.push(`<li>${renderInline(lines[i].trim().replace(/^\d+\.\s+/, ''))}</li>`)
        i++
      }
      out.push(`<ol>${items.join('')}</ol>`)
      continue
    }

    // 普通段落
    const para: string[] = []
    while (
      i < lines.length &&
      lines[i].trim() &&
      !lines[i].trim().startsWith('#') &&
      !lines[i].trim().startsWith('```') &&
      !lines[i].trim().startsWith('>') &&
      !/^[-*]\s+/.test(lines[i].trim()) &&
      !/^\d+\.\s+/.test(lines[i].trim())
    ) {
      para.push(lines[i].trim())
      i++
    }
    out.push(`<p>${para.map(renderInline).join(' ')}</p>`)
  }

  return out.join('\n')
}
