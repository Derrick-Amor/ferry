<script setup>
import { computed, reactive, ref, onMounted } from 'vue'
import { useAuthStore } from '@/store/auth'
import { updateInfo, resetPassword, uploadAvatar } from '@/api/user'
import { toast } from '@/utils/toast'
import { ROLE_TEXT } from '@/utils/status'
import StatusTag from '@/components/StatusTag.vue'
import { mine as myCourses } from '@/api/course'
import { list as orderList } from '@/api/order'

const auth = useAuthStore()

/** 表单只放「用户自己能改」的字段；登录名与角色只读 */
const form = reactive({ nickname: '', realName: '', phone: '', email: '' })
const pwd = reactive({ oldPassword: '', newPassword: '', confirm: '' })

/** 三个密码框各自独立的显隐开关：切一个不会带动另外两个 */
const showOldPwd = ref(false)
const showNewPwd = ref(false)
const showConfirmPwd = ref(false)
const courses = ref([])
const orders = ref([])
const saving = ref(false)
const pwdSaving = ref(false)
const uploading = ref(false)
const avatarBroken = ref(false)
const fileInput = ref(null)

const u = computed(() => auth.userInfo || {})
const roleText = computed(() => ROLE_TEXT[auth.role] || '用户')
const initial = computed(() => (u.value.nickname || u.value.username || '?').slice(0, 2))

const avatarUrl = computed(() => (avatarBroken.value ? '' : u.value.avatar || ''))

/**
 * 有没有改动。用「原值 vs 表单值」逐项比，而不是在 input 上挂 dirty 标记：
 * 用户改了又改回去，按钮应该重新变灰。
 */
const dirty = computed(() => {
  const src = u.value
  return (form.nickname || '') !== (src.nickname || '')
    || (form.realName || '') !== (src.realName || '')
    || (form.phone || '') !== (src.phone || '')
    || (form.email || '') !== (src.email || '')
})

function fillForm() {
  form.nickname = u.value.nickname || ''
  form.realName = u.value.realName || ''
  form.phone = u.value.phone || ''
  form.email = u.value.email || ''
}

onMounted(async () => {
  fillForm()
  if (auth.role === 0) {
    courses.value = await myCourses().catch(() => [])
    const o = await orderList({ page: 1, size: 5 }).catch(() => null)
    orders.value = o?.list || []
  }
})

/** 后端返回的是 ISO 字符串，这里只取到分钟，避免一长串毫秒 */
function fmt(dt) {
  if (!dt) return '—'
  const d = new Date(dt)
  if (Number.isNaN(d.getTime())) return dt
  const p = n => String(n).padStart(2, '0')
  return `${d.getFullYear()}-${p(d.getMonth() + 1)}-${p(d.getDate())} ${p(d.getHours())}:${p(d.getMinutes())}`
}

async function saveInfo() {
  if (!form.nickname.trim()) return toast('昵称不能为空', 'error')
  if (form.phone && !/^1[0-9]{10}$/.test(form.phone)) return toast('手机号需为 11 位，以 1 开头', 'error')
  if (form.email && !/^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(form.email)) return toast('邮箱格式不正确', 'error')
  saving.value = true
  try {
    await updateInfo({
      nickname: form.nickname.trim(),
      realName: form.realName.trim(),
      phone: form.phone.trim(),
      email: form.email.trim()
    })
    await auth.fetchInfo()
    fillForm()
    toast('资料已更新', 'success')
  } finally {
    saving.value = false
  }
}

function pickAvatar() {
  if (uploading.value) return
  fileInput.value?.click()
}

async function onAvatarPick(e) {
  const file = e.target.files?.[0]
  // 立刻清空 input：同一张图连选两次也要能触发 change
  e.target.value = ''
  if (!file) return
  if (!file.type.startsWith('image/')) return toast('请选择图片文件', 'error')
  if (file.size > 2 * 1024 * 1024) return toast('头像不能超过 2MB', 'error')
  uploading.value = true
  try {
    await uploadAvatar(file)
    await auth.fetchInfo()
    avatarBroken.value = false
    toast('头像已更新', 'success')
  } finally {
    uploading.value = false
  }
}

