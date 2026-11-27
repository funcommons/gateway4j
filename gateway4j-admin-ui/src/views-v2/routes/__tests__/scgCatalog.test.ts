/**
 * S13-U4-T：SCG 类型目录测试（先红，RED 留原文）。
 *
 * 票面 A 条：`scgCatalog.ts` 覆盖 scg-capabilities 下发的 supported 名字共 41 条
 * （谓词 11 + 过滤器 30）——capabilities 过滤器名单里的 `Path` 是 S13-B3 的名单 bug
 * （把谓词的 SUPPORTED_NOTES 补进了两个名单；引擎没有 Path 过滤器工厂，路径改写是
 * SetPath，check() 对过滤位 Path=/x 判 UNKNOWN），目录不收录，test 钉住防回填。
 * 每条 { name, label(中文短语), phase, args[], example, doc }。
 * - phase 与 U2 的 RESPONSE_DIRECTION_FILTERS 口径一致（SetStatus/RedirectTo 为 terminal）
 * - 每条 example 必须能被本目录自身的解析器拆回同参（build(parse(example)) === example，
 *   这是「参数控件 → 定义串重写」往返不漂移的数据面前提）
 * - shortcut 参数序依据本机 jar 源码逐一核对
 *   （~/.m2/.../spring-cloud-gateway-server-4.3.1-sources.jar，各 Factory 的 Config
 *   字段声明顺序 + shortcutFieldOrder() 覆写；GATHER_LIST 形工厂的 multi 位见 scgCatalog 头注）
 *
 * 参数序核对结论（本测试固化的关键形态）：
 *   - Header 谓词 = [header, regexp]（字段名是 header 不是 name）
 *   - Query 谓词 shortcutFieldOrder 有第三位 predicate（函数类型）——定义串表达不了，
 *     引擎必判 INVALID（目录如实收录，doc 说明）
 *   - Path 谓词 = GATHER_LIST_TAIL_FLAG [patterns, matchTrailingSlash]，目录只给
 *     单个 path 输入（本仓拒收 /a,/b 多 pattern；尾参 trailing-slash 开关走原始串）
 *   - Host/Method/RemoteAddr/XForwardedRemoteAddr/AddRequestHeadersIfNotPresent =
 *     GATHER_LIST（全部实参聚到一位 → multi）
 *   - RequestSize 无 shortcutFieldOrder 覆写（javap 已核）→ shortcut 实参不生效 → 目录无参
 *   - Retry shortcut 9 位，目录只收前 5 位（超出走原始串）
 *   - RewriteLocationResponseHeader 第 1 位枚举值是 NEVER_STRIP/AS_IN_REQUEST/ALWAYS_STRIP
 */
import { describe, it, expect } from 'vitest'
import {
  SCG_PREDICATE_CATALOG,
  SCG_FILTER_CATALOG,
  catalogEntry,
  parseTypedDefinition,
  buildDefinition,
  type ScgCatalogEntry
} from '../scgCatalog'
import { RESPONSE_DIRECTION_FILTERS } from '../scgModel'

/** GET /v1/routes/scg-capabilities 实测（2026-11-27，supported=true 名单，逐字；
 * 过滤器名单已扣除 S13-B3 的 Path 名单 bug——该名单条目后端 S13-B5 会修掉） */
const SUPPORTED_PREDICATES = [
  'After',
  'Before',
  'Between',
  'Cookie',
  'Header',
  'Host',
  'Method',
  'Path',
  'Query',
  'RemoteAddr',
  'XForwardedRemoteAddr'
]
const SUPPORTED_FILTERS = [
  'AddRequestHeader',
  'AddRequestHeadersIfNotPresent',
  'AddRequestParameter',
  'AddResponseHeader',
  'CacheRequestBody',
  'DedupeResponseHeader',
  'FallbackHeaders',
  'MapRequestHeader',
  'PrefixPath',
  'PreserveHostHeader',
  'RedirectTo',
  'RemoveRequestHeader',
  'RemoveRequestParameter',
  'RemoveResponseHeader',
  'RequestHeaderSize',
  'RequestSize',
  'Retry',
  'RewriteLocationResponseHeader',
  'RewritePath',
  'RewriteRequestParameter',
  'RewriteResponseHeader',
  'SaveSession',
  'SecureHeaders',
  'SetPath',
  'SetRequestHeader',
  'SetRequestHostHeader',
  'SetRequestUri',
  'SetResponseHeader',
  'SetStatus',
  'StripPrefix'
]

