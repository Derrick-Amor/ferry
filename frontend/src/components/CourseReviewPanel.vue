<script setup>
import { ref, computed, onMounted } from 'vue'
import { reviews, submitReview } from '@/api/course'
import { toast } from '@/utils/toast'

/**
 * 课程评价面板（S-1）。
 *
 * 评价门槛是「有学习权」（后端 canStudy 判定），前端只负责：
 * 没有学习权时不显示表单，改为一句可操作的提示。
 * 匿名只影响昵称展示，评分照常参与聚合。
 */
const props = defineProps({
  courseId: { type: [Number, String], required: true },
  /** 当前用户能否评价（= 有学习权且不是课程作者，由详情页计算） */
  canReview: { type: Boolean, default: false },
  /** 是否是当前用户自己发布的课程：能学但不能自评 */
  ownCourse: { type: Boolean, default: false },
  /** 是否登录；未登录时提示先登录 */
  loggedIn: { type: Boolean, default: false }
})

const data = ref({ list: [], total: 0 })
const page = ref(1)
const size = 5
const loading = ref(false)
const submitting = ref(false)
const score = ref(5)
const content = ref('')
const anonymous = ref(false)

const hasMore = computed(() => data.value.list.length < data.value.total)
const averageText = computed(() => {
  if (!data.value.list.length) return ''
  const sum = data.value.list.reduce((acc, r) => acc + Number(r.score || 0), 0)
  return (sum / data.value.list.length).toFixed(1)
})

async function load(append = false) {
  loading.value = true
  try {
    const res = await reviews(props.courseId, { page: page.value, size })
    data.value = {
      list: append ? [...data.value.list, ...(res.list || [])] : (res.list || []),
      total: res.total || 0
    }
  } finally {
    loading.value = false
  }
}

onMounted(() => load())

function loadMore() {
  page.value += 1
  load(true)
}

async function submit() {
  if (submitting.value) return
  if (content.value.length > 500) return toast('评论不能超过 500 字', 'error')
  submitting.value = true
  try {
    await submitReview(props.courseId, {
      score: score.value,
      content: content.value.trim() || null,
      anonymous: anonymous.value ? 1 : 0
    })
    toast('评价已提交', 'success')
    content.value = ''
    anonymous.value = false
    page.value = 1
    await load()
  } catch (e) {
    // 失败原因（无学习权 / 评分越界）由拦截器 toast
  } finally {
    submitting.value = false
  }
}

function fmtTime(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : ''
}
</script>

<template>
  <section class="review-panel">
    <div class="head">
      <h2 class="font-display sec">课程评价</h2>
      <span v-if="data.total" class="summary">{{ data.total }} 条 · 平均 {{ averageText }} 分</span>
    </div>

    <div v-if="canReview" class="form">
      <div class="stars" role="radiogroup" aria-label="评分">
        <button v-for="n in 5" :key="n" type="button" class="star"
                :class="{ active: n <= score }" :aria-label="`${n} 星`"
                @click="score = n">★</button>
        <span class="score-text">{{ score }} 分</span>
      </div>
      <textarea v-model="content" class="textarea" rows="3" maxlength="500"
                placeholder="说说这门课哪里讲得清楚、哪里还能更好（选填，500 字以内）"></textarea>
      <div class="form-foot">
        <label class="anon"><input type="checkbox" v-model="anonymous" /> 匿名评价</label>
        <button class="btn btn-primary btn-sm" :disabled="submitting" @click="submit">
          {{ submitting ? '提交中…' : '提交评价' }}
        </button>
      </div>
    </div>
    <p v-else-if="loggedIn && ownCourse" class="hint">这是您发布的课程，可以自己学习，但不能给自己的课程评分。</p>
    <p v-else-if="loggedIn" class="hint">获得该课程的学习权后即可评价（免费课开通学习即可）。</p>
    <p v-else class="hint">登录并学习该课程后可以发表评价。</p>

    <div v-if="loading && !data.list.length" class="empty-hint">加载中…</div>
    <div v-else-if="data.list.length" class="list">
      <article v-for="r in data.list" :key="r.id" class="item">
        <div class="item-head">
          <span class="nick">{{ r.nickname }}</span>
          <span class="item-stars">{{ '★'.repeat(r.score) }}<span class="dim">{{ '★'.repeat(5 - r.score) }}</span></span>
          <span class="time">{{ fmtTime(r.createTime) }}</span>
        </div>
        <p v-if="r.content" class="content">{{ r.content }}</p>
        <p v-else class="content dim">（未填写文字评价）</p>
      </article>
      <button v-if="hasMore" class="btn btn-ghost btn-sm more" :disabled="loading" @click="loadMore">
        {{ loading ? '加载中…' : '加载更多' }}
      </button>
    </div>
    <p v-else class="hint">还没有评价，学完后来写第一条。</p>
  </section>
</template>

<style scoped>
.review-panel { margin-top: 28px; }
.head { display: flex; align-items: baseline; gap: 12px; }
.sec { font-size: 1.4rem; margin: 0 0 14px; }
.summary { color: var(--text-dim); font-size: 13px; }

.form { border: 1px solid var(--fern); border-radius: var(--radius-card, 14px); padding: 14px; margin-bottom: 16px; }
.stars { display: flex; align-items: center; gap: 4px; margin-bottom: 10px; }
.star { border: none; background: none; cursor: pointer; font-size: 1.5rem; line-height: 1; color: var(--fern-strong, #c3d2c7); padding: 0 2px; }
.star.active { color: #f2b544; }
.score-text { color: var(--text-dim); font-size: 13px; margin-left: 8px; }
.form-foot { display: flex; align-items: center; justify-content: space-between; margin-top: 10px; }
.anon { color: var(--text-dim); font-size: 13px; display: flex; align-items: center; gap: 6px; }

.hint { color: var(--text-faint); font-size: 13px; }
.list { display: flex; flex-direction: column; gap: 12px; }
.item { border-bottom: 1px solid var(--fern); padding-bottom: 12px; }
.item-head { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.nick { color: var(--text); font-size: 13.5px; font-weight: 600; }
.item-stars { color: #f2b544; font-size: 13px; letter-spacing: 1px; }
.item-stars .dim { color: var(--fern-strong, #c3d2c7); }
.time { color: var(--text-faint); font-size: 12px; margin-left: auto; }
.content { color: var(--text-dim); font-size: 14px; line-height: 1.7; margin-top: 6px; white-space: pre-wrap; }
.content.dim { color: var(--text-faint); }
.more { align-self: flex-start; }
.empty-hint { color: var(--text-faint); font-size: 13px; }
</style>
