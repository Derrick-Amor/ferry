<script setup>
import { computed, nextTick, onBeforeUnmount, onMounted, reactive, ref } from 'vue'
import { useAuthStore } from '@/store/auth'
import { streamChat } from '@/api/assistant'

const props = defineProps({
  /**
   * 问答类型。默认 auto：服务端按问题内容决定走学习答疑还是岗位检索。
   * tutor / job 仍保留，给需要固定链路的场景（比如以后的客服入口）用。
   */
  scope: { type: String, default: 'auto' },
  // 场景提示：课程名、职位名这类背景；后端限 60 字，只影响讲解时挑重点
  context: { type: String, default: '' },
  // 当前页面对应的岗位 id：在职位详情页提问时，让「它要求什么学历」有确定指代
  contextJobId: { type: Number, default: null },
  // 紧凑模式：悬浮面板里用，字号与留白都收一档
  compact: { type: Boolean, default: false }
})

// 事件名用全小写：带冒号与驼峰的 emit 名在模板里容易被转成另一种写法
const emit = defineEmits(['has-messages'])

const auth = useAuthStore()

const messages = ref([])
const input = ref('')
const sending = ref(false)
const scroller = ref(null)
const box = ref(null)
let controller = null

const scopeLabel = computed(() => (props.scope === 'job' ? '岗位咨询'
  : props.scope === 'tutor' ? '学习答疑' : '学习 · 岗位'))

const INTRO_TEXT = '学习上的概念、写法、面试怎么准备，或者某个城市在招什么岗位，都可以直接问。'

const suggestions = computed(() => [
  'Java 的多态怎么理解？',
  '北京有哪些 Java 后端岗位？',
  '项目经历在简历里怎么写？'
])

// 后端对 context 有 60 字上限，超了会直接判校验失败；前端先截一刀，别把请求打成 400
const safeContext = computed(() => (props.context || '').trim().slice(0, 60))

/** 答案渲染用的角标编号不能超过引用条数；auto 模式下没有引用的回答不显示编号 */
function citationCount(m) {
  return m.citations ? m.citations.length : 0
}

function scrollToBottom(force = false) {
  nextTick(() => {
    const el = scroller.value
    if (!el) return
    // 用户往上翻历史时不要把他拽回底部；只在自己发言、刚发问时强制滚动
    const nearBottom = el.scrollHeight - el.scrollTop - el.clientHeight < 120
    if (force || nearBottom) el.scrollTop = el.scrollHeight
  })
}

/**
 * 取最近若干轮作为上下文。注意要排除当前这一问：
 * 后端拿 history 做指代消解，若把当前问句也放进去会自己指代自己。
 */
const HISTORY_MAX_TURNS = 20
/** 单条发回后端的字符上限；只截断副本，界面上的消息保持完整 */
const HISTORY_MAX_ITEM = 2000

/** 明确指向「某一条」岗位的说法 */
const REFER_TOKENS = ['它', '这个', '该岗位', '这岗位', '这家', '那家', '此岗位', '这条']
/** 岗位属性词：短句里出现这些，基本可以认定在问当前这一条 */
const JOB_ATTR_WORDS = ['薪资', '工资', '待遇', '学历', '经验', '要求', '城市', '地点',
  '公司', '福利', '加班', '几年', '多少', '双休', '五险']

/**
 * 这句话要不要绑定到「当前页面这一条岗位」。
 *
 * <p>职位详情页的悬浮问答带着 {@code contextJobId}，但不能无条件绑：
 * 用户在这一页问「北京有哪些岗位」时，绑定会把检索限制在当前这一条，
 * 后端只会拿它作答，等于答非所问。所以只有出现明确指代（「它」「这家」），
 * 或短句里问的是岗位属性（「薪资多少」）时才绑。
 */
function bindsPageJob(question) {
  if (!props.contextJobId) return false
  const q = (question || '').trim()
  if (!q) return false
  if (REFER_TOKENS.some(t => q.includes(t))) return true
  return q.length <= 12 && JOB_ATTR_WORDS.some(t => q.includes(t))
}

/**
 * 上一轮回答引用到的岗位 id。
 *
 * <p>只有岗位链路需要：用户接着说「它要求什么学历」，这个「它」必须能对上
 * 上一轮引用的岗位；不带的话后端只能全库检索，语义相近的别的岗位会混进来。
 */
