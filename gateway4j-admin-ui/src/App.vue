<template>
  <el-config-provider :locale="epLocale">
    <FcThemeProvider brand="apple" theme="light" :persist="false" :locale="fcLocale">
      <router-view />
    </FcThemeProvider>
  </el-config-provider>
</template>

<script setup lang="ts">
import { computed } from 'vue'
import { useI18n } from 'vue-i18n'
import zhCn from 'element-plus/es/locale/lang/zh-cn'
import en from 'element-plus/es/locale/lang/en'
import { FcThemeProvider } from '@/components/sdk'
import { useBusinessErrorHandler } from '@/composables/useBusinessErrorHandler'

const { locale } = useI18n()
const fcLocale = computed<'zh-CN' | 'en-US'>(() => (locale.value === 'en-US' ? 'en-US' : 'zh-CN'))
const epLocale = computed(() => (fcLocale.value === 'en-US' ? en : zhCn))

useBusinessErrorHandler()
</script>
