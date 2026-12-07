<script setup>
import { ref, reactive, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { list, markRead, markAllRead } from '@/api/notice'
import Pagination from '@/components/Pagination.vue'
import { toast } from '@/utils/toast'

/** 站内消息中心（A-1）：列表 + 未读筛选 + 单条/全部已读。 */
const router = useRouter()
const data = ref({ list: [], total: 0 })
const q = reactive({ page: 1, size: 10, unreadOnly: false })
const loading = ref(false)

const TYPE_TEXT = {
  course_offline: '课程下架',
  job_offline: '职位下架',
  course_deleted: '课程删除',
  job_deleted: '职位删除',
  apply_approved: '审核通过',
  apply_rejected: '审核驳回',
  course_closed: '课程停开',
  job_closed: '职位关闭',
  role_review: '账号角色'
}

async function load() {
  loading.value = true
  try {
    data.value = await list({ page: q.page, size: q.size, unreadOnly: q.unreadOnly })
  } finally {
    loading.value = false
  }
}

onMounted(load)

function change(page) {
  q.page = page
  load()
}

function switchFilter() {
  q.page = 1
  load()
}

async function openItem(n) {
  if (!n.read) {
    try {
      await markRead(n.id)
      n.read = true
    } catch (e) {
      // 已读失败不阻止跳转
    }
  }
  if (n.bizType === 'course' && n.bizId) router.push(`/course/${n.bizId}`)
  else if (n.bizType === 'job' && n.bizId) router.push(`/job/${n.bizId}`)
}

async function readAll() {
  const res = await markAllRead()
  toast(`已标记 ${res?.updated || 0} 条为已读`, 'success')
  load()
}

function fmtTime(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : ''
}
</script>

<template>
  <div class="container page">
    <div class="head">
      <h1 class="font-display page-title">站内消息</h1>
      <div class="actions">
        <button class="btn btn-ghost btn-sm" :class="{ 'is-on': q.unreadOnly }" @click="q.unreadOnly = !q.unreadOnly; switchFilter()">
          {{ q.unreadOnly ? '只看未读' : '全部消息' }}
        </button>
        <button class="btn btn-primary btn-sm" @click="readAll">全部标为已读</button>
      </div>
    </div>

    <div v-if="loading && !data.list.length" class="empty">加载中…</div>
    <div v-else-if="data.list.length" class="list">
      <article v-for="n in data.list" :key="n.id" class="item" :class="{ unread: !n.read }" @click="openItem(n)">
        <div class="item-head">
          <span class="type">{{ TYPE_TEXT[n.type] || n.type }}</span>
          <strong class="title">{{ n.title }}</strong>
          <span class="time">{{ fmtTime(n.createTime) }}</span>
        </div>
        <p class="content">{{ n.content }}</p>
      </article>
      <Pagination :total="data.total" :page="q.page" :size="q.size" @change="change" />
    </div>
    <div v-else class="empty">{{ q.unreadOnly ? '没有未读消息' : '还没有收到消息' }}</div>
  </div>
</template>

<style scoped>
.head { display: flex; align-items: center; justify-content: space-between; gap: 12px; flex-wrap: wrap; }
.actions { display: flex; gap: 10px; }
.btn-ghost.is-on { color: var(--firefly-soft); border-color: rgba(79, 116, 184, .55); background: rgba(79, 116, 184, .14); }
.list { display: flex; flex-direction: column; gap: 12px; margin-top: 8px; }
.item { background: #fff; border: 1px solid var(--fern); border-radius: var(--radius-card, 14px); padding: 14px 16px; cursor: pointer; transition: border-color .2s, box-shadow .2s; }
.item:hover { border-color: var(--firefly-soft); box-shadow: 0 8px 22px rgba(0,0,0,.06); }
.item.unread { border-left: 3px solid var(--firefly); }
.item-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.type { font-size: 11.5px; color: var(--firefly-soft); background: rgba(168, 199, 250, .09); border-radius: 999px; padding: 2px 9px; }
.title { color: var(--text); font-size: 14px; }
.time { color: var(--text-faint); font-size: 12px; margin-left: auto; }
.content { color: var(--text-dim); font-size: 13.5px; line-height: 1.7; margin-top: 6px; white-space: pre-wrap; }
</style>