async function removeAvatar() {
  await updateInfo({ avatar: '' })
  await auth.fetchInfo()
  toast('已恢复默认头像', 'success')
}

async function savePwd() {
  if (!pwd.oldPassword || !pwd.newPassword) return toast('请填写原密码和新密码', 'error')
  if (pwd.newPassword.length < 6) return toast('新密码至少 6 位', 'error')
  if (pwd.newPassword !== pwd.confirm) return toast('两次输入的新密码不一致', 'error')
  pwdSaving.value = true
  try {
    await resetPassword({ oldPassword: pwd.oldPassword, newPassword: pwd.newPassword })
    pwd.oldPassword = pwd.newPassword = pwd.confirm = ''
    toast('密码已修改', 'success')
  } finally {
    pwdSaving.value = false
  }
}
</script>

<template>
  <div class="container page">
    <header class="head">
      <p class="eyebrow">ACCOUNT</p>
      <h1 class="font-display page-title">个人中心</h1>
      <p class="sub">资料是招聘方认识你的第一眼，留空的地方最好补上。</p>
    </header>

    <div class="layout">
      <!-- 左侧身份区：只读信息，不放输入框 -->
      <aside class="identity">
        <div class="avatar-block">
          <button class="avatar" :class="{ uploading }" type="button" aria-label="更换头像" @click="pickAvatar">
            <img v-if="avatarUrl" :src="avatarUrl" alt="" @error="avatarBroken = true" />
            <span v-else class="avatar-text">{{ initial }}</span>
            <span class="avatar-mask">{{ uploading ? '上传中…' : '更换头像' }}</span>
          </button>
          <input ref="fileInput" type="file" accept="image/png,image/jpeg,image/webp,image/gif" hidden @change="onAvatarPick" />
          <button v-if="u.avatar" class="avatar-reset" type="button" @click="removeAvatar">移除头像</button>
        </div>

        <h2 class="name">{{ u.nickname || u.username }}</h2>
        <p class="role"><span class="role-badge">{{ roleText }}</span></p>
        <p class="handle">@{{ u.username }}</p>

        <dl class="facts">
          <div>
            <dt>登录名</dt>
            <dd>{{ u.username }}<span class="lock">不可修改</span></dd>
          </div>
          <div>
            <dt>注册时间</dt>
            <dd>{{ fmt(u.createTime) }}</dd>
          </div>
          <div>
            <dt>最近登录</dt>
            <dd>{{ fmt(u.lastLoginTime) }}</dd>
          </div>
          <div v-if="auth.role === 0">
            <dt>在学课程</dt>
            <dd>{{ courses.length }} 门</dd>
          </div>
        </dl>

        <nav class="quick" aria-label="常用入口">
          <router-link to="/user/my-apply">我的申请<span>→</span></router-link>
          <!-- 学员与讲师都具备课程消费能力：学习、收藏、购物车、订单入口对两者一致 -->
          <router-link v-if="auth.role === 0 || auth.role === 1" to="/user/my-course">我的学习<span>→</span></router-link>
          <router-link v-if="auth.role === 0 || auth.role === 1" to="/favorites">我的收藏<span>→</span></router-link>
          <router-link v-if="auth.role === 0 || auth.role === 1" to="/cart">购物车<span>→</span></router-link>
          <router-link v-if="auth.role === 0 || auth.role === 1" to="/order">我的订单<span>→</span></router-link>
          <!-- 简历与面试是求职侧功能，只属于学员 -->
          <router-link v-if="auth.role === 0" to="/user/resume">我的简历<span>→</span></router-link>
          <router-link v-if="auth.role === 0" to="/interview/my">我的面试<span>→</span></router-link>
        </nav>
      </aside>

      <!-- 右侧表单区：用细线分区，不做一叠卡片 -->
      <div class="main">
        <section class="block">
          <div class="block-head">
            <p class="no">01</p>
            <div>
              <h2 class="block-title">基本资料</h2>
              <p class="block-hint">手机号用于登录后找回密码，邮箱会出现在投递记录里。</p>
            </div>
          </div>

          <div class="fields">
            <div class="field">
              <label for="nickname">昵称</label>
              <input id="nickname" v-model="form.nickname" class="input" maxlength="20" placeholder="展示在投递记录中的名字" />
            </div>
            <div class="field">
              <label for="realName">真实姓名</label>
              <input id="realName" v-model="form.realName" class="input" maxlength="20" placeholder="选填，投递时更有说服力" />
            </div>
            <div class="field">
              <label for="phone">手机号</label>
              <input id="phone" v-model="form.phone" class="input" inputmode="numeric" maxlength="11" placeholder="11 位手机号" />
            </div>
            <div class="field">
              <label for="email">邮箱</label>
              <input id="email" v-model="form.email" class="input" type="email" maxlength="100" placeholder="you@example.com" />
            </div>
          </div>

          <div class="save-row">
            <button class="btn btn-primary" :disabled="saving || !dirty" @click="saveInfo">
              {{ saving ? '保存中…' : '保存资料' }}
            </button>
            <button v-if="dirty" class="btn btn-ghost" :disabled="saving" @click="fillForm">撤销修改</button>
            <span class="save-hint">{{ dirty ? '有未保存的修改' : '资料已是最新' }}</span>
          </div>
        </section>

        <section class="block">
          <div class="block-head">
            <p class="no">02</p>
            <div>
              <h2 class="block-title">账号安全</h2>
              <p class="block-hint">改完密码后，其它设备上的登录状态仍会保留到过期为止。</p>
            </div>
          </div>

          <div class="fields">
            <div class="field">
              <label for="oldPwd">原密码</label>
              <div class="pwd-wrap">
                <input
                  id="oldPwd"
                  v-model="pwd.oldPassword"
                  class="input"
                  :type="showOldPwd ? 'text' : 'password'"
                  autocomplete="current-password"
                />
                <button
                  class="pwd-toggle"
                  type="button"
                  :aria-label="showOldPwd ? '隐藏密码' : '显示密码'"
                  :aria-pressed="showOldPwd"
                  :title="showOldPwd ? '隐藏密码' : '显示密码'"
                  @mousedown.prevent
                  @click="showOldPwd = !showOldPwd"
                >
                  <svg v-if="showOldPwd" viewBox="0 0 24 24" width="18" height="18" fill="none"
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
            <div class="field">
              <label for="newPwd">新密码</label>
              <div class="pwd-wrap">
                <input
                  id="newPwd"
                  v-model="pwd.newPassword"
                  class="input"
                  :type="showNewPwd ? 'text' : 'password'"
                  autocomplete="new-password"
                  placeholder="6–20 位"
                />
                <button
                  class="pwd-toggle"
                  type="button"
                  :aria-label="showNewPwd ? '隐藏密码' : '显示密码'"
                  :aria-pressed="showNewPwd"
                  :title="showNewPwd ? '隐藏密码' : '显示密码'"
                  @mousedown.prevent
                  @click="showNewPwd = !showNewPwd"
                >
                  <svg v-if="showNewPwd" viewBox="0 0 24 24" width="18" height="18" fill="none"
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
            <div class="field">
              <label for="confirmPwd">确认新密码</label>
              <div class="pwd-wrap">
                <input
                  id="confirmPwd"
                  v-model="pwd.confirm"
                  class="input"
                  :type="showConfirmPwd ? 'text' : 'password'"
                  autocomplete="new-password"
                />
                <button
                  class="pwd-toggle"
                  type="button"
                  :aria-label="showConfirmPwd ? '隐藏密码' : '显示密码'"
                  :aria-pressed="showConfirmPwd"
                  :title="showConfirmPwd ? '隐藏密码' : '显示密码'"
                  @mousedown.prevent
                  @click="showConfirmPwd = !showConfirmPwd"
                >
                  <svg v-if="showConfirmPwd" viewBox="0 0 24 24" width="18" height="18" fill="none"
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
          </div>

          <div class="save-row">
            <button class="btn btn-ghost" :disabled="pwdSaving" @click="savePwd">
              {{ pwdSaving ? '更新中…' : '更新密码' }}
            </button>
          </div>
        </section>

        <!-- 学员才有学习与订单 -->
        <section v-if="auth.role === 0" class="block">
          <div class="block-head">
            <p class="no">03</p>
            <div>
              <h2 class="block-title">学习与订单</h2>
              <p class="block-hint">最近报名的课程和最近的订单，完整记录在各自列表页。</p>
            </div>
          </div>

          <div class="two-col">
            <div class="mini">
              <div class="mini-head">
                <h3>报名课程</h3>
                <router-link to="/user/my-course" class="link">全部 →</router-link>
              </div>
              <ul v-if="courses.length" class="mini-list">
                <li v-for="c in courses.slice(0, 5)" :key="c.id" @click="$router.push(`/course/study/${c.id}`)">
                  <span class="li-name">{{ c.courseName }}</span>
                  <span class="li-meta">{{ c.teacherName || '—' }}</span>
                </li>
              </ul>
              <p v-else class="empty-line">还没有报名课程，去 <router-link to="/course" class="link">课程中心</router-link> 逛逛</p>
            </div>

            <div class="mini">
              <div class="mini-head">
                <h3>订单记录</h3>
                <router-link to="/order" class="link">全部 →</router-link>
              </div>
              <ul v-if="orders.length" class="mini-list">
                <li v-for="o in orders" :key="o.id" @click="$router.push(`/order/${o.id}`)">
                  <span class="li-name mono">{{ o.orderNo }}</span>
                  <span class="li-meta price">¥{{ o.totalAmount }}</span>
                  <StatusTag :status="o.status" type="order" />
                </li>
              </ul>
              <p v-else class="empty-line">还没有订单记录</p>
            </div>
          </div>
        </section>
      </div>
    </div>
  </div>
