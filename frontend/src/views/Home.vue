<script setup>
import { ref, onMounted, onBeforeUnmount, onUpdated } from 'vue'
import { list as courseList } from '@/api/course'
import { list as jobList } from '@/api/job'
import { useAuthStore } from '@/store/auth'

const auth = useAuthStore()
const courses = ref([]), jobs = ref([])
const deckRef = ref(null)
let raf = 0

const clamp = (v) => Math.min(1, Math.max(0, v))

// 滚动折叠：下一张卡片接近吸顶位置时，上一张缩小、淡出，形成卡片被“折过去”的层次
const updateDeck = () => {
  const cards = deckRef.value?.querySelectorAll('[data-deck-card]')
  if (!cards || !cards.length) return
  const stickyTop = 84
  const trigger = stickyTop + Math.min(window.innerHeight * 0.48, 360)
  cards.forEach((card, i) => {
    const next = cards[i + 1]
    let fold = 0
    if (next) {
      const nextTop = next.getBoundingClientRect().top
      fold = clamp((trigger - nextTop) / (trigger - stickyTop))
    }
    card.style.setProperty('--fold', fold.toFixed(3))
  })
}

const onScroll = () => {
  if (raf) return
  raf = requestAnimationFrame(() => {
    updateDeck()
    raf = 0
  })
}

onMounted(async () => {
  updateDeck()
  window.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('resize', onScroll)

  // 企业端没有课程、讲师端没有职位：不拉对应数据，首页就不会出现点了被弹走的入口
  const [jobRes, courseRes] = await Promise.all([
    auth.role === 1 ? Promise.resolve(null) : jobList({ page: 1, size: 4 }),
    auth.role === 3 ? Promise.resolve(null) : courseList({ page: 1, size: 5, sortBy: 'enroll', order: 'desc' })
  ])
  if (jobRes) jobs.value = jobRes.list
  if (courseRes) courses.value = courseRes.list
})

onBeforeUnmount(() => {
  window.removeEventListener('scroll', onScroll)
  window.removeEventListener('resize', onScroll)
  if (raf) cancelAnimationFrame(raf)
})

onUpdated(updateDeck)
</script>

<template>
  <div class="container page">
    <div ref="deckRef" class="home-deck">
      <section class="hero deck-card" data-deck-card>
        <div class="hero-copy">
          <h1 class="font-display">渡口</h1>
          <p>课程是岸，岗位是岸。中间那一段水，这里有船。</p>
          <div class="flex">
            <router-link v-if="auth.role !== 3" to="/course" class="btn btn-primary">开始探索</router-link>
            <router-link v-if="auth.role !== 1" to="/job" class="btn" :class="auth.role === 3 ? 'btn-primary' : 'btn-ghost'">寻找职位</router-link>
          </div>
        </div>
        <div class="hero-light" aria-hidden="true"></div>
        <div class="scroll-hint" aria-hidden="true">
          <span class="scroll-hint-dot"></span>
          <span>向下滚动切换</span>
        </div>
      </section>

      <section v-if="auth.role !== 3" class="panel deck-card" data-deck-card>
        <div class="flex between section-head">
          <h2 class="font-display">热门课程</h2>
          <router-link to="/course" class="more">查看全部课程</router-link>
        </div>
        <ol class="rank">
          <li v-for="(c, i) in courses" :key="c.id">
            <span class="no font-display">{{ String(i + 1).padStart(2, '0') }}</span>
            <router-link :to="`/course/${c.id}`" class="rank-main">
              <span class="rank-name">{{ c.courseName }}</span>
              <span class="rank-meta">{{ c.teacherName || '—' }} · <template v-if="c.rating != null">★ {{ Number(c.rating).toFixed(1) }} · </template><template v-else>暂无评分 · </template>{{ c.enrollCount }} 人报名</span>
            </router-link>
            <span class="rank-price">{{ c.isFree ? '免费' : '¥' + c.price }}</span>
          </li>
        </ol>
      </section>

      <section v-if="auth.role !== 1" class="panel deck-card" data-deck-card>
        <div class="flex between section-head">
          <h2 class="font-display">最新职位</h2>
          <router-link to="/job" class="more">查看全部职位</router-link>
        </div>
        <ul class="jobs">
          <li v-for="j in jobs" :key="j.id">
            <router-link :to="`/job/${j.id}`" class="job-row">
              <span class="job-name">{{ j.jobName }}</span>
              <span class="job-company">{{ j.companyName || '—' }}</span>
              <span class="job-city">{{ j.city || '—' }}</span>
              <span class="job-salary">{{ j.salaryMin }}–{{ j.salaryMax }}K</span>
            </router-link>
          </li>
        </ul>
      </section>
    </div>
  </div>
</template>

