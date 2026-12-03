<template>
  <div class="rb-root">
    <!-- 1. create snapshot: archive all current routes; receipt shows #id (N routes) -->
    <div class="rb-row">
      <FcButton
        data-testid="imp-snapshot-create-btn"
        :loading="creating"
        @click="onCreateSnapshot"
      >
        {{ t('v2.importExport.rollbackCreateSnapshot') }}
      </FcButton>
      <span v-if="createdNote" class="rb-created" data-testid="imp-snapshot-created">
        <i class="ri-camera-lens-line" aria-hidden="true"></i>
        {{ createdNote }}
      </span>
    </div>

    <!-- 2. snapshot id + preview (dry_run=true is read-only, writes nothing) -->
    <div class="rb-row rb-row--fields">
      <label class="rb-field">
        <span class="rb-field-label">{{ t('v2.importExport.rollbackSnapshotIdLabel') }}</span>
        <FcInput
          v-model="snapshotId"
          data-testid="imp-rollback-id-input"
          :placeholder="t('v2.importExport.rollbackSnapshotIdPlaceholder')"
          clearable
        />
      </label>
      <FcButton
        type="primary"
        data-testid="imp-rollback-preview-btn"
        :loading="previewing"
        :disabled="!snapshotId.trim()"
        @click="onPreview"
      >
        {{ t('v2.importExport.rollbackPreviewBtn') }}
      </FcButton>
    </div>

    <!-- Panel-level error bar: preview / create / execute failures land here;
         rate-limit errors come with the shared-quota hint -->
    <div v-if="panelError" class="rb-error" role="alert" data-testid="imp-rollback-error">
      <i class="ri-error-warning-line" aria-hidden="true"></i>
      <span>{{ panelError }}</span>
      <span v-if="rateLimited" class="rb-quota" data-testid="imp-rollback-rate-limit-hint">
        {{ t('v2.importExport.rollbackRateLimitHint') }}
      </span>
    </div>

    <!-- Preview panel: big-number counts + color-coded diff columns; rendered only
         after a successful preview (a failure never leaves stale data behind) -->
    <div v-if="preview" class="rb-preview" data-testid="imp-rollback-preview">
      <p class="rb-meta" data-testid="imp-rollback-snapshot-meta">{{ snapshotMeta }}</p>
      <p class="rb-summary" data-testid="imp-rollback-summary">{{ summaryText }}</p>
      <div class="rb-stats">
        <div class="rb-stat" data-testid="imp-rollback-current-count">
          <span class="rb-num">{{ currentCount }}</span>
          <span class="rb-cap">{{ t('v2.importExport.rollbackCurrentCap') }}</span>
        </div>
        <span class="rb-arrow"><i class="ri-arrow-right-line" aria-hidden="true"></i></span>
        <div class="rb-stat is-ok" data-testid="imp-rollback-restore-count">
          <span class="rb-num">{{ restoreCount }}</span>
          <span class="rb-cap">{{ t('v2.importExport.rollbackRestoreCap') }}</span>
        </div>
        <div class="rb-stat is-danger" data-testid="imp-rollback-will-delete-count">
          <span class="rb-num">{{ purgeCount }}</span>
          <span class="rb-cap">{{ t('v2.importExport.rollbackDeleteCap') }}</span>
        </div>
      </div>
      <p class="rb-purge" data-testid="imp-rollback-purge-detail">{{ purgeDetail }}</p>
      <div class="rb-cols">
        <div class="rb-col is-add" data-testid="imp-rollback-col-add">
          <span class="rb-col-num" data-testid="imp-rollback-add-count">{{ addCount }}</span>
          <span class="rb-col-title">{{ t('v2.importExport.rollbackColAdd') }}</span>
          <ul v-if="addNames.length > 0" class="rb-names" data-testid="imp-rollback-add-names">
            <li v-for="n in addNames" :key="n">{{ n }}</li>
          </ul>
          <p v-if="addMore > 0" class="rb-more" data-testid="imp-rollback-add-more">
            {{ t('v2.importExport.rollbackMoreNames', { n: addMore }) }}
          </p>
        </div>
        <div class="rb-col is-same" data-testid="imp-rollback-col-unchanged">
          <span class="rb-col-num" data-testid="imp-rollback-unchanged-count">{{ unchangedCount }}</span>
          <span class="rb-col-title">{{ t('v2.importExport.rollbackColUnchanged') }}</span>
          <ul v-if="unchangedNames.length > 0" class="rb-names" data-testid="imp-rollback-unchanged-names">
            <li v-for="n in unchangedNames" :key="n">{{ n }}</li>
          </ul>
          <p v-if="unchangedMore > 0" class="rb-more" data-testid="imp-rollback-unchanged-more">
            {{ t('v2.importExport.rollbackMoreNames', { n: unchangedMore }) }}
          </p>
        </div>
        <div class="rb-col is-del" data-testid="imp-rollback-col-delete">
          <span class="rb-col-num" data-testid="imp-rollback-delete-count">{{ loseCount }}</span>
          <span class="rb-col-title">{{ t('v2.importExport.rollbackColLose') }}</span>
          <!-- Distinct from the "will delete" big-number tile (will_delete.routes,
               purge-and-reload total): this column is the diff-scoped list of routes
               that exist now but are absent from the snapshot = truly lost -->
          <span class="rb-col-hint" data-testid="imp-rollback-delete-hint">
            {{ t('v2.importExport.rollbackColLoseHint') }}
          </span>
          <ul v-if="deleteNames.length > 0" class="rb-names" data-testid="imp-rollback-delete-names">
            <li v-for="n in deleteNames" :key="n">{{ n }}</li>
          </ul>
          <p v-if="deleteMore > 0" class="rb-more" data-testid="imp-rollback-delete-more">
            {{ t('v2.importExport.rollbackMoreNames', { n: deleteMore }) }}
          </p>
        </div>
      </div>
      <div class="rb-row rb-row--exec">
        <FcButton type="danger" data-testid="imp-rollback-exec-btn" @click="openConfirm">
          {{ t('v2.importExport.rollbackExecBtn') }}
        </FcButton>
        <span class="rb-quota" data-testid="imp-rollback-quota-note">
          <i class="ri-timer-flash-line" aria-hidden="true"></i>
          {{ t('v2.importExport.rollbackQuotaNote') }}
        </span>
      </div>
    </div>

    <!-- 3. confirm dialog: the full snapshot id must be typed before executing
         (frontend mirror of the backend 10100 confirm guard) -->
    <FcDialog
      v-model:open="confirmOpen"
      :title="t('v2.importExport.rollbackConfirmTitle')"
      :width="460"
      :draggable="false"
    >
      <div v-if="confirmOpen" data-testid="imp-rollback-confirm-dialog">
        <div class="rb-danger-note" data-testid="imp-rollback-danger-note">
          <i class="ri-alarm-warning-line" aria-hidden="true"></i>
          <span>{{ dangerNote }}</span>
        </div>
        <label class="rb-field">
          <span class="rb-field-label">{{ confirmInputLabel }}</span>
          <FcInput
            v-model="confirmText"
            data-testid="imp-rollback-confirm-input"
            :placeholder="confirmTarget"
          />
        </label>
      </div>
      <template #footer>
        <div class="rb-dialog-footer">
          <FcButton data-testid="imp-rollback-cancel-btn" @click="closeConfirm">
            {{ t('v2.importExport.rollbackCancel') }}
          </FcButton>
          <FcButton
            type="danger"
            data-testid="imp-rollback-confirm-exec-btn"
            :loading="executing"
            :disabled="!canConfirm"
            @click="onExecute"
          >
            {{ t('v2.importExport.rollbackExecBtn') }}
          </FcButton>
        </div>
      </template>
    </FcDialog>
  </div>
