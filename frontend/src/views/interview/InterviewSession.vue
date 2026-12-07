<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { answer as submitAnswer, detail, streamQuestion } from '@/api/interview'
import { toast } from '@/utils/toast'

const route = useRoute()
const router = useRouter()
const id = computed(() => route.params.id)

/** 后端 InterviewTopic 的固定顺序（报告与进度条都按这个顺序展示） */
const TOPICS = [
  { key: 'self_intro', label: '自我介绍' },
  { key: 'project', label: '项目深挖' },
  { key: 'tech', label: '技术基础' },
  { key: 'match', label: '岗位匹配' },
  { key: 'ask_back', label: '反问' }
]

const MAX_ANSWER = 3000

const loading = ref(true)
const fatal = ref('')
const info = ref(null)

/** 已答轮次（不含 voided、不含当前未答题），只用于侧栏回看 */
const turns = ref([])

/** 当前题：{ seq, topic, topicLabel, kind, parentSeq, followupReason, resumed, question } */
const current = ref(null)
const streaming = ref(false)
const streamError = ref('')
const answer = ref('')
const submitting = ref(false)
const submitError = ref('')
const swapRemaining = ref(0)
const finished = ref(false)
/** 反问轮 AI 依据 JD 的回答；只有 ask_back 会填 */
const aiReply = ref('')
const restoreNotice = ref('')

let questionController = null
let elapsed = ref(0)
let timer = null

const answeredKeys = computed(() => new Set(turns.value.map(t => t.topic)))
const answeredCount = computed(() => answeredKeys.value.size)

const topicIndex = computed(() => {
  const i = TOPICS.findIndex(t => t.key === current.value?.topic)
  return i < 0 ? 0 : i + 1
})

const topicStates = computed(() => TOPICS.map(t => {
  if (current.value && current.value.topic === t.key && !finished.value) return 'current'
  return answeredKeys.value.has(t.key) ? 'done' : 'todo'
}))

const clock = computed(() => {
  const s = elapsed.value
  return `${String(Math.floor(s / 60)).padStart(2, '0')}:${String(s % 60).padStart(2, '0')}`
})

const canSubmit = computed(() => !!current.value && !streaming.value && !submitting.value && !!answer.value.trim())

function topicLabelOf(key) {
  return TOPICS.find(t => t.key === key)?.label || '面试'
}

function followupText(reason) {
  if (reason === 'too_short') return '你刚才的回答较短'
  if (reason === 'all_miss') return '这个点还没答到'
  return '围绕你刚才的回答再问一层'
}

/**
 * 统一整理 GET 详情里的 turns：
 * - 只有未作废且已作答的轮次进入「已答记录」；
 * - ask_back 轮的 aiReply 是「AI 依据 JD 的回答」，只用于展示，不参与任何评分逻辑；
 * - 字段缺失（后端未编译完）时回落为空串，页面静默不显示，不报错。
 */
function normalizeTurns(list) {
  return (list || [])
    .filter(t => !t.voided && t.answer != null)
    .map(t => ({
      seq: t.seq,
      topic: t.topic,
      topicLabel: t.topicLabel || topicLabelOf(t.topic),
      isFollowup: !!t.isFollowup,
      question: t.question || '',
      answer: t.answer,
      answerChars: t.answerChars,
      aiReply: t.topic === 'ask_back' ? (t.aiReply || '') : ''
    }))
}

/** 刷新后把反问轮的 AI 回答补回「答完」面板，避免只剩一句「五个主题都答完了」 */
function restoreAskBackReply() {
  if (aiReply.value) return
  const hit = [...turns.value].reverse().find(t => t.topic === 'ask_back' && t.aiReply)
  if (hit) aiReply.value = hit.aiReply
}

/**
 * 进入页面：先 GET 详情，有未答轮次就直接渲染该题（不调 /question），
 * 否则出一题。status=2 直接跳报告页（PRD §7.2）。
 */
