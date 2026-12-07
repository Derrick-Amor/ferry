<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRouter } from 'vue-router'
import { myCollections as myJobCollections, collect as collectJob } from '@/api/job'
import { myCollections as myCourseCollections, collect as collectCourse } from '@/api/course'
import { useAuthStore } from '@/store/auth'
import { toast } from '@/utils/toast'
import { courseTypeText } from '@/utils/status'

const router = useRouter()
const auth = useAuthStore()
/** 讲师只有课程收藏能力，没有职位收藏（职位功能不对讲师开放） */
const isStudent = computed(() => auth.role === 0)

const tab = ref(isStudent.value ? 'job' : 'course')
const jobs = ref([])
const courses = ref([])
const loading = ref(true)
/** 正在取消的那一条，形如 job:50，避免整页按钮一起转圈 */
const removing = ref('')

const current = computed(() => (tab.value === 'job' ? jobs.value : courses.value))

async function load() {
  loading.value = true
  try {
    // 两个接口互不依赖，并行取；讲师没有职位收藏，直接跳过职位接口
    const [jobList, courseList] = await Promise.all([
      isStudent.value ? myJobCollections().catch(() => []) : Promise.resolve([]),
      myCourseCollections().catch(() => [])
    ])
    jobs.value = jobList || []
    courses.value = courseList || []
    // 默认落在有内容的那一栏：收藏了课程却停在空的职位栏，看起来像「收藏没生效」
    if (isStudent.value && !jobs.value.length && courses.value.length) tab.value = 'course'
  } finally {
    loading.value = false
  }
}

onMounted(load)

/** 取消收藏：两个收藏接口都是开关，再调一次就是取消 */
async function unfavoriteJob(job) {
  removing.value = `job:${job.id}`
  try {
    await collectJob(job.id)
    jobs.value = jobs.value.filter(j => j.id !== job.id)
    toast('已取消收藏', 'success')
  } finally {
    removing.value = ''
  }
}

async function unfavoriteCourse(course) {
  removing.value = `course:${course.id}`
  try {
    await collectCourse(course.id)
    courses.value = courses.value.filter(c => c.id !== course.id)
    toast('已取消收藏', 'success')
  } finally {
    removing.value = ''
  }
}

function goJob(id) { router.push(`/job/${id}`) }
function goCourse(course) {
  if (course.status !== 1) return
  router.push(`/course/${course.id}`)
}
function salary(j) {
  return j.salaryMin != null && j.salaryMax != null ? `${j.salaryMin}–${j.salaryMax}K` : '面议'
}
function price(c) {
  return c.isFree === 1 ? '免费' : `¥${c.price}`
}
</script>

<template>
  <div class="container page">
    <header class="head">
      <p class="eyebrow">SAVED</p>
      <h1 class="font-display page-title">我的收藏</h1>
      <p class="sub">课程与职位，先收着，想清楚了再决定。</p>
    </header>

    <!-- 两个分区共用一个列表容器：切换时只换内容，不换骨架 -->
    <div class="tabs" role="tablist" aria-label="收藏分类">
      <button
        v-if="isStudent"
        role="tab"
        :aria-selected="tab === 'job'"
        class="tab"
        :class="{ active: tab === 'job' }"
        @click="tab = 'job'"
      >
        职位<span class="count">{{ jobs.length }}</span>
      </button>
      <button
        role="tab"
        :aria-selected="tab === 'course'"
        class="tab"
        :class="{ active: tab === 'course' }"
        @click="tab = 'course'"
      >
        课程<span class="count">{{ courses.length }}</span>
      </button>
    </div>

    <div v-if="loading" class="state">正在取回收藏…</div>

    <template v-else>
      <!-- 职位 -->
      <div v-if="tab === 'job'" class="sheet">
        <div v-if="!jobs.length" class="state">
          <p class="state-title">还没有收藏的职位</p>
          <p class="state-sub">看到合适的先收着，投递前再对比。</p>
          <button class="btn btn-ghost btn-sm" @click="router.push('/job')">去职位列表</button>
        </div>

        <template v-else>
        <article v-for="j in jobs" :key="j.id" class="item">
          <button class="item-main" @click="goJob(j.id)">
            <span class="item-title">{{ j.jobName }}</span>
            <span class="item-meta">
              {{ j.companyName }}
              <i class="sep"></i>{{ j.city || '城市不限' }}
              <i class="sep"></i>{{ j.education || '学历不限' }}
              <i class="sep"></i>{{ j.experience || '经验不限' }}
            </span>
          </button>
          <div class="item-side">
            <span class="salary">{{ salary(j) }}</span>
            <button
              class="remove"
              :disabled="removing === `job:${j.id}`"
              @click="unfavoriteJob(j)"
            >{{ removing === `job:${j.id}` ? '处理中' : '取消收藏' }}</button>
          </div>
        </article>
        </template>
      </div>

      <!-- 课程 -->
      <div v-else class="sheet">
        <div v-if="!courses.length" class="state">
          <p class="state-title">还没有收藏的课程</p>
          <p class="state-sub">课程详情页点「收藏」，就会出现在这里。</p>
          <button class="btn btn-ghost btn-sm" @click="router.push('/course')">去课程中心</button>
        </div>

        <template v-else>
        <article v-for="c in courses" :key="c.id" class="item">
          <button class="item-main course" @click="goCourse(c)">
            <span class="cover" :style="c.coverImage ? { backgroundImage: `url(${c.coverImage})` } : {}"></span>
            <span class="course-text">
              <span class="item-title">
                {{ c.courseName }}
                <span v-if="c.status !== 1" class="off">已下架</span>
              </span>
              <span class="item-meta">
                {{ c.teacherName || '讲师待定' }}
                <i class="sep"></i>{{ courseTypeText(c.courseType) }}
                <i class="sep"></i>{{ c.courseLevel || '不限' }}
              </span>
            </span>
          </button>
          <div class="item-side">
            <span class="salary" :class="{ free: c.isFree === 1 }">{{ price(c) }}</span>
            <button
              class="remove"
              :disabled="removing === `course:${c.id}`"
              @click="unfavoriteCourse(c)"
            >{{ removing === `course:${c.id}` ? '处理中' : '取消收藏' }}</button>
          </div>
        </article>
        </template>
      </div>

      <p v-if="current.length" class="foot">
        共 {{ current.length }} 条 · 取消收藏后不会删除学习记录与投递记录
      </p>
    </template>
  </div>
