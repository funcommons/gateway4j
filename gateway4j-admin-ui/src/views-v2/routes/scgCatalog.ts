/**
 * S13-U4：SCG 类型目录（scg-capabilities 下发的 supported 工厂的「类型化行」数据面）。
 *
 * 覆盖范围 = `GET /v1/routes/scg-capabilities` 中 supported=true 的名字：谓词 11 + 过滤器 30。
 * 注意：capabilities 过滤器名单里的 `Path` 是 S13-B3 的名单 bug（把谓词的 SUPPORTED_NOTES
 * 补进了两个名单）——引擎没有名为 Path 的过滤器工厂（SCG 4.3.1 只有已废弃且本仓未注册的
 * PathGatewayFilterFactory；路径改写是 SetPath），check() 对过滤位 Path=/x 判 UNKNOWN；
 * 后端 S13-B5 修名单，目录此处【不收录】过滤器 Path（谓词 Path= 条目保留，那是真实存在的）。
 * 纯前端数据（不请求后端）；下拉可选项再与 capabilities.supported 取交集（组件层做）。
 *
 * ══ shortcut 参数序的依据（逐工厂核对，非凭记忆）══
 * 来源：本机 `~/.m2/repository/org/springframework/cloud/spring-cloud-gateway-server/4.3.1/
 * spring-cloud-gateway-server-4.3.1-sources.jar`，逐个看各 Factory 的 Config 字段声明顺序
 * 与 `shortcutFieldOrder()` 覆写（javap 二进制侧同样核对过 RequestSize 无覆写）。
 * `Name=v1, v2` 的参数序 = shortcutFieldOrder()（覆写）或其继承链默认（NameValue 形 = name,value）。
 *
 * 关键核对结论（与直觉不同的都在这）：
 * 1. **Header 谓词**的第一参字段名是 `header`（不是 name）；Cookie 是 `name`。
 * 2. **Query 谓词** shortcutFieldOrder 有第三位 `predicate`（`Predicate<String>` 函数类型）——
 *    定义串表达不了，引擎按「必填参数缺失」判 INVALID（实测任何 Query= 串都 INVALID，
 *    引擎名单 supported 与判定口径不一致；目录如实收录并在 doc 说明）。
 * 3. **Path 谓词**是 GATHER_LIST_TAIL_FLAG：`Path=/a,/b` 的第二位其实是
 *    matchTrailingSlash 开关而不是第二个 pattern。本仓拒收多 pattern，目录只给单个 path 位。
 * 4. **GATHER_LIST 形**（Host/Method/RemoteAddr/XForwardedRemoteAddr/AddRequestHeadersIfNotPresent）
 *    全部实参聚合到同一位（`multi: true`）：`Method=GET,POST` 是一个参数位的两个枚举值。
 * 5. **RequestSize** 没有 shortcutFieldOrder 覆写（javap 已核）→ `RequestSize=1MB` 的实参
 *    绑定到 _genkey_0 被丢弃、永不生效（引擎也判 OK，因为默认值合法）→ 目录按无参收录，
 *    需要设上限走原始串逃生口（但同样不生效，doc 说明）。
 * 6. **Retry** shortcut 有 9 位（retries/statuses/methods/backoff.firstBackoff/backoff.maxBackoff/
 *    backoff.factor/backoff.basedOnPreviousValue/jitter.randomFactor/timeout），目录收前 5 位，
 *    手写更长的串自然退化为原始串模式。
 * 7. **RewriteLocationResponseHeader** 第一位枚举值是 NEVER_STRIP/AS_IN_REQUEST/ALWAYS_STRIP
 *    （不是 NEVER/ALWAYS——SCG 源码常量名带了 _STRIP 后缀）。
 * 8. **AddResponseHeader** 的第三位是 `override`（boolean，缺省 true）；
 *    **RedirectTo** 第三位是 `includeRequestParams`（boolean，缺省 false）。
 * 9. **DedupeResponseHeader** Config 继承 NameConfig，第二位 strategy 枚举
 *    RETAIN_FIRST/RETAIN_LAST/RETAIN_UNIQUE。
 *
 * ══ 引擎判定口径与名单不一致的两条（doc 已注明，example 灌 scg-validate 暂为非 OK）══
 * - `Query=`：引擎要求不可表达的第三位 predicate → 必 INVALID（判法误伤，修法在后端）。
 * - `AddRequestHeadersIfNotPresent=`：引擎内置绑定器缺 KeyValueConverter（SCG 自己的
 *   ConfigurationService 路径有），`Name:Value` 实参绑不上 KeyValue[] → 必 INVALID。
 * 这两条保留在目录里是因为工厂本身真实可用（SCG 4.3.1 语义成立），只是引擎判定暂时不认；
 * 校验显式报出来比藏起来更符合「失败要显式」。
 */