async function bootstrap() {
  loading.value = true
  try {
    const d = await detail(id.value)
    info.value = d
    turns.value = normalizeTurns(d.turns)
    swapRemaining.value = d.swapRemaining ?? 0
    restoreAskBackReply()

    if (d.status === 2) {
      router.replace(`/interview/${id.value}/report`)
      return
    }

    if (d.pending) {
      current.value = pendingToCurrent(d.pending)
      if (answeredCount.value > 0) {
        restoreNotice.value = `你上次停在第 ${d.pending.seq} 题（${current.value.topicLabel}），已答 ${answeredCount.value} 题。题干已恢复，接着答就行。`
      }
    } else if (answeredCount.value >= TOPICS.length) {
      // 五个主题位都答完了但还没生成报告：刷新后不该再出一题
      finished.value = true
    } else {
      await loadQuestion()
    }
  } catch (e) {
    fatal.value = e.message || '面试加载失败'
  } finally {
    loading.value = false
  }
}

function pendingToCurrent(pending) {
  return {
    seq: pending.seq,
    topic: pending.topic,
    topicLabel: pending.topicLabel || topicLabelOf(pending.topic),
    kind: pending.isFollowup ? 'followup' : 'main',
    parentSeq: pending.parentSeq ?? null,
    followupReason: null,
    resumed: true,
    question: pending.question || ''
  }
}

/**
 * 出题 / 追问 / 换题共用一条通道，事件固定为 meta → delta* → done。
 * 「停止」只中断前端接收：题目在推流前已落库，重试会以 resumed 的方式拿回原题。
 */
async function loadQuestion(kind = 'auto', seq = null) {
  streamError.value = ''
  submitError.value = ''
  streaming.value = true
  current.value = null
  finished.value = false
  answer.value = ''
  aiReply.value = ''

  questionController = new AbortController()
  try {
    await streamQuestion(id.value, {
      kind,
      seq,
      signal: questionController.signal,
      onEvent: (event, data) => {
        if (event === 'meta') {
          current.value = {
            seq: data.seq,
            topic: data.topic,
            topicLabel: data.topicLabel || topicLabelOf(data.topic),
            kind: data.kind === 'followup' ? 'followup' : 'main',
            parentSeq: data.parentSeq ?? null,
            followupReason: data.followupReason ?? null,
            resumed: !!data.resumed,
            question: ''
          }
          if (typeof data.swapRemaining === 'number') swapRemaining.value = data.swapRemaining
        } else if (event === 'delta') {
          if (current.value) current.value.question += data.text || ''
        } else if (event === 'done') {
          if (info.value && info.value.status === 0) info.value.status = 1
        } else if (event === 'error') {
          throw new Error(data.message || '出题失败')
        }
      }
    })
  } catch (e) {
    if (e.name === 'AbortError') {
      streamError.value = '已停止。重新出题会接着这道题，不会重复记录。'
    } else {
      streamError.value = e.message || '出题失败'
      toast(streamError.value, 'error')
      // 锁被占用 / 多标签页竞态：以服务端为准，把 pending 拉回来
      await syncDetail()
    }
  } finally {
    streaming.value = false
    questionController = null
  }
}

/** 以 GET 详情为准做一次对账，用于并发冲突与重复提交后的恢复 */
async function syncDetail() {
  try {
    const d = await detail(id.value)
    info.value = d
    turns.value = normalizeTurns(d.turns)
    swapRemaining.value = d.swapRemaining ?? swapRemaining.value
    restoreAskBackReply()

    if (d.status === 2) {
      router.replace(`/interview/${id.value}/report`)
      return
    }

    if (d.pending) {
      current.value = pendingToCurrent(d.pending)
      finished.value = false
      streamError.value = ''
    } else if (answeredCount.value >= TOPICS.length) {
      current.value = null
      finished.value = true
      streamError.value = ''
    }
  } catch {
    // 对账失败就保留原来的错误提示，不覆盖成新的错误
  }
}

function stopStream() {
  questionController?.abort()
}

