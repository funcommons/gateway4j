/**
 * FcImagePicker 的公开类型.
 *
 * 从 FcImagePicker.vue 拆出, 组件文件只保留状态与模板.
 * 组件文件仍会 `export type { ... } from './FcImagePicker.types'`,
 * 宿主从 `.vue` 或从 barrel 引入都继续可用.
 */
import type { RecentProvider } from '../utils'

/**
 * 上传服务配置. 业务 wrapper 通过 server 把 OSS/自建上传端点配置给 SDK,
 * SDK 内部 serverUpload 会组装 FormData + fetch + assertSuccess + 提取 URL.
 *
 * 字段语义:
 *  - 静态字段 (url/method/fieldName/formData/queryParams/headers/withCredentials):
 *    请求构造参数, 全部可选 (除 url).
 *  - 动态字段 (getHeaders): 用于 token / 签名等运行时才拿到的 header.
 *  - 响应字段 (responseUrlPath/parseResponse): 从响应里拿到图片 URL.
 *  - 控制字段 (assertSuccess/onProgress/fetcher): 业务码判定 / 进度 / 自定义 fetch.
 *
 * 默认行为:
 *  - method = 'POST'
 *  - fieldName = 'file'
 *  - withCredentials = false
 *  - responseUrlPath = 'data.url' (对齐 mc-api-spec v1.6 信封 { code, message, data, ... })
 *  - assertSuccess = 不判断 (HTTP ok 即视为成功, 兼容纯 REST 风格后端)
 */
export interface FcImagePickerServerConfig {
  /** 上传 URL. 相对路径基于当前 origin 解析. */
  url: string
  /** HTTP method. 默认 'POST'. */
  method?: 'POST' | 'PUT'
  /** file 字段名. 默认 'file'. */
  fieldName?: string
  /** 额外 FormData 字段 (业务参数). */
  formData?: Record<string, string | Blob>
  /** URL query 参数. */
  queryParams?: Record<string, string>
  /** 静态请求头. */
  headers?: Record<string, string>
  /** 动态请求头 (token / 签名). Promise 支持异步. */
  getHeaders?: () => Record<string, string> | Promise<Record<string, string>>
  /** with credentials. 默认 false. */
  withCredentials?: boolean
  /** 从响应提取 URL 的 path. 默认 'data.url'. */
  responseUrlPath?: string
  /** 自定义响应解析器 (返回最终 URL). 优先级高于 responseUrlPath. */
  parseResponse?: (response: Response, json: unknown) => string | Promise<string>
  /** 上传进度. */
  onProgress?: (event: { loaded: number; total: number; percent: number }) => void
  /** 自定义 fetcher. 默认 window.fetch. */
  fetcher?: (url: string, init: RequestInit) => Promise<Response>
  /**
   * 上传成功断言 (HTTP 200 + 业务码 != 0 场景).
   * throws 抛错; 不 throw 视为成功.
   * 默认不判断 (只看 HTTP status).
   * 注意: HTTP !ok 时不会调用 (HTTP 错误已抛).
   */
  assertSuccess?: (response: Response, json: unknown) => void
}

/** FcImagePicker 全部 props 类型 (供业务 wrapper 继承) */
export interface FcImagePickerProps {
  // ===== Model =====
  modelValue: string | null

  // ===== Visual =====
  mode?: 'inline' | 'popover'
  shape?: 'rect' | 'circle'
  width?: number
  height?: number
  placeholder?: string
  disabled?: boolean
  coverMenu?: boolean
  clickAction?: 'upload' | 'menu'

  // ===== File handling (SDK 内部处理) =====
  allowedTypes?: string[]
  maxSize?: number
  accept?: string
  convertFormat?: 'webp' | 'png' | 'jpg' | null
  maxEdge?: number | null
  blobMode?: boolean

  // ===== Tabs =====
  showSources?: string[]
  defaultTab?: string
  sourceLabels?: Record<string, string>
  sourceIcons?: Record<string, string>

  // ===== Picker behavior =====
  pasteEnabled?: boolean
  multiple?: boolean

  // ===== URL mode =====
  urlMode?: 'reference' | 'download'
  sameOriginPath?: string[]

  // ===== Dialog =====
  dialogWidth?: number
  dialogHeight?: number
  dialogTitle?: string

  // ===== Upload (二选一: upload 函数 或 server 配置; 都不传则需 blobMode=true) =====
  upload?: (file: File) => Promise<string>

  /** 上传服务配置. 与 upload 二选一; 同时传时 upload 优先. */
  server?: FcImagePickerServerConfig

  // ===== Recent images (OPTIONAL) =====
  /** 自定义最近列表后端. 传了之后 recentStorageKey 失效 (不再走 localStorage). */
  recentProvider?: RecentProvider<string>
  /** localStorage key, 默认 'fc-image-picker:recent'. 仅在 recentProvider 未传时生效. */
  recentStorageKey?: string

  // ===== i18n =====
  t?: (key: string, params?: Record<string, unknown>) => string
}