import { definitionArgs, definitionName } from './scgModel'

/** 过滤器作用阶段（与 scgModel.RESPONSE_DIRECTION_FILTERS 同口径；SetStatus/RedirectTo 是 terminal） */
export type ScgPhase = 'request' | 'response' | 'terminal'

/** 参数控件类型（票面枚举 + method 专用于 Method 多选） */
export type ScgArgType = 'text' | 'number' | 'boolean' | 'enum' | 'path' | 'regex' | 'header' | 'method'

/** 一个参数位（= shortcutFieldOrder 的一位） */
export interface ScgArgSpec {
  /** 参数键（SCG Config 字段名；testid 尾段 scg-<kind>-arg-<ri>-<i>-<key>） */
  key: string
  /** 控件标签（placeholder 呈现） */
  label: string
  /** 占位文案（含示例值） */
  placeholder: string
  /** 必填（SCG @NotEmpty/@NotNull 口径；缺省可选，可选尾参缺省时从定义串省略） */
  required?: boolean
  /** 控件类型（缺省 text） */
  type?: ScgArgType
  /** enum/method 位的候选值 */
  enum?: string[]
  /**
   * GATHER_LIST 形：本位吸收全部剩余实参（`Method=GET,POST` = 一位的两个枚举值）。
   * 目录里 multi 位恒在最后（解析按「吸收剩余」处理）。
   */
  multi?: boolean
}

/** 一个工厂的类型条目 */
export interface ScgCatalogEntry {
  /** 工厂名（大小写敏感 = SCG Factory#name()） */
  name: string
  /** 中文短语（下拉选项副名） */
  label: string
  /** 作用阶段（过滤器用；谓词恒 request） */
  phase: ScgPhase
  /** 参数位（无参工厂 = []，定义串就是名字本身） */
  args: ScgArgSpec[]
  /** 示范定义串（必被本文件解析器拆回同参；多数能被引擎判 OK，例外见头注） */
  example: string
  /** 一句话中文说明 */
  doc: string
}

const METHODS = ['GET', 'POST', 'PUT', 'DELETE', 'PATCH', 'HEAD', 'OPTIONS', 'TRACE'] as const

