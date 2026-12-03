<script setup>
import { computed, onMounted, ref } from 'vue'
import { useRoute } from 'vue-router'
import { detail } from '@/api/course'
import AssistantChat from '@/components/AssistantChat.vue'

const route = useRoute()
const chat = ref(null)
const hasMessages = ref(false)

// 从课程学习页跳进来时带 ?courseId=。后端不按课程检索，这一条只作为
// 「用户正在学这门课」的背景提示，帮模型挑重点，不改变回答范围。
const courseId = ref(Number(route.query.courseId) || null)
const courseName = ref('')

const context = computed(() => courseName.value)

onMounted(async () => {
  if (!courseId.value) return
  try {
    const data = await detail(courseId.value)
    courseName.value = data.course?.courseName || ''
  } catch {
    // 课程查不到就当没有背景，不至于整页打不开
    courseId.value = null
  }
})

function dropContext() {
  courseId.value = null
  courseName.value = ''
}
</script>

<template>
  <div class="container ask">
    <header class="bar">
      <p class="brand">
        问渡口<span class="brand-dot">·</span><span class="brand-en">FERRY</span>
      </p>
      <div class="bar-side">
        <span v-if="courseName" class="ctx" :title="courseName">
          {{ courseName }}
          <button class="ctx-x" aria-label="取消课程背景" @click="dropContext">×</button>
        </span>
        <button v-if="hasMessages" class="new" @click="chat?.clear()">新对话</button>
      </div>
    </header>

    <!-- 只有一个提问入口：问学习内容还是问岗位，交给服务端判断 -->
    <div class="stage">
      <AssistantChat
        ref="chat"
        scope="auto"
        :context="context"
        @has-messages="hasMessages = $event"
      />
    </div>
  </div>
</template>

<style scoped>
.ask {
  display: flex;
  flex-direction: column;
  /* 顶部只有一条固定导航（约 66px），减去它让输入框正好落在视口底部 */
  height: calc(100vh - 78px);
  min-height: 520px;
  padding-top: 10px;
}

.bar {
  /* 与对话列同宽、居中：太宽的输入框会让一行字跑得很长，读起来累 */
  width: 100%;
  max-width: 780px;
  margin: 0 auto;
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  flex-shrink: 0;
  padding-bottom: 14px;
  border-bottom: 1px solid var(--fern);
}
.brand {
  display: flex;
  align-items: baseline;
  gap: 6px;
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: 17px;
  font-weight: 600;
  color: var(--text);
  letter-spacing: .01em;
}
.brand-dot { color: var(--firefly); }
.brand-en { font-family: inherit; font-size: 10.5px; letter-spacing: .2em; color: var(--text-faint); }

.bar-side { display: flex; align-items: center; gap: 10px; min-width: 0; }
.ctx {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 22em;
  padding: 3px 8px 3px 10px;
  border-radius: 999px;
  background: rgba(255, 255, 255, .65);
  border: 1px solid var(--fern);
  color: var(--text-dim);
  font-size: 12px;
  overflow: hidden;
  text-overflow: ellipsis;
  white-space: nowrap;
}
.ctx-x {
  border: none;
  background: transparent;
  color: var(--text-faint);
  font-size: 14px;
  line-height: 1;
  cursor: pointer;
}
.ctx-x:hover { color: var(--text); }
.new {
  padding: 5px 12px;
  border: 1px solid var(--fern);
  border-radius: 999px;
  background: transparent;
  color: var(--text-dim);
  font-size: 12.5px;
  cursor: pointer;
  transition: color .15s, border-color .15s;
}
.new:hover { color: var(--text); border-color: var(--text-faint); }

.stage {
  flex: 1;
  min-height: 0;
  width: 100%;
  max-width: 780px;
  margin: 0 auto;
  display: flex;
  padding-top: 4px;
}
.stage > * { flex: 1; min-height: 0; }

@media (max-width: 760px) {
  .ask { height: calc(100vh - 66px); min-height: 480px; }
  .brand-en { display: none; }
  .ctx { max-width: 12em; }
}
</style>