function lastContextJobIds(question) {
  const ids = []
  // 只有出现指代词才收窄到上一轮引用的岗位。
  // 之前是无条件带上，于是「深圳有哪些岗位」之后再问「RAG 应用工程师呢」，
  // 范围被锁死在上一轮那 3 条里，模型据此说「深圳只有一条」——库里有 8 条。
  if (hasReferent(question)) {
    for (let i = messages.value.length - 1; i >= 0; i--) {
      const m = messages.value[i]
      if (m.role === 'assistant' && m.citations && m.citations.length) {
        m.citations.forEach(c => c.jobId && ids.push(c.jobId))
        break
      }
    }
  }
  if (bindsPageJob(question)) ids.push(props.contextJobId)
  return [...new Set(ids)].slice(0, 3)
}

/** 这句话有没有明确指代（与后端 AssistantServiceImpl.hasReferent 保持同一套词） */
function hasReferent(question) {
  const q = (question || '').trim()
  return !!q && REFER_TOKENS.some(t => q.includes(t))
}

function buildHistory() {
  return messages.value
    .filter(m => m.role === 'user' || (m.status === 'done'))
    .map(m => ({
      role: m.role,
      content: m.text.length > HISTORY_MAX_ITEM ? m.text.slice(0, HISTORY_MAX_ITEM) + '…' : m.text
    }))
    .filter(m => m.content && m.content.trim())
    .slice(-HISTORY_MAX_TURNS)
}

/**
 * 会话落 sessionStorage：用户切到别的页面再回来，追问还能接上。
 *
 * 为什么是 sessionStorage 而不是 localStorage：一次学习会话结束后不该在
 * 共享电脑上留下对话记录；关掉标签页就没了，符合直觉。
 * key 带上 scope 与 context，课程页的答疑与岗位页的咨询不会互相串。
 *
 * 只在「用户发言 / 回答结束 / 清空」三个时机写盘，不在每个 token 上写——
 * 流式输出每来一个字就 JSON.stringify 整个会话，会把主线程拖垮。
 */
function storageKey() {
  const ctx = (props.context || '').trim()
  return `ferry_chat:${props.scope}:${ctx || '-'}`
}

function persist() {
  try {
    if (!messages.value.length) {
      sessionStorage.removeItem(storageKey())
      return
    }
    sessionStorage.setItem(storageKey(), JSON.stringify(messages.value))
  } catch (e) {
    // 隐私模式或超配额：存不下就算了，不能因此影响对话本身
  }
}

function restore() {
  try {
    const raw = sessionStorage.getItem(storageKey())
    if (!raw) return
    const list = JSON.parse(raw)
    if (!Array.isArray(list)) return
    messages.value = list
      .filter(m => m && m.role && typeof m.text === 'string')
      .map(m => ({
        role: m.role,
        text: m.text,
        scope: m.scope === 'job' ? 'job' : 'tutor',
        citations: Array.isArray(m.citations) ? m.citations : [],
        // 恢复出来的消息一律视为已完成：绝不能让上一轮的气泡继续转圈
        status: 'done',
        rejected: !!m.rejected,
        topScore: m.topScore || 0,
        error: '',
        firstAt: 0,
        elapsed: m.elapsed || 0,
        openIndex: -1
      }))
  } catch (e) {
    // 坏数据当作没有，不要让一条脏缓存把整个页面搞白
  }
}

function clearAll() {
  messages.value = []
  persist()
  emit('has-messages', false)
}

/**
 * 岗位模式的拒答。citations 事件一定先于第一条 delta 到达，
 * 所以这里能在任何正文渲染之前就判定出来，不会出现「先闪一下答案再变成拒答」。
 */
function isJobReject(m) {
  return m.scope === 'job' && !!m.rejected
}

