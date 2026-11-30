<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { myCollections, collect } from '@/api/job'
import { toast } from '@/utils/toast'

const router = useRouter()
const list = ref([])
const loading = ref(true)
const removing = ref(null)

async function load() {
  loading.value = true
  try {
    list.value = await myCollections()
  } finally {
    loading.value = false
  }
}

onMounted(load)

/** 取消收藏：收藏接口本身是开关，再调一次就是取消 */
async function unfavorite(job) {
  removing.value = job.id
  try {
    await collect(job.id)
    toast('已取消收藏', 'success')
    list.value = list.value.filter(j => j.id !== job.id)
  } finally {
    removing.value = null
  }
}

function goDetail(id) { router.push(`/job/${id}`) }
function salary(j) {
  return j.salaryMin != null && j.salaryMax != null ? `${j.salaryMin}–${j.salaryMax}K` : '面议'
}
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">我的收藏</h1>
    <p class="sub">先收着，想清楚再投。</p>

    <div v-if="loading" class="empty">加载中…</div>

    <div v-else-if="!list.length" class="empty">
      <p>还没有收藏的岗位。</p>
      <button class="btn btn-primary" style="margin-top:12px" @click="router.push('/job')">去看看职位</button>
    </div>

    <template v-else>
      <article v-for="j in list" :key="j.id" class="fav-card panel">
        <div class="fav-main" @click="goDetail(j.id)">
          <h3 class="job-name">{{ j.jobName }}</h3>
          <p class="meta">
            <span>{{ j.companyName }}</span>
            <span class="dot-sep">·</span>
            <span>{{ j.city || '城市不限' }}</span>
            <span class="dot-sep">·</span>
            <span>{{ j.education || '学历不限' }}</span>
            <span class="dot-sep">·</span>
            <span>{{ j.experience || '经验不限' }}</span>
          </p>
        </div>
        <div class="fav-right">
          <span class="salary">{{ salary(j) }}</span>
          <button class="btn btn-ghost btn-sm" :disabled="removing === j.id" @click="unfavorite(j)">
            {{ removing === j.id ? '处理中…' : '取消收藏' }}
          </button>
        </div>
      </article>
    </template>
  </div>
</template>

<style scoped>
.fav-card {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  padding: 18px 20px;
  margin-bottom: 12px;
  cursor: default;
}
.fav-main { cursor: pointer; flex: 1; min-width: 0; }
.job-name { font-size: 17px; margin-bottom: 6px; }
.meta { color: var(--muted); font-size: 13px; }
.dot-sep { margin: 0 6px; opacity: .5; }
.fav-right { display: flex; align-items: center; gap: 14px; flex-shrink: 0; }
.salary { color: var(--accent); font-weight: 600; }
.btn-sm { padding: 6px 12px; font-size: 13px; }
</style>