const ARG_TYPES = ['text', 'number', 'boolean', 'enum', 'path', 'regex', 'header', 'method'] as const
const PHASES = ['request', 'response', 'terminal'] as const

const sorted = (list: readonly string[]) => [...list].sort()

describe('S13-U4 — 目录覆盖：41 个 supported 名字，不多不少', () => {
  it('谓词目录 = 11 个 supported 谓词名（无多余）', () => {
    expect(sorted(SCG_PREDICATE_CATALOG.map((e) => e.name))).toEqual(sorted(SUPPORTED_PREDICATES))
    expect(SCG_PREDICATE_CATALOG.length).toBe(11)
  })

  it('过滤器目录 = 30 个 supported 过滤器名（无多余）', () => {
    expect(sorted(SCG_FILTER_CATALOG.map((e) => e.name))).toEqual(sorted(SUPPORTED_FILTERS))
    expect(SCG_FILTER_CATALOG.length).toBe(30)
  })

  it('名字不重复；catalogEntry(pred|filter, name) 可反查', () => {
    for (const list of [SCG_PREDICATE_CATALOG, SCG_FILTER_CATALOG]) {
      expect(new Set(list.map((e) => e.name)).size).toBe(list.length)
    }
    expect(catalogEntry('pred', 'Path')?.name).toBe('Path')
    expect(catalogEntry('filter', 'Path'), '过滤器 Path 是 S13-B3 名单 bug（引擎无此工厂）→ 目录不收录')
      .toBeUndefined()
    expect(catalogEntry('pred', 'StripPrefix')).toBeUndefined()
    expect(catalogEntry('filter', 'StripPrefix')?.name).toBe('StripPrefix')
    expect(catalogEntry('pred', 'CircuitBreaker')).toBeUndefined()
  })
})

