<script setup>
import { reactive, ref } from 'vue'
import { useRouter } from 'vue-router'
import { register } from '@/api/user'
import { toast } from '@/utils/toast'
const router = useRouter()
const form = reactive({ username: '', password: '', nickname: '', phone: '', email: '', role: 0 })

/** 密码明文/密文切换：只作用于本页这一个密码框 */
const showPassword = ref(false)
function validate() {
  if (!form.username) return '用户名不能为空'
  if (form.username.length < 3 || form.username.length > 20) return '用户名长度需在3-20个字符之间'
  if (!/^[a-zA-Z0-9_]+$/.test(form.username)) return '用户名只能包含字母、数字和下划线'
  if (!form.password) return '密码不能为空'
  if (form.password.length < 6 || form.password.length > 20) return '密码长度需在6-20个字符之间'
  if (form.nickname && form.nickname.length > 20) return '昵称不能超过20个字符'
  if (!form.phone) return '手机号不能为空'
  if (!/^1[0-9]{10}$/.test(form.phone)) return '手机号必须为11位数字'
  if (!form.email) return '邮箱不能为空'
  if (!/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(form.email)) return '邮箱格式不正确'
  return ''
}
async function submit() {
  const msg = validate()
  if (msg) return toast(msg, 'error')
  await register(form)
  toast('注册成功，请登录', 'success')
  router.push('/login')
}
</script>
<template>
  <div class="auth-wrap">
    <div class="panel auth-card">
      <h1 class="font-display auth-title">注册账号</h1>
      <p class="req-tip">带 <span class="req">*</span> 为必填项，其余为选填</p>
      <div class="field"><label>用户名 <span class="req">*</span></label><input class="input" v-model="form.username" /></div>
      <div class="field">
        <label>密码 <span class="req">*</span></label>
        <div class="pwd-wrap">
          <input
            class="input"
            :type="showPassword ? 'text' : 'password'"
            v-model="form.password"
            autocomplete="new-password"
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
      <div class="field"><label>邮箱 <span class="req">*</span></label><input class="input" v-model="form.email" /></div>
      <div class="field"><label>手机号 <span class="req">*</span></label><input class="input" v-model="form.phone" /></div>
      <div class="field"><label>身份 <span class="req">*</span></label>
        <select class="select" v-model="form.role">
          <option :value="0">学生</option>
          <option :value="1">讲师</option>
          <option :value="3">企业</option>
        </select>
        <p class="role-tip">管理员账号不开放自助注册，请联系平台运营。</p>
      </div>
      <div class="field"><label>昵称 <span class="opt">选填</span></label><input class="input" v-model="form.nickname" /></div>
      <button class="btn btn-primary" style="width:100%" @click="submit">注册</button>
      <p class="text-muted mt">已有账号，<router-link to="/login">去登录</router-link></p>
    </div>
  </div>
</template>
<style scoped>
.auth-wrap { min-height: 80vh; display: flex; align-items: center; justify-content: center; }
.auth-card { width: 380px; }
.auth-title { font-size: 1.7rem; margin-bottom: 10px; }
.req-tip { color: var(--text-faint); font-size: 13px; margin-bottom: 16px; }
.req { color: #dc2626; }
.opt { color: var(--text-faint); font-size: 12px; font-weight: 400; }
.role-tip { color: var(--text-faint); font-size: 12px; margin-top: 6px; }

/* ---------- 密码框右侧的显示/隐藏按钮（局部样式，不动全局 .input） ---------- */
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