async function send(text) {
  const question = (text ?? input.value).trim()
  if (!question || sending.value) return
  // 接口要登录态，公开页上的浮标没登录时直接拦掉，别让用户等一个 401
  if (!auth.isLogin) return
  const history = buildHistory()
  // 追问的指代对象：上一条有引用的助手消息里的 jobId（去重、最多 3 个）。
  // 放在 push 用户消息之前取，否则会把这一问也算进去。
  const contextJobIds = lastContextJobIds(question)
  input.value = ''
  resetBoxHeight()
  messages.value.push({ role: 'user', text: question })
  persist()
  emit('has-messages', true)

  const startedAt = performance.now()
  // 必须是 reactive 而不是 ref({...}).value：后者拿到的是原始对象，
  // 推进数组后再改它绕过了 Proxy，流式追加的文本不会触发视图更新。
  const msg = reactive({
    role: 'assistant', text: '', scope: 'tutor', citations: [], status: 'thinking',
    rejected: false, topScore: 0, error: '', firstAt: 0, elapsed: 0, openIndex: -1
  })
  messages.value.push(msg)
  sending.value = true
  scrollToBottom(true)

  controller = new AbortController()
  try {
    await streamChat({
      question,
      scope: props.scope,
      context: safeContext.value,
      history,
      contextJobIds,
      signal: controller.signal,
      onCitations: payload => {
        msg.citations = payload.citations || []
        msg.rejected = !!payload.rejected
        msg.topScore = payload.topScore || 0
        // 后端回传实际使用的链路：auto 模式下前端不知道走了哪条，
        // 只有岗位链路才显示「依据在架职位」与来源列表
        msg.scope = payload.scope === 'job' ? 'job' : 'tutor'
        scrollToBottom()
      },
      onDelta: delta => {
        if (!msg.firstAt) msg.firstAt = performance.now() - startedAt
        msg.status = 'streaming'
        msg.text += delta
        scrollToBottom()
      },
      onDone: payload => {
        msg.status = 'done'
        msg.elapsed = payload.elapsedMs || 0
      }
    })
    // 正常收流但没收到 done（老版本后端/网络截断）也要收尾，避免转圈不停
    if (msg.status === 'thinking' || msg.status === 'streaming') msg.status = 'done'
  } catch (e) {
    if (e.name === 'AbortError') {
      // 用户点了停止：一个字都没吐出来时给个明确交代，别留空气泡
      if (!msg.text) msg.text = '（已停止）'
      msg.status = 'done'
    } else {
      msg.status = 'error'
      msg.error = e.message || '请求失败'
    }
  } finally {
    sending.value = false
    controller = null
    scrollToBottom()
    // 一轮结束后落盘：此时内容才稳定，流式过程中写盘是浪费
    persist()
  }
}

function onKeydown(e) {
  // Enter 发送，Shift+Enter 换行；输入法组词期间的 Enter 不能当发送
  if (e.key === 'Enter' && !e.shiftKey && !e.isComposing) {
    e.preventDefault()
    send()
  }
}

function stop() {
  controller?.abort()
}

/** 输入框随内容长高，最多 5 行；超过后自己滚 */
function autoGrow() {
  const el = box.value
  if (!el) return
  el.style.height = 'auto'
  el.style.height = Math.min(el.scrollHeight, 168) + 'px'
}

function resetBoxHeight() {
  nextTick(() => {
    if (box.value) box.value.style.height = 'auto'
  })
}

/** 复制整段回答；失败时静默——剪贴板权限在非 https 下可能不可用 */
async function copyAnswer(m) {
  try {
    await navigator.clipboard.writeText(m.text)
  } catch (e) {
    /* 忽略 */
  }
}

/**
 * 把答案渲染成「文本块 / 代码块 / 标题块」序列。
 *
 * 为什么不直接 {{ text }}：模型输出里既有 ``` 围栏代码块，也有 `行内代码`，
 * 原样展示会看到一堆反引号。这里做一个极小的渲染器——只处理围栏代码、
 * 行内代码、引用角标与 Markdown 标题，其余一律按纯文本转义输出，
 * 不引入 markdown 库，也不给模型输出任何执行 HTML 的机会。
 */
function blocks(text, citeCount, streaming) {
  if (!text) return streaming ? [{ type: 'text', segs: [caretSeg()] }] : []
  const out = []
  const fence = /```[a-zA-Z]*\n?([\s\S]*?)```/g
  let last = 0
  let match
  while ((match = fence.exec(text)) !== null) {
    if (match.index > last) out.push(...splitBlocks(text.slice(last, match.index), citeCount))
    out.push({ type: 'code', text: match[1].replace(/\n$/, '') })
    last = fence.lastIndex
  }
  if (last < text.length) out.push(...splitBlocks(text.slice(last), citeCount))

  if (streaming) {
    // 光标要跟在最后一个字后面，单独放会让它掉到下一行
    const tail = out[out.length - 1]
    if (tail && (tail.type === 'text' || tail.type === 'heading')) tail.segs.push(caretSeg())
    else if (tail && tail.type === 'list' && tail.items.length) tail.items[tail.items.length - 1].segs.push(caretSeg())
    else out.push({ type: 'text', segs: [caretSeg()] })
  }
  return out
}

/**
 * 把一段正文拆成「标题 / 段落」交替的块。
 *
 * 答疑模式是生成式的，模型会写 `### 解决方法` 这种 Markdown 标题，
 * 原样显示就是一串井号。整行以 `#` 开头（井号后要有空格）才算标题，
 * 判定与 CommonMark 一致。项目里没装 markdown 库，也不值得为几个标题引一个，
 * 所以在现有渲染器里补这一条规则就够了。
 */