</template>

<script setup lang="ts">
/**
 * ImportRollbackPanel — 快照与回滚面板（S18-U1，契约 §16.1；宿主 = ImportExport.vue
 * 第 4 个 Tab「快照与回滚」，canEdit('route') 门控由父页完成）。
 *
 * 后端事实（S18-B5，RouteController :550-572 + ImportSnapshotService）：
 *  - 创建快照 POST /v1/routes/import/snapshot → 裸对象 {snapshot_id, route_count}；
 *  - 预览 POST /v1/routes/import/rollback {snapshot_id, dry_run:true} → 裸对象
 *    {snapshot, current_counts, will_delete, will_restore, diff}，只读不写；
 *  - 真回滚 {snapshot_id, confirm_snapshot_id} → 事务内硬删清空六表后按快照重建，
 *    不可撤销；confirm 不等 → 10100；预览与执行共用 2/min/IP 额度（超额 10500）；
 *    快照不存在 → 10615。
 *
 * UX 口径（管理端体验标准：直观 / 方便 / 可视化 / 免文档）：
 *  - 计数用大数字（当前 N → 恢复为 M / 将删除 X），差异三栏着色（新增绿 / 不变灰 /
 *    丢失红），名字名单截前 8 个 + 「还有 N 个未列出」（计数永远是全量）；
 *  - 「将删除」语义两处必分清（U1 实播打回项）：大数字/摘要/危险文案用
 *    will_delete.routes（回滚清空重灌的当前全部路由，三处同源恒一致）；
 *    差异列「将丢失」用 diff.to_delete_count（当前有、快照没有 = 真正会丢失），列下
 *    附小字「当前有、快照没有」防混读；
 *  - 危险操作要像危险的：执行入口 type=danger + FcDialog 确认框要求输入完整快照 id
 *    （输入不等 → 执行钮禁用，与后端 confirm 护栏同一口径的前端前置）；
 *  - 失败显式报错并给下一步：预览失败清空面板不残留旧数据；限流附共用额度提示；
 *  - 签名强制（S18-B4）与本面板无关：浏览器端不持有签名密钥，指路提示在导入 Tab
 *    （imp-signature-hint，父页 ImportExport.vue）。
 *
 * 数字字段多为字符串（framework4j Long→String 契约）→ 展示层一律 num() 归一。
 */