describe('S13-U4 — 目录条目形状：label/args/example/doc 齐备', () => {
  const checkEntry = (e: ScgCatalogEntry) => {
    expect(e.label.trim(), `${e.name}.label 非空`).not.toBe('')
    expect(e.doc.trim(), `${e.name}.doc 非空`).not.toBe('')
    expect(e.example.trim(), `${e.name}.example 非空`).not.toBe('')
    expect(PHASES, `${e.name}.phase 枚举内`).toContain(e.phase)
    expect(Array.isArray(e.args), `${e.name}.args 是数组`).toBe(true)
    for (const arg of e.args) {
      expect(arg.key.trim(), `${e.name}.arg.key 非空`).not.toBe('')
      expect(arg.label.trim(), `${e.name}.arg(${arg.key}).label 非空`).not.toBe('')
      expect(arg.placeholder.trim(), `${e.name}.arg(${arg.key}).placeholder 非空`).not.toBe('')
      if (arg.type !== undefined) {
        expect(ARG_TYPES, `${e.name}.arg(${arg.key}).type 枚举内`).toContain(arg.type)
      }
      if (arg.type === 'enum' || arg.type === 'method') {
        expect(Array.isArray(arg.enum), `${e.name}.arg(${arg.key}) enum/method 须给选项`).toBe(true)
        expect(arg.enum?.length ?? 0, `${e.name}.arg(${arg.key}) enum 非空`).toBeGreaterThan(0)
      } else {
        // 非 enum/method 位不挂选项（避免歧义）
        expect(arg.enum, `${e.name}.arg(${arg.key}) 非 enum/method 不挂选项`).toBeUndefined()
      }
    }
  }

  it('谓词目录每条形状齐备', () => {
    SCG_PREDICATE_CATALOG.forEach(checkEntry)
  })

  it('过滤器目录每条形状齐备', () => {
    SCG_FILTER_CATALOG.forEach(checkEntry)
  })

  it('example 的名字 = 条目名；可被本目录解析器拆回同参且 build(parse(example)) === example', () => {
    const lists: Array<[readonly ScgCatalogEntry[], 'pred' | 'filter']> = [
      [SCG_PREDICATE_CATALOG, 'pred'],
      [SCG_FILTER_CATALOG, 'filter']
    ]
    for (const [list] of lists) {
      for (const e of list) {
        const parsed = parseTypedDefinition(e, e.example)
        expect(parsed.typed, `${e.name}.example 应可按类型解析`).toBe(true)
        // 每个必填位都被 example 填了（example 是该类型的「完整示范」）
        e.args.forEach((arg, i) => {
          if (arg.required) {
            expect(parsed.values[i].trim(), `${e.name}.example 应示范必填位 ${arg.key}`).not.toBe('')
          }
        })
        expect(
          buildDefinition(e, parsed.values),
          `${e.name}.example 往返（build∘parse）应等于自身`
        ).toBe(e.example)
      }
    }
  })

  it('无参工厂 args=[] 且 example = 名字本身（PreserveHostHeader/SaveSession/CacheRequestBody/SecureHeaders）', () => {
    for (const name of ['PreserveHostHeader', 'SaveSession', 'CacheRequestBody', 'SecureHeaders']) {
      const e = catalogEntry('filter', name)
      expect(e, `${name} 在过滤器目录`).toBeTruthy()
      expect(e?.args, `${name} 无参`).toEqual([])
      expect(e?.example, `${name} 定义串就是名字`).toBe(name)
    }
  })
})

describe('S13-U4 — phase 口径与 RESPONSE_DIRECTION_FILTERS 一致', () => {
  it('谓词全部 request', () => {
    for (const e of SCG_PREDICATE_CATALOG) expect(e.phase).toBe('request')
  })

  it('过滤器：RESPONSE_DIRECTION_FILTERS 内 → response；SetStatus/RedirectTo → terminal；其余 request', () => {
    for (const e of SCG_FILTER_CATALOG) {
      if (e.name === 'SetStatus' || e.name === 'RedirectTo') {
        expect(e.phase, `${e.name} 为 terminal`).toBe('terminal')
      } else if (RESPONSE_DIRECTION_FILTERS.has(e.name)) {
        expect(e.phase, `${e.name} 为 response`).toBe('response')
      } else {
        expect(e.phase, `${e.name} 为 request`).toBe('request')
      }
    }
  })

  it('目录 phase=response 的过滤器集合恰为 RESPONSE_DIRECTION_FILTERS 与目录的交集', () => {
    const responseInCatalog = SCG_FILTER_CATALOG.filter((e) => e.phase === 'response').map((e) => e.name)
    const expected = SUPPORTED_FILTERS.filter((n) => RESPONSE_DIRECTION_FILTERS.has(n))
    expect(sorted(responseInCatalog)).toEqual(sorted(expected))
  })
})

