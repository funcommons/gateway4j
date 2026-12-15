/**
 * FcImagePicker 的 i18n 兜底与 source label/icon 解析.
 *
 * 从 FcImagePicker.vue 拆出. 传入组件的 props (响应式), 返回的函数在调用时读 props,
 * 因此在 computed 里调用仍能正确追踪依赖.
 */
import type { FcImagePickerProps } from './FcImagePicker.types'

/** 默认英文翻译 (业务未传 t 时的兜底) */
const en = {
  'common.uploading': 'Uploading…',
  'common.confirm': 'Confirm',
  'common.clear': 'Clear',
  'common.close': 'Close',
  'menu.preview': 'Preview',
  'menu.delete': 'Delete',
  'menu.upload': 'Upload',
  'menu.paste': 'Paste',
  'menu.more': 'More',
  'menu.cancel': 'Cancel',
  'upload.hint': 'Click or drag image here',
  'upload.dropHint': 'Drop image here or click to browse',
  'upload.selectedHint': '{n} selected',
  'url.placeholder': 'Paste image URL…',
  'recent.empty': 'No recent images',
  'recent.remove': 'Remove',
} as const

const builtinSourceIcons: Record<string, string> = {
  upload: 'ri-upload-cloud-2-line',
  url: 'ri-link',
  recent: 'ri-time-line',
}

const builtinSourceLabels: Record<string, string> = {
  upload: 'Upload',
  url: 'URL',
  recent: 'Recent',
}

export function useImagePickerI18n(props: FcImagePickerProps) {
  const t = (key: string, params?: Record<string, unknown>): string => {
    if (props.t) return props.t(key, params)
    let str = (en as Record<string, string>)[key] ?? key
    if (params) {
      for (const [k, v] of Object.entries(params)) {
        str = str.replace(`{${k}}`, String(v))
      }
    }
    return str
  }

  // label 解析顺序: props.sourceLabels (业务覆盖) → i18n `source.${s}` (项目 locales) → builtin 英文兜底 → 原值
  function labelOf(s: string): string {
    if (props.sourceLabels?.[s]) return props.sourceLabels[s]
    const i18nKey = `source.${s}`
    const localized = t(i18nKey)
    if (localized && localized !== i18nKey) return localized
    return builtinSourceLabels[s] || s
  }

  function iconOf(s: string): string {
    return props.sourceIcons?.[s] || builtinSourceIcons[s] || 'ri-folder-line'
  }

  return { t, labelOf, iconOf }
}
