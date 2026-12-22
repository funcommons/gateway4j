# 复测业务线 06：插件管理与旁路规则（2026-12-22-01）

- 本轮：3 例 · PASS 3 · FAIL 0 · BLOCKED 0
- 上一轮缺陷复核：3/3 已修复

## 上一轮缺陷复核

| 缺陷 | 级别 | 上轮问题 | 复测结论 | 复测用例 | 说明 |
|---|---|---|---|---|---|
| 06-D-01 | P2 | 共享段插件选择器仅列出内置目录，自定义（GROOVY 等）插件无法加入共享段 | ✅ 已修复 | R6-02 |  |
| 06-D-02 | P2 | 插件列表组合筛选丢失 keyword 条件：输入框仍显示关键词但请求未携带，结果与界面不一致 | ✅ 已修复 | R6-01 |  |
| 06-D-03 | P3 | 状态筛选「已卸载」恒为空，选项语义与后端数据/接口不匹配 | ✅ 已修复 | R6-01 |  |

**06-D-01 证据（FIXED）**

![06-D-01](evidence/06-plugins-bypass/R6-02-picker-custom-plugin.png)

![06-D-01](evidence/06-plugins-bypass/R6-02-shared-bound.png)

**06-D-02 证据（FIXED）**

![06-D-02](evidence/06-plugins-bypass/R6-01-combo-filter.png)

**06-D-03 证据（FIXED）**

![06-D-03](evidence/06-plugins-bypass/R6-01-combo-filter.png)

## 复测用例结果

| 用例 | 名称 | 结果 | 耗时 | 说明 |
|---|---|---|---:|---|
| R6-01 | 插件列表组合筛选保留 keyword + 移除已卸载选项 | ✅ PASS | 2.1s | 状态筛选项=["全部","已启用","已停用"]；组合筛选 rows=["plg-row--21"] query=page=1&page_size=20&keyword=watermark&placement=ROUTE |
| R6-02 | 共享段选择器包含自定义 Groovy 插件（可添加/移除） | ✅ PASS | 2.9s | 选择器搜索 reg22_plg_mxy6iraf 出现 GROOVY 自定义插件；添加产生 binding 45，移除后软删 |
| R6-03 | 自定义插件编辑器与旁路编辑器渲染回归 | ✅ PASS | 1.2s | 插件编辑器加载正常，bypass-rules-editor 可见（33 字符） |

## 截图证据（通过=关键图；失败=完整证据）

**R6-01 插件列表组合筛选保留 keyword + 移除已卸载选项（PASS）**

![R6-01](evidence/06-plugins-bypass/R6-01-combo-filter.png)

**R6-02 共享段选择器包含自定义 Groovy 插件（可添加/移除）（PASS）**

![R6-02](evidence/06-plugins-bypass/R6-02-picker-custom-plugin.png)

**R6-03 自定义插件编辑器与旁路编辑器渲染回归（PASS）**

![R6-03](evidence/06-plugins-bypass/R6-03-plugin-editor-bypass.png)
