/**
 * FcImagePicker 的 server 上传管线 (纯函数, 无 Vue 依赖).
 *
 * 业务传 `server` 配置时, 组件用这里组装 FormData + fetch/XHR + 断言 + 提取 URL.
 * 从 FcImagePicker.vue 拆出: 组件文件只关心"用哪个 upload 函数", 不关心请求细节.
 */
import type { FcImagePickerServerConfig } from './FcImagePicker.types'

/**
 * 按 path 取嵌套值. 'data.url' → obj.data.url; 不存在返回 undefined.
 * 用于从 server 响应里提取图片 URL.
 */
export function getPath(obj: unknown, path: string): unknown {
  if (!obj || !path) return undefined
  const segs = path.split('.')
  let cur: unknown = obj
  for (const s of segs) {
    if (cur == null || typeof cur !== 'object') return undefined
    cur = (cur as Record<string, unknown>)[s]
  }
  return cur
}

export function safeParseJson(text: string): unknown {
  try { return JSON.parse(text) } catch { return text }
}

async function assertOk(res: Response, json: unknown, cfg: FcImagePickerServerConfig) {
  if (cfg.assertSuccess) {
    await cfg.assertSuccess(res, json)
  }
}

export function extractUrl(json: unknown, cfg: FcImagePickerServerConfig, rawText: string): string {
  if (cfg.parseResponse) {
    const r = cfg.parseResponse({} as Response, json)
    if (typeof r === 'string') return r
    // Promise<string> — 罕见, 上游已 await 过; 退回 raw
    return rawText
  }
  const path = cfg.responseUrlPath ?? 'data.url'
  const v = getPath(json, path)
  if (typeof v === 'string' && v) return v
  throw new Error(`FcImagePicker: cannot extract url from response (path="${path}")`)
}

/**
 * 默认上传实现: 用 server 配置组装 FormData + fetch + assertSuccess + 提取 URL.
 * 失败时 throw, 由组件的 uploadFile catch 转 emit('error').
 */
export async function serverUpload(file: File, cfg: FcImagePickerServerConfig): Promise<string> {
  const method = cfg.method || 'POST'
  const fieldName = cfg.fieldName || 'file'

  // URL + query string
  let url = cfg.url
  if (cfg.queryParams) {
    const qs = new URLSearchParams(cfg.queryParams).toString()
    if (qs) url += (url.includes('?') ? '&' : '?') + qs
  }

  // FormData
  const fd = new FormData()
  fd.append(fieldName, file)
  if (cfg.formData) {
    for (const [k, v] of Object.entries(cfg.formData)) fd.append(k, v)
  }

  // Headers: 静态 + 动态
  const headers: Record<string, string> = { ...(cfg.headers || {}) }
  if (cfg.getHeaders) {
    const dyn = await cfg.getHeaders()
    Object.assign(headers, dyn)
  }

  // fetch (支持进度 via XHR 替代)
  const fetcher = cfg.fetcher || ((u: string, init: RequestInit) => fetch(u, init))

  // onProgress 需 XHR; fetch 无原生进度. 这里走 XHR 实现 (fetcher 未自定义时).
  if (cfg.onProgress && !cfg.fetcher) {
    const text = await new Promise<string>((resolve, reject) => {
      const xhr = new XMLHttpRequest()
      xhr.open(method, url, true)
      xhr.withCredentials = !!cfg.withCredentials
      for (const [k, v] of Object.entries(headers)) xhr.setRequestHeader(k, v)
      xhr.upload.onprogress = (ev) => {
        if (ev.lengthComputable) {
          cfg.onProgress!({ loaded: ev.loaded, total: ev.total, percent: Math.round(ev.loaded / ev.total * 100) })
        }
      }
      xhr.onload = () => {
        if (xhr.status >= 200 && xhr.status < 300) {
          resolve(xhr.responseText)
        } else {
          reject(new Error(`Upload failed: HTTP ${xhr.status}`))
        }
      }
      xhr.onerror = () => reject(new Error('Upload failed: network error'))
      xhr.send(fd)
    })
    // 把 response text 包成 Response-like 给后续 parse
    const json = safeParseJson(text)
    await assertOk({ status: 200, ok: true } as Response, json, cfg)
    return extractUrl(json, cfg, text)
  }

  const res = await fetcher(url, {
    method,
    body: fd,
    headers,
    credentials: cfg.withCredentials ? 'include' : 'same-origin',
  })
  if (!res.ok) throw new Error(`Upload failed: HTTP ${res.status}`)
  const text = await res.text()
  const json = safeParseJson(text)
  await assertOk(res, json, cfg)
  return extractUrl(json, cfg, text)
}
