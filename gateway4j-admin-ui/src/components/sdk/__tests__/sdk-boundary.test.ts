import { describe, it, expect } from 'vitest'

const rawFiles = import.meta.glob('../**/*.{vue,ts,js,scss,css}', {
  query: '?raw',
  import: 'default',
  eager: true,
}) as Record<string, string>

const FORBIDDEN_PATTERN = /(?:@use|@forward|from)\s+['"]@\/(?!components\/sdk)/g

describe('SDK self-containment boundary', () => {
  it('has zero imports referencing host @/* modules outside src/components/sdk', () => {
    const violations: string[] = []
    for (const [path, content] of Object.entries(rawFiles)) {
      if (path.includes('__tests__/') || path.endsWith('.test.ts')) continue
      const matches = content.match(FORBIDDEN_PATTERN)
      if (matches) {
        violations.push(`${path}: ${matches.join(', ')}`)
      }
    }
    expect(violations).toEqual([])
  })
})
