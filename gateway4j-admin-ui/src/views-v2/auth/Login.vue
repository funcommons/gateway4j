<template>
  <div class="auth-page">
    <FcSectionCard width="420" class="auth-card">
      <h2 class="title">{{ t('auth.title') }}</h2>
      <p class="subtitle">{{ t('auth.welcome') }}</p>
      <!-- S13-U1：被登出可见提示（http.ts 登出前置 sessionStorage 旗标，挂载消费、用后即清） -->
      <p v-if="kicked" class="auth-error" data-testid="auth-kicked" role="alert">{{ t('auth.sessionExpired') }}</p>
      <el-form :model="form" :rules="rules" label-width="0" size="large" @keydown.enter.prevent="submit">
        <FcFormItem prop="username">
          <FcInput v-model="form.username" :placeholder="t('auth.username')" clearable maxlength="50">
            <template #prefix><FcIcon><EpIconUser /></FcIcon></template>
          </FcInput>
        </FcFormItem>
        <FcFormItem prop="password">
          <FcInput v-model="form.password" type="password" :placeholder="t('auth.password')" show-password>
            <template #prefix><FcIcon><EpIconLock /></FcIcon></template>
          </FcInput>
        </FcFormItem>
        <FcFormItem>
          <div class="remember-row">
            <FcCheckbox v-model="remember" :label="t('auth.remember')" />
          </div>
        </FcFormItem>
        <FcFormItem>
          <FcButton variant="primary" :loading="loading" @click="submit" style="width: 100%">
            {{ t('auth.submit') }}
          </FcButton>
        </FcFormItem>
      </el-form>
      <p v-if="error" class="auth-error">{{ error }}</p>
    </FcSectionCard>
  </div>
</template>

<script setup lang="ts">
import { onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { FcSectionCard, FcFormItem, FcInput, FcButton, FcIcon, FcCheckbox } from '@/components'
import { useAuthStore } from '@/store/auth'
import { KICKED_KEY } from '@/api/http'

const { t } = useI18n()
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const form = ref({ username: '', password: '' })
const remember = ref(true)
const loading = ref(false)
const error = ref('')

// S13-U1：被登出可见提示。http.ts 刷新重试耗尽/确定性失败登出时（不在 /login）置
// sessionStorage KICKED_KEY；这里消费成一行行内提示并立即清除（刷新不再复活）。
const kicked = ref(false)
onMounted(() => {
  try {
    if (sessionStorage.getItem(KICKED_KEY) === '1') {
      sessionStorage.removeItem(KICKED_KEY)
      kicked.value = true
    }
  } catch { /* 隐私模式等场景静默 */ }
})

const rules = {
  username: [{ required: true, message: () => t('auth.username'), trigger: 'blur' }],
  password: [{ required: true, message: () => t('auth.password'), trigger: 'blur' }]
}

async function submit() {
  // Trim username to reject whitespace-only inputs. Password is NOT trimmed
  // for submission because passwords can legitimately contain leading/trailing
  // spaces, but we DO trim for the empty-check so all-whitespace passwords
  // are rejected as "empty".
  const username = (form.value.username || '').trim()
  const password = form.value.password || ''
  if (!username || !password.trim()) {
    error.value = t('auth.usernamePasswordRequired')
    return
  }
  error.value = ''
  loading.value = true
  try {
    await auth.doLogin(username, password, remember.value)
    const redirect = (route.query.redirect as string) || '/v2/routes/topology'
    await router.push(redirect.startsWith('/') && !redirect.startsWith('//') ? redirect : '/v2/routes/topology')
  } catch (e: any) {
    error.value = e?.message || t('common.loginFailed')
  } finally {
    loading.value = false
  }
}
</script>

<style scoped>
.auth-page {
  /* S27-FV-X2：border-box —— content-box 会把上下 24px padding 排在 100vh 之外
   * （900+48=948），登录卡整体偏下 24px 且页面凭空多 48px 纵向滚动。 */
  box-sizing: border-box;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 24px;
  background: var(--app-bg-page);
}
.auth-card {
  max-width: 100%;
}
.title {
  margin: 0 0 4px;
  font-size: 22px;
  font-weight: 600;
  color: var(--app-text);
}
.subtitle {
  margin: 0 0 24px;
  color: var(--app-text-secondary);
  font-size: 13px;
}
.auth-error {
  color: var(--app-danger);
  font-size: 13px;
  text-align: center;
  margin-top: 12px;
}
.remember-row { display: flex; align-items: center; }
</style>