/** 谓词目录（11，= capabilities.predicates 中 supported=true 名单） */
export const SCG_PREDICATE_CATALOG: readonly ScgCatalogEntry[] = [
  {
    name: 'After',
    label: '此时间之后',
    phase: 'request',
    args: [
      { key: 'datetime', label: '时间点', placeholder: '2017-01-20T17:42:47.478-08:00[America/Denver]', required: true }
    ],
    example: 'After=2017-01-20T17:42:47.478-08:00[America/Denver]',
    doc: '请求时间晚于该时间点才命中（ZonedDateTime 带时区）。'
  },
  {
    name: 'Before',
    label: '此时间之前',
    phase: 'request',
    args: [
      { key: 'datetime', label: '时间点', placeholder: '2017-01-20T17:42:47.478-08:00[America/Denver]', required: true }
    ],
    example: 'Before=2017-01-20T17:42:47.478-08:00[America/Denver]',
    doc: '请求时间早于该时间点才命中（ZonedDateTime 带时区）。'
  },
  {
    name: 'Between',
    label: '时间区间',
    phase: 'request',
    args: [
      { key: 'datetime1', label: '起始时间', placeholder: '2017-01-20T17:42:47.478-08:00[America/Denver]', required: true },
      { key: 'datetime2', label: '结束时间', placeholder: '2017-04-20T17:42:47.478-08:00[America/Denver]', required: true }
    ],
    example: 'Between=2017-01-20T17:42:47.478-08:00[America/Denver], 2017-04-20T17:42:47.478-08:00[America/Denver]',
    doc: '请求时间落在 [起始, 结束) 区间才命中。'
  },
  {
    name: 'Cookie',
    label: 'Cookie 正则',
    phase: 'request',
    args: [
      { key: 'name', label: 'Cookie 名', placeholder: 'chocolate', required: true },
      { key: 'regexp', label: '值正则', placeholder: 'ch.', type: 'regex' }
    ],
    example: 'Cookie=chocolate, ch.',
    doc: '指定 Cookie 存在且值匹配正则才命中（正则缺省时只要求存在）。'
  },
  {
    name: 'Header',
    label: '请求头正则',
    phase: 'request',
    args: [
      { key: 'header', label: '请求头名', placeholder: 'X-Request-Id', required: true, type: 'header' },
      { key: 'regexp', label: '值正则', placeholder: '\\d+', type: 'regex' }
    ],
    example: 'Header=X-Request-Id, \\d+',
    doc: '指定请求头存在且值匹配正则才命中（正则缺省时只要求存在）。注意第一参字段名是 header。'
  },
  {
    name: 'Host',
    label: '主机名',
    phase: 'request',
    args: [
      { key: 'patterns', label: '主机名（可逗号分隔多个）', placeholder: 'api.example.com', required: true, multi: true }
    ],
    example: 'Host=api.example.com,other.example.org',
    doc: 'Host 头匹配任一 pattern（Ant 风格，如 **.example.com）才命中；多个逗号分隔。'
  },
  {
    name: 'Method',
    label: 'HTTP 方法',
    phase: 'request',
    args: [
      { key: 'methods', label: 'HTTP 方法（可多选）', placeholder: 'GET', required: true, type: 'method', enum: [...METHODS], multi: true }
    ],
    example: 'Method=GET,POST',
    doc: '请求方法在所选集合内才命中；多选即 Method=GET,POST 形态。'
  },
  {
    name: 'Path',
    label: '路径匹配',
    phase: 'request',
    args: [{ key: 'patterns', label: '路径 pattern', placeholder: '/api/**', required: true, type: 'path' }],
    example: 'Path=/api/**',
    doc: '落在路由的 path 字段：一条路由只能有一个 Path=，不支持 /a,/b 多 pattern。'
  },
  {
    name: 'Query',
    label: '查询参数',
    phase: 'request',
    args: [
      { key: 'param', label: '参数名', placeholder: 'color', required: true },
      { key: 'regexp', label: '值正则', placeholder: 'red', type: 'regex' }
    ],
    example: 'Query=color, red',
    doc: '指定查询参数存在且值匹配正则才命中。注意：SCG 该工厂 shortcut 第三位是函数类型（predicate），定义串表达不了，引擎对任何 Query= 串都会判「缺必填参数」INVALID。'
  },
  {
    name: 'RemoteAddr',
    label: '来源 IP 段',
    phase: 'request',
    args: [
      { key: 'sources', label: '来源地址段 CIDR（可逗号分隔多个）', placeholder: '192.168.1.0/24', required: true, multi: true }
    ],
    example: 'RemoteAddr=192.168.1.0/24',
    doc: '请求来源地址落在任一 CIDR 段内才命中。'
  },
  {
    name: 'XForwardedRemoteAddr',
    label: 'X-Forwarded-For IP 段',
    phase: 'request',
    args: [
      { key: 'sources', label: 'X-Forwarded-For 地址段 CIDR（可逗号分隔多个）', placeholder: '10.0.0.1/8', required: true, multi: true }
    ],
    example: 'XForwardedRemoteAddr=10.0.0.1/8',
    doc: '按 X-Forwarded-For 头判定来源地址（可配合 maxTrustedIndex，走原始串）。'
  }
]

