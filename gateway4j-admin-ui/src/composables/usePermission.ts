import { useAuthStore } from '@/store/auth'

/**
 * 极简管理员模式：application.yml 配置单管理员账密，登录后拥有全部操作权限。
 */
export function usePermission() {
  const auth = useAuthStore()

  function hasPermission(_code?: string): boolean {
    return auth.isLogin
  }

  function hasAnyPermission(..._codes: string[]): boolean {
    return auth.isLogin
  }

  function canEdit(_resource?: string): boolean {
    return auth.isLogin
  }

  return { hasPermission, hasAnyPermission, canEdit }
}