async function onSubmit() {
  if (!canSubmit.value) return
  const text = answer.value.trim()
  submitting.value = true
  submitError.value = ''
  try {
    const res = await submitAnswer(id.value, { seq: current.value.seq, answer: text })

    turns.value.push({
      seq: current.value.seq,
      topic: current.value.topic,
      topicLabel: current.value.topicLabel,
      isFollowup: current.value.kind === 'followup',
      question: current.value.question,
      answer: text,
      answerChars: res.answerChars ?? text.length,
      aiReply: current.value.topic === 'ask_back' ? (res.aiReply || '') : ''
    })

    current.value = null
    answer.value = ''

    // 反问轮：本页直接展示 AI 回答，并标注来源
    if (res.aiReply) aiReply.value = res.aiReply

    if (res.nextAction === 'finish') {
      finished.value = true
      return
    }
    // followup / next 都走同一个出题接口：服务端决定是追问还是下一主题位
    await loadQuestion()
  } catch (e) {
    submitError.value = e.message || '提交失败'
    toast(submitError.value, 'error')
    await syncDetail()
  } finally {
    submitting.value = false
  }
}

async function onSwap() {
  if (!current.value || streaming.value || submitting.value || swapRemaining.value <= 0) return
  await loadQuestion('swap', current.value.seq)
}

function goReport() {
  router.push(`/interview/${id.value}/report`)
}

function onKeydown(e) {
  if ((e.ctrlKey || e.metaKey) && e.key === 'Enter') {
    e.preventDefault()
    onSubmit()
  }
}

onMounted(() => {
  bootstrap()
  timer = setInterval(() => { elapsed.value += 1 }, 1000)
})

onBeforeUnmount(() => {
  questionController?.abort()
  if (timer) clearInterval(timer)
})
</script>

<template>
  <div class="container page">
    <div v-if="loading" class="empty">面试加载中…</div>

    <section v-else-if="fatal" class="panel fatal">
      <p class="fatal-title font-display">进不去这场面试</p>
      <p class="fatal-msg">{{ fatal }}</p>
      <div class="fatal-actions">
        <router-link to="/job" class="btn btn-ghost btn-sm">去职位列表</router-link>
        <router-link to="/interview/my" class="btn btn-ghost btn-sm">我的面试</router-link>
      </div>
    </section>

    <template v-else>
      <header class="head">
        <div class="head-main">
          <p class="eyebrow">模拟面试</p>
          <h1 class="font-display title">{{ info?.jobName || '模拟面试' }}</h1>
          <p class="sub">{{ info?.companyName || '—' }} · 随时可以离开，进度会保留</p>
        </div>
        <span class="clock">{{ clock }}</span>
      </header>

      <div class="track">
        <span
          v-for="(t, i) in TOPICS"
          :key="t.key"
          class="track-item"
          :class="topicStates[i]"
        >
          <span class="dot"></span>{{ t.label }}
        </span>
      </div>

      <p v-if="current" class="meta-line">
        第 {{ topicIndex }}/{{ TOPICS.length }} 题 · {{ current.topicLabel }}
        <span class="sep">·</span>
        已答 {{ answeredCount }} 题
      </p>

      <div v-if="restoreNotice" class="notice">
        <p>{{ restoreNotice }}</p>
        <button class="btn btn-ghost btn-sm" @click="restoreNotice = ''">知道了</button>
      </div>

      <section class="panel q-panel">
        <div v-if="streamError" class="q-error">
          <p>{{ streamError }}</p>
          <button class="btn btn-ghost btn-sm" @click="loadQuestion()">重新出题</button>
        </div>

        <p v-else-if="streaming && (!current || !current.question)" class="skeleton">
          正在出题<span class="ellipsis">…</span>
        </p>

        <template v-else-if="current">
          <div class="q-tags">
            <span class="tag tag--violet">第 {{ current.seq }} 题</span>
            <span class="tag tag--slate">{{ current.topicLabel }}</span>
            <span v-if="current.kind === 'followup'" class="tag tag--amber">AI 追问</span>
          </div>
          <p v-if="current.kind === 'followup'" class="q-reason">AI 追问（{{ followupText(current.followupReason) }}）：</p>
          <p class="q-text">{{ current.question }}<span v-if="streaming" class="caret"></span></p>
          <button v-if="streaming" class="btn btn-ghost btn-sm stop" @click="stopStream">停止</button>
        </template>

        <div v-else-if="finished" class="finish">
          <p class="finish-title font-display">五个主题都答完了</p>
          <p class="finish-sub">报告只会给你自己看，招聘方看不到这一页。</p>
          <div v-if="aiReply" class="ai-reply">
            <p class="ai-label">AI 依据岗位描述回答：</p>
            <p class="ai-text">{{ aiReply }}</p>
            <p class="ai-src">以下内容来自该职位的岗位描述</p>
          </div>
          <button class="btn btn-primary" @click="goReport">生成报告</button>
        </div>
      </section>

      <section v-if="current && !streaming && !streamError" class="panel answer-panel">
        <textarea
          v-model="answer"
          class="textarea"
          rows="6"
          :maxlength="MAX_ANSWER"
          :disabled="submitting"
          :placeholder="current.topic === 'ask_back'
            ? '写下你想问这家公司的问题，AI 会依据岗位描述回答'
            : '把思路说清楚：先给结论，再分点讲做法和结果。'"
          @keydown="onKeydown"
        ></textarea>
        <div class="answer-foot">
          <span class="counter">{{ answer.length }}/{{ MAX_ANSWER }} 字</span>
          <button
            class="btn btn-ghost"
            :disabled="swapRemaining <= 0 || submitting"
            :title="swapRemaining <= 0 ? '本场换题次数已用完' : ''"
            @click="onSwap"
          >换一题（剩 {{ swapRemaining }} 次）</button>
          <button class="btn btn-primary" :disabled="!canSubmit" @click="onSubmit">
            {{ submitting ? '正在记录…' : '提交回答' }}
          </button>
        </div>
        <p class="hint">提交后会同步记录这道题，评分只在报告里出现。Ctrl / Cmd + Enter 也可提交。</p>
        <p v-if="submitError" class="submit-error">{{ submitError }}</p>
      </section>

      <section v-if="turns.length" class="panel history">
        <h2 class="history-title font-display">已答记录（{{ turns.length }}）</h2>
        <details v-for="t in turns" :key="t.seq" class="history-item">
          <summary>
            第 {{ t.seq }} 题 · {{ t.topicLabel }}
            <span v-if="t.isFollowup" class="tag tag--amber history-tag">追问</span>
          </summary>

          <!-- 反问轮：answer 是学员的提问，aiReply 是 AI 依据 JD 的回答，不参与评分 -->
          <template v-if="t.topic === 'ask_back'">
            <p class="h-label">你的问题</p>
            <p class="h-a">{{ t.answer }}</p>
            <template v-if="t.aiReply">
              <p class="h-label">AI 回答（依据该职位岗位描述）</p>
              <p class="h-a">{{ t.aiReply }}</p>
              <p class="h-src">以下内容来自该职位的岗位描述</p>
            </template>
          </template>

          <template v-else>
            <p class="h-q">{{ t.question }}</p>
            <p class="h-a">{{ t.answer }}</p>
          </template>
        </details>
      </section>
    </template>
  </div>
