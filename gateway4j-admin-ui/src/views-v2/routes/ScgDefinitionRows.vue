<script setup lang="ts">
/**
 * S13-U2：ScgDefinitionRows —— 「定义串行编辑」小组件（谓词区 / 过滤器区共用）。
 *
 * 从 ScgRoutesForm.vue 抽出：行数组 + 前缀 testid + 增删上下移。行编辑本票仍是
 * 裸文本行（每行一个定义串如 `Path=/api/**`）；S13-U4 将替换本组件内部实现为
 * 类型化的谓词/过滤器行 —— 只换内部实现，接口（下方契约）与 DOM 形态不动。
 *
 * ══ 行操作归属（票面裁决的「最不易出错」方案）══
 * 行操作（增删上下移）由组件直接改共享的行数组（defineModel 拿到父层同一 reactive
 * 引用，就地 push/splice）：路由列表由父层管理，行数组生命周期与所在路由一致，
 * 就地改可避免事件往返与「先删后移」的索引漂移。文本编辑同理（就地写 rows[i]）。
 *
 * ══ 接口契约（U4 不得破坏）══
 * v-model:rows: string[] —— 行数组（与父层共享引用；行序 = 提交序/执行序）
 * testid 前缀五件套（与既有 ScgRoutesForm DOM 契约逐字对齐；词序是历史既定的
 * `<kind>-<ri>-<i>`，删除钮是 `scg-rm-<kind>-<ri>-<i>`，故拆成独立前缀而非一个）：
 *   inputTestidPrefix   输入框   `${p}-${i}`   （scg-pred-0 → scg-pred-0-1）
 *   rowTestidPrefix     行根     `${p}-${i}`   （scg-pred-row-0 → scg-pred-row-0-1）
 *   upTestidPrefix      上移钮   `${p}-${i}`   （scg-pred-up-0 → scg-pred-up-0-1）
 *   downTestidPrefix    下移钮   `${p}-${i}`   （scg-pred-down-0 → …）
 *   removeTestidPrefix  删除钮   `${p}-${i}`   （scg-rm-pred-0 → scg-rm-pred-0-1）
 * addTestid           添加按钮 testid（scg-add-pred-0）
 * title/addLabel/placeholder/ariaLabel/removeTitle  文案全走 props（组件不做 i18n，
 *                 文案决策留在父层；上移/下移 title 亦走 props：moveUpTitle/moveDownTitle）
 * sectionHint     区标题旁说明（S13-U2 票面第 4 条，恒显）
 * hint            行前提示（仅行存在时渲染 —— 沿用 predOrderHint 既有行为）
 */
import { FcButton, FcIcon, FcInput } from '@/components'

const rows = defineModel<string[]>('rows', { required: true })

defineProps<{
  inputTestidPrefix: string
  rowTestidPrefix: string
  upTestidPrefix: string
  downTestidPrefix: string
  removeTestidPrefix: string
  addTestid: string
  title: string
  addLabel: string
  placeholder: string
  ariaLabel: string
  removeTitle: string
  moveUpTitle: string
  moveDownTitle: string
  sectionHint?: string
  hint?: string
}>()

/* ── 行操作（就地改共享数组）────────────────────────────────────────────── */
function addRow() {
  rows.value.push('')
}
function removeRow(index: number) {
  rows.value.splice(index, 1)
}
function moveRow(index: number, delta: number) {
  const list = rows.value
  const next = index + delta
  if (next < 0 || next >= list.length) return
  const [row] = list.splice(index, 1)
  list.splice(next, 0, row)
}
</script>

<template>
  <div class="scg-rows">
    <div class="scg-rows-head">
      <span class="scg-label">{{ title }}</span>
      <span v-if="sectionHint" class="scg-sec-hint">{{ sectionHint }}</span>
      <FcButton variant="secondary" size="sm" :data-testid="addTestid" @click="addRow">
        <FcIcon name="ri-add-line" :size="13" />
        <span>{{ addLabel }}</span>
      </FcButton>
    </div>
    <p v-if="hint && rows.length > 0" class="scg-hint">{{ hint }}</p>
    <div
      v-for="(row, ri) in rows"
      :key="ri"
      class="scg-row"
      :data-testid="`${rowTestidPrefix}-${ri}`"
    >
      <span class="scg-row-no">{{ ri + 1 }}</span>
      <FcInput
        v-model="rows[ri]"
        class="is-grow"
        :placeholder="placeholder"
        :aria-label="ariaLabel"
        :data-testid="`${inputTestidPrefix}-${ri}`"
      />
      <div class="scg-row-ops">
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${upTestidPrefix}-${ri}`"
          :disabled="ri === 0"
          :title="moveUpTitle"
          @click="moveRow(ri, -1)"
        >
          <FcIcon name="ri-arrow-up-line" :size="14" />
        </button>
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${downTestidPrefix}-${ri}`"
          :disabled="ri === rows.length - 1"
          :title="moveDownTitle"
          @click="moveRow(ri, 1)"
        >
          <FcIcon name="ri-arrow-down-line" :size="14" />
        </button>
        <button
          type="button"
          class="scg-icon-btn"
          :data-testid="`${removeTestidPrefix}-${ri}`"
          :title="removeTitle"
          @click="removeRow(ri)"
        >
          <FcIcon name="ri-close-line" :size="14" />
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
/* 自 ScgRoutesForm.vue 抽出（间距原样：外层卡片 gap 8px，组内同级 gap 8px） */
.scg-rows {
  display: flex;
  flex-direction: column;
  gap: 8px;
}

.scg-rows-head {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 8px;
  margin-top: 4px;
}

.scg-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.scg-sec-hint {
  flex: 1;
  min-width: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

.is-grow {
  flex: 1;
  min-width: 0;
}

.scg-row {
  display: flex;
  align-items: center;
  gap: 8px;
  padding: 4px 0;
  border-bottom: 1px solid var(--app-border-light);
}

.scg-row-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 18px;
  height: 18px;
  font-size: 11px;
  color: var(--app-text-tertiary);
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-chip);
}

.scg-row-ops {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  flex-shrink: 0;
}

.scg-icon-btn {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 26px;
  height: 26px;
  color: var(--app-text-tertiary);
  background: transparent;
  border: 1px solid var(--app-border-light);
  border-radius: var(--app-radius-sm);
  cursor: pointer;
}

.scg-icon-btn:hover:not(:disabled) {
  color: var(--app-color-danger-text-on-tint);
  border-color: var(--app-color-danger);
}

.scg-icon-btn:disabled {
  opacity: 0.4;
  cursor: not-allowed;
}

.scg-hint {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-tertiary);
}
</style>
