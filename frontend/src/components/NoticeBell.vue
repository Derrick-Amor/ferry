<script setup>
import { ref, onMounted, onBeforeUnmount } from 'vue'
import { useRouter } from 'vue-router'
import { list, unreadCount, markRead } from '@/api/notice'

/**
 * 头部通知铃铛：未读数轮询（60s）+ 最近 5 条下拉。
 *
 * 轮询而不是 SSE：通知不是实时协作场景，60 秒的延迟用户完全无感，
 * 而 SSE 会让每个在线用户常驻一条连接。
 */
const router = useRouter()
const count = ref(0)
const open = ref(false)
const items = ref([])
const root = ref(null)
let timer = null

async function refreshCount() {
  try {
    const res = await unreadCount()
    count.value = res?.count || 0
  } catch (e) {
    // 未读数失败不打扰用户：铃铛只是辅助入口
  }
}

async function loadPreview() {
  try {
    const res = await list({ page: 1, size: 5 })
    items.value = res.list || []
  } catch (e) {
    items.value = []
  }
}

async function toggle() {
  open.value = !open.value
  if (open.value) {
    await loadPreview()
    await refreshCount()
  }
}

async function openItem(n) {
  if (!n.read) {
    try {
      await markRead(n.id)
      count.value = Math.max(0, count.value - 1)
    } catch (e) {
      // 已读失败不阻止跳转
    }
  }
  open.value = false
  if (n.bizType === 'course' && n.bizId) router.push(`/course/${n.bizId}`)
  else if (n.bizType === 'job' && n.bizId) router.push(`/job/${n.bizId}`)
  else router.push('/notice')
}

function onClickOutside(e) {
  if (root.value && !root.value.contains(e.target)) open.value = false
}

function fmtTime(t) {
  return t ? String(t).replace('T', ' ').slice(5, 16) : ''
}

onMounted(() => {
  refreshCount()
  timer = setInterval(refreshCount, 60000)
  document.addEventListener('click', onClickOutside)
})

onBeforeUnmount(() => {
  clearInterval(timer)
  document.removeEventListener('click', onClickOutside)
})
</script>

<template>
  <div ref="root" class="notice-bell">
    <button class="bell-btn" :aria-label="count ? `通知，${count} 条未读` : '通知'" @click.stop="toggle">
      <svg viewBox="0 0 24 24" width="18" height="18" aria-hidden="true">
        <path d="M12 3a6 6 0 0 0-6 6v3.2l-1.4 2.5A1 1 0 0 0 5.5 16h13a1 1 0 0 0 .9-1.3L18 12.2V9a6 6 0 0 0-6-6Z"
              fill="none" stroke="currentColor" stroke-width="1.6" stroke-linejoin="round"/>
        <path d="M9.5 18.5a2.6 2.6 0 0 0 5 0" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round"/>
      </svg>
      <span v-if="count" class="badge">{{ count > 99 ? '99+' : count }}</span>
    </button>

    <div v-if="open" class="dropdown" @click.stop>
      <div class="drop-head">
        <strong>站内消息</strong>
        <router-link to="/notice" class="all" @click="open = false">查看全部</router-link>
      </div>
      <div v-if="items.length" class="drop-list">
        <button v-for="n in items" :key="n.id" class="drop-item" :class="{ unread: !n.read }" @click="openItem(n)">
          <span class="drop-title">{{ n.title }}</span>
          <span class="drop-content">{{ n.content }}</span>
          <span class="drop-time">{{ fmtTime(n.createTime) }}</span>
        </button>
      </div>
      <p v-else class="drop-empty">暂无消息</p>
    </div>
  </div>
</template>

<style scoped>
.notice-bell { position: relative; }
.bell-btn { position: relative; border: none; background: none; color: var(--text-dim); cursor: pointer; padding: 4px; display: flex; }
.bell-btn:hover { color: var(--firefly-soft); }
.badge {
  position: absolute; top: -3px; right: -6px; min-width: 15px; height: 15px; padding: 0 4px;
  border-radius: 999px; background: #d9534f; color: #fff; font-size: 10px; line-height: 15px; text-align: center;
}
.dropdown {
  position: absolute; right: 0; top: 32px; width: 320px; max-width: 86vw; z-index: 80;
  background: #fff; border: 1px solid var(--fern); border-radius: 14px; box-shadow: 0 16px 40px rgba(0,0,0,.14);
}
.drop-head { display: flex; align-items: center; justify-content: space-between; padding: 10px 12px; border-bottom: 1px solid var(--fern); font-size: 13.5px; }
.all { color: var(--firefly-soft); font-size: 12.5px; }
.drop-list { max-height: 320px; overflow-y: auto; }
.drop-item { display: flex; flex-direction: column; gap: 2px; width: 100%; text-align: left; border: none; background: none; padding: 10px 12px; cursor: pointer; border-bottom: 1px solid var(--fern); }
.drop-item:hover { background: rgba(168, 199, 250, .05); }
.drop-item.unread .drop-title::before { content: '●'; color: #d9534f; font-size: 9px; margin-right: 5px; vertical-align: 2px; }
.drop-title { color: var(--text); font-size: 13px; font-weight: 600; }
.drop-content { color: var(--text-dim); font-size: 12.5px; line-height: 1.5; display: -webkit-box; -webkit-line-clamp: 2; -webkit-box-orient: vertical; overflow: hidden; }
.drop-time { color: var(--text-faint); font-size: 11.5px; }
.drop-empty { color: var(--text-faint); font-size: 13px; padding: 18px 12px; text-align: center; }
</style>
