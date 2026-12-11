<template>
  <!-- S27-X1: config sync chip, moved out of TopologyToolbar to the map card header
       (user ruling: the toolbar stays on one line in every sync state). Markup / states /
       testids are byte-for-byte the toolbar's old chip — polling「同步中」/ synced「已生效」/
       delayed「同步延迟」+ retry. -->
  <span
    v-if="syncPhase !== 'idle'"
    class="rt-sync"
    :class="`is-${syncPhase}`"
    :data-phase="syncPhase"
    data-testid="rt-sync-chip"
    role="status"
  >
    <FcIcon :name="syncIcon" :size="12" />
    <span>{{ syncLabel }}</span>
    <FcButton
      v-if="syncPhase === 'delayed'"
      class="rt-sync-retry"
      variant="text"
      size="sm"
      data-testid="rt-sync-retry"
      @click="sync.retry()"
    >
      {{ t('v2.routeToolbar.syncRetry') }}
    </FcButton>
  </span>
</template>

<script setup lang="ts">
defineOptions({ name: 'V2RouteSyncStatusChip' })
/**
 * S27-X1：路由拓扑页「配置同步」chip（自 TopologyToolbar 迁出的独立组件，放地图卡卡头右端）。
 * 内部 usePublishSync 挂载即 start()（列表页 OPT-6 同口径；S27-X1 起它是本页【唯一】实例，
 * 别在页面/工具条里再起第二个）；delayed 出重试钮（restartSync 同口径）。
 * 三态与迁移前完全一致；testid 不变（rt-sync-chip / rt-sync-retry，E2E 钉与核验脚本依赖）；
 * i18n 复用 v2.routeToolbar.sync* 既有 key，零新增。
 * props / emits: 无
 * expose: restartSync()（页面发布类动作成功后经 ref 调用，重启一轮同步轮询）
 */
import { computed, onMounted } from 'vue'
import { useI18n } from 'vue-i18n'
import { FcButton, FcIcon } from '@/components'
import { usePublishSync } from '@/composables/usePublishSync'

const { t } = useI18n()

// 一个组件实例一个轮询——usePublishSync 铁律；挂载即 start()，页面恰一枚（本组件）
const sync = usePublishSync()
onMounted(() => sync.start())

// 发布类动作成功后由页面经 ref 调用 restartSync：重启一轮同步轮询（列表页批量发布收尾同口径）
defineExpose({ restartSync: () => sync.start() })

const syncPhase = computed(() => sync.phase.value)

const syncLabel = computed(() => {
  switch (syncPhase.value) {
    case 'polling': return t('v2.routeToolbar.syncSyncing')
    case 'synced': return t('v2.routeToolbar.syncSynced')
    case 'delayed': return t('v2.routeToolbar.syncDelayed')
    default: return ''
  }
})

const syncIcon = computed(() => {
  switch (syncPhase.value) {
    case 'synced': return 'ri-check-line'
    case 'delayed': return 'ri-error-warning-line'
    default: return 'ri-time-line'
  }
})
</script>

<style scoped lang="scss">
/* Config sync chip: three phase tints, same recipe as the list page chip
   (styles moved verbatim from TopologyToolbar.vue, S27-X1) */
.rt-sync {
  display: inline-flex;
  align-items: center;
  flex: none;
  gap: 6px;
  padding: 3px 10px;
  font-size: 12px;
  border-radius: var(--app-radius-full);
  border: 1px solid transparent;
  white-space: nowrap;

  &.is-polling { color: var(--app-accent-text-on-tint); background: color-mix(in srgb, var(--app-primary) 12%, transparent); border-color: color-mix(in srgb, var(--app-primary) 30%, transparent); }
  &.is-synced { color: var(--app-color-success-text-on-tint); background: color-mix(in srgb, var(--app-color-success) 12%, transparent); border-color: color-mix(in srgb, var(--app-color-success) 30%, transparent); }
  &.is-delayed { color: var(--app-color-warning-text-on-tint); background: color-mix(in srgb, var(--app-color-warning) 12%, transparent); border-color: color-mix(in srgb, var(--app-color-warning) 30%, transparent); }
}

/* S27-X1-F（评审收尾）：卡头高度必须三态一致（用户口径「不让地图跳」）。真浏览器实测：品牌层
   html[data-brand] .el-button 的 min-height:32px（_apple.scss HIG 触达高，该层注释明说「压过
   scoped CSS」，特异性 (0,2,1)）把重试钮钳到 32px → delayed chip 25→40px → 卡头 50→65px、
   下方整体 +15px 位移。这里 .rt-sync .rt-sync-retry 提一级特异性（scoped 后 (0,3,0)）+
   min-height:0 + height:17px（= chip 内容行高，icon 12 / 文案 17）→ delayed chip 恒 25px，
   卡头三态 Δ=0；重试钮仍是完整可点的文字钮（12px 字 + 6px 水平内边距，全品牌统一生效）。 */
.rt-sync .rt-sync-retry { min-height: 0; height: 17px; padding: 0 6px; }
</style>
