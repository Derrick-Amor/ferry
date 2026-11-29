<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { my as myInterviews } from '@/api/interview'
import { statusMeta } from '@/utils/status'
import StatusTag from '@/components/StatusTag.vue'
import Pagination from '@/components/Pagination.vue'

const router = useRouter()

const PAGE_SIZE = 10
const page = ref(1)
const data = ref({ total: 0, bestScore: null, latest: null, items: [] })
const loading = ref(true)

const items = computed(() => data.value.items || [])

/** 接口新增 bestJobName 后直接用它；旧后端缺字段时退化为当前页同分记录反查 */
const bestJobName = computed(() => {
  if (data.value.bestJobName) return data.value.bestJobName
  const best = data.value.bestScore
  if (best == null) return ''
  const hit = items.value.find(it => it.totalScore != null && Number(it.totalScore) === Number(best))
  return hit?.jobName || ''
})

async function load() {
  loading.value = true
  try {
    data.value = await myInterviews({ page: page.value, size: PAGE_SIZE })
  } finally {
    loading.value = false
  }
}

function onPage(p) {
  page.value = p
  load()
}

function open(it) {
  // 已完成的看报告；待开始 / 进行中都回会话页（服务端决定是出题还是续答）
  if (it.status === 2) router.push(`/interview/${it.id}/report`)
  else router.push(`/interview/${it.id}`)
}

function fmtNum(v) {
  if (v == null || Number.isNaN(Number(v))) return '—'
  const n = Number(v)
  return Number.isInteger(n) ? String(n) : n.toFixed(1)
}

function scoreText(it) {
  if (it.status !== 2 || it.totalScore == null) return '—'
  // legacy 分数是旧口径，单独加标记，且不参与最高分
  return it.legacy ? `${fmtNum(it.totalScore)}（旧）` : fmtNum(it.totalScore)
}

function fmtTime(t) {
  return t ? String(t).replace('T', ' ').slice(5, 16) : '—'
}

/**
 * 「最近一次」时间：已完成用 finishTime；还没完成时用 createTime + 状态文案，
 * 而不是给用户一个「—」（进行中的记录本来就没有完成时间）。
 */
function latestText(latest) {
  if (!latest) return '—'
  if (latest.finishTime) return fmtTime(latest.finishTime)
  // latest 可能只带 id/jobName/finishTime：同一行一定在 items 里（最近一次=createTime 倒序第一条），
  // 从行数据补 status / createTime，避免进行中的记录显示「—」
  const row = items.value.find(it => it.id === latest.id)
  const status = latest.status ?? row?.status
  const created = latest.createTime || row?.createTime
  if (status == null && !created) return '—'
  const statusText = status == null ? '' : statusMeta('interview', status).text
  const timeText = created ? fmtTime(created) : ''
  if (statusText && timeText) return `${statusText} · ${timeText}`
  return timeText || statusText || '—'
}

onMounted(load)
</script>

<template>
  <div class="container page">
    <header class="head">
      <div class="head-main">
        <p class="eyebrow">练习记录</p>
        <h1 class="font-display title">我的面试</h1>
        <p class="sub">分数只给你自己看。招聘方看不到这里的任何内容。</p>
      </div>
      <router-link to="/user" class="btn btn-ghost btn-sm">返回个人中心</router-link>
    </header>

    <div class="summary panel">
      <div class="summary-item">
        <p class="summary-label">最高分</p>
        <p class="summary-value">
          {{ fmtNum(data.bestScore) }}
          <span v-if="bestJobName" class="summary-job">（{{ bestJobName }}）</span>
        </p>
      </div>
      <div class="summary-item">
        <p class="summary-label">最近一次</p>
        <p class="summary-value">
          <template v-if="data.latest">
            {{ latestText(data.latest) }}
            <span v-if="data.latest.jobName" class="summary-job">{{ data.latest.jobName }}</span>
          </template>
          <template v-else>—</template>
        </p>
      </div>
    </div>

    <div v-if="loading" class="empty">加载中…</div>

    <template v-else-if="items.length">
      <div class="table-wrap panel">
        <table class="table">
          <thead>
            <tr>
              <th>岗位</th>
              <th>公司</th>
              <th>状态</th>
              <th>分数</th>
              <th>时间</th>
            </tr>
          </thead>
          <tbody>
            <tr v-for="it in items" :key="it.id" class="row" @click="open(it)">
              <td class="job-cell">
                {{ it.jobName || '已下架职位' }}
                <span v-if="it.legacy" class="legacy-mark">旧版计分</span>
              </td>
              <td class="dim">{{ it.companyName || '—' }}</td>
              <td><StatusTag :status="it.status" type="interview" /></td>
              <td class="score">{{ scoreText(it) }}</td>
              <td class="dim">{{ fmtTime(it.createTime) }}</td>
            </tr>
          </tbody>
        </table>
      </div>

      <Pagination :total="data.total" :page="page" :size="PAGE_SIZE" @change="onPage" />
    </template>

    <div v-else class="empty">
      <p>还没有练习记录</p>
      <p class="empty-sub">去职位详情页点「模拟面试练习」，AI 会按岗位出题。</p>
      <router-link to="/job"><button class="btn btn-primary" style="margin-top:16px">去逛一逛职位</button></router-link>
    </div>
  </div>
</template>

<style scoped>
.head { display: flex; align-items: flex-end; justify-content: space-between; gap: 16px; margin-bottom: 18px; }
.head-main { min-width: 0; }
.eyebrow { color: var(--text-faint); font-size: 12px; letter-spacing: .18em; text-transform: uppercase; }
.title { font-size: 1.9rem; line-height: 1.3; margin: 4px 0; }
.sub { color: var(--text-dim); font-size: 13px; }
.head .btn { text-decoration: none; flex-shrink: 0; }

.summary { display: flex; gap: 40px; flex-wrap: wrap; padding: 20px 24px; margin-bottom: 18px; }
.summary-label { color: var(--text-faint); font-size: 12px; margin-bottom: 4px; }
.summary-value { font-family: "Noto Serif SC", "Songti SC", serif; font-size: 1.5rem; font-weight: 600; color: var(--text); display: flex; align-items: baseline; gap: 10px; flex-wrap: wrap; }
.summary-job { font-family: inherit; font-size: 12.5px; font-weight: 400; color: var(--text-dim); }

.table-wrap { padding: 4px 6px; overflow-x: auto; }
.table { min-width: 560px; }
.row { cursor: pointer; }
.job-cell { color: var(--text); font-weight: 500; }
.dim { color: var(--text-dim); }
.score { color: var(--firefly-soft); font-weight: 600; font-family: ui-monospace, Consolas, monospace; }
.legacy-mark {
  margin-left: 8px; padding: 1px 8px; border-radius: 999px;
  background: rgba(100, 116, 139, .14); color: #475569; font-size: 11px; font-weight: 400;
}

.empty-sub { color: var(--text-faint); font-size: 13px; margin-top: 6px; }

@media (max-width: 640px) {
  .head { flex-direction: column; align-items: flex-start; }
  .summary { gap: 20px; }
}
</style>
