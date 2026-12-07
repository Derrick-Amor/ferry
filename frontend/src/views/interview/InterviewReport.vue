<script setup>
import { computed, onBeforeUnmount, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { create, detail, getReport, streamReport } from '@/api/interview'
import { toast } from '@/utils/toast'

const route = useRoute()
const router = useRouter()
const id = computed(() => route.params.id)

const detailData = ref(null)
/** v2 报告（report 事件 / GET 报告） */
const report = ref(null)
/** legacy 记录：{ legacy:true, score, rawResult, createTime } */
const legacy = ref(null)
const generating = ref(true)
const meta = ref(null)
/** 仅当 meta.total > 0 时出现 */
const progress = ref(null)
const error = ref('')
const sseError = ref(null)
/** 已作答轮次全文：seq → answer（架构 R3，报告里只有 120 字摘要） */
const openSeqs = ref({})

let controller = null

const jobName = computed(() => report.value?.job?.jobName || detailData.value?.jobName || '面试报告')
const companyName = computed(() => report.value?.job?.companyName || detailData.value?.companyName || '')
const finishTime = computed(() => report.value?.generatedAt || legacy.value?.createTime || detailData.value?.finishTime || '')

const totals = computed(() => report.value?.totals || {})
const counts = computed(() => report.value?.counts || {})
/** 计分主题位不足 3 个：四个 totals 全为 null，不画空进度条 */
const isInsufficient = computed(() => report.value?.incomplete === 'insufficient')
/** 至少一维在所有计入轮次里都缺失：缺的那维为 null，已有维度照常显示 */
const isPartial = computed(() => report.value?.incomplete === 'partial')
/** 模型抖动导致部分题目评估失败：分数只基于已评题目，如实标注，不伪装成完整报告 */
const isGradeIncomplete = computed(() => report.value?.incomplete === 'grade_incomplete')
const failedTurns = computed(() => counts.value.failed ?? 0)
const noScore = computed(() => totals.value.score == null)

const dims = computed(() => ([
  { key: 'tech', label: '技术准确度', value: totals.value.tech },
  { key: 'structure', label: '表达结构', value: totals.value.structure },
  { key: 'match', label: '岗位匹配度', value: totals.value.match }
]))

/**
 * 三维依据：报告 JSON 的 dimEvidence[key] = { high:{seq,evidence}, low:{seq,evidence} }。
 * high 在前、low 在后；字段缺失、维度为 null、evidence 为空都直接不渲染，绝不编造。
 * 只有一个样本时后端会把 high/low 指向同一个对象，这里按「seq + 原文」去重，避免同一句渲染两遍。
 */
const dimEvidence = computed(() => {
  const src = report.value?.dimEvidence || {}
  const out = {}
  for (const key of ['tech', 'structure', 'match']) {
    const d = src[key]
    const list = []
    const seen = new Set()
    for (const part of [d?.high, d?.low]) {
      const text = typeof part?.evidence === 'string' ? part.evidence.trim() : ''
      if (!text) continue
      const dedupeKey = `${part.seq ?? ''}|${text}`
      if (seen.has(dedupeKey)) continue
      seen.add(dedupeKey)
      list.push({ evidence: text, seq: part.seq })
    }
    out[key] = list
  }
  return out
})

const weightsLine = computed(() => {
  const w = report.value?.weights
  if (!w) return '技术 50% · 表达 25% · 匹配 25%'
  const pct = v => `${Math.round(Number(v) * 100)}%`
  return `技术 ${pct(w.tech)} · 表达 ${pct(w.structure)} · 匹配 ${pct(w.match)}`
})

/**
 * P0-13 / A17：免责声明要逐字比对，前端不得改写、缩写或截断。
 * 优先用报告 JSON 的原文；只有字段缺失（legacy 记录 / 后端未返回）才用固定字面量兜底。
 */
const DEFAULT_DISCLAIMER = '本报告由 AI 依据你的回答生成，仅用于个人练习，不构成任何招聘结论；招聘方看不到本页内容。'
const disclaimer = computed(() => {
  const text = report.value?.disclaimer
  return typeof text === 'string' && text.trim() ? text : DEFAULT_DISCLAIMER
})

const answerMap = computed(() => {
  const map = {}
  for (const t of detailData.value?.turns || []) {
    if (t.answer != null) map[t.seq] = t.answer
  }
  return map
})

/** 换题作废的题目：报告 items 不含它们，但在本页单独列出，保证换题痕迹可见 */
const voidedTurns = computed(() => (detailData.value?.turns || []).filter(t => t.voided))

function fmtNum(v) {
  if (v == null || Number.isNaN(Number(v))) return '—'
  const n = Number(v)
  return Number.isInteger(n) ? String(n) : n.toFixed(1)
}

function barWidth(v) {
  const n = Number(v)
  if (!Number.isFinite(n)) return '0%'
  return `${Math.max(0, Math.min(100, n))}%`
}

function fmtTime(t) {
  return t ? String(t).replace('T', ' ').slice(0, 16) : '—'
}

function verdictMeta(verdict) {
  if (verdict === 'hit') return { text: '命中', tone: 'ok' }
  if (verdict === 'partial') return { text: '部分', tone: 'mid' }
  return { text: '未命中', tone: 'bad' }
}

function isOpen(seq) {
  return !!openSeqs.value[seq]
}

function toggle(seq) {
  openSeqs.value = { ...openSeqs.value, [seq]: !openSeqs.value[seq] }
}

function fullAnswer(seq) {
  return answerMap.value[seq] || ''
}

/**
 * 生成 / 读取报告。
 *
 * 一律走 SSE：status=2 时后端返回 cached 的 meta + report + done，
 * legacy 记录返回 meta.legacy + legacy report，不需要前端分支预判。
 */
/**
 * 生成报告。
 *
 * @param {boolean} force 用户点「重新生成」时为 true：跳过服务端幂等回放，
 *   让上次没评上的题再评一次。首次进入不要带，否则每次开报告页都会重算一遍。
 */
async function generate(force = false) {
  generating.value = true
  error.value = ''
  sseError.value = null
  meta.value = null
  progress.value = null
  report.value = null
  legacy.value = null

  controller = new AbortController()
  try {
    await streamReport(id.value, {
      force,
      signal: controller.signal,
      onEvent: (event, data) => {
        if (event === 'meta') {
          meta.value = data
          // 正常路径 total=0：不显示进度条，避免「明明已经评完却先闪一下 0/0」
          if (data.total > 0) progress.value = { done: 0, total: data.total, topicLabel: '' }
        } else if (event === 'progress') {
          progress.value = data
        } else if (event === 'report') {
          if (data && data.legacy) legacy.value = data
          else report.value = data
        } else if (event === 'error') {
          sseError.value = data
          throw new Error(data.message || '报告生成失败')
        }
      }
    })
  } catch (e) {
    if (e.name === 'AbortError') return
    error.value = e.message || '报告生成失败'
  } finally {
    generating.value = false
    controller = null
  }
}

async function loadDetail() {
  try {
    detailData.value = await detail(id.value)
  } catch {
    // 详情只用于岗位名与回答全文；拿不到不影响报告主体
  }
}

/** 同一岗位再练一次：先建新会话，再进会话页出第一题 */
async function practiceAgain() {
  const jobId = detailData.value?.jobId || report.value?.job?.id
  if (!jobId) return toast('找不到岗位信息，请回到职位页重新进入', 'error')
  try {
    const data = await create({ jobId })
    router.push(`/interview/${data.interviewId}`)
  } catch (e) {
    toast(e.message || '创建练习失败', 'error')
  }
}

/** 用户从「已完成」列表进入时直接读已存报告，失败不再跑一次生成（避免误改状态） */
async function loadCached() {
  try {
    const data = await getReport(id.value)
    if (data?.legacy) legacy.value = data
    else if (data?.report) report.value = data.report
  } catch {
    // 忽略：随后仍会走 SSE 生成
  }
}

onMounted(async () => {
  await loadDetail()
  if (detailData.value?.status === 2) {
    // 先试一次只读接口，成功就不用再发 SSE
    await loadCached()
    generating.value = false
    if (report.value || legacy.value) return
  }
  await generate()
})

onBeforeUnmount(() => controller?.abort())
</script>

<template>
  <div class="container page">
    <!-- 正常路径没有 progress：只在等报告时显示一句占位，不预设进度条 -->
    <div v-if="!report && !legacy && !error && !progress" class="empty">
      正在整理报告…
    </div>

    <template v-else>
      <header class="head">
        <div class="head-main">
          <p class="eyebrow">面试报告</p>
          <h1 class="font-display title">{{ jobName }}</h1>
          <p class="sub">{{ companyName }}<template v-if="finishTime"> · {{ fmtTime(finishTime) }}</template></p>
        </div>
        <router-link to="/interview/my" class="btn btn-ghost btn-sm">我的面试</router-link>
      </header>

      <!-- 只有存在待补评轮次时才出现；正常路径一次都不会渲染 -->
      <div v-if="progress && progress.total > 0" class="progress-box">
        <p class="progress-text">
          正在评估第 {{ Math.min(progress.done + 1, progress.total) }}/{{ progress.total }} 题
          <template v-if="progress.topicLabel">· {{ progress.topicLabel }}</template>
        </p>
        <div class="progress-track">
          <span class="progress-fill" :style="{ width: barWidth((progress.done / progress.total) * 100) }"></span>
        </div>
      </div>

      <section v-if="error" class="panel error-panel">
        <p class="error-title font-display">报告没生成出来</p>
        <p class="error-msg">{{ error }}</p>
        <p v-if="sseError?.code === 'GRADE_INCOMPLETE'" class="error-sub">
          已评估 {{ sseError.graded ?? 0 }}/{{ sseError.total ?? 0 }} 题，还有题目没评估完。已答内容都还在，重试即可。
        </p>
        <p v-else-if="sseError?.retryable" class="error-sub">这是临时问题，稍等几秒再试一次。</p>
        <div class="error-actions">
          <button class="btn btn-primary" :disabled="generating" @click="generate">
            {{ generating ? '正在重试…' : '重试' }}
          </button>
          <router-link :to="`/interview/${id}`" class="btn btn-ghost">回到对话</router-link>
        </div>
      </section>

      <template v-else-if="legacy">
        <section class="panel top legacy-top">
          <p class="legacy-tag">旧版记录</p>
          <p class="score-big">{{ fmtNum(legacy.score) }}</p>
          <p class="score-meta">本次是旧版记录，只有总分，没有逐题报告。</p>
          <p class="disclaimer">{{ disclaimer }}</p>
          <p class="legacy-time">记录时间：{{ fmtTime(legacy.createTime) }}</p>
        </section>

        <section class="panel legacy-raw">
          <h2 class="sec-title font-display">当时的回答原文</h2>
          <p class="raw-hint">下面这段是数据库里的原始内容，未做任何解析或改写。</p>
          <pre class="raw">{{ legacy.rawResult || '（这份旧记录没有保存回答原文）' }}</pre>
        </section>

        <div class="foot-actions">
          <button class="btn btn-primary" @click="practiceAgain">再练一次</button>
          <router-link to="/job" class="btn btn-ghost">换个岗位练</router-link>
        </div>
      </template>

      <template v-else-if="report">
        <!-- 总分 + 免责声明必须在首屏 -->
        <section class="panel top">
          <p class="score-big" :class="{ muted: noScore }">
            {{ noScore ? '—' : fmtNum(totals.score) }}
          </p>
          <p v-if="isInsufficient" class="insufficient">练习量不足，本次不计算总分</p>
          <p v-else-if="isPartial" class="insufficient">成绩不完整：某一维度没有有效评分</p>
          <p class="score-weights">{{ weightsLine }}</p>
          <p class="disclaimer">{{ disclaimer }}</p>

          <p v-if="report.incomplete === 'expired'" class="warn">这场面试没答完就超时了，分数仅供参考。</p>
          <p v-if="isGradeIncomplete" class="warn">
            有 {{ failedTurns }} 道题评估未完成，分数仅基于已评题目；这几道题不计入三维分。
          </p>
          <p v-if="isInsufficient" class="warn">
            已答 {{ counts.topics ?? 0 }} 个主题位，满 3 个计分主题位才会计算总分。
          </p>
          <button v-if="isPartial" class="btn btn-ghost btn-sm regen" :disabled="generating" @click="generate(true)">
            {{ generating ? '正在重新生成…' : '重新生成报告' }}
          </button>
        </section>

        <!-- insufficient 时三个分数全为空：直接不渲染，避免一排 0 分空条 -->
        <section v-if="!isInsufficient" class="panel dims">
          <div v-for="d in dims" :key="d.key" class="dim" :class="{ empty: d.value == null }">
            <div class="dim-head">
              <span class="dim-label">{{ d.label }}</span>
              <span class="dim-value">{{ d.value == null ? '—' : fmtNum(d.value) }}</span>
            </div>
            <div class="dim-track">
              <span v-if="d.value != null" class="dim-fill" :style="{ width: barWidth(d.value) }"></span>
            </div>
            <p v-if="dimEvidence[d.key].length" class="dim-evidence">
              依据：<template v-for="(e, i) in dimEvidence[d.key]" :key="i"><template v-if="i">；</template>「{{ e.evidence }}」<template v-if="e.seq != null">（第 {{ e.seq }} 题）</template></template>
            </p>
          </div>
        </section>

        <section class="items">
          <article v-for="it in report.items" :key="it.seq" class="panel item">
            <header class="item-head">
              <span class="item-title">
                第 {{ it.seq }} 题 · {{ it.topicLabel }}
                <span v-if="it.isFollowup" class="tag tag--amber item-tag">追问</span>
              </span>
              <span v-if="it.counted && it.scores" class="item-score">本题 {{ fmtNum(it.scores.tech) }}</span>
              <span v-else-if="!it.counted" class="item-nocount">不计分</span>
              <span v-else class="item-nocount">本题评估未完成</span>
            </header>

            <!-- 反问轮：形状与计分题不同 -->
            <template v-if="!it.counted">
              <p class="item-q">你问：{{ it.myQuestion || '（无记录）' }}</p>
              <div class="ai-answer">
                <p class="ai-label">AI 依据岗位描述回答：</p>
                <p class="ai-text">{{ it.aiReply || '（未生成回答）' }}</p>
                <p class="ai-src">以下内容来自该职位的岗位描述</p>
              </div>
            </template>

            <template v-else>
              <p class="item-q">Q：{{ it.question }}</p>

              <div class="my-answer">
                <p class="a-label">我的回答</p>
                <p v-if="!isOpen(it.seq)" class="a-summary">{{ it.answerSummary || '（无记录）' }}</p>
                <p v-else class="a-full">{{ fullAnswer(it.seq) || it.answerSummary || '（无记录）' }}</p>
                <button
                  v-if="fullAnswer(it.seq)"
                  class="btn btn-ghost btn-sm a-toggle"
                  @click="toggle(it.seq)"
                >{{ isOpen(it.seq) ? '收起' : '展开全文' }}</button>
              </div>

              <ul class="verdicts">
                <li v-for="(v, vi) in it.verdicts" :key="vi" class="verdict">
                  <span class="v-badge" :class="verdictMeta(v.verdict).tone">{{ verdictMeta(v.verdict).text }}</span>
                  <span class="v-point">{{ v.point }}</span>
                  <span class="v-weight">权重 {{ v.weight }}</span>
                  <span v-if="v.evidence" class="v-evidence">「{{ v.evidence }}」</span>
                </li>
              </ul>

              <div v-if="it.missing && it.missing.length" class="sub-block miss">
                <p class="sub-title">还没答到的点</p>
                <p v-for="(m, mi) in it.missing" :key="mi" class="sub-item">{{ m }}</p>
              </div>

              <div v-if="it.advice && it.advice.length" class="sub-block advice">
                <p class="sub-title">下次可以这样改</p>
                <p v-for="(a, ai) in it.advice" :key="ai" class="sub-item">{{ a }}</p>
              </div>
            </template>
          </article>

          <p v-if="!report.items?.length" class="empty">这场面试还没有可展示的题目。</p>
        </section>

        <!-- 换题作废的题目：报告 items 里没有，单独留档 -->
        <section v-if="voidedTurns.length" class="panel voided">
          <h2 class="sec-title font-display">已换掉的题目（{{ voidedTurns.length }}）</h2>
          <p class="raw-hint">这些题被「换一题」作废，不参与评分。</p>
          <div v-for="t in voidedTurns" :key="t.seq" class="voided-item">
            <p class="voided-q">第 {{ t.seq }} 题 · {{ t.topicLabel }}</p>
            <p class="voided-text">{{ t.question }}</p>
          </div>
        </section>

        <div class="foot-actions">
          <button class="btn btn-primary" @click="practiceAgain">再练一次（同一岗位）</button>
          <router-link to="/job" class="btn btn-ghost">换个岗位练</router-link>
        </div>
      </template>
    </template>
  </div>
</template>

<style scoped>
.head { display: flex; align-items: flex-end; justify-content: space-between; gap: 16px; margin-bottom: 18px; }
.head-main { min-width: 0; }
.eyebrow { color: var(--text-faint); font-size: 12px; letter-spacing: .18em; text-transform: uppercase; }
.title { font-size: 1.9rem; line-height: 1.3; margin: 4px 0; }
.sub { color: var(--text-dim); font-size: 13px; }
.head .btn { text-decoration: none; flex-shrink: 0; }

.progress-box { padding: 12px 16px; margin-bottom: 16px; background: var(--moss); border: 1px solid var(--fern); border-radius: var(--radius-card); }
.progress-text { color: var(--text-dim); font-size: 13px; margin-bottom: 8px; }
.progress-track { height: 6px; border-radius: 999px; background: var(--fern); overflow: hidden; }
.progress-fill { display: block; height: 100%; background: var(--firefly); transition: width .3s; }

.top { text-align: center; padding: 34px 24px 26px; margin-bottom: 16px; }
.score-big { font-family: "Noto Serif SC", "Songti SC", serif; font-size: 3.6rem; line-height: 1; font-weight: 600; color: var(--text); }
.score-big.muted { color: var(--text-faint); }
.insufficient { color: var(--text-dim); font-size: 14px; margin-top: 10px; }
.score-weights { color: var(--text-faint); font-size: 12.5px; margin-top: 10px; }
.disclaimer {
  max-width: 56ch; margin: 18px auto 0; padding-top: 14px;
  border-top: 1px dashed var(--fern);
  color: var(--text-dim); font-size: 13px; line-height: 1.8;
}
.warn { color: #b45309; font-size: 13px; margin-top: 10px; }
.regen { margin-top: 14px; }

.dims { padding: 24px; margin-bottom: 20px; display: flex; flex-direction: column; gap: 18px; }
.dim-head { display: flex; align-items: baseline; justify-content: space-between; margin-bottom: 7px; }
.dim-label { font-size: 14px; color: var(--text); }
.dim-value { font-size: 15px; font-weight: 600; color: var(--text); font-family: ui-monospace, Consolas, monospace; }
.dim.empty .dim-label, .dim.empty .dim-value { color: var(--text-faint); }
.dim-track { height: 9px; border-radius: 999px; background: #eef4ef; border: 1px solid var(--fern); overflow: hidden; }
.dim-fill { display: block; height: 100%; background: linear-gradient(90deg, var(--firefly), var(--firefly-soft)); }
.dim-evidence { color: var(--text-faint); font-size: 12px; margin-top: 7px; line-height: 1.7; }

.items { display: flex; flex-direction: column; gap: 14px; }
.item { padding: 22px 24px; }
.item-head { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; margin-bottom: 12px; flex-wrap: wrap; }
.item-title { font-size: 14px; font-weight: 600; color: var(--text); }
.item-tag { margin-left: 8px; }
.item-score { color: var(--firefly-soft); font-weight: 600; font-size: 14px; }
.item-nocount { color: var(--text-faint); font-size: 12.5px; }

.item-q { color: var(--text); font-size: 14.5px; line-height: 1.8; white-space: pre-wrap; word-break: break-word; }

.my-answer { margin-top: 14px; padding: 12px 14px; background: #f7faf8; border: 1px solid var(--fern); border-radius: var(--radius); }
.a-label { color: var(--text-faint); font-size: 12px; margin-bottom: 5px; }
.a-summary, .a-full { color: var(--text-dim); font-size: 13.5px; line-height: 1.8; white-space: pre-wrap; word-break: break-word; }
.a-toggle { margin-top: 8px; }

.verdicts { list-style: none; margin-top: 16px; display: flex; flex-direction: column; gap: 10px; }
.verdict { display: flex; align-items: baseline; flex-wrap: wrap; gap: 8px; font-size: 13.5px; }
.v-badge { padding: 1px 9px; border-radius: 999px; font-size: 11.5px; flex-shrink: 0; }
.v-badge.ok { background: rgba(22, 163, 74, .12); color: var(--lichen); }
.v-badge.mid { background: rgba(217, 119, 6, .13); color: #b45309; }
.v-badge.bad { background: rgba(220, 38, 38, .1); color: #dc2626; }
.v-point { color: var(--text); }
.v-weight { color: var(--text-faint); font-size: 12px; }
.v-evidence { color: var(--text-dim); font-size: 12.5px; font-style: italic; }

.sub-block { margin-top: 16px; padding-top: 12px; border-top: 1px dashed var(--fern); }
.sub-title { font-size: 12.5px; color: var(--text-faint); margin-bottom: 6px; }
.sub-item { color: var(--text-dim); font-size: 13.5px; line-height: 1.8; }
.miss .sub-item::before { content: '· '; }
.advice .sub-item::before { content: '→ '; color: var(--firefly-soft); }

.ai-answer { margin-top: 12px; padding: 12px 14px; background: rgba(168, 199, 250, .06); border: 1px solid rgba(168, 199, 250, .18); border-radius: var(--radius); }
.ai-label { color: var(--text-faint); font-size: 12px; margin-bottom: 5px; }
.ai-text { color: var(--text); font-size: 14px; line-height: 1.8; white-space: pre-wrap; }
.ai-src { color: var(--text-faint); font-size: 11.5px; margin-top: 8px; }

.sec-title { font-size: 1.1rem; margin-bottom: 8px; }
.voided { margin-top: 16px; padding: 20px 22px; }
.raw-hint { color: var(--text-faint); font-size: 12.5px; margin-bottom: 12px; }
.voided-item { padding: 10px 0; border-top: 1px solid var(--fern); }
.voided-q { color: var(--text-faint); font-size: 12.5px; margin-bottom: 4px; }
.voided-text { color: var(--text-dim); font-size: 13.5px; white-space: pre-wrap; }

.legacy-top { padding: 34px 24px; }
.legacy-tag { display: inline-block; padding: 2px 10px; border-radius: 999px; background: rgba(100, 116, 139, .14); color: #475569; font-size: 12px; }
.legacy-top .score-big { margin-top: 14px; }
.score-meta { color: var(--text-dim); font-size: 14px; margin-top: 10px; }
.legacy-time { color: var(--text-faint); font-size: 12.5px; margin-top: 6px; }
.legacy-raw { margin-top: 16px; padding: 22px 24px; }
.raw {
  margin-top: 6px; padding: 14px; max-height: 420px; overflow: auto;
  background: #f7faf8; border: 1px solid var(--fern); border-radius: var(--radius);
  color: var(--text-dim); font-family: ui-monospace, Consolas, monospace;
  font-size: 12.5px; line-height: 1.7; white-space: pre-wrap; word-break: break-word;
}

.foot-actions { display: flex; justify-content: center; gap: 12px; margin-top: 26px; }
.foot-actions .btn { text-decoration: none; }

.error-panel { padding: 30px 26px; text-align: center; }
.error-title { font-size: 1.2rem; margin-bottom: 8px; }
.error-msg { color: #b91c1c; font-size: 14px; }
.error-sub { color: var(--text-dim); font-size: 13px; margin-top: 10px; }
.error-actions { display: flex; justify-content: center; gap: 10px; margin-top: 20px; }
.error-actions .btn { text-decoration: none; }

@media (max-width: 640px) {
  .head { flex-direction: column; align-items: flex-start; }
  .score-big { font-size: 2.8rem; }
  .item { padding: 18px; }
  .foot-actions { flex-direction: column; }
  .foot-actions .btn { width: 100%; }
}
</style>