<style scoped>
.home-deck {
  position: relative; display: flex; flex-direction: column; gap: 28px;
  padding-bottom: 14vh;
}
.deck-card {
  position: sticky; top: 84px; z-index: 1;
  min-height: 440px;
  transform-origin: top center;
  transform: translate3d(0, calc(var(--fold, 0) * -12px), 0) scale(calc(1 - var(--fold, 0) * .04));
  opacity: calc(1 - var(--fold, 0) * .42);
  filter: blur(calc(var(--fold, 0) * 1.2px));
  will-change: transform, opacity;
}
.hero {
  position: relative; display: flex; align-items: center; overflow: hidden;
  padding: 44px 40px; background: linear-gradient(135deg, rgba(255,255,255,.92), rgba(255,255,255,.72));
  border: 1px solid rgba(207,224,210,.9);
  border-radius: var(--radius-card); min-height: 440px;
  backdrop-filter: blur(10px);
  box-shadow: 0 24px 60px rgba(23,48,31,.08);
}
/* .hero 的 position:relative 会覆盖 .deck-card 的 sticky，必须在后面提权 */
.hero.deck-card { position: sticky; }
.hero::before {
  content: ""; position: absolute; right: -14%; top: -58%; width: 80%; height: 215%;
  background: conic-gradient(from 210deg at 55% 45%, transparent 0deg,
    rgba(45,212,191,.20) 58deg, rgba(139,92,246,.18) 128deg,
    rgba(74,222,128,.10) 180deg, transparent 250deg);
  filter: blur(48px);
  animation: hero-aurora 24s ease-in-out infinite alternate;
  pointer-events: none;
}
.hero-copy { position: relative; z-index: 2; max-width: 36rem; text-align: left; }
.hero h1 { font-size: 3.2rem; line-height: 1.2; margin-bottom: 1rem; }
.hero p { color: var(--text-dim); font-size: 1.05rem; margin-bottom: 2rem; }
.hero-light {
  position: absolute; left: -8%; bottom: -34%; width: 72%; height: 135%;
  background: linear-gradient(110deg, transparent 36%, rgba(45,212,191,.18) 52%,
    rgba(139,92,246,.16) 66%, transparent 82%);
  filter: blur(18px);
  transform: skewX(-8deg);
  animation: hero-light-drift 20s ease-in-out infinite alternate;
}
.scroll-hint {
  position: absolute; left: 40px; bottom: 22px; z-index: 2;
  display: flex; align-items: center; gap: 8px;
  color: var(--text-faint); font-size: 12px; letter-spacing: .12em;
}
.scroll-hint-dot {
  width: 6px; height: 6px; border-radius: 50%;
  background: var(--firefly); box-shadow: 0 0 0 4px rgba(168,199,250,.12);
  animation: hint-pulse 2.4s ease-in-out infinite;
}
@keyframes hint-pulse {
  0%, 100% { transform: translateY(0); opacity: .5; }
  50% { transform: translateY(4px); opacity: 1; }
}

.section-head { margin-bottom: 18px; }
.section-head h2 { font-size: 1.6rem; }
.more { color: var(--text-dim); font-size: 14px; }
.more:hover { color: var(--firefly-soft); }

.rank { list-style: none; }
.rank li { display: flex; align-items: center; gap: 20px; padding: 16px 6px; border-bottom: 1px solid var(--fern); }
.rank li:last-child { border-bottom: none; }
.rank .no { font-size: 1.5rem; color: var(--text-faint); width: 2.4rem; }
.rank li:first-child .no { color: var(--firefly); }
.rank-main { flex: 1; display: flex; flex-direction: column; }
.rank-name { font-size: 16px; font-weight: 600; }
.rank-meta { font-size: 13px; color: var(--text-dim); }
.rank-price { color: var(--firefly-soft); font-weight: 600; }

.jobs { list-style: none; }
.jobs li { border-bottom: 1px solid var(--fern); }
.jobs li:last-child { border-bottom: none; }
.job-row { display: flex; align-items: center; gap: 16px; padding: 16px 6px; transition: .18s; }
.job-row:hover { background: rgba(168,199,250,.06); }
.job-name { flex: 1; font-weight: 600; }
.job-company { color: var(--text-dim); width: 200px; }
.job-city { color: var(--text-faint); width: 90px; }
.job-salary { color: var(--lichen); font-weight: 600; width: 110px; text-align: right; }

@media (max-width: 760px) {
  .home-deck { gap: 24px; padding-bottom: 0; }
  .deck-card {
    position: relative; top: auto; min-height: 0;
    transform: none !important; opacity: 1 !important; filter: none !important;
  }
  /* 提权覆盖 .hero.deck-card 的 sticky */
  .hero.deck-card { position: relative; }
  .scroll-hint { display: none; }
  .hero { min-height: 320px; }
}
@media (max-width: 700px) {
  .job-company, .job-city { display: none; }
  .hero h1 { font-size: 2.3rem; }
  .hero::before { opacity: .55; }
}
</style>
