import { http, envelope } from './http'

export interface LoginUserInfo {
  user_id: string
  username: string
  real_name?: string
  roles?: string[]
  access_token: string
  refresh_token?: string
  expires_in?: number
}

export interface LoginResponse {
  user_id: string
  username: string
  real_name?: string
  roles: string[]
  access_token: string
  refresh_token: string
  expires_in: number
}

export function login(username: string, password: string) {
  return envelope<LoginResponse>(http.post('/v1/auth/login', { username, password }))
}

export function refreshToken(refreshToken: string) {
  return envelope<LoginResponse>(http.post('/v1/auth/refresh', { refresh_token: refreshToken }))
}