</template>

<style scoped>
.head { margin-bottom: 30px; }
.eyebrow { color: var(--text-faint); font-size: 11px; letter-spacing: .22em; text-transform: uppercase; }
.head .page-title { margin: 6px 0 6px; }
.sub { color: var(--text-dim); font-size: 14px; }

.layout { display: grid; grid-template-columns: 292px minmax(0, 1fr); gap: 44px; align-items: start; }

/* ---------- 左：身份区（无卡片，靠一条竖线与右侧分开） ---------- */
.identity { padding-right: 36px; border-right: 1px solid var(--fern); position: sticky; top: 92px; }

.avatar-block { display: flex; flex-direction: column; align-items: flex-start; gap: 10px; }
.avatar {
  position: relative;
  width: 96px;
  height: 96px;
  padding: 0;
  border: 1px solid var(--fern);
  border-radius: 50%;
  overflow: hidden;
  background: linear-gradient(135deg, var(--firefly), var(--firefly-soft));
  cursor: pointer;
  box-shadow: 0 10px 26px rgba(79, 111, 168, .22);
}
.avatar img { width: 100%; height: 100%; object-fit: cover; display: block; }
.avatar-text {
  display: grid;
  place-items: center;
  width: 100%;
  height: 100%;
  color: var(--accent-ink);
  font-size: 30px;
  font-weight: 600;
  letter-spacing: .02em;
}
.avatar-mask {
  position: absolute;
  inset: 0;
  display: grid;
  place-items: center;
  background: rgba(23, 48, 31, .62);
  color: #fff;
  font-size: 12.5px;
  opacity: 0;
  transition: opacity .18s;
}
.avatar:hover .avatar-mask, .avatar:focus-visible .avatar-mask, .avatar.uploading .avatar-mask { opacity: 1; }
.avatar-reset {
  border: none;
  background: transparent;
  color: var(--text-faint);
  font-size: 12px;
  cursor: pointer;
  padding: 0;
}
.avatar-reset:hover { color: var(--text-dim); text-decoration: underline; }