</template>

<style scoped>
.head { display: flex; align-items: flex-end; justify-content: space-between; gap: 16px; margin-bottom: 16px; }
.head-main { min-width: 0; }
.eyebrow { color: var(--text-faint); font-size: 12px; letter-spacing: .18em; text-transform: uppercase; }
.title { font-size: 1.8rem; line-height: 1.3; margin: 4px 0 4px; }
.sub { color: var(--text-dim); font-size: 13px; }
.clock {
  font-family: ui-monospace, Consolas, monospace; font-size: 13px; color: var(--text-dim);
  padding: 4px 12px; border: 1px solid var(--fern); border-radius: 999px; flex-shrink: 0;
}

/* 主题位进度 */
.track { display: flex; flex-wrap: wrap; gap: 8px 18px; margin-bottom: 12px; }
.track-item { display: inline-flex; align-items: center; gap: 6px; font-size: 12.5px; color: var(--text-faint); }
.track-item .dot { width: 8px; height: 8px; border-radius: 50%; border: 1.5px solid var(--fern); }
.track-item.done { color: var(--lichen); }
.track-item.done .dot { background: var(--lichen); border-color: var(--lichen); }
.track-item.current { color: var(--firefly-soft); font-weight: 600; }
.track-item.current .dot { background: var(--firefly); border-color: var(--firefly); box-shadow: 0 0 8px var(--glow); }

