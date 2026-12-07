<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { mine } from '@/api/course'
import { courseTypeText } from '@/utils/status'
import StatusTag from '@/components/StatusTag.vue'

const router = useRouter()
const courses = ref([])
onMounted(async () => { courses.value = await mine() })

/**
 * 这门课现在还能不能进学习页。
 *
 * 下架/待审核/驳回/已停开都不行。以前后端把下架课程直接从「我的课程」里过滤掉，
 * 学生的已购课程会凭空消失（A-3）；现在后端照常返回并带上 status/deleted，
 * 由这里把入口置灰——「按钮灰着 + 写清原因」远好于「点了才弹错误」。
 */
function learnable(c) {
  return c.status === 1 && !c.deleted
}

function goStudy(c) {
  if (!learnable(c)) return          // 关键：不可学时点击不发任何请求
  router.push(`/course/study/${c.id}`)
}

function stateHint(c) {
  if (c.deleted) return '课程已停开，暂时无法学习'
  if (c.status !== 1) return '课程已下架，暂时无法学习'
  return ''
}
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">我的课程</h1>

    <div v-if="courses.length">
      <ul class="course-list">
        <li v-for="c in courses" :key="c.id" class="course-item" :class="{ inactive: !learnable(c) }">
          <div class="cover" :style="c.coverImage ? { backgroundImage: `url(${c.coverImage})` } : {}"></div>
          <div class="main">
            <p class="name">
              {{ c.courseName }}
              <StatusTag :status="c.status" type="course" />
              <span v-if="c.deleted" class="tag tag--slate">已停开</span>
            </p>
            <p class="meta">
              {{ c.teacherName || '—' }} · {{ c.courseLevel || '不限' }} · {{ courseTypeText(c.courseType) }}
              · <span class="rating">{{ c.rating != null ? '★ ' + Number(c.rating).toFixed(1) : '暂无评分' }}</span>
            </p>
            <p v-if="stateHint(c)" class="hint">{{ stateHint(c) }}</p>
          </div>
          <button
            class="btn btn-primary btn-sm"
            :disabled="!learnable(c)"
            @click="goStudy(c)"
          >{{ learnable(c) ? '去学习' : '暂不可学' }}</button>
        </li>
      </ul>
    </div>
    <div v-else class="empty">
      <p>还没有已购课程，去挑一门吧</p>
      <button class="btn btn-primary" style="margin-top:16px" @click="router.push('/course')">去逛一逛课程</button>
    </div>
  </div>
</template>

<style scoped>
.course-list { list-style: none; }
.course-item { display: flex; align-items: center; gap: 16px; padding: 14px; background: var(--moss); border: 1px solid var(--fern); border-radius: var(--radius-card); margin-bottom: 12px; }
/* 不可学的课压暗一档，和可学的区分开，但课程信息仍然可读 */
.course-item.inactive .cover, .course-item.inactive .name { opacity: .6; }
.cover { width: 110px; height: 66px; border-radius: var(--radius); background: linear-gradient(135deg, #d7e7db, #bfd6c5) center/cover; flex-shrink: 0; }
.main { flex: 1; }
.name { font-weight: 600; display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.meta { color: var(--text-dim); font-size: 13px; margin-top: 4px; }
.hint { color: var(--text-faint); font-size: 12.5px; margin-top: 4px; }
</style>