.name { font-size: 1.45rem; font-weight: 700; margin-top: 18px; line-height: 1.3; }
.role { margin: 8px 0 2px; }
.role-badge {
  padding: 2px 10px;
  border-radius: 999px;
  background: rgba(168, 199, 250, .12);
  color: var(--firefly-soft);
  font-size: 12px;
  font-weight: 600;
}
.handle { color: var(--text-faint); font-size: 12.5px; }

.facts { margin: 22px 0 0; padding: 16px 0 0; border-top: 1px solid var(--fern); }
.facts > div { display: flex; justify-content: space-between; gap: 12px; padding: 7px 0; }
.facts dt { color: var(--text-faint); font-size: 12.5px; flex-shrink: 0; }
.facts dd { color: var(--text-dim); font-size: 13px; text-align: right; font-variant-numeric: tabular-nums; }
.lock { margin-left: 6px; color: var(--text-faint); font-size: 11px; }

.quick { display: flex; flex-direction: column; margin-top: 22px; padding-top: 14px; border-top: 1px solid var(--fern); }
.quick a {
  display: flex;
  align-items: center;
  justify-content: space-between;
  padding: 9px 0;
  color: var(--text-dim);
  font-size: 13.5px;
  transition: color .15s, padding-left .15s;
}
.quick a span { color: var(--text-faint); transition: transform .15s, color .15s; }
.quick a:hover { color: var(--firefly-soft); padding-left: 4px; }
.quick a:hover span { color: var(--firefly-soft); transform: translateX(2px); }