.meta-line { color: var(--text-dim); font-size: 13px; margin-bottom: 14px; }
.sep { margin: 0 6px; color: var(--text-faint); }

.notice {
  display: flex; align-items: center; justify-content: space-between; gap: 14px;
  padding: 12px 16px; margin-bottom: 14px; font-size: 13px; color: var(--text-dim);
  background: rgba(168, 199, 250, .07); border: 1px solid rgba(168, 199, 250, .2); border-radius: var(--radius-card);
}

.q-panel { padding: 24px 26px; margin-bottom: 16px; }
.q-tags { display: flex; flex-wrap: wrap; gap: 8px; margin-bottom: 12px; }
.q-reason { color: #b45309; font-size: 13px; margin-bottom: 8px; }
.q-text { font-size: 1.12rem; line-height: 1.85; white-space: pre-wrap; word-break: break-word; }
.caret {
  display: inline-block; width: 2px; height: 1em; margin-left: 2px;
  background: var(--firefly); vertical-align: text-bottom; animation: blink 1s step-end infinite;
}
@keyframes blink { 50% { opacity: 0; } }
.stop { margin-top: 14px; }

.skeleton { color: var(--text-faint); font-size: 14px; padding: 4px 0; }
.ellipsis { animation: blink 1.1s step-end infinite; }

.q-error { color: #b91c1c; font-size: 14px; }
.q-error .btn { margin-top: 12px; }

.finish { text-align: center; padding: 14px 0 6px; }
.finish-title { font-size: 1.35rem; }
.finish-sub { color: var(--text-dim); font-size: 13px; margin: 8px 0 18px; }
.ai-reply {
  text-align: left; margin: 0 auto 18px; max-width: 640px; padding: 14px 16px;
  background: #f7faf8; border: 1px solid var(--fern); border-radius: var(--radius-card);
}
.ai-label { color: var(--text-faint); font-size: 12px; margin-bottom: 6px; }
.ai-text { color: var(--text); font-size: 14px; line-height: 1.8; white-space: pre-wrap; }
.ai-src { color: var(--text-faint); font-size: 11.5px; margin-top: 8px; }

.answer-panel { padding: 18px 20px; margin-bottom: 16px; }
.answer-panel .textarea { min-height: 132px; line-height: 1.75; }
.answer-foot { display: flex; align-items: center; gap: 12px; margin-top: 10px; flex-wrap: wrap; }
.counter { margin-right: auto; color: var(--text-faint); font-size: 12px; }
.hint { color: var(--text-faint); font-size: 11.5px; margin-top: 8px; }
.submit-error { color: #dc2626; font-size: 13px; margin-top: 8px; }

.history { padding: 18px 20px; }
.history-title { font-size: 1.05rem; margin-bottom: 10px; }
.history-item { border-top: 1px solid var(--fern); padding: 10px 0; }
.history-item summary { cursor: pointer; font-size: 13.5px; color: var(--text-dim); }
.history-tag { margin-left: 6px; }
.h-q { color: var(--text); font-size: 13.5px; margin: 10px 0 6px; white-space: pre-wrap; }
.h-label { color: var(--text-faint); font-size: 11.5px; margin: 12px 0 4px; }
.h-a { color: var(--text-dim); font-size: 13px; line-height: 1.8; white-space: pre-wrap; border-left: 2px solid var(--fern); padding-left: 10px; }
.h-src { color: var(--text-faint); font-size: 11px; margin-top: 6px; }

.fatal { max-width: 520px; margin: 60px auto; text-align: center; padding: 34px 26px; }
.fatal-title { font-size: 1.25rem; margin-bottom: 8px; }
.fatal-msg { color: var(--text-dim); font-size: 14px; }
.fatal-actions { display: flex; justify-content: center; gap: 10px; margin-top: 20px; }
.fatal-actions .btn { text-decoration: none; }

@media (max-width: 640px) {
  .head { flex-direction: column; align-items: flex-start; }
  .q-panel { padding: 18px; }
  .answer-foot { gap: 8px; }
  .answer-foot .btn { flex: 1; }
  .counter { width: 100%; margin-right: 0; }
  .track { gap: 6px 12px; }
}
</style>
