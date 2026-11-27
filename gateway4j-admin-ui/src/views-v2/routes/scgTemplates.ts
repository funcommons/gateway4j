/**
 * S13-U5-B：路由模板库（纯前端数据，不请求后端）。
 *
 * 每条模板 = 一份 ScgRouteModel 预填 + 一句中文说明（i18n key，v2.scg.u5Tpl* 双语）。
 * 约定（票面 B 条）：
 * - uri 一律留 `http://` 占位 —— 必须由用户改成真实上游（占位串过不了 ^https?://\S+$
 *   提交校验，这是有意的：模板只解决「SCG 形态怎么写」，上游地址只有用户知道）；
 * - name 给可改的缺省（my_proxy 等，满足 ^[a-zA-Z0-9_]{2,50}$，不挡提交）；
 * - build() 每次返回新对象（同模板可连开多张卡，互不共享引用）；
 * - header-only 模板刻意不带 Path=（按请求头命中），链路预览照常工作、
 *   遮蔽检查不发请求（无合法 Path）。
 */
import { emptyScgRoute, type ScgRouteModel } from './scgModel'

export type ScgTemplateKey = 'proxy' | 'host-split' | 'redirect' | 'add-header' | 'header-only'

export interface ScgRouteTemplate {
  /** 模板键（testid 尾段 scg-tpl-<key>） */
  key: ScgTemplateKey
  /** i18n：模板名 key */
  labelKey: string
  /** i18n：一句中文说明 key */
  docKey: string
  /** 生成一份预填路由（新对象） */
  build(): ScgRouteModel
}

/** 模板骨架：可改缺省名 + http:// 占位上游（其余字段取空路由行） */
function base(name: string): ScgRouteModel {
  const route = emptyScgRoute()
  route.name = name
  route.uri = 'http://'
  return route
}

export const SCG_TEMPLATES: readonly ScgRouteTemplate[] = [
  {
    key: 'proxy',
    labelKey: 'v2.scg.u5TplProxy',
    docKey: 'v2.scg.u5TplProxyDoc',
    build: () => ({ ...base('my_proxy'), predicates: ['Path=/svc/**'], filters: ['StripPrefix=1'] })
  },
  {
    key: 'host-split',
    labelKey: 'v2.scg.u5TplHostSplit',
    docKey: 'v2.scg.u5TplHostSplitDoc',
    build: () => ({ ...base('my_host_split'), predicates: ['Host=api.example.com', 'Path=/api/**'] })
  },
  {
    key: 'redirect',
    labelKey: 'v2.scg.u5TplRedirect',
    docKey: 'v2.scg.u5TplRedirectDoc',
    build: () => ({
      ...base('my_redirect'),
      predicates: ['Path=/old-page'],
      filters: ['RedirectTo=302, https://example.org']
    })
  },
  {
    key: 'add-header',
    labelKey: 'v2.scg.u5TplAddHeader',
    docKey: 'v2.scg.u5TplAddHeaderDoc',
    build: () => ({
      ...base('my_add_header'),
      predicates: ['Path=/api/**'],
      filters: ['AddRequestHeader=X-Request-Source, gateway']
    })
  },
  {
    key: 'header-only',
    labelKey: 'v2.scg.u5TplHeaderOnly',
    docKey: 'v2.scg.u5TplHeaderOnlyDoc',
    build: () => ({ ...base('my_header_only'), predicates: ['Header=X-Vip, 1'], filters: ['PrefixPath=/api'] })
  }
]

/** 按键查模板（视图层用，未知名 → undefined） */
export function templateByKey(key: string): ScgRouteTemplate | undefined {
  return SCG_TEMPLATES.find((tpl) => tpl.key === key)
}
