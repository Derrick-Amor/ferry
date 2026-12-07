import { defineStore } from 'pinia'
import { ref, computed } from 'vue'
import * as userApi from '@/api/user'
import { getToken, setToken, clearAuth, TOKEN_KEY } from '@/utils/auth'

export const useAuthStore = defineStore('auth', () => {
  const token = ref(getToken() || '')
  const userInfo = ref(null)
  const role = computed(() => userInfo.value?.role ?? null)
  const isLogin = computed(() => !!token.value)
  const isAdmin = computed(() => role.value === 2)

  async function login(payload) {
    const data = await userApi.login(payload)
    token.value = data.token
    userInfo.value = data.user
    setToken(data.token)
    return data
  }
  async function fetchInfo() {
    if (token.value) userInfo.value = await userApi.getInfo()
  }
  /** 只清本地登录态，不调退出接口——用于 token 已失效、接口必然失败的情况 */
  function resetLocal() {
    clearAuth()
    token.value = ''
    userInfo.value = null
  }

  async function logout() {
    try { await userApi.logout() } catch (e) { /* 忽略 */ }
    clearAuth()
    token.value = ''
    userInfo.value = null
  }

  /**
   * 跨标签页同步登录态。
   *
   * <p>token 存在 localStorage（所有标签共享），userInfo 只在本标签的 Pinia 内存里。
   * 另一个标签切换账号后，本标签若不重新拉用户信息，就会出现「界面显示讲师、
   * 请求却带着企业/管理员 token」的错位——后端按 token 判权限，于是明明该有权限的
   * 页面弹出「无权限」（`/course/my-published` 只允许 role=1 就是这么 403 的）。
   */
  if (typeof window !== 'undefined') {
    window.addEventListener('storage', e => {
      // key === null 表示 storage.clear()，按退出处理
      if (e.key !== TOKEN_KEY && e.key !== null) return
      const next = e.key === null ? '' : (e.newValue || '')
      if (!next) {
        resetLocal()
        window.location.reload()
        return
      }
      token.value = next
      // 换账号后整个页面重载：路由守卫会重新拉用户信息并检查 roles，
      // 不会出现「当前页是讲师页面、角色已经变成企业」的半错位状态。
      window.location.reload()
    })
  }
  return { token, userInfo, role, isLogin, isAdmin, login, fetchInfo, logout, resetLocal }
})
