/**
 * eslint-plugin-fc — Fc SDK 的 ESLint 规则 (随 SDK 一起分发).
 *
 * 宿主接入:
 *   import fc from '@/components/sdk/eslint'
 *   export default [{
 *     files: ['src/**\/*.vue'],
 *     processor: 'vue/vue',
 *     languageOptions: { parser: vueParser, parserOptions: { parser: tseslint.parser, ... } },
 *     plugins: { vue, fc },
 *     rules: {
 *       'vue/no-restricted-syntax': ['error', ...fc.restrictedSyntax],
 *       'fc/require-fc-class': 'error',
 *       'fc/prefer-fc-button': 'warn',
 *     },
 *   }]
 *
 * 规则与数据表原先内联在宿主 eslint.config.js 里, 宿主各拷一份必然分叉;
 * 收进 SDK 后, 宿主只认这一个入口.
 */
import vueUtilsImport from 'eslint-plugin-vue/dist/utils/index.js'

// vue plugin 是 CJS, ESM 引入后是 { default: { default: <real module> } }
// 双重 default 包装, 取出真正的 utils 对象.
const vueUtils = vueUtilsImport.default?.default ?? vueUtilsImport.default ?? vueUtilsImport

/** SDK 已封装的 el-* 组件: 业务必须改用对应 Fc* 组件. */
export const SDK_WRAPPED = {
  'el-button': '业务代码禁用 <el-button>, 请用 FcButton 替代.',
  'el-card': '业务代码禁用 <el-card>, 请用 FcSection / FcSectionCard 替代.',
  'el-dialog': '业务代码禁用 <el-dialog>, 请用 FcDialog 替代.',
  'el-drawer': '业务代码禁用 <el-drawer>, 请用 FcDrawer 替代.',
  'el-empty': '业务代码禁用 <el-empty>, 请用 FcEmpty 替代.',
  'el-pagination': '业务代码禁用 <el-pagination>, 请用 FcPagination 替代.',
  'el-popover': '业务代码禁用 <el-popover>, 请用 FcPopover 替代.',
  'el-skeleton': '业务代码禁用 <el-skeleton>, 请用 FcSkeleton 替代.',
  'el-switch': '业务代码禁用 <el-switch>, 请用 FcSwitch 替代.',
  'el-tabs': '业务代码禁用 <el-tabs>, 请用 FcTabsPanel 替代.',
  'el-tag': '业务代码禁用 <el-tag>, 请用 FcTag 替代.',
  'el-tooltip': '业务代码禁用 <el-tooltip>, 请用 FcTooltip 替代.',
  'el-select': '业务代码禁用 <el-select>, 请用 FcSelect 替代.',
}

/** SDK 选择保留 EP 原生, 但必须带对应 fc-* 全局 class 才能拿到统一外观. */
export const GLOBAL_CLASS_RULES = {
  'el-input': 'fc-input',
  'el-form-item': 'fc-form-item',
  'el-slider': 'fc-slider',
  'el-table': 'fc-table',
}

/** 直接喂给 `vue/no-restricted-syntax` 的 selector/message 列表. */
export const restrictedSyntax = Object.entries(SDK_WRAPPED).map(([tag, message]) => ({
  selector: `VElement[rawName='${tag}']`,
  message,
}))

const requiredClassMessage = (tag, cls) =>
  `业务使用 <${tag}> 时必须带 class="${cls}" 以加载 SDK 统一外观. 不要重新封装 ${cls} 的同名 Fc 薄封装组件.`

const CLASS_RULE_SELECTOR = Object.keys(GLOBAL_CLASS_RULES)
  .map((tag) => `VElement[rawName='${tag}']`)
  .join(', ')

/**
 * 校验 el-input / el-form-item / el-slider / el-table 是否带对应 fc-* class.
 * esquery 无法稳定地表达 "任意 attribute 名等于 class 且值包含 token" + "attribute 数量不固定",
 * 因此走 AST 节点遍历. 业务大多 class 不会走 v-bind 表达式, 这层用静态 class 检测即可.
 *
 * 关键: 必须用 vue 的 defineTemplateBodyVisitor 把选择器作用到 template AST,
 * 否则 ESLint 默认只走 Program.body (script), 完全看不到 template 里的 VElement.
 */
const requireFcClassRule = {
  meta: { type: 'problem', schema: false, messages: {} },
  create(context) {
    return vueUtils.defineTemplateBodyVisitor(context, {
      [CLASS_RULE_SELECTOR](node) {
        const requiredClass = GLOBAL_CLASS_RULES[node.rawName]
        const attributes = node.startTag?.attributes ?? []
        const hasStaticClass = attributes.some((attr) => {
          if (attr.key?.name !== 'class' || attr.value?.value === undefined) {
            return false
          }
          return new RegExp(`\\b${requiredClass}\\b`).test(attr.value.value)
        })
        if (hasStaticClass) return
        context.report({
          node,
          message: requiredClassMessage(node.rawName, requiredClass),
        })
      },
    })
  },
}

/**
 * (warn 级) 推荐 <button> 带 fc-button / fc-button-* class.
 *
 * 鼓励用 FcButton 组件, 但允许逃生: 原生 <button> 带上 fc-button 或
 * fc-button-* (fc-button-primary / fc-button-ghost / fc-button-text 等)
 * 表示采用了 SDK 视觉, 跳过警告. 业务已存在大量存量按钮, 先以 warn 兜住,
 * 等存量迁移到 FcButton (或 fc-button-* class) 之后再考虑升级 error.
 */
const FC_BUTTON_CLASS_RE = /\bfc-button(?:-\w+)?\b/
const preferFcButtonRule = {
  meta: {
    type: 'suggestion',
    schema: false,
    messages: {
      noFcButton: '业务代码 <button> 推荐带 fc-button / fc-button-* class (如 fc-button-primary, fc-button-ghost), 或者直接用 FcButton 组件.',
    },
  },
  create(context) {
    return vueUtils.defineTemplateBodyVisitor(context, {
      "VElement[rawName='button']"(node) {
        const attributes = node.startTag?.attributes ?? []
        const hasFcButtonClass = attributes.some((attr) => {
          if (attr.key?.name !== 'class' || attr.value?.value === undefined) {
            return false
          }
          return FC_BUTTON_CLASS_RE.test(attr.value.value)
        })
        if (hasFcButtonClass) return
        context.report({ node, messageId: 'noFcButton' })
      },
    })
  },
}

export default {
  meta: { name: 'eslint-plugin-fc', version: '1.0.0' },
  rules: {
    'require-fc-class': requireFcClassRule,
    'prefer-fc-button': preferFcButtonRule,
  },
  restrictedSyntax,
}