/** 过滤器目录（30，= capabilities.filters 中 supported=true 名单减去名单 bug 的 Path，见头注） */
export const SCG_FILTER_CATALOG: readonly ScgCatalogEntry[] = [
  {
    name: 'AddRequestHeader',
    label: '加请求头',
    phase: 'request',
    args: [
      { key: 'name', label: '请求头名', placeholder: 'X-Foo', required: true, type: 'header' },
      { key: 'value', label: '值', placeholder: 'bar', required: true }
    ],
    example: 'AddRequestHeader=X-Foo, bar',
    doc: '向下游请求加一个请求头（值支持 #{...} 取路由元数据）。'
  },
  {
    name: 'AddRequestHeadersIfNotPresent',
    label: '请求头缺失才加',
    phase: 'request',
    args: [
      { key: 'keyValues', label: '头键值对 Name:Value（可逗号分隔多组）', placeholder: 'X-Foo:bar', required: true, multi: true }
    ],
    example: 'AddRequestHeadersIfNotPresent=X-Foo:bar,X-Bar:baz',
    doc: '缺失或空白的请求头才补上（Name:Value 形态）。注意：引擎内置绑定器缺 KeyValue 转换器，该串会被判绑定失败 INVALID（SCG 官方 ConfigurationService 路径可过）。'
  },
  {
    name: 'AddRequestParameter',
    label: '加请求参数',
    phase: 'request',
    args: [
      { key: 'name', label: '参数名', placeholder: 'foo', required: true },
      { key: 'value', label: '值', placeholder: 'bar', required: true }
    ],
    example: 'AddRequestParameter=foo, bar',
    doc: '向下游请求的查询串加一个参数。'
  },
  {
    name: 'AddResponseHeader',
    label: '加响应头',
    phase: 'response',
    args: [
      { key: 'name', label: '响应头名', placeholder: 'X-Foo', required: true, type: 'header' },
      { key: 'value', label: '值', placeholder: 'bar', required: true },
      { key: 'override', label: '覆盖已有（缺省 true）', placeholder: '默认', type: 'boolean' }
    ],
    example: 'AddResponseHeader=X-Foo, bar',
    doc: '向上游响应加一个响应头；第三位 override=false 时保留已有同名头。'
  },
  {
    name: 'CacheRequestBody',
    label: '缓存请求体',
    phase: 'request',
    args: [],
    example: 'CacheRequestBody',
    doc: '先缓存请求体再放行（后续过滤器可重复读体）。本目录按无参收录；要指定 bodyClass 走原始串。'
  },
  {
    name: 'DedupeResponseHeader',
    label: '响应头去重',
    phase: 'response',
    args: [
      { key: 'name', label: '响应头名（可逗号分隔多个）', placeholder: 'Access-Control-Allow-Credentials', required: true, type: 'header' },
      { key: 'strategy', label: '保留策略（缺省 RETAIN_FIRST）', placeholder: '默认', type: 'enum', enum: ['RETAIN_FIRST', 'RETAIN_LAST', 'RETAIN_UNIQUE'] }
    ],
    example: 'DedupeResponseHeader=Location',
    doc: '对重复的同名响应头按策略去重（保留首个/末个/唯一值）。'
  },
  {
    name: 'FallbackHeaders',
    label: '熔断回退头',
    phase: 'response',
    args: [],
    example: 'FallbackHeaders',
    doc: '把熔断回退时的异常信息写入响应头（头名可用 Config 定制，走原始串）。'
  },
  {
    name: 'MapRequestHeader',
    label: '请求头改名',
    phase: 'request',
    args: [
      { key: 'fromHeader', label: '来源头名', placeholder: 'X-Start', required: true, type: 'header' },
      { key: 'toHeader', label: '目标头名', placeholder: 'X-End', required: true, type: 'header' }
    ],
    example: 'MapRequestHeader=X-Start, X-End',
    doc: '把来源头的值复制到目标头（来源头缺省时不动）。'
  },
  {
    name: 'PrefixPath',
    label: '前缀加路径',
    phase: 'request',
    args: [{ key: 'prefix', label: '前缀', placeholder: '/api', required: true, type: 'path' }],
    example: 'PrefixPath=/api',
    doc: '给下游请求路径加统一前缀（/hello → /api/hello）。'
  },
  {
    name: 'PreserveHostHeader',
    label: '保留 Host 头',
    phase: 'request',
    args: [],
    example: 'PreserveHostHeader',
    doc: '转发时保留客户端原始 Host 头（缺省会被替换为上游主机）。'
  },
  {
    name: 'RedirectTo',
    label: '重定向',
    phase: 'terminal',
    args: [
      { key: 'status', label: '重定向状态码', placeholder: '302', required: true, type: 'enum', enum: ['301', '302', '303', '307', '308'] },
      { key: 'url', label: '目标地址', placeholder: 'https://example.org', required: true },
      { key: 'includeRequestParams', label: '携带原查询参数（缺省否）', placeholder: '默认', type: 'boolean' }
    ],
    example: 'RedirectTo=302, https://example.org',
    doc: '直接以指定状态码重定向到目标地址（不再转发上游）。'
  },
  {
    name: 'RemoveRequestHeader',
    label: '删请求头',
    phase: 'request',
    args: [{ key: 'name', label: '请求头名', placeholder: 'X-Foo', required: true, type: 'header' }],
    example: 'RemoveRequestHeader=X-Foo',
    doc: '删除向下游请求中的指定头。'
  },
  {
    name: 'RemoveRequestParameter',
    label: '删请求参数',
    phase: 'request',
    args: [{ key: 'name', label: '参数名', placeholder: 'foo', required: true }],
    example: 'RemoveRequestParameter=foo',
    doc: '删除向下游请求查询串中的指定参数。'
  },
  {
    name: 'RemoveResponseHeader',
    label: '删响应头',
    phase: 'response',
    args: [{ key: 'name', label: '响应头名', placeholder: 'X-Foo', required: true, type: 'header' }],
    example: 'RemoveResponseHeader=X-Foo',
    doc: '从上游响应中删除指定头。'
  },
  {
    name: 'RequestHeaderSize',
    label: '请求头大小限制',
    phase: 'request',
    args: [
      { key: 'maxSize', label: '允许的最大头大小（DataSize）', placeholder: '16KB', required: true },
      { key: 'errorHeaderName', label: '出错时携带原因的响应头名', placeholder: 'errorMessage' }
    ],
    example: 'RequestHeaderSize=16KB',
    doc: '请求头超过大小上限即拒绝（默认 16KB），可自定义报错头名。'
  },
  {
    name: 'RequestSize',
    label: '请求体大小限制',
    phase: 'request',
    args: [],
    example: 'RequestSize',
    doc: '限制请求体大小（默认 5MB）。注意：SCG 4.3.1 该工厂没有 shortcut 参数序，定义串里的实参不生效（默认值合法所以校验仍 OK）；确需调整走原始串并知悉该限制。'
  },
  {
    name: 'Retry',
    label: '重试',
    phase: 'request',
    args: [
      { key: 'retries', label: '重试次数', placeholder: '3', required: true, type: 'number' },
      { key: 'statuses', label: '触发重试的状态码', placeholder: '503' },
      { key: 'methods', label: '触发重试的方法', placeholder: 'GET' },
      { key: 'backoff.firstBackoff', label: '退避首次间隔', placeholder: '10ms' },
      { key: 'backoff.maxBackoff', label: '退避最大间隔', placeholder: '500ms' }
    ],
    example: 'Retry=3',
    doc: '对失败请求按策略重试（默认对 GET 与 5xx 重试 3 次）。shortcut 共 9 位，更深的退避/抖动参数走原始串。'
  },
  {
    name: 'RewriteLocationResponseHeader',
    label: '改写 Location 头',
    phase: 'response',
    args: [
      { key: 'stripVersion', label: '剥离版本策略（缺省 AS_IN_REQUEST）', placeholder: '默认', type: 'enum', enum: ['NEVER_STRIP', 'AS_IN_REQUEST', 'ALWAYS_STRIP'] },
      { key: 'locationHeaderName', label: '目标响应头名（缺省 Location）', placeholder: 'Location' },
      { key: 'hostValue', label: '替换后的 host 值', placeholder: 'example.com' },
      { key: 'protocols', label: '协议白名单（缺省 http|https）', placeholder: 'http|https' }
    ],
    example: 'RewriteLocationResponseHeader=AS_IN_REQUEST, Location, example.com, http|https',
    doc: '把上游 Location 头里的 host:port 改写为对外地址（典型反代场景）。枚举值是 NEVER_STRIP/AS_IN_REQUEST/ALWAYS_STRIP。'
  },
  {
    name: 'RewritePath',
    label: '路径正则改写',
    phase: 'request',
    args: [
      { key: 'regexp', label: '路径正则', placeholder: '/red/(?<segment>.*)', required: true, type: 'regex' },
      { key: 'replacement', label: '替换模板', placeholder: '/${segment}', required: true }
    ],
    example: 'RewritePath=/red/(?<segment>.*), /${segment}',
    doc: '按正则改写下游请求路径（命名捕获组用 ${segment} 引用）。'
  },
  {
    name: 'RewriteRequestParameter',
    label: '参数改写',
    phase: 'request',
    args: [
      { key: 'name', label: '参数名', placeholder: 'baz', required: true },
      { key: 'replacement', label: '替换值', placeholder: 'ya', required: true }
    ],
    example: 'RewriteRequestParameter=baz, ya',
    doc: '把指定查询参数改写为新值。'
  },
  {
    name: 'RewriteResponseHeader',
    label: '响应头正则改写',
    phase: 'response',
    args: [
      { key: 'name', label: '响应头名', placeholder: 'X-Example-Secret', required: true, type: 'header' },
      { key: 'regexp', label: '值正则', placeholder: 'password=[^&]+', required: true, type: 'regex' },
      { key: 'replacement', label: '替换文本', placeholder: 'password=***', required: true }
    ],
    example: 'RewriteResponseHeader=X-Example-Secret, password=[^&]+, password=***',
    doc: '对指定响应头的值按正则做替换（脱敏/改写）。'
  },
  {
    name: 'SaveSession',
    label: '保存会话',
    phase: 'request',
    args: [],
    example: 'SaveSession',
    doc: '转发前强制保存 WebSession（会话型上游在转发前挂）。'
  },
  {
    name: 'SecureHeaders',
    label: '安全响应头',
    phase: 'response',
    args: [],
    example: 'SecureHeaders',
    doc: '给响应加一组安全头（XSS/Frame-Options/HSTS/CSP 等，全局属性可调缺省清单）。'
  },
  {
    name: 'SetPath',
    label: '重设路径',
    phase: 'request',
    args: [{ key: 'template', label: '路径模板', placeholder: '/{segment}', required: true, type: 'path' }],
    example: 'SetPath=/{segment}',
    doc: '按模板重设下游请求路径（路径段用 {segment} 引用）。'
  },
  {
    name: 'SetRequestHeader',
    label: '设请求头',
    phase: 'request',
    args: [
      { key: 'name', label: '请求头名', placeholder: 'X-Request-Red', required: true, type: 'header' },
      { key: 'value', label: '值', placeholder: 'Blue', required: true }
    ],
    example: 'SetRequestHeader=X-Request-Red, Blue',
    doc: '设置（覆盖）向下游请求的指定头（区别于 Add 的追加语义）。'
  },
  {
    name: 'SetRequestHostHeader',
    label: '设 Host 头',
    phase: 'request',
    args: [{ key: 'host', label: 'Host 值', placeholder: 'example.org', required: true }],
    example: 'SetRequestHostHeader=example.org',
    doc: '覆盖向下游请求的 Host 头。'
  },
  {
    name: 'SetRequestUri',
    label: '重设请求 URI',
    phase: 'request',
    args: [{ key: 'template', label: 'URI 模板', placeholder: 'api/example', required: true }],
    example: 'SetRequestUri=api/example',
    doc: '按模板重设下游请求 URI（配合 ChangeRequestUri 机制）。'
  },
  {
    name: 'SetResponseHeader',
    label: '设响应头',
    phase: 'response',
    args: [
      { key: 'name', label: '响应头名', placeholder: 'X-Response-Red', required: true, type: 'header' },
      { key: 'value', label: '值', placeholder: 'Blue', required: true }
    ],
    example: 'SetResponseHeader=X-Response-Red, Blue',
    doc: '设置（覆盖）上游响应的指定头。'
  },
  {
    name: 'SetStatus',
    label: '设定响应状态',
    phase: 'terminal',
    args: [
      { key: 'status', label: '状态码（数字或枚举名）', placeholder: '200', required: true }
    ],
    example: 'SetStatus=200',
    doc: '把返回给客户端的响应状态码设定为指定值（如 200 / NOT_FOUND）。'
  },
  {
    name: 'StripPrefix',
    label: '剥离路径前缀',
    phase: 'request',
    args: [{ key: 'parts', label: '剥离的路径段数（缺省 1）', placeholder: '1', type: 'number' }],
    example: 'StripPrefix=2',
    doc: '转发前剥掉指定段数的前缀（/a/b/c 剥 2 段 → /c）。'
  }
]

