<script setup>
import { reactive, ref, onUnmounted } from 'vue'
import { useRouter } from 'vue-router'
import { forgotPassword, sendPasswordResetCode } from '@/api/user'
import { toast } from '@/utils/toast'
const router = useRouter()
const form = reactive({ phone: '', code: '', newPassword: '' })
const countdown = ref(0)

/** 新密码明文/密文切换：只作用于本页这一个密码框 */
const showPassword = ref(false)
let timer = null

function validate() {
  if (!form.phone) return '手机号不能为空'
  if (!/^1[0-9]{10}$/.test(form.phone)) return '手机号必须为11位数字'
  if (!form.code) return '验证码不能为空'
  if (!/^[0-9]{6}$/.test(form.code)) return '验证码为6位数字'
  if (!form.newPassword) return '新密码不能为空'
  if (form.newPassword.length < 6 || form.newPassword.length > 20) return '密码长度需在6-20个字符之间'
  return ''
}

// 60 秒冷却与后端 setIfAbsent 的 TTL 对齐，免得按钮能点但请求被拒
async function sendCode() {
  if (countdown.value > 0) return
  if (!/^1[0-9]{10}$/.test(form.phone)) return toast('请先填写正确的手机号', 'error')
  await sendPasswordResetCode({ phone: form.phone })
  toast('验证码已发送，请查看服务端日志', 'success')
  countdown.value = 60
  timer = setInterval(() => {
    countdown.value -= 1
    if (countdown.value <= 0) clearInterval(timer)
  }, 1000)
}

async function submit() {
  const msg = validate()
  if (msg) return toast(msg, 'error')
  await forgotPassword(form)
  toast('密码已重置，请登录', 'success')
  router.push('/login')
}

onUnmounted(() => timer && clearInterval(timer))
</script>
<template>
  <div class="auth-wrap">
    <div class="panel auth-card">
      <h1 class="font-display auth-title">找回密码</h1>
      <p class="text-muted" style="margin-bottom:16px">用注册手机号接收验证码后重置密码</p>
      <div class="field"><label>手机号</label><input class="input" v-model="form.phone" /></div>
      <div class="field">
        <label>验证码</label>
        <div class="code-row">
          <input class="input" v-model="form.code" maxlength="6" placeholder="6 位数字" />
          <button class="btn btn-ghost btn-sm" :disabled="countdown > 0" @click="sendCode">
            {{ countdown > 0 ? `${countdown}s 后重发` : '获取验证码' }}
          </button>
        </div>
      </div>
      <div class="field">
        <label>新密码</label>
        <div class="pwd-wrap">
          <input
            class="input"
            :type="showPassword ? 'text' : 'password'"
            v-model="form.newPassword"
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
      <button class="btn btn-primary" style="width:100%" @click="submit">重置密码</button>
      <p class="text-muted mt"><router-link to="/login">返回登录</router-link></p>
    </div>
  </div>
</template>
<style scoped>
.auth-wrap { min-height: 80vh; display: flex; align-items: center; justify-content: center; }
.auth-card { width: 380px; }
.auth-title { font-size: 1.7rem; margin-bottom: 22px; }
.code-row { display: flex; gap: 8px; }
.code-row .input { flex: 1; }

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