function splitBlocks(text, citeCount) {
  const out = []
  let para = []
  let list = null

  const flushPara = (nextIsHeading) => {
    if (!para.length) return
    let chunk = para.join('\n')
    para = []
    // 纯空白的段落不渲染：标题之间夹的空行没必要单独占一个 p
    if (!chunk.trim()) return
    // 标题自己带上下间距，紧跟其后的段落就不必再留一行空行
    if (out.length && out[out.length - 1].type === 'heading') chunk = chunk.replace(/^\n+/, '')
    // 同理，紧挨在标题前面的段落也不用把空行带出来
    if (nextIsHeading) chunk = chunk.replace(/\n+$/, '')
    out.push({ type: 'text', segs: splitCites(chunk, citeCount) })
  }

  const flushList = () => {
    if (list) {
      out.push(list)
      list = null
    }
  }

  for (const line of text.split('\n')) {
    // 标题：整行以 # 开头（井号后要有空格），判定与 CommonMark 一致
    const heading = line.match(/^(#{1,6})[ \t]+(.*)$/)
    if (heading) {
      flushPara(true)
      flushList()
      out.push({
        type: 'heading',
        // 正文里不放 h1/h2：标题压到 h3/h4，免得一个「## 概述」把整段回答顶下去
        level: heading[1].length <= 3 ? 3 : 4,
        // 标题里也可能夹着 [1]，角标照样得能点
        segs: splitCites(heading[2].trim(), citeCount)
      })
      continue
    }

    // 列表项：- / * / + 或 1. 2.，模型列岗位时最常用的写法。
    // 不处理的话页面上会是一串带星号和短横的原文（用户截图里正是这个）。
    const item = line.match(/^[ \t]*([-*+]|\d{1,2}[.)])[ \t]+(.*)$/)
    if (item) {
      flushPara(false)
      const ordered = /^\d/.test(item[1])
      if (!list || list.ordered !== ordered) {
        flushList()
        list = { type: 'list', ordered, items: [] }
      }
      list.items.push({ segs: splitCites(item[2].trim(), citeCount) })
      continue
    }

    flushList()
    para.push(line)
  }
  flushPara(false)
  flushList()
  return out
}

function caretSeg() {
  return { html: '<span class="caret"></span>' }
}

function splitCites(text, citeCount) {
  const segs = []
  const re = /\[(\d{1,2})]/g
  let last = 0
  let match
  while ((match = re.exec(text)) !== null) {
    if (match.index > last) segs.push({ html: inline(text.slice(last, match.index)) })
    const n = Number(match[1])
    // 超出引用条数的编号按纯文本渲染：那多半是模型自己编的
    if (n >= 1 && n <= citeCount) segs.push({ cite: n })
    else segs.push({ html: escapeHtml(match[0]) })
    last = match.index + match[0].length
  }
  if (last < text.length) segs.push({ html: inline(text.slice(last)) })
  return segs
}

function escapeHtml(s) {
  return s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
}

function inline(s) {
  return escapeHtml(s)
    .replace(/`([^`\n]+)`/g, '<code>$1</code>')
    // 模型习惯用 **加粗** 强调字段名；不处理就会把星号原样显示出来
    .replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
}

function toggleCite(msg, index) {
  msg.openIndex = msg.openIndex === index ? -1 : index
}

onMounted(() => {
  restore()
  emit('has-messages', messages.value.length > 0)
  scrollToBottom(true)
})

onBeforeUnmount(() => controller?.abort())

defineExpose({ clear: clearAll })
</script>

<template>
  <div class="chat" :class="{ compact }">
    <div ref="scroller" class="stream">
      <!-- 空态：像一张信纸的开头，而不是一个功能卡片 -->
      <div v-if="!messages.length" class="intro">
        <p class="intro-kicker">{{ compact ? scopeLabel : 'ASK FERRY' }}</p>
        <h2 class="intro-title font-display">{{ compact ? '问渡口' : '问点什么' }}</h2>
        <p class="intro-sub">{{ INTRO_TEXT }}</p>
        <ul v-if="auth.isLogin" class="suggests">
          <li v-for="(s, i) in suggestions" :key="s" :style="{ '--i': i }">
            <button class="suggest" @click="send(s)">
              <span>{{ s }}</span>
              <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M5 12h13M13 6l6 6-6 6" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round"/></svg>
            </button>
          </li>
        </ul>
        <p v-if="!auth.isLogin" class="intro-gate">
          登录之后才能提问。<router-link to="/login" class="link">去登录</router-link>
        </p>
      </div>

      <article v-for="(m, mi) in messages" :key="mi" class="row" :class="m.role">
        <template v-if="m.role === 'user'">
          <p class="ask-text">{{ m.text }}</p>
        </template>

        <template v-else>
          <div class="who" aria-hidden="true">渡</div>
          <div class="reply">
            <p v-if="m.status === 'thinking' && !isJobReject(m)" class="thinking">
              <span class="dot"></span><span class="dot"></span><span class="dot"></span>
              {{ m.scope === 'job' ? '正在查在架职位' : '正在组织回答' }}
            </p>

            <!-- 岗位拒答：只给一句明确交代，不铺引用区，也不展示后端那句固定回答 -->
            <p v-else-if="isJobReject(m)" class="reject">
              系统里暂时没有符合条件的岗位。换个城市、岗位名或薪资范围再问一次试试。
            </p>

            <div v-else class="answer">
              <template v-for="(block, bi) in blocks(m.text, citationCount(m), m.status === 'streaming')" :key="bi">
                <pre v-if="block.type === 'code'" class="code"><code>{{ block.text }}</code></pre>

                <!-- 列表：模型列岗位时最爱用的写法，按无序/有序分别渲染 -->
                <ul v-else-if="block.type === 'list' && !block.ordered" class="md-list">
                  <li v-for="(item, ii) in block.items" :key="ii">
                    <template v-for="(seg, si) in item.segs" :key="si">
                      <button
                        v-if="seg.cite"
                        class="cite-ref"
                        :title="m.citations[seg.cite - 1]?.title"
                        @click="toggleCite(m, seg.cite - 1)"
                      >{{ seg.cite }}</button>
                      <span v-else v-html="seg.html"></span>
                    </template>
                  </li>
                </ul>
                <ol v-else-if="block.type === 'list'" class="md-list">
                  <li v-for="(item, ii) in block.items" :key="ii">
                    <template v-for="(seg, si) in item.segs" :key="si">
                      <button
                        v-if="seg.cite"
                        class="cite-ref"
                        :title="m.citations[seg.cite - 1]?.title"
                        @click="toggleCite(m, seg.cite - 1)"
                      >{{ seg.cite }}</button>
                      <span v-else v-html="seg.html"></span>
                    </template>
                  </li>
                </ol>

                <!-- 标题与正文共用一套角标渲染：标题里也可能夹着 [1] -->
                <component
                  v-else
                  :is="block.type === 'heading' ? 'h' + block.level : 'p'"
                  :class="block.type === 'heading' ? 'heading' : 'para'"
                >
                  <template v-for="(seg, si) in block.segs" :key="si">
                    <button
                      v-if="seg.cite"
                      class="cite-ref"
                      :title="m.citations[seg.cite - 1]?.title"
                      @click="toggleCite(m, seg.cite - 1)"
                    >{{ seg.cite }}</button>
                    <span v-else v-html="seg.html"></span>
                  </template>
                </component>
              </template>
            </div>

            <p v-if="m.status === 'error'" class="err">{{ m.error }}</p>

            <p v-if="m.rejected && m.status === 'done' && m.scope !== 'job'" class="hint">
              资料里最相关的一条只有 {{ Math.round((m.topScore || 0) * 100) }}% 相关，所以没有作答。
            </p>

            <!-- 来源：一条细线引出的列表，不做成卡片 -->
            <div v-if="m.citations.length && !isJobReject(m)" class="cites">
              <p class="cites-label">
                <span class="cites-tag">岗位库</span>
                依据 {{ m.citations.length }} 条在架职位
              </p>
              <div class="cite-list">
                <button
                  v-for="(c, ci) in m.citations"
                  :key="c.chunkId"
                  class="cite-chip"
                  :class="{ active: m.openIndex === ci }"
                  @click="toggleCite(m, ci)"
                >
                  <span class="cite-no">{{ ci + 1 }}</span>
                  <span class="cite-title">{{ c.title }}</span>
                </button>
              </div>
            </div>

            <div v-if="m.openIndex >= 0 && m.citations[m.openIndex]" class="source">
              <div class="source-head">
                <span class="source-title">{{ m.citations[m.openIndex].title }}</span>
                <span class="source-meta">
                  第 {{ (m.citations[m.openIndex].chunkNo ?? 0) + 1 }} 块 ·
                  相关度 {{ Math.round((m.citations[m.openIndex].score || 0) * 100) }}%
                </span>
              </div>
              <p class="source-body">{{ m.citations[m.openIndex].content }}</p>
              <!-- 岗位来源的引用能直接跳到岗位详情；课程来源没有 jobId，就不显示这个入口 -->
              <router-link
                v-if="m.citations[m.openIndex].jobId"
                class="job-link"
                :to="`/job/${m.citations[m.openIndex].jobId}`"
              >查看岗位详情 →</router-link>
            </div>

            <div v-if="m.status === 'done' && m.text" class="tools">
              <span v-if="m.scope === 'job'" class="tool-tag">按在架职位回答</span>
              <span v-if="m.elapsed" class="stamp">
                {{ (m.elapsed / 1000).toFixed(1) }}s<template v-if="m.firstAt"> · 首字 {{ (m.firstAt / 1000).toFixed(1) }}s</template>
              </span>
              <button class="tool-btn" @click="copyAnswer(m)">复制</button>
            </div>
          </div>
        </template>
      </article>
    </div>

    <!-- 悬浮提问框：贴在对话列底部，滚动内容从它下方淡出 -->
    <div class="composer">
      <div class="composer-box" :class="{ 'is-sending': sending, 'is-locked': !auth.isLogin }">
        <textarea
          ref="box"
          v-model="input"
          class="composer-input"
          rows="1"
          :disabled="!auth.isLogin"
          :placeholder="auth.isLogin ? '问点什么…' : '登录后可以提问'"
          @input="autoGrow"
          @keydown="onKeydown"
        ></textarea>
        <div class="composer-bar">
          <span class="composer-hint">
            <template v-if="sending">正在回答，可以随时停下</template>
            <template v-else>Enter 发送 · Shift + Enter 换行</template>
          </span>
          <div class="composer-actions">
            <span class="counter" :class="{ 'counter--long': input.length > 5000 }">{{ input.length }}</span>
            <button v-if="sending" class="stop" @click="stop">停止</button>
            <button
              class="send"
              aria-label="发送"
              :disabled="sending || !input.trim() || !auth.isLogin"
              @click="send()"
            >
              <svg viewBox="0 0 24 24" aria-hidden="true"><path d="M12 19V5M5 12l7-7 7 7" fill="none" stroke="currentColor" stroke-width="1.8" stroke-linecap="round" stroke-linejoin="round"/></svg>
            </button>
          </div>
        </div>
      </div>
      <p class="fineprint">
        回答由 AI 生成；涉及在招岗位时会标注来源，记录里没有的字段不会替你猜。
      </p>
    </div>
  </div>
</template>

<style scoped>
.chat { display: flex; flex-direction: column; height: 100%; min-height: 0; }

/* ---------- 消息流 ---------- */
.stream {
  flex: 1;
  overflow-y: auto;
  min-height: 0;
  padding: 8px 2px 20px;
  scrollbar-width: thin;
}

/* 空态 */
.intro { padding: 12vh 0 0; max-width: 46rem; }
.intro-kicker {
  color: var(--text-faint);
  font-size: 11.5px;
  letter-spacing: .22em;
  text-transform: uppercase;
}
.intro-title {
  font-size: 2.6rem;
  line-height: 1.15;
  letter-spacing: -.02em;
  margin: 10px 0 12px;
}
.intro-sub { color: var(--text-dim); font-size: 15px; max-width: 34rem; line-height: 1.75; }
.suggests { list-style: none; margin-top: 34px; border-top: 1px solid var(--fern); }
.suggests li { border-bottom: 1px solid var(--fern); }
.suggest {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 16px;
  width: 100%;
  padding: 15px 4px;
  border: none;
  background: transparent;
  color: var(--text);
  font-size: 14.5px;
  text-align: left;
  cursor: pointer;
  transition: color .16s, padding-left .16s;
}
.suggest svg { width: 17px; height: 17px; color: var(--text-faint); transition: transform .16s, color .16s; }
.suggest:hover { color: var(--firefly-soft); padding-left: 10px; }
.suggest:hover svg { color: var(--firefly-soft); transform: translateX(2px); }
.intro-gate { margin-top: 24px; color: var(--text-faint); font-size: 13.5px; }

/* 一轮对话 */
.row { display: flex; margin-bottom: 30px; }
.row.user { justify-content: flex-end; }
.ask-text {
  max-width: 36rem;
  padding: 11px 16px;
  border-radius: 16px 16px 4px 16px;
  background: rgba(168, 199, 250, .09);
  color: var(--text);
  font-size: 14.5px;
  line-height: 1.7;
  white-space: pre-wrap;
  word-break: break-word;
}

.row.assistant { gap: 14px; align-items: flex-start; }
.who {
  flex-shrink: 0;
  width: 28px;
  height: 28px;
  margin-top: 2px;
  border-radius: 50%;
  display: grid;
  place-items: center;
  background: var(--text);
  color: #f4faf5;
  font-family: "Noto Serif SC", "Songti SC", serif;
  font-size: 13px;
  line-height: 1;
  user-select: none;
}
.reply { min-width: 0; flex: 1; max-width: 46rem; }

/* 正文排版：行长与行距按阅读节奏定，不跟界面字号走 */
.answer { font-size: 15px; line-height: 1.8; color: var(--text); }
.para { white-space: pre-wrap; }
.para + .para { margin-top: 10px; }
.para code {
  padding: 1px 5px;
  border-radius: 3px;
  background: rgba(168, 199, 250, .09);
  font-family: ui-monospace, Consolas, monospace;
  font-size: 13px;
}
/* 列表：缩进克制一点，别把回答推成公文排版 */
.md-list { margin: 10px 0 10px 1.25em; }
.md-list li { margin: 5px 0; padding-left: 2px; }
.md-list li::marker { color: var(--text-faint); }
.answer strong { font-weight: 600; }
.heading { margin: 22px 0 6px; line-height: 1.5; font-weight: 600; letter-spacing: .01em; }
.heading:first-child { margin-top: 0; }
h3.heading { font-size: 16.5px; }
h4.heading { font-size: 15px; }
.code {
  margin: 12px 0;
  padding: 13px 15px;
  overflow-x: auto;
  background: #f2f7f3;
  border-left: 2px solid var(--fern);
  border-radius: 2px 6px 6px 2px;
  font-size: 13px;
  line-height: 1.65;
}
.code code { font-family: ui-monospace, Consolas, monospace; white-space: pre; }

.thinking { display: flex; align-items: center; gap: 4px; color: var(--text-faint); font-size: 13.5px; padding-top: 3px; }
.thinking .dot { width: 5px; height: 5px; border-radius: 50%; background: var(--text-faint); animation: pulse 1.1s infinite; }
.thinking .dot:nth-child(2) { animation-delay: .18s; }
.thinking .dot:nth-child(3) { animation-delay: .36s; margin-right: 6px; }
@keyframes pulse { 0%, 60%, 100% { opacity: .25; } 30% { opacity: 1; } }

.err { color: #dc2626; font-size: 13px; margin-top: 8px; }
.hint { color: var(--text-faint); font-size: 12.5px; margin-top: 8px; }
.reject { color: var(--text-dim); font-size: 14.5px; line-height: 1.75; }

/* 角标 */
.cite-ref {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  min-width: 17px;
  height: 17px;
  padding: 0 4px;
  margin: 0 2px;
  border: none;
  border-radius: 4px;
  cursor: pointer;
  background: rgba(168, 199, 250, .14);
  color: var(--firefly-soft);
  font-size: 11px;
  font-weight: 600;
  line-height: 1;
  vertical-align: super;
}
.cite-ref:hover { background: var(--firefly); color: var(--accent-ink); }

.caret {
  display: inline-block;
  width: 2px;
  height: 1em;
  margin-left: 2px;
  background: var(--firefly);
  vertical-align: text-bottom;
  animation: blink 1s step-end infinite;
}
@keyframes blink { 50% { opacity: 0; } }

/* 来源 */
.cites { margin-top: 18px; }
.cites-label { display: flex; align-items: center; gap: 8px; color: var(--text-faint); font-size: 12px; }
.cites-tag {
  padding: 1px 7px;
  border-radius: 3px;
  background: rgba(168, 199, 250, .1);
  color: var(--firefly-soft);
  font-size: 11px;
  letter-spacing: .04em;
}
.cite-list { display: flex; flex-wrap: wrap; gap: 6px; margin-top: 9px; }
.cite-chip {
  display: inline-flex;
  align-items: center;
  gap: 6px;
  max-width: 100%;
  padding: 4px 10px 4px 5px;
  border: 1px solid var(--fern);
  border-radius: 999px;
  background: transparent;
  color: var(--text-dim);
  font-size: 12px;
  cursor: pointer;
  transition: border-color .15s, color .15s;
}
.cite-chip:hover { border-color: var(--text-faint); color: var(--text); }
.cite-chip.active { border-color: var(--firefly); color: var(--text); }
.cite-no {
  display: inline-flex;
  align-items: center;
  justify-content: center;
  width: 16px;
  height: 16px;
  border-radius: 50%;
  background: rgba(168, 199, 250, .14);
  color: var(--firefly-soft);
  font-size: 10.5px;
}
.cite-title { overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 16em; }

.source {
  margin-top: 12px;
  padding: 2px 0 2px 14px;
  border-left: 2px solid var(--fern);
}
.source-head { display: flex; align-items: baseline; justify-content: space-between; gap: 10px; margin-bottom: 6px; }
.source-title { font-size: 13px; font-weight: 600; }
.source-meta { color: var(--text-faint); font-size: 11.5px; white-space: nowrap; }
.source-body {
  color: var(--text-dim);
  font-size: 13px;
  line-height: 1.75;
  white-space: pre-wrap;
  max-height: 220px;
  overflow-y: auto;
}
.job-link { display: inline-block; margin-top: 8px; color: var(--firefly-soft); font-size: 12.5px; }
.job-link:hover { text-decoration: underline; }

/* 回答底部工具条：默认低存在感，悬停才提亮 */
.tools { display: flex; align-items: center; gap: 12px; margin-top: 14px; min-height: 24px; }
.tool-tag { color: var(--text-faint); font-size: 11.5px; letter-spacing: .04em; }
.stamp { color: var(--text-faint); font-size: 11.5px; font-variant-numeric: tabular-nums; }
.tool-btn {
  margin-left: auto;
  padding: 3px 8px;
  border: none;
  border-radius: 4px;
  background: transparent;
  color: var(--text-faint);
  font-size: 12px;
  cursor: pointer;
  opacity: 0;
  transition: opacity .15s, color .15s, background .15s;
}
.row:hover .tool-btn, .tool-btn:focus-visible { opacity: 1; }
.tool-btn:hover { background: rgba(23, 48, 31, .05); color: var(--text); }

/* ---------- 悬浮提问框 ---------- */
.composer {
  position: relative;
  flex-shrink: 0;
  padding: 26px 0 4px;
  background: linear-gradient(to top, var(--canopy) 62%, rgba(233, 241, 234, 0));
}
.composer-box {
  border: 1px solid rgba(207, 224, 210, .9);
  border-radius: 16px;
  background: var(--moss);
  box-shadow: 0 10px 34px rgba(23, 48, 31, .09), 0 1px 0 rgba(255, 255, 255, .8) inset;
  transition: border-color .18s, box-shadow .18s;
}
.composer-box:focus-within {
  border-color: rgba(168, 199, 250, .55);
  box-shadow: 0 12px 38px rgba(23, 48, 31, .11), var(--focus-ring);
}
.composer-box.is-sending { border-color: rgba(168, 199, 250, .35); }
.composer-input {
  display: block;
  width: 100%;
  min-height: 54px;
  max-height: 168px;
  padding: 15px 18px 4px;
  border: none;
  outline: none;
  resize: none;
  background: transparent;
  color: var(--text);
  font-family: inherit;
  font-size: 15px;
  line-height: 1.7;
}
.composer-input::placeholder { color: var(--text-faint); }
.composer-input:disabled { cursor: not-allowed; }
.composer-bar {
  display: flex;
  align-items: center;
  justify-content: space-between;
  gap: 12px;
  padding: 4px 10px 10px 18px;
}
.composer-hint { color: var(--text-faint); font-size: 11.5px; }
.composer-actions { display: flex; align-items: center; gap: 8px; }
.counter { color: var(--text-faint); font-size: 11.5px; font-variant-numeric: tabular-nums; }
.counter--long { color: var(--firefly-soft); }
.stop {
  padding: 5px 12px;
  border: 1px solid var(--fern);
  border-radius: 999px;
  background: transparent;
  color: var(--text-dim);
  font-size: 12.5px;
  cursor: pointer;
}
.stop:hover { color: var(--text); border-color: var(--text-faint); }
.send {
  display: grid;
  place-items: center;
  width: 36px;
  height: 36px;
  border: none;
  border-radius: 50%;
  background: var(--firefly);
  color: var(--accent-ink);
  cursor: pointer;
  transition: background .16s, transform .16s, opacity .16s;
}
.send svg { width: 18px; height: 18px; }
.send:hover:not(:disabled) { background: var(--firefly-soft); transform: translateY(-1px); }
.send:disabled { background: rgba(23, 48, 31, .12); color: rgba(23, 48, 31, .3); cursor: not-allowed; }
.fineprint { margin-top: 9px; text-align: center; color: var(--text-faint); font-size: 11px; }

/* 紧凑模式：悬浮面板 */
.compact .intro { padding: 6px 2px 0; }
.compact .intro-title { font-size: 1.5rem; margin: 6px 0 8px; }
.compact .intro-sub { font-size: 13px; line-height: 1.65; }
.compact .suggests { margin-top: 16px; }
.compact .suggest { padding: 10px 2px; font-size: 13px; }
.compact .row { margin-bottom: 18px; }
.compact .who { width: 24px; height: 24px; font-size: 11px; }
.compact .answer { font-size: 13.5px; line-height: 1.75; }
.compact .ask-text { font-size: 13.5px; max-width: 90%; }
.compact .composer { padding-top: 16px; }
.compact .composer-input { min-height: 44px; padding: 11px 14px 2px; font-size: 14px; }
.compact .composer-bar { padding: 2px 8px 8px 14px; }
.compact .send { width: 32px; height: 32px; }
.compact .fineprint, .compact .composer-hint { display: none; }

@media (max-width: 760px) {
  .intro { padding-top: 5vh; }
  .intro-title { font-size: 2rem; }
  .reply { max-width: none; }
  .row.assistant { gap: 10px; }
  .tools { flex-wrap: wrap; }
  .tool-btn { opacity: 1; margin-left: 0; }
}
</style>