/** 按区查目录条目（kind ∈ pred|filter，与组件 testid 的 kind 段一致） */
export function catalogEntry(kind: 'pred' | 'filter', name: string): ScgCatalogEntry | undefined {
  const list = kind === 'pred' ? SCG_PREDICATE_CATALOG : SCG_FILTER_CATALOG
  return list.find((e) => e.name === name)
}

/* ── 定义串 ⇄ 参数位（目录自身的解析器 / 构造器；往返必须稳定）──────────────── */

/** 解析结果：typed=false 时 values 为空数组（调用方按原始串模式渲染，不丢文本） */
export interface ParsedTypedDefinition {
  typed: boolean
  name: string
  /** 与 entry.args 等长；缺位为 ''；multi 位为逗号连接的原始实参串 */
  values: string[]
}

/**
 * 按目录条目解析一条定义串：
 * - 名字不等于条目名 / 无 = 而条目有参 / 实参个数超出参数位 → typed=false；
 * - 无参工厂只认「名字本身」形态（带 = 不算 typed，避免改写用户串）；
 * - multi 位吸收剩余全部实参；缺位补 ''（必填位空着也保持 typed，交给校验标红）。
 */
export function parseTypedDefinition(entry: ScgCatalogEntry, definition: string): ParsedTypedDefinition {
  const raw = String(definition ?? '')
  const name = definitionName(raw)
  const notTyped: ParsedTypedDefinition = { typed: false, name, values: [] }
  if (raw.trim() === '' || name !== entry.name) return notTyped
  if (entry.args.length === 0) {
    // 无参工厂：定义串就是名字本身
    return raw.includes('=') ? notTyped : { typed: true, name, values: [] }
  }
  if (!raw.includes('=')) return notTyped
  const parts = definitionArgs(raw).split(',').map((p) => p.trim())
  const values: string[] = []
  let consumed = 0
  for (const arg of entry.args) {
    if (arg.multi) {
      values.push(parts.slice(consumed).join(','))
      consumed = parts.length
      break
    }
    values.push(consumed < parts.length ? parts[consumed] : '')
    consumed += 1
  }
  if (consumed < parts.length) return notTyped
  return { typed: true, name, values }
}

/**
 * 参数位 → 定义串：`Name=v1, v2`（分隔「, 」）；尾部空位省略；全空 → `Name=`；
 * 无参工厂 → 名字本身。与 parseTypedDefinition 构成稳定往返（目录 example 依赖此性质）。
 */
export function buildDefinition(entry: ScgCatalogEntry, values: string[]): string {
  if (entry.args.length === 0) return entry.name
  const filled = [...values]
  while (filled.length > 0 && String(filled[filled.length - 1] ?? '').trim() === '') filled.pop()
  if (filled.length === 0) return `${entry.name}=`
  return `${entry.name}=${filled.map((v) => String(v ?? '').trim()).join(', ')}`
}
