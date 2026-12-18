<template>
  <div class="auth-page login-page">
    <div class="login-corner">
      <FcThemeSwitcher :locales="localeOptions" :locale="currentLocale" @update:locale="onLocaleChange" />
    </div>
    <div class="login-card">
      <div class="brand-area">
        <h1 class="brand-title">{{ t('app.shortTitle') }}</h1>
        <p class="brand-subtitle">{{ t('auth.brandSubtitle') }}</p>
      </div>

      <div class="form-area">
        <h2 class="form-title">{{ t('auth.welcomeBack') }}</h2>
        <p class="form-subtitle">{{ t('auth.loginToContinue') }}</p>

        <!-- S13-U1：被登出可见提示（http.ts 登出前置 sessionStorage 旗标，挂载消费、用后即清） -->
        <el-alert
          v-if="kicked"
          type="warning"
          :closable="false"
          show-icon
          role="alert"
          data-testid="auth-kicked"
          style="margin-bottom: 16px"
        >
          {{ t('auth.sessionExpired') }}
        </el-alert>

        <el-form
          :model="form"
          :rules="rules"
          label-width="0"
          size="large"
          @keydown.enter.prevent="submit"
          @submit.prevent="submit"
        >
          <el-form-item class="fc-form-item" prop="username">
            <el-input v-model="form.username" class="fc-input" :placeholder="t('auth.username')" :prefix-icon="User" size="large" clearable maxlength="50" />
          </el-form-item>

          <el-form-item class="fc-form-item" prop="password">
            <el-input
              v-model="form.password"
              class="fc-input"
              type="password"
              :placeholder="t('auth.password')"
              :prefix-icon="Lock"
              size="large"
              show-password
            />
          </el-form-item>

          <div class="remember-row">
            <el-checkbox v-model="remember" :label="t('auth.remember')" />
          </div>

          <el-alert
            v-if="error"
            type="error"
            :closable="false"
            show-icon
            role="alert"
            style="margin-bottom: 16px"
          >
            {{ error }}
          </el-alert>

          <el-form-item class="fc-form-item">
            <FcButton
              variant="primary"
              size="lg"
              block
              :loading="loading"
              class="submit-btn"
              @click="submit"
            >
              {{ t('auth.submit') }}
            </FcButton>
          </el-form-item>
        </el-form>
      </div>

      <div class="footer">{{ t('app.title') }}</div>
    </div>
  </div>
</template>

<script setup lang="ts">
import { computed, onMounted, ref } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useI18n } from 'vue-i18n'
import { User, Lock } from '@element-plus/icons-vue'
import { FcButton, FcThemeSwitcher } from '@/components/sdk'
import { useAuthStore } from '@/store/auth'
import { KICKED_KEY } from '@/api/http'

defineOptions({ name: 'LoginPage' })

const { t, locale } = useI18n()
const router = useRouter()
const route = useRoute()
const auth = useAuthStore()

const localeOptions = [
  { id: 'zh-CN', name: '中文' },
  { id: 'en-US', name: 'English' }
]
const currentLocale = computed(() => String(locale.value || 'zh-CN'))
function onLocaleChange(lang: string): void {
  const next = lang === 'en-US' ? 'en-US' : 'zh-CN'
  locale.value = next
  try {
    localStorage.setItem('gw4j_lang', next)
  } catch { /* ignore */ }
}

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

<style scoped lang="scss">
.auth-page {
  position: relative;
  box-sizing: border-box;
  min-height: 100vh;
  display: flex;
  align-items: center;
  justify-content: center;
  padding: 20px;
  background: linear-gradient(
    135deg,
    color-mix(in srgb, var(--app-primary) 10%, var(--app-bg-page)) 0%,
    var(--app-bg-page) 100%
  );
}

.login-corner {
  position: absolute;
  top: 16px;
  right: 20px;
}

.login-card {
  width: 420px;
  max-width: 100%;
  box-sizing: border-box;
  background: var(--app-bg-card);
  border-radius: var(--app-radius-card, 16px);
  padding: 40px 36px 28px;
  box-shadow: var(--app-shadow-lg, 0 10px 40px rgba(15, 23, 42, 0.08));
}

.brand-area {
  text-align: center;
  margin-bottom: 32px;
}

.brand-title {
  margin: 0 0 6px;
  font-size: 22px;
  font-weight: 700;
  color: var(--app-primary);
  letter-spacing: 0.5px;
}

.brand-subtitle {
  margin: 0;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.form-area {
  margin-bottom: 16px;
}

.form-title {
  margin: 0 0 4px;
  font-size: 20px;
  font-weight: 600;
  color: var(--app-text-primary);
}

.form-subtitle {
  margin: 0 0 24px;
  font-size: 13px;
  color: var(--app-text-secondary);
}

.remember-row {
  display: flex;
  align-items: center;
  margin: -4px 0 16px;
}

.submit-btn {
  width: 100%;
  font-weight: 600;
  letter-spacing: 2px;
}

.footer {
  margin-top: 12px;
  text-align: center;
  font-size: 12px;
  color: var(--app-text-tertiary);
}

@media (max-width: 480px) {
  .login-card {
    padding: 32px 24px 20px;
    border-radius: 12px;
  }
  .brand-title { font-size: 20px; }
  .form-title { font-size: 18px; }
}
</style>