import { computed, ref } from 'vue'
import { useI18n } from 'vue-i18n'
import { createImportSnapshot, rollbackPreview, rollbackImport } from '@/api/routes'
import type { RollbackPreview } from '@/api/routes'
import { BusinessError, ERR_RATE_LIMITED } from '@/api/http'
import { FcButton, FcDialog, FcInput, toast } from '@/components'

const emit = defineEmits<{ 'rolled-back': [] }>()
const { t } = useI18n()

// ── 状态 ────────────────────────────────────────────────────────────────
const creating = ref(false)
const createdNote = ref('')
const snapshotId = ref('')
const previewing = ref(false)
/** 只在预览成功后非空；任何失败置空（不残留旧数据） */
const preview = ref<RollbackPreview | null>(null)
const panelError = ref('')
const rateLimited = ref(false)
const confirmOpen = ref(false)
const confirmText = ref('')
const executing = ref(false)

/** framework4j Long→String 契约：计数可能以字符串到达，统一 Number() 归一 */
function num(v: unknown): number {
  const n = Number(v)
  return Number.isFinite(n) ? n : 0
}

// ── 预览派生 ────────────────────────────────────────────────────────────
const currentCount = computed(() => num(preview.value?.current_counts?.routes))
const restoreCount = computed(() => num(preview.value?.will_restore?.routes))
/** 「将删除」大数字与危险文案/摘要行的同一真相源：回滚会清空重灌的当前全部路由
 *  （will_delete.routes）。实播钉：will_delete.routes=7 而 diff.to_delete_count=0 ——
 *  两键语义不同，不得混用（U1 实播打回项）。 */
const purgeCount = computed(() => num(preview.value?.will_delete?.routes))
/** 差异「将丢失」列：当前有、快照没有 = 真正会丢失的名单与计数（diff.to_delete_count） */
const loseCount = computed(() => num(preview.value?.diff?.to_delete_count))
const addCount = computed(() => num(preview.value?.diff?.to_add_count))
const unchangedCount = computed(() => num(preview.value?.diff?.unchanged_count))

/** 名单展示上限（后端 diff.*_count 是全量真相，名单本身另封顶 200） */
const NAME_CAP = 8
const addNames = computed(() => (preview.value?.diff?.to_add ?? []).slice(0, NAME_CAP))
const unchangedNames = computed(() => (preview.value?.diff?.unchanged ?? []).slice(0, NAME_CAP))
const deleteNames = computed(() => (preview.value?.diff?.to_delete ?? []).slice(0, NAME_CAP))
const addMore = computed(() => Math.max(0, addCount.value - addNames.value.length))
const unchangedMore = computed(() => Math.max(0, unchangedCount.value - unchangedNames.value.length))
const deleteMore = computed(() => Math.max(0, loseCount.value - deleteNames.value.length))

function formatCreated(v: unknown): string {
  if (v == null || v === '') return '—'
  const asNum = Number(v)
  if (v !== '' && Number.isFinite(asNum)) return new Date(asNum).toLocaleString()
  const d = new Date(String(v))
  return Number.isNaN(d.getTime()) ? String(v) : d.toLocaleString()
}