describe('S13-U4 — 关键工厂的参数形态（jar 源码核对结论固化）', () => {
  it('Method：enum 多选 8 方法（GET/POST/PUT/DELETE/PATCH/HEAD/OPTIONS/TRACE）+ multi', () => {
    const e = catalogEntry('pred', 'Method')
    expect(e?.args.length).toBe(1)
    const arg = e?.args[0]
    expect(arg?.type).toBe('method')
    expect(arg?.multi).toBe(true)
    expect(sorted(arg?.enum ?? [])).toEqual(
      sorted(['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'HEAD', 'OPTIONS', 'TRACE'])
    )
    expect(e?.example).toBe('Method=GET,POST')
  })

  it('Path 谓词：单个 path 输入；example 无逗号多 pattern', () => {
    const e = catalogEntry('pred', 'Path')
    expect(e?.args.length).toBe(1)
    expect(e?.args[0].type).toBe('path')
    expect(e?.args[0].required).toBe(true)
    expect(e?.example).toBe('Path=/api/**')
    expect(e?.example.includes(',')).toBe(false)
  })

  it('过滤器目录无 Path 条目（S13-B3 名单 bug 防回填：引擎无 Path 过滤器工厂，路径改写是 SetPath）', () => {
    expect(SCG_FILTER_CATALOG.some((e) => e.name === 'Path')).toBe(false)
    // 路径改写的正主是 SetPath，必须收录
    expect(catalogEntry('filter', 'SetPath')?.example).toBe('SetPath=/{segment}')
  })

  it('Header 谓词参数名是 header（SCG 字段名，不是 name）', () => {
    const e = catalogEntry('pred', 'Header')
    expect(e?.args[0].key).toBe('header')
    expect(e?.args[1].key).toBe('regexp')
  })

  it('GATHER_LIST 形工厂：单一 multi 位（Host/RemoteAddr/XForwardedRemoteAddr/AddRequestHeadersIfNotPresent）', () => {
    expect(catalogEntry('pred', 'Host')?.args).toEqual([expect.objectContaining({ key: 'patterns', multi: true })])
    expect(catalogEntry('pred', 'RemoteAddr')?.args[0].key).toBe('sources')
    expect(catalogEntry('pred', 'RemoteAddr')?.args[0].multi).toBe(true)
    expect(catalogEntry('pred', 'XForwardedRemoteAddr')?.args[0].key).toBe('sources')
    expect(catalogEntry('filter', 'AddRequestHeadersIfNotPresent')?.args[0].key).toBe('keyValues')
    expect(catalogEntry('filter', 'AddRequestHeadersIfNotPresent')?.args[0].multi).toBe(true)
  })

  it('RequestSize 无参（SCG 4.3.1 该工厂无 shortcutFieldOrder，实参不生效）；RequestHeaderSize 收 maxSize', () => {
    expect(catalogEntry('filter', 'RequestSize')?.args).toEqual([])
    expect(catalogEntry('filter', 'RequestHeaderSize')?.args[0].key).toBe('maxSize')
  })

  it('Retry 收前 5 个 shortcut 位（retries/statuses/methods/backoff.firstBackoff/backoff.maxBackoff）', () => {
    const keys = catalogEntry('filter', 'Retry')?.args.map((a) => a.key) ?? []
    expect(keys).toEqual(['retries', 'statuses', 'methods', 'backoff.firstBackoff', 'backoff.maxBackoff'])
  })

  it('RewriteLocationResponseHeader 枚举值是 NEVER_STRIP/AS_IN_REQUEST/ALWAYS_STRIP（不是 NEVER）', () => {
    const arg = catalogEntry('filter', 'RewriteLocationResponseHeader')?.args[0]
    expect(arg?.key).toBe('stripVersion')
    expect(sorted(arg?.enum ?? [])).toEqual(sorted(['NEVER_STRIP', 'AS_IN_REQUEST', 'ALWAYS_STRIP']))
  })

  it('布尔位：AddResponseHeader.override 与 RedirectTo.includeRequestParams（可选 boolean）', () => {
    const override = catalogEntry('filter', 'AddResponseHeader')?.args[2]
    expect(override?.type).toBe('boolean')
    expect(override?.required).toBeFalsy()
    const irp = catalogEntry('filter', 'RedirectTo')?.args[2]
    expect(irp?.type).toBe('boolean')
    expect(irp?.required).toBeFalsy()
  })

  it('SetStatus/RedirectTo phase=terminal；SecureHeaders/FallbackHeaders phase=response', () => {
    expect(catalogEntry('filter', 'SetStatus')?.phase).toBe('terminal')
    expect(catalogEntry('filter', 'RedirectTo')?.phase).toBe('terminal')
    expect(catalogEntry('filter', 'SecureHeaders')?.phase).toBe('response')
    expect(catalogEntry('filter', 'FallbackHeaders')?.phase).toBe('response')
  })
})