</template>

<style scoped>
.head { margin-bottom: 22px; }
.eyebrow { color: var(--text-faint); font-size: 11px; letter-spacing: .22em; text-transform: uppercase; }
.head .page-title { margin: 6px 0 6px; }
.sub { color: var(--text-dim); font-size: 14px; }

/* 分区切换：下划线跟随，而不是胶囊按钮 */
.tabs { display: flex; gap: 26px; border-bottom: 1px solid var(--fern); margin-bottom: 4px; }
.tab {
  position: relative;
  display: inline-flex;
  align-items: baseline;
  gap: 7px;
  padding: 10px 2px 12px;
  border: none;
  background: transparent;
  color: var(--text-dim);
  font-size: 14.5px;
  cursor: pointer;
  transition: color .15s;
}
.tab:hover { color: var(--text); }
.tab.active { color: var(--text); font-weight: 600; }
.tab.active::after {
  content: '';
  position: absolute;
  left: 0; right: 0; bottom: -1px;
  height: 2px;
  background: var(--firefly);
}
.count {
  font-size: 11.5px;
  font-weight: 500;
  color: var(--text-faint);
  font-variant-numeric: tabular-nums;
}
.tab.active .count { color: var(--firefly-soft); }

/* 列表：一张纸上的若干行，不做一叠卡片 */
.sheet { background: var(--moss); border: 1px solid var(--fern); border-radius: 12px; padding: 4px 22px; }
.item {
  display: flex;
  align-items: center;
  gap: 20px;
  padding: 18px 0;
  border-bottom: 1px solid var(--fern);
}
.item:last-child { border-bottom: none; }
.item-main {
  flex: 1;
  min-width: 0;
  display: flex;
  flex-direction: column;
  align-items: flex-start;
  gap: 6px;
  padding: 0;
  border: none;
  background: transparent;
  text-align: left;
  cursor: pointer;
}
.item-main.course { flex-direction: row; align-items: center; gap: 14px; }
.item-title {
  display: flex;
  align-items: center;
  gap: 8px;
  font-size: 15.5px;
  font-weight: 600;
  color: var(--text);
  transition: color .15s;
}
.item-main:hover .item-title { color: var(--firefly-soft); }
.item-meta { color: var(--text-faint); font-size: 12.5px; }
.sep { display: inline-block; width: 1px; height: 9px; margin: 0 8px; background: var(--fern); vertical-align: -1px; }

.cover {
  flex-shrink: 0;
  width: 74px;
  height: 46px;
  border-radius: 4px;
  background-color: #eef4ef;
  background-size: cover;
  background-position: center;
  border: 1px solid var(--fern);
}
.course-text { display: flex; flex-direction: column; gap: 5px; min-width: 0; }

.off { padding: 1px 7px; border-radius: 3px; background: rgba(100, 116, 139, .14); color: #475569; font-size: 11px; font-weight: 500; }

.item-side { display: flex; align-items: center; gap: 16px; flex-shrink: 0; }
.salary { color: var(--firefly-soft); font-weight: 600; font-size: 14.5px; font-variant-numeric: tabular-nums; }
.salary.free { color: var(--lichen); }
.remove {
  padding: 5px 11px;
  border: 1px solid transparent;
  border-radius: 999px;
  background: transparent;
  color: var(--text-dim);
  font-size: 12.5px;
  cursor: pointer;
  transition: color .15s, border-color .15s, background .15s;
}
.remove:hover:not(:disabled) { color: #b91c1c; border-color: rgba(220, 38, 38, .3); background: rgba(220, 38, 38, .04); }
.remove:disabled { opacity: .5; cursor: default; }

.state { text-align: center; padding: 64px 0; }
.state-title { color: var(--text); font-size: 15px; font-weight: 600; }
.state-sub { color: var(--text-faint); font-size: 13px; margin: 6px 0 16px; }
.foot { margin-top: 14px; color: var(--text-faint); font-size: 12px; }

@media (max-width: 720px) {
  .sheet { padding: 2px 16px; }
  .item { align-items: flex-start; flex-direction: column; gap: 10px; }
  .item-side { align-self: stretch; justify-content: space-between; }
  .cover { width: 58px; height: 38px; }
}
</style>