const snapshotMeta = computed(() => {
  const p = preview.value
  if (!p) return ''
  return t('v2.importExport.rollbackSnapshotMeta', {
    id: p.snapshot?.snapshot_id ?? '',
    count: num(p.snapshot?.route_count),
    created: formatCreated(p.snapshot?.created_at)
  })
})

const summaryText = computed(() => {
  if (!preview.value) return ''
  // 「将删除 X 条」与大数字/危险文案同源（will_delete.routes），非 diff.to_delete_count
  return `${t('v2.importExport.rollbackSummaryLine', { current: currentCount.value, restore: restoreCount.value })}；${t('v2.importExport.rollbackDeleteLine', { count: purgeCount.value })}`
})

const purgeDetail = computed(() => {
  const w = preview.value?.will_delete
  if (!w) return ''
  return t('v2.importExport.rollbackPurgeDetail', {
    conditions: num(w.conditions),
    bindings: num(w.bindings),
    canvases: num(w.canvases),
    scg: num(w.scg_definitions)
  })
})

// ── 确认框派生 ──────────────────────────────────────────────────────────
/** 待确认目标：优先快照响应里的 id，兜底输入框文本 */
const confirmTarget = computed(() =>
  String(preview.value?.snapshot?.snapshot_id ?? snapshotId.value).trim(),
)
const confirmInputLabel = computed(() =>
  t('v2.importExport.rollbackConfirmInputLabel', { id: confirmTarget.value }),
)
const dangerNote = computed(() =>
  t('v2.importExport.rollbackDangerNote', { current: currentCount.value, restore: restoreCount.value }),
)
// 危险文案的「删除当前 N 条」= 当前路由总数（current_counts.routes），
// 与「将删除」大数字（will_delete.routes）同源同口径，两处恒一致
/** 输入完整快照 id（trim 后全等）才能执行 */
const canConfirm = computed(() =>
  confirmTarget.value !== '' && confirmText.value.trim() === confirmTarget.value,
)

// ── 动作 ────────────────────────────────────────────────────────────────
function applyPanelError(e: unknown) {
  if (e instanceof BusinessError && e.code === ERR_RATE_LIMITED) {
    rateLimited.value = true
    panelError.value = e.message || t('v2.importExport.rollbackFailed')
    return
  }
  rateLimited.value = false
  panelError.value = (e as Error)?.message || t('v2.importExport.rollbackFailed')
}

function clearError() {
  panelError.value = ''
  rateLimited.value = false
}

async function onCreateSnapshot() {
  if (creating.value) return
  creating.value = true
  clearError()
  try {
    const res = await createImportSnapshot()
    createdNote.value = t('v2.importExport.rollbackSnapshotCreated', {
      id: res?.snapshot_id != null ? String(res.snapshot_id) : '',
      count: num(res?.route_count)
    })
  } catch (e) {
    createdNote.value = ''
    applyPanelError(e)
  } finally {
    creating.value = false
  }
}

async function onPreview() {
  if (previewing.value) return
  const id = snapshotId.value.trim()
  if (!id) return
  previewing.value = true
  clearError()
  try {
    preview.value = await rollbackPreview(id)
  } catch (e) {
    preview.value = null // 预览失败：不残留上一次的旧数据
    applyPanelError(e)
  } finally {
    previewing.value = false
  }
}

function openConfirm() {
  confirmText.value = ''
  confirmOpen.value = true
}
function closeConfirm() {
  confirmOpen.value = false
}

async function onExecute() {
  if (!canConfirm.value || executing.value) return
  executing.value = true
  clearError()
  try {
    const res = await rollbackImport(confirmTarget.value)
    confirmOpen.value = false
    preview.value = null // 回滚后预览已过期
    toast.success(t('v2.importExport.rollbackSuccess', {
      id: confirmTarget.value,
      restored: num((res as { restored?: unknown })?.restored)
    }))
    emit('rolled-back') // 父页 loadRoutes 刷新路由列表
  } catch (e) {
    // 失败关框：错误条在面板上直接可见（限流时附共用额度提示）
    confirmOpen.value = false
    applyPanelError(e)
  } finally {
    executing.value = false
  }
}
</script>

<style scoped lang="scss">
.rb-root {
  display: flex;
  flex-direction: column;
  gap: 14px;
}

.rb-row {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 12px;

  &--fields {
    align-items: flex-end;
  }

  &--exec {
    align-items: center;
    justify-content: flex-start;
    padding-top: 4px;
  }
}