/* ---------- 右：表单区 ---------- */
.main { min-width: 0; }
.block { padding: 0 0 34px; margin-bottom: 34px; border-bottom: 1px solid var(--fern); }
.block:last-child { border-bottom: none; margin-bottom: 0; padding-bottom: 0; }

.block-head { display: flex; gap: 16px; align-items: flex-start; margin-bottom: 22px; }
.no {
  font-family: ui-monospace, Consolas, monospace;
  font-size: 11.5px;
  color: var(--firefly-soft);
  letter-spacing: .06em;
  padding-top: 3px;
  min-width: 20px;
}
.block-title { font-size: 1.1rem; font-weight: 700; letter-spacing: .01em; }
.block-hint { color: var(--text-faint); font-size: 12.5px; margin-top: 4px; }

.fields { display: grid; grid-template-columns: 1fr 1fr; gap: 0 24px; }
.fields .field { margin-bottom: 18px; }
.field label { font-size: 12.5px; color: var(--text-dim); }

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

.save-row { display: flex; align-items: center; gap: 12px; margin-top: 4px; }
.save-hint { margin-left: auto; color: var(--text-faint); font-size: 12px; }

.two-col { display: grid; grid-template-columns: 1fr 1fr; gap: 34px; }
.mini-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 6px; }
.mini-head h3 { font-size: 13.5px; font-weight: 600; color: var(--text-dim); }
.mini-list { list-style: none; }
.mini-list li {
  display: flex;
  align-items: center;
  gap: 10px;
  padding: 11px 0;
  border-bottom: 1px solid var(--fern);
  cursor: pointer;
}
.mini-list li:last-child { border-bottom: none; }
.mini-list li:hover .li-name { color: var(--firefly-soft); }
.li-name { flex: 1; min-width: 0; font-size: 13.5px; color: var(--text); overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.li-name.mono { font-family: ui-monospace, Consolas, monospace; font-size: 12.5px; }
.li-meta { color: var(--text-faint); font-size: 12px; flex-shrink: 0; }
.li-meta.price { color: var(--firefly-soft); font-weight: 600; }
.empty-line { color: var(--text-faint); font-size: 13px; padding: 10px 0; }
.link { color: var(--firefly-soft); font-size: 12.5px; }
.link:hover { text-decoration: underline; }

@media (max-width: 900px) {
  .layout { grid-template-columns: 1fr; gap: 30px; }
  .identity { position: static; padding-right: 0; padding-bottom: 26px; border-right: none; border-bottom: 1px solid var(--fern); }
  .facts { display: grid; grid-template-columns: 1fr 1fr; gap: 0 20px; }
  .quick { flex-direction: row; flex-wrap: wrap; gap: 0 22px; }
  .quick a { gap: 8px; }
  .fields, .two-col { grid-template-columns: 1fr; }
}
</style>
