<script setup>
import { ref, computed, onMounted } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { detail, collect } from '@/api/course'
import { add as addCart } from '@/api/cart'
import { useAuthStore } from '@/store/auth'
import { toast } from '@/utils/toast'
import { formatDuration } from '@/utils/time'
import { courseTypeText } from '@/utils/status'
import CourseReviewPanel from '@/components/CourseReviewPanel.vue'

const route = useRoute(), router = useRouter(), auth = useAuthStore()
const data = ref({ course: null, chapters: [] })
onMounted(async () => { data.value = await detail(route.params.id) })

/** 自己发布的课程：可以免费学习，但不能给自己打分（后端同样拒绝） */
const isOwnCourse = computed(() => auth.userInfo?.id != null
  && data.value.course?.teacherId != null
  && data.value.course.teacherId === auth.userInfo.id)
const canReview = computed(() => !!data.value.purchased && (auth.role === 0 || auth.role === 1) && !isOwnCourse.value)

/** 章节类型：老数据没有 contentType 时按「有视频地址即视频，否则图文」兜底 */
const CHAPTER_TYPE_LABEL = { 1: '视频', 2: '图文', 3: '图片', 4: '附件' }
function chapterType(ch) {
  const t = Number(ch?.contentType)
  if (t >= 1 && t <= 4) return t
  return ch?.videoUrl ? 1 : 2
}

// 技术体系 / 技术方向是多选（B3 起由 course_tag 承载）。
// 旧接口只给单值时也兼容：没有数组就退回旧字段，避免「升级后标签区变空」。
const techTags = computed(() => {
  const c = data.value.course
  if (!c) return []
  const systems = Array.isArray(c.techSystems) && c.techSystems.length ? c.techSystems : (c.techSystem ? [c.techSystem] : [])
  const directions = Array.isArray(c.techDirections) && c.techDirections.length ? c.techDirections : (c.techDirection ? [c.techDirection] : [])
  return [...systems, ...directions]
})

async function onCollect() {
  if (!auth.isLogin) return router.push('/login')
  // 接口是开关：收藏 / 取消收藏都走它，本地状态跟着翻面
  await collect(route.params.id)
  data.value.collected = !data.value.collected
  toast(data.value.collected ? '已收藏，可在「我的收藏」查看' : '已取消收藏', 'success')
}
async function onStudy() {
  if (!auth.isLogin) return router.push('/login')
  // 学员和讲师都能学习；企业/管理员没有课程消费能力
  if (auth.role !== 0 && auth.role !== 1) return toast('当前角色不可学习课程', 'info')
  router.push(`/course/study/${route.params.id}`)
}
async function onCart() {
  if (!auth.isLogin) return router.push('/login')
  if (auth.role !== 0 && auth.role !== 1) return toast('当前角色不可购买课程', 'info')
  await addCart(route.params.id)
  toast('已加入购物车，请结算支付后学习', 'success')
  router.push('/cart')
}
</script>