.rb-field {
  display: flex;
  flex-direction: column;
  gap: 4px;
  min-width: 220px;
}

.rb-field-label {
  font-size: 12px;
  color: var(--app-text-secondary);
}

.rb-created {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  padding: 6px 12px;
  border-radius: var(--app-radius-sm);
  background: color-mix(in srgb, var(--app-success, #52c41a) 10%, transparent);
  color: var(--app-success, #52c41a);
  font-size: 13px;
  font-weight: 500;
}

.rb-error {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 8px;
  padding: 8px 12px;
  border-radius: var(--app-radius-sm);
  background: color-mix(in srgb, var(--app-danger) 8%, transparent);
  color: var(--app-danger);
  font-size: 13px;
  font-weight: 500;
}

.rb-quota {
  display: inline-flex;
  align-items: center;
  gap: 4px;
  font-size: 12px;
  font-weight: 400;
  color: var(--app-text-secondary);
}

.rb-preview {
  display: flex;
  flex-direction: column;
  gap: 12px;
  padding: 14px;
  border: 1px solid var(--app-separator);
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-muted);
}

.rb-meta,
.rb-summary,
.rb-purge {
  margin: 0;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.rb-summary {
  font-size: 14px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.rb-stats {
  display: flex;
  flex-wrap: wrap;
  align-items: center;
  gap: 16px;
}

.rb-stat {
  display: flex;
  flex-direction: column;
  gap: 2px;
  min-width: 96px;
  padding: 10px 14px;
  border-radius: var(--app-radius-sm);
  background: var(--app-bg-elevated, var(--app-bg));

  .rb-num {
    font-size: 28px;
    font-weight: 700;
    line-height: 1.1;
    color: var(--app-text-primary);
    font-variant-numeric: tabular-nums;
  }

  .rb-cap {
    font-size: 12px;
    color: var(--app-text-secondary);
  }

  &.is-ok .rb-num {
    color: var(--app-success, #52c41a);
  }

  &.is-danger {
    background: color-mix(in srgb, var(--app-danger) 8%, transparent);

    .rb-num {
      color: var(--app-danger);
    }

    .rb-cap {
      color: var(--app-danger);
    }
  }
}

.rb-arrow {
  display: inline-flex;
  color: var(--app-text-secondary);
  font-size: 18px;
}

/* 差异三栏：新增绿 / 不变灰 / 删除红 */
.rb-cols {
  display: grid;
  grid-template-columns: repeat(3, minmax(0, 1fr));
  gap: 10px;
}

.rb-col {
  display: flex;
  flex-direction: column;
  gap: 6px;
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  border: 1px solid transparent;
  font-size: 13px;

  &.is-add {
    background: color-mix(in srgb, var(--app-success, #52c41a) 7%, transparent);
    border-color: color-mix(in srgb, var(--app-success, #52c41a) 30%, transparent);

    .rb-col-num {
      color: var(--app-success, #52c41a);
    }
  }

  &.is-same {
    background: var(--app-bg-elevated, var(--app-bg));
    border-color: var(--app-separator);

    .rb-col-num {
      color: var(--app-text-secondary);
    }
  }

  &.is-del {
    background: color-mix(in srgb, var(--app-danger) 7%, transparent);
    border-color: color-mix(in srgb, var(--app-danger) 30%, transparent);

    .rb-col-num {
      color: var(--app-danger);
    }
  }
}

.rb-col-num {
  font-size: 20px;
  font-weight: 700;
  line-height: 1.2;
  font-variant-numeric: tabular-nums;
}

.rb-col-title {
  font-size: 12px;
  font-weight: 500;
  color: var(--app-text-secondary);
}

.rb-col-hint {
  font-size: 11px;
  color: var(--app-text-secondary);
}

.rb-names {
  margin: 0;
  padding-left: 18px;
  color: var(--app-text-primary);
}

.rb-more {
  margin: 0;
  font-size: 12px;
  color: var(--app-text-secondary);
}

.rb-danger-note {
  display: flex;
  align-items: flex-start;
  gap: 8px;
  margin-bottom: 12px;
  padding: 10px 12px;
  border-radius: var(--app-radius-sm);
  background: color-mix(in srgb, var(--app-danger) 8%, transparent);
  color: var(--app-danger);
  font-size: 13px;
  font-weight: 600;
  line-height: 1.5;
}

.rb-dialog-footer {
  display: flex;
  justify-content: flex-end;
  gap: 10px;
}
</style>
