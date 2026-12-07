<script setup>
import { reactive, ref, onMounted } from 'vue'
import { useRouter, useRoute } from 'vue-router'
import { useAuthStore } from '@/store/auth'
import { toast } from '@/utils/toast'
const auth = useAuthStore()
const router = useRouter()
const route = useRoute()
const form = reactive({ username: '', password: '' })

/** 密码明文/密文切换：只作用于本页这一个密码框 */
const showPassword = ref(false)

onMounted(() => {
  // 守卫把用户送到这里时会带 expired=1：说明不是他主动退出，而是登录态失效了
  if (route.query.expired) toast('登录状态已失效，请重新登录', 'error')
})

async function submit() {
  if (!form.username || !form.password) return toast('请输入用户名和密码', 'error')
  await auth.login(form)
  toast('登录成功', 'success')
  // 登录后回到被拦下的那个页面，而不是一律回首页
  const back = typeof route.query.redirect === 'string' ? route.query.redirect : '/'
  router.push(back.startsWith('/') ? back : '/')
}
</script>
<template>
  <div class="auth-wrap">
    <div class="panel auth-card">
      <h1 class="font-display auth-title">欢迎登录</h1>
      <div class="field"><label>用户名</label><input class="input" v-model="form.username" placeholder="用户名" /></div>
      <div class="field">
        <label>密码</label>
        <div class="pwd-wrap">
          <input
            class="input"
            :type="showPassword ? 'text' : 'password'"
            v-model="form.password"
            placeholder="密码"
            autocomplete="current-password"
            @keyup.enter="submit"
          />
          <button
            class="pwd-toggle"
            type="button"
            :aria-label="showPassword ? '隐藏密码' : '显示密码'"
            :aria-pressed="showPassword"
            :title="showPassword ? '隐藏密码' : '显示密码'"
            @mousedown.prevent
            @click="showPassword = !showPassword"
          >
            <svg v-if="showPassword" viewBox="0 0 24 24" width="18" height="18" fill="none"
              stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M1.9 12S5.6 5.6 12 5.6 22.1 12 22.1 12 18.4 18.4 12 18.4 1.9 12 1.9 12Z" />
              <circle cx="12" cy="12" r="3.1" />
              <path d="M4 20 20 4" />
            </svg>
            <svg v-else viewBox="0 0 24 24" width="18" height="18" fill="none"
              stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">
              <path d="M1.9 12S5.6 5.6 12 5.6 22.1 12 22.1 12 18.4 18.4 12 18.4 1.9 12 1.9 12Z" />
              <circle cx="12" cy="12" r="3.1" />
            </svg>
          </button>
        </div>
      </div>
      <button class="btn btn-primary" style="width:100%" @click="submit">登录</button>
      <div class="flex between mt">
        <router-link to="/forgot" class="text-muted">忘记密码</router-link>
        <router-link to="/register">注册账号</router-link>
      </div>
    </div>
  </div>
</template>
<style scoped>
.auth-wrap { min-height: 80vh; display: flex; align-items: center; justify-content: center; }
.auth-card { width: 380px; }
.auth-title { font-size: 1.7rem; margin-bottom: 22px; }

/* ---------- 密码框右侧的显示/隐藏按钮 ---------- */
/* 只在本页局部生效，不进全局 .input，避免影响其它表单 */
.pwd-wrap { position: relative; width: 100%; }
.pwd-wrap .input { padding-right: 44px; }
.pwd-toggle {
  position: absolute;
  top: 50%;
  right: 5px;
  transform: translateY(-50%);
  display: grid;
  place-items: center;
  width: 32px;
  height: 32px;
  padding: 0;
  border: none;
  border-radius: 50%;
  background: transparent;
  color: var(--text-faint);
  cursor: pointer;
  transition: color .15s, background-color .15s;
}
.pwd-toggle:hover { color: var(--text-dim); background: var(--canopy); }
.pwd-toggle:focus-visible { color: var(--firefly-soft); outline-offset: 1px; }
.pwd-toggle svg { display: block; }
</style>