<template>
  <div class="container page" v-if="data.course">
    <div class="detail-grid">
      <main>
        <div class="tags">
          <span class="tag tag--type">{{ courseTypeText(data.course.courseType) }}</span>
          <span class="tag tag--slate">{{ data.course.courseLevel || '不限' }}</span>
          <span class="tag" :class="data.course.isFree ? 'tag--emerald' : 'tag--amber'">{{ data.course.isFree ? '免费' : '付费' }}</span>
          <span v-for="t in techTags" :key="t" class="tag">{{ t }}</span>
        </div>
        <h1 class="font-display title">{{ data.course.courseName }}</h1>
        <!-- rating=null 表示「还没有人评」，必须显示「暂无评分」而不是「评分 0.0」（A-S1-6） -->
        <p class="meta">
          {{ data.course.teacherName || '—' }} ·
          <span v-if="data.course.rating != null">评分 {{ Number(data.course.rating).toFixed(1) }}（{{ data.course.reviewCount || 0 }} 条评价）</span>
          <span v-else>暂无评分</span>
          · {{ data.course.enrollCount }} 人报名
        </p>

        <h2 class="font-display sec">课程说明</h2>
        <p class="desc">{{ data.course.description || '暂无说明' }}</p>

        <h2 class="font-display sec">章节</h2>
        <ol class="chapters">
          <li v-for="(ch, i) in data.chapters" :key="ch.id">
            <span class="no font-display">{{ String(i + 1).padStart(2, '0') }}</span>
            <span class="ch-name">{{ ch.chapterName }}</span>
            <span class="ch-type">{{ CHAPTER_TYPE_LABEL[chapterType(ch)] }}</span>
            <span class="ch-dur">{{ chapterType(ch) === 1 ? formatDuration(ch.duration) : '' }}</span>
          </li>
        </ol>

        <!-- 评价面板：学员和讲师 + 有学习权才能提交；游客也能看评价列表 -->
        <CourseReviewPanel
          :course-id="route.params.id"
          :can-review="canReview"
          :own-course="isOwnCourse"
          :logged-in="auth.isLogin" />
      </main>

      <aside>
        <div class="panel side-card">
          <div class="plate" :style="data.course.coverImage ? { backgroundImage: `url(${data.course.coverImage})` } : {}"></div>
          <p class="side-price">{{ data.course.isFree ? '免费' : '¥' + data.course.price }}</p>
          <!-- 已购（含免费课）只给「继续学习」，不再显示「加入购物车」：
               已购的人点加购只会吃一个 400「您已购买该课程」，纯属自找报错 -->
          <button v-if="data.purchased" class="btn btn-primary" style="width:100%" @click="onStudy">
            {{ data.course.isFree ? '开始学习' : '继续学习' }}
          </button>
          <button v-else class="btn btn-primary" style="width:100%" @click="onCart">加入购物车</button>
          <button class="btn btn-ghost" :class="{ 'is-collected': data.collected }" style="width:100%; margin-top:10px" @click="onCollect">
            {{ data.collected ? '已收藏' : '收藏' }}
          </button>
        </div>
      </aside>
    </div>
  </div>
</template>

<style scoped>

/* 已收藏：按钮不能还是「收藏」，否则用户会以为没点上 */
.btn-ghost.is-collected { color: var(--firefly-soft); border-color: rgba(79, 116, 184, .55); background: rgba(79, 116, 184, .14); }
.detail-grid { display: grid; grid-template-columns: 1fr 300px; gap: 40px; }
.tags { display: flex; gap: 8px; margin-bottom: 12px; }
.title { font-size: 2.2rem; line-height: 1.3; }
.meta { color: var(--text-dim); font-size: 14px; margin: 10px 0 26px; }
.sec { font-size: 1.4rem; margin: 28px 0 14px; }
.desc { color: var(--text-dim); max-width: 68ch; }

.chapters { list-style: none; }
.chapters li { display: flex; align-items: center; gap: 16px; padding: 13px 4px; border-bottom: 1px solid var(--fern); }
.chapters .no { color: var(--text-faint); width: 2rem; font-size: 1.1rem; }
.ch-name { flex: 1; }
.ch-type { color: var(--text-faint); font-size: 12px; border: 1px solid var(--fern); border-radius: 999px; padding: 1px 9px; }
.ch-dur { color: var(--text-dim); font-size: 13px; min-width: 44px; text-align: right; }

.side-card { position: sticky; top: 90px; }
.plate { height: 150px; border-radius: var(--radius); background: linear-gradient(135deg, #d7e7db, #bfd6c5) center/cover; margin-bottom: 14px; }
.side-price { font-size: 1.6rem; font-weight: 700; color: var(--firefly-soft); margin-bottom: 14px; }
@media (max-width: 820px) { .detail-grid { grid-template-columns: 1fr; } .side-card { position: static; } }
</style>
