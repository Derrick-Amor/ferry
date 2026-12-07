<script setup>
import { computed } from 'vue'
import { courseTypeText } from '@/utils/status'

const props = defineProps({ course: Object })

/**
 * 已购（含免费课——后端对免费课也返回 purchased=true）时，卡片主按钮变成「继续学习」，
 * 直接进学习页；未购才是「立即购买」，先进详情页。
 *
 * 为什么按钮不放进 `<router-link>` 里面：整个卡片是链接时，内部再放一个链接/按钮
 * 就是「a 套 a」（HTML 不允许，点击落到哪一层也没保证），拿键盘 Tab 还会重复聚焦。
 * 所以卡片主体保持是链接，按钮作为平级元素放在下方，各指各的目标。
 */
const owned = computed(() => props.course?.purchased === true)
/** 评分统一保留一位小数：后端可能给 4 或 4.0，卡片上始终显示 4.0 */
const ratingText = computed(() => (props.course?.rating == null ? '' : Number(props.course.rating).toFixed(1)))
const target = computed(() => (owned.value
  ? `/course/study/${props.course.id}`
  : `/course/${props.course.id}`))
const ctaText = computed(() => {
  if (!owned.value) return '立即购买'
  // 免费课谈不上「继续」——第一次点就是开始学；付费课才是回来接着学
  return props.course?.isFree === 1 ? '开始学习' : '继续学习'
})
</script>
<template>
  <div class="specimen">
    <router-link :to="`/course/${course.id}`" class="card-link">
      <div class="plate" :style="course.coverImage ? { backgroundImage: `url(${course.coverImage})` } : {}">
        <span class="tag tag--type">{{ courseTypeText(course.courseType) }}</span>
        <span v-if="owned" class="tag tag--emerald owned-tag">已购</span>
      </div>
      <div class="body">
        <h3 class="name">{{ course.courseName }}</h3>
        <p class="meta">{{ course.teacherName || '—' }} · {{ course.courseLevel || '不限' }}</p>
        <!-- 综合评分：null 表示还没有人评价，显示「暂无评分」而不是 0.0 -->
        <p class="rating">
          <template v-if="course.rating != null">
            <span class="star">★</span>{{ ratingText }}
            <span class="count">（{{ course.reviewCount || 0 }} 条）</span>
          </template>
          <span v-else class="none">暂无评分</span>
        </p>
        <p class="price">{{ course.isFree ? '免费' : '¥' + course.price }}</p>
      </div>
    </router-link>
    <router-link :to="target" class="btn btn-sm cta" :class="owned ? 'btn-primary' : 'btn-ghost'">
      {{ ctaText }}
    </router-link>
  </div>
</template>

<style scoped>
.specimen {
  display: flex; flex-direction: column; gap: 12px;
  padding: 14px; border-left: 2px solid var(--fern);
  background: var(--moss); border-radius: 0 var(--radius-card) var(--radius-card) 0;
  transition: border-color .18s, transform .18s;
}
.specimen:hover { border-left-color: var(--firefly); transform: translateY(-2px); }
/* 主体链接：封面/标题/价格都能进详情 */
.card-link { display: flex; flex-direction: column; gap: 12px; }
.plate { height: 140px; border-radius: var(--radius); background: linear-gradient(135deg, #d7e7db, #bfd6c5) center/cover; position: relative; }
.plate .tag { position: absolute; top: 10px; left: 10px; }
.plate .owned-tag { left: auto; right: 10px; }
.name { font-size: 16px; line-height: 1.4; }
.meta { font-size: 13px; color: var(--text-dim); }
.rating { font-size: 12.5px; color: var(--text-dim); display: flex; align-items: center; gap: 3px; }
.star { color: #d99a2b; font-size: 13px; line-height: 1; }
.count, .none { color: var(--text-faint); }
.price { color: var(--firefly-soft); font-weight: 600; }
/* 按钮独占一行，不挤进链接内部 */
.cta { width: 100%; }
</style>
