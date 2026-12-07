<script setup>
import { ref, computed, onMounted, onBeforeUnmount, nextTick } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { study, reportChapter, completeChapter } from '@/api/course'
import { formatDuration } from '@/utils/time'
import { renderMarkdown } from '@/utils/markdown'
import { toast } from '@/utils/toast'
import AssistantDock from '@/components/AssistantDock.vue'

const route = useRoute()
const router = useRouter()
const courseId = Number(route.params.id)

const data = ref({ course: null, chapters: [], progress: 0, chapterId: null })
const current = ref(null)
const videoEl = ref(null)
const videoError = ref(false)
const saving = ref(false)
const drawerOpen = ref(false)

// 非视频章节的「看到最后才能完成」门闩：滚动到底或下载附件后打开
const reachedEnd = ref(false)
const downloaded = ref(false)

// 视频 src 加载失败后置 true，换 key 强制重建 <video> 才能重试同一地址
const videoAttempt = ref(0)

const REPORT_INTERVAL_MS = 5000
let lastReportAt = 0
// 并发上报时只采用「最新一次」的课程进度，避免旧响应把进度条拉回去
let reportSeq = 0
let appliedSeq = 0

const CHAPTER_TYPE_LABEL = { 1: '视频', 2: '图文笔记', 3: '图片', 4: '附件' }

/** 老数据没有 contentType 时按「有视频地址即视频，否则图文」兜底 */
function typeOf(ch) {
  if (!ch) return 0
  const t = Number(ch.contentType)
  if (t >= 1 && t <= 4) return t
  return ch.videoUrl ? 1 : 2
}

const currentType = computed(() => typeOf(current.value))
const isVideoCurrent = computed(() => currentType.value === 1)
const currentIndex = computed(() => data.value.chapters.findIndex(c => c.id === current.value?.id))

const progressValue = computed(() => {
  const p = Number(data.value.progress)
  return Number.isFinite(p) ? Math.min(100, Math.max(0, p)) : 0
})
const progressWidth = computed(() => progressValue.value)
const progressText = computed(() => {
  const p = progressValue.value
  return Number.isInteger(p) ? String(p) : p.toFixed(1)
})
const completedCount = computed(() => data.value.chapters.filter(c => c.completed).length)
const allCompleted = computed(() => data.value.chapters.length > 0 && completedCount.value === data.value.chapters.length)

// V4 不回填逐章进度（架构 §3.2 有意为之）：老记录只有总进度、没有逐章明细。
// 这里显式说明一句，避免用户看到「已学 100% / 已完成 0 章」以为是 bug；
// 首次上报任意一章后，进度就改为按逐章完成数重算。
const legacyProgress = computed(() => progressValue.value > 0
  && data.value.chapters.length > 0
  && data.value.chapters.every(c => !c.completed && !Number(c.maxPosition)))

const renderedContent = computed(() => (currentType.value === 2 ? renderMarkdown(current.value?.content) : ''))

/** 附件展示名：优先教师上传时的原始文件名；缺失时用章节名 + URL 扩展名兜底 */
const attachmentName = computed(() => {
  const ch = current.value
  if (!ch) return '章节附件'
  const rawUrl = (ch.fileUrl || '').split('?')[0]
  let urlName = rawUrl.split('/').pop() || ''
  try { urlName = decodeURIComponent(urlName) } catch (e) { /* 保持原样 */ }
  const dot = urlName.lastIndexOf('.')
  const urlExt = dot > -1 ? urlName.slice(dot) : ''
  const base = ch.fileName || ch.chapterName || urlName || '章节附件'
  return /\.[a-z0-9]{1,5}$/i.test(base) ? base : `${base}${urlExt}`
})

const fileExt = computed(() => {
  const name = attachmentName.value
  const ext = name.split('.').pop()
  return ext && ext !== name && ext.length <= 5 ? ext.toUpperCase() : 'FILE'
})

const canComplete = computed(() => {
  if (!current.value || isVideoCurrent.value) return false
  return !!current.value.completed || reachedEnd.value || downloaded.value
})

function formatSize(bytes) {
  const size = Number(bytes)
  if (!bytes || !Number.isFinite(size)) return ''
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

/** 页面是否已经滚到底（短内容一进页面就满足，属于「已经全部看到」） */
function checkReachedEnd() {
  if (!current.value || isVideoCurrent.value) return
  const doc = document.documentElement
  if (window.innerHeight + window.scrollY >= doc.scrollHeight - 32) reachedEnd.value = true
}

function onScroll() { checkReachedEnd() }

onMounted(async () => {
  document.addEventListener('visibilitychange', onVisibilityChange)
  window.addEventListener('scroll', onScroll, { passive: true })
  window.addEventListener('resize', checkReachedEnd)
  try {
    data.value = await study(courseId)
    data.value.chapters = data.value.chapters || []
    // 续播：优先上次学到的章，其次第一章。没有真章节时保持空态，不再造假章节
    current.value = data.value.chapters.find(c => c.id === data.value.chapterId)
      || data.value.chapters[0]
      || null
    await nextTick()
    checkReachedEnd()
  } catch (e) {
    router.replace(`/course/${courseId}`)
  }
})

onBeforeUnmount(() => {
  document.removeEventListener('visibilitychange', onVisibilityChange)
  window.removeEventListener('scroll', onScroll)
  window.removeEventListener('resize', checkReachedEnd)
  flushVideo()
})

/** 上报用的时长：优先播放器真实 metadata，拿不到时退回库里存的秒数 */
function currentDuration() {
  const el = videoEl.value
  if (el && Number.isFinite(el.duration) && el.duration >= 1) return Math.round(el.duration)
  const d = Number(current.value?.duration)
  return Number.isFinite(d) && d >= 1 ? Math.round(d) : 0
}

/**
 * 上报播放位置（秒）。后端按「历史最大位置 / 时长 >= 90%」判定完成，
 * 位置由 SQL 的 GREATEST 保证单调不减，所以这里重复/乱序上报都不会让进度回退。
 */
async function report(position) {
  const ch = current.value
  if (!ch) return
  const duration = currentDuration()
  if (!duration) return
  const pos = Math.min(Math.max(0, Math.round(Number(position) || 0)), duration)

  const seq = ++reportSeq
  lastReportAt = Date.now()
  try {
    const res = await reportChapter({ courseId, chapterId: ch.id, position: pos, duration })
    ch.maxPosition = Math.max(Number(ch.maxPosition || 0), pos)
    if (res?.completed) ch.completed = true
    if (seq > appliedSeq && res?.progress != null) {
      appliedSeq = seq
      data.value.progress = res.progress
    }
  } catch (e) {
    // 请求层已 toast 过一次；网络抖动不该打断正在播放的视频
  }
}

function onTimeUpdate() {
  if (Date.now() - lastReportAt < REPORT_INTERVAL_MS) return
  report(videoEl.value?.currentTime || 0)
}

/** 暂停 / 页面隐藏 / 卸载时补报一次，避免「看了十分钟没上报」 */
function flushVideo() {
  const el = videoEl.value
  if (!el || !(el.currentTime > 0)) return
  report(el.currentTime)
}

function onPause() { flushVideo() }

function onEnded() {
  const el = videoEl.value
  report(el?.duration || currentDuration())
}

function onVisibilityChange() {
  if (document.visibilityState === 'hidden') flushVideo()
}

function onVideoError() { videoError.value = true }

/** metadata 到达后定位到历史最大位置，实现「继续播放」 */
function onMetaLoaded() {
  const el = videoEl.value
  const ch = current.value
  if (!el || !ch) return
  const pos = Number(ch.maxPosition || 0)
  if (pos <= 0) return
  const total = Number.isFinite(el.duration) && el.duration > 0 ? el.duration : currentDuration()
  // 留 1 秒余量：停在片尾时直接 seek 到 duration 会立刻触发 ended
  el.currentTime = Math.min(pos, Math.max(0, total - 1))
}

async function play(ch) {
  if (current.value?.id === ch.id) {
    drawerOpen.value = false
    return
  }
  flushVideo()
  current.value = ch
  videoError.value = false
  videoAttempt.value = 0
  drawerOpen.value = false
  // 换章后重置「读到底」门闩，并回到页面顶部
  reachedEnd.value = false
  downloaded.value = false
  window.scrollTo({ top: 0 })
  await nextTick()
  if (videoEl.value && videoEl.value.readyState >= 1) onMetaLoaded()
  checkReachedEnd()
}

function goSibling(step) {
  const next = data.value.chapters[currentIndex.value + step]
  if (next) play(next)
}

function retryVideo() {
  videoError.value = false
  videoAttempt.value += 1
}

/** 仅非视频章节提供手动完成；视频章节后端会拒绝（需播到 90%） */
async function markComplete(ch) {
  if (!ch || ch.completed || saving.value) return
  if (!canComplete.value) {
    toast('请先阅读到本章内容末尾，再标记完成', 'info')
    return
  }
  saving.value = true
  try {
    const res = await completeChapter(ch.id, courseId)
    ch.completed = true
    if (res?.progress != null) data.value.progress = res.progress
    toast('本章已标记完成', 'success')
  } catch (e) {
    // 请求层已提示具体原因
  } finally {
    saving.value = false
  }
}

/**
 * 下载章节附件。
 *
 * <p>不用裸 `<a download>`：部分浏览器对 markdown / pdf 这类可内联预览的类型
 * 会直接在标签页里打开，用户看到的是「没法下载」。这里先 fetch 成 Blob 再触发下载，
 * 文件名用教师上传时的原始名称；拉取失败则退回直接打开原地址，至少能另存为。
 */
async function downloadAttachment() {
  const ch = current.value
  if (!ch?.fileUrl) {
    toast('附件地址缺失，请联系讲师重新上传', 'error')
    return
  }
  const name = attachmentName.value
  try {
    const res = await fetch(ch.fileUrl)
    if (!res.ok) throw new Error(`HTTP ${res.status}`)
    const blob = await res.blob()
    const url = URL.createObjectURL(blob)
    const a = document.createElement('a')
    a.href = url
    a.download = name
    document.body.appendChild(a)
    a.click()
    a.remove()
    setTimeout(() => URL.revokeObjectURL(url), 1000)
  } catch (e) {
    // 兜底：同一个地址用新标签打开，用户仍可手动保存
    window.open(ch.fileUrl, '_blank', 'noopener')
  }
  downloaded.value = true
}

/**
 * 下载图文笔记。
 *
 * <p>正文本身就是 Markdown，原样导出为 .md 最忠实（标题、列表、代码块都能保留）。
 * 图片引用是站内相对路径 {@code /uploads/...}，直接写进本地文件会找不到；
 * 导出时补成当前站点绝对地址，离线打开 Markdown 阅读器时仍能加载。
 */
function downloadNote() {
  const ch = current.value
  if (!ch || !ch.content) return
  const origin = window.location.origin
  const body = String(ch.content).replace(/\]\((\/uploads\/[^)]+)\)/g, `](${origin}$1)`)
  const text = `# ${ch.chapterName || '图文笔记'}\n\n${body}\n`
  const safeName = (ch.chapterName || '图文笔记')
    .replace(/[\\/:*?"<>|\r\n]/g, '_')
    .replace(/[. ]+$/, '')
    .slice(0, 80) || '图文笔记'
  const blob = new Blob([text], { type: 'text/markdown;charset=utf-8' })
  const url = URL.createObjectURL(blob)
  const a = document.createElement('a')
  a.href = url
  a.download = `${safeName}.md`
  document.body.appendChild(a)
  a.click()
  a.remove()
  // 立即 revoke 在部分浏览器会让下载中断，延迟释放更稳
  setTimeout(() => URL.revokeObjectURL(url), 1000)
}
</script>

<template>
  <div class="study-page">
    <div class="container page study-wrap">
      <!-- 视频章节：播放器 + 右侧章节栏 -->
      <div v-if="isVideoCurrent" class="study-grid">
        <main>
          <div class="video">
            <template v-if="current">
              <video v-if="current.videoUrl && !videoError"
                     :key="`${current.id}-${videoAttempt}`"
                     ref="videoEl"
                     :src="current.videoUrl"
                     controls
                     playsinline
                     style="width:100%; height:100%"
                     @timeupdate="onTimeUpdate"
                     @pause="onPause"
                     @ended="onEnded"
                     @error="onVideoError"
                     @loadedmetadata="onMetaLoaded"></video>
              <div v-else class="video-empty">
                <template v-if="videoError">
                  <span class="empty-icon">!</span>
                  <p class="empty-title">视频暂不可用</p>
                  <p class="empty-sub">文件可能缺失或网络中断，可重新加载或先看其他章节</p>
                  <button class="btn btn-ghost btn-sm" @click="retryVideo">重新加载</button>
                </template>
                <template v-else>
                  <span class="empty-icon">◈</span>
                  <p class="empty-title">本章暂未上传视频</p>
                  <p class="empty-sub">可以先看其他章节</p>
                </template>
              </div>
            </template>
          </div>

          <div class="flex between mt">
            <h2 class="font-display">{{ current?.chapterName || '暂无章节' }}</h2>
            <span v-if="current?.completed" class="done-chip">已完成</span>
          </div>
          <p class="text-muted video-tip">视频播放到 90% 自动完成本章</p>
        </main>

        <aside>
          <div class="panel">
            <h3 class="font-display side-title">{{ data.course?.courseName }}</h3>
            <p v-if="!data.chapters.length" class="text-muted">该课程还没有章节</p>
            <ol v-else class="chapters">
              <li v-for="(ch, i) in data.chapters" :key="ch.id"
                  :class="{ active: current?.id === ch.id, done: ch.completed }"
                  @click="play(ch)">
                <span class="no">{{ ch.completed ? '✓' : i + 1 }}</span>
                <span class="ch-name">{{ ch.chapterName }}</span>
                <span class="ch-dur">{{ typeOf(ch) === 1 ? formatDuration(ch.duration) : CHAPTER_TYPE_LABEL[typeOf(ch)] }}</span>
              </li>
            </ol>
          </div>
        </aside>
      </div>

      <!-- 非视频章节：网页文章式阅读 -->
      <article v-else-if="current" class="article-page">
        <header class="article-head">
          <div class="article-head-main">
            <p class="crumb">{{ data.course?.courseName }}<span v-if="data.course?.teacherName"> · {{ data.course.teacherName }}</span></p>
            <h1 class="article-title font-display">{{ current.chapterName }}</h1>
            <p class="article-meta">
              <span class="type-chip">{{ CHAPTER_TYPE_LABEL[currentType] }}</span>
              <span>第 {{ currentIndex + 1 }} / {{ data.chapters.length }} 章</span>
              <span v-if="current.completed" class="done-text">已完成</span>
            </p>
          </div>
          <!-- 图文笔记：正文就是 Markdown，直接导出为 .md 供离线阅读 -->
          <button v-if="currentType === 2 && current.content"
                  class="btn btn-ghost btn-sm note-download" type="button"
                  title="保存为 Markdown 文件" @click="downloadNote">下载笔记</button>
        </header>

        <!-- 图文：正文 + 空正文提示必须包在同一个分支里；
             直接在 <div v-if> 后面写 <p v-if> 会打断 v-if/v-else 链，
             让下面的 v-else 附件卡片也渲染到图文页上（本次修复的 bug）。 -->
        <template v-if="currentType === 2">
          <div class="article-body" v-html="renderedContent"></div>
          <p v-if="!current.content" class="article-empty">本章暂未填写正文，可先学习其他章节。</p>
        </template>

        <div v-else-if="currentType === 3" class="image-body">
          <img :src="current.fileUrl" :alt="current.chapterName" loading="lazy" />
          <p v-if="current.fileName" class="image-caption">{{ current.fileName }}</p>
        </div>

        <div v-else-if="currentType === 4" class="file-body">
          <a class="file-card" :class="{ missing: !current.fileUrl }"
             :href="current.fileUrl || undefined" @click.prevent="downloadAttachment">
            <span class="file-badge">{{ fileExt }}</span>
            <span class="file-meta">
              <span class="file-name">{{ attachmentName }}</span>
              <span class="file-size">{{ formatSize(current.fileSize) || '大小未知' }}</span>
            </span>
            <span class="file-action">{{ current.fileUrl ? '下载' : '不可下载' }}</span>
          </a>
          <p class="file-tip" :class="{ warn: !current.fileUrl }">
            {{ current.fileUrl ? '下载并查看附件后，可标记本章完成' : '附件地址缺失，请联系讲师重新上传' }}
          </p>
        </div>

        <p v-else class="article-empty">本章内容暂不可用，可先学习其他章节。</p>

        <!-- 内容末尾：完成门闩在这里收口 -->
        <div class="article-end">
          <div class="end-line"></div>
          <button v-if="!current.completed" class="btn btn-primary"
                  :disabled="saving || !canComplete"
                  @click="markComplete(current)">
            {{ saving ? '保存中…' : '标记本章完成' }}
          </button>
          <span v-else class="done-chip">本章已完成</span>
          <p v-if="!current.completed && !canComplete" class="gate-hint">继续向下阅读，看到内容末尾后才能标记完成</p>

          <div class="sibling-nav">
            <button class="btn btn-ghost btn-sm" :disabled="currentIndex <= 0" @click="goSibling(-1)">上一章</button>
            <button class="btn btn-ghost btn-sm" :disabled="currentIndex >= data.chapters.length - 1" @click="goSibling(1)">下一章</button>
          </div>
        </div>
      </article>

      <div v-else class="video-empty empty-chapters">
        <span class="empty-icon">◈</span>
        <p class="empty-title">该课程还没有章节</p>
        <p class="empty-sub">讲师补充章节后即可开始学习</p>
      </div>
    </div>

    <!-- 非视频章节：导航收进悬浮按钮，点击后在按钮上方弹出悬浮窗 -->
    <button v-if="!isVideoCurrent && current && data.chapters.length"
            class="chapter-fab" :class="{ on: drawerOpen }" type="button"
            :aria-expanded="drawerOpen" @click="drawerOpen = !drawerOpen">
      <span class="fab-icon">{{ drawerOpen ? '×' : '☰' }}</span>章节
    </button>

    <template v-if="drawerOpen">
      <!-- 透明遮罩：点空白处关闭，不压暗正文 -->
      <div class="pop-mask" @click="drawerOpen = false"></div>
      <aside class="chapter-pop" role="dialog" aria-label="章节目录">
        <div class="chapter-pop-head">
          <h3 class="font-display">{{ data.course?.courseName }}</h3>
          <button type="button" class="drawer-close" @click="drawerOpen = false">×</button>
        </div>
        <ol class="chapters">
          <li v-for="(ch, i) in data.chapters" :key="ch.id"
              :class="{ active: current?.id === ch.id, done: ch.completed }"
              @click="play(ch)">
            <span class="no">{{ ch.completed ? '✓' : i + 1 }}</span>
            <span class="ch-name">{{ ch.chapterName }}</span>
            <span class="ch-dur">{{ typeOf(ch) === 1 ? formatDuration(ch.duration) : CHAPTER_TYPE_LABEL[typeOf(ch)] }}</span>
          </li>
        </ol>
      </aside>
    </template>

    <!-- 学习进度：固定在页面最下方 -->
    <footer class="study-footer">
      <div class="container footer-inner">
        <div class="progress-bar">
          <div class="progress-fill" :style="{ width: progressWidth + '%' }"></div>
        </div>
        <p class="footer-text">
          已学 {{ progressText }}% · 已完成 {{ completedCount }} / {{ data.chapters.length }} 章
          <span v-if="allCompleted"> · 本课程已全部学完</span>
          <span v-else-if="legacyProgress"> · 历史记录只保留总进度，播放后按逐章重算</span>
        </p>
      </div>
    </footer>

    <!-- 课程学习页的浮标走学习答疑：课程名作为背景提示，模型讲的时候能对上正在学的内容 -->
    <AssistantDock scope="auto" :context="data.course?.courseName || ''" />
  </div>
</template>

<style scoped>
.study-page { padding-bottom: 78px; }
.study-grid { display: grid; grid-template-columns: 1fr 320px; gap: 30px; }
.video { aspect-ratio: 16 / 9; background: #dfe8e1; border-radius: var(--radius-card); overflow: hidden; }
.video-empty { display: flex; flex-direction: column; align-items: center; justify-content: center; height: 100%; gap: 8px; color: var(--text-faint); padding: 0 20px; text-align: center; }
.empty-chapters { min-height: 320px; aspect-ratio: auto; background: transparent; }
.empty-icon { font-size: 2.4rem; color: var(--firefly-soft); opacity: .8; }
.empty-title { font-size: 1.1rem; color: var(--text-dim); }
.empty-sub { font-size: 13px; }
.video-tip { margin-top: 8px; font-size: 13px; }
.done-chip { font-size: 12px; color: var(--firefly-soft); border: 1px solid rgba(168, 199, 250, .45); background: rgba(168, 199, 250, .08); border-radius: 999px; padding: 3px 10px; white-space: nowrap; }
.btn:disabled { opacity: .55; cursor: not-allowed; }

/* 章节栏 */
.side-title { font-size: 1.15rem; margin-bottom: 14px; }
.chapters { list-style: none; }
.chapters li { display: flex; gap: 12px; align-items: center; padding: 10px 6px; border-radius: var(--radius); cursor: pointer; color: var(--text-dim); }
.chapters li:hover { background: rgba(168,199,250,.06); }
.chapters li.active { background: rgba(79,116,184,.16); color: var(--text); }
.chapters li.done .no { color: var(--firefly-soft); }
.chapters .no { color: var(--text-faint); width: 1.4rem; text-align: center; }
.ch-name { flex: 1; }
.ch-dur { color: var(--text-faint); font-size: 12px; }

/* 文章式章节 */
.article-page { max-width: 820px; margin: 0 auto; }
.article-head { margin-bottom: 26px; display: flex; align-items: flex-start; justify-content: space-between; gap: 16px; }
.article-head-main { flex: 1; min-width: 0; }
.note-download { flex: 0 0 auto; margin-top: 26px; white-space: nowrap; }
.crumb { color: var(--text-faint); font-size: 13px; margin-bottom: 8px; }
.article-title { font-size: 2rem; line-height: 1.35; }
.article-meta { display: flex; align-items: center; gap: 12px; color: var(--text-faint); font-size: 13px; margin-top: 10px; }
.type-chip { border: 1px solid var(--fern-strong, #b9cbbf); border-radius: 999px; padding: 2px 10px; color: var(--text-dim); }
.done-text { color: var(--firefly-soft); }
.article-body { color: var(--text-dim); line-height: 1.95; font-size: 15.5px; overflow-wrap: anywhere; }
.article-body :deep(h2), .article-body :deep(h3), .article-body :deep(h4), .article-body :deep(h5) { color: var(--text); margin: 26px 0 10px; line-height: 1.45; font-family: var(--font-display, inherit); }
.article-body :deep(p) { margin: 12px 0; }
.article-body :deep(ul), .article-body :deep(ol) { margin: 12px 0 12px 22px; }
.article-body :deep(li) { margin: 5px 0; }
.article-body :deep(img) { max-width: 100%; border-radius: 10px; margin: 14px 0; display: block; }
.article-body :deep(a) { color: var(--firefly-soft); text-decoration: underline; text-underline-offset: 3px; }
.article-body :deep(blockquote) { border-left: 3px solid var(--firefly-soft); background: rgba(168, 199, 250, .05); padding: 8px 14px; margin: 14px 0; color: var(--text-faint); border-radius: 0 8px 8px 0; }
.article-body :deep(pre.md-code) { background: #22302a; color: #e6f0e9; padding: 14px 16px; border-radius: 10px; overflow: auto; margin: 16px 0; }
.article-body :deep(pre.md-code code) { background: transparent; padding: 0; font-size: 13px; }
.article-body :deep(code) { background: rgba(168, 199, 250, .12); padding: 1px 6px; border-radius: 4px; font-size: 13.5px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; }
.article-body :deep(hr) { border: none; border-top: 1px solid var(--fern); margin: 26px 0; }
.article-empty { color: var(--text-faint); font-size: 14px; padding: 26px 0; }

.image-body { text-align: center; }
.image-body img { max-width: 100%; border-radius: 12px; }
.image-caption { color: var(--text-faint); font-size: 12.5px; margin-top: 10px; }

.file-body { margin: 30px 0; }
.file-card { display: flex; align-items: center; gap: 14px; border: 1px solid var(--fern); border-radius: var(--radius-card, 14px); padding: 16px; background: rgba(168, 199, 250, .04); text-decoration: none; color: var(--text); transition: border-color .2s, background .2s; }
.file-card:hover { border-color: var(--firefly-soft); background: rgba(168, 199, 250, .08); }
.file-card.missing { opacity: .62; cursor: not-allowed; }
.file-card.missing:hover { border-color: var(--fern); background: rgba(168, 199, 250, .04); }
.file-badge { flex: 0 0 auto; min-width: 52px; height: 52px; border-radius: 10px; display: flex; align-items: center; justify-content: center; background: rgba(168, 199, 250, .12); color: var(--firefly-soft); font-size: 12px; font-weight: 700; }
.file-meta { display: flex; flex-direction: column; gap: 4px; flex: 1; min-width: 0; }
.file-name { font-size: 14.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-size { color: var(--text-faint); font-size: 12.5px; }
.file-action { color: var(--firefly-soft); font-size: 13px; }
.file-tip { color: var(--text-faint); font-size: 12.5px; margin-top: 10px; }
.file-tip.warn { color: #b4423a; }

.article-end { margin-top: 46px; text-align: center; }
.end-line { height: 1px; background: var(--fern); margin-bottom: 26px; }
.gate-hint { color: var(--text-faint); font-size: 12.5px; margin-top: 8px; }
.sibling-nav { display: flex; justify-content: space-between; margin-top: 26px; }

/* 悬浮章节按钮 + 上方悬浮窗 */
.chapter-fab { position: fixed; left: 24px; right: auto; bottom: 92px; z-index: 40; display: flex; align-items: center; gap: 6px; border: 1px solid rgba(168, 199, 250, .45); background: var(--surface, #fff); color: var(--text); border-radius: 999px; padding: 10px 16px; font-size: 13px; cursor: pointer; box-shadow: 0 6px 22px rgba(0, 0, 0, .12); }
.chapter-fab:hover, .chapter-fab.on { border-color: var(--firefly-soft); color: var(--firefly-soft); }
.fab-icon { color: var(--firefly-soft); }

/* 透明遮罩放在面板下面：点页面空白关闭，不压暗正文 */
.pop-mask { position: fixed; inset: 0; z-index: 65; background: transparent; }
.chapter-pop {
  position: fixed; left: 24px; bottom: 144px; z-index: 70;
  width: min(360px, calc(100vw - 48px));
  max-height: min(62vh, 560px);
  display: flex; flex-direction: column;
  background: var(--surface, #fff);
  border: 1px solid var(--fern);
  border-radius: 16px;
  box-shadow: 0 18px 48px rgba(0, 0, 0, .16);
  overflow: hidden;
}
.chapter-pop-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; padding: 14px 16px 10px; border-bottom: 1px solid var(--fern); flex: 0 0 auto; }
.chapter-pop-head h3 { font-size: 1.05rem; line-height: 1.4; }
.chapter-pop .chapters { flex: 1 1 auto; min-height: 0; overflow-y: auto; padding: 6px 10px 10px; }
.drawer-close { border: none; background: transparent; font-size: 1.6rem; line-height: 1; color: var(--text-faint); cursor: pointer; }

/* 底部固定进度条 */
.study-footer { position: fixed; left: 0; right: 0; bottom: 0; z-index: 30; background: var(--surface, #fff); border-top: 1px solid var(--fern); box-shadow: 0 -4px 18px rgba(0, 0, 0, .05); }
.footer-inner { padding-top: 10px; padding-bottom: 10px; }
.progress-bar { height: 8px; border-radius: 999px; background: var(--fern); overflow: hidden; }
.progress-fill { height: 100%; background: var(--firefly); transition: width .3s; }
.footer-text { color: var(--text-faint); font-size: 12.5px; margin-top: 6px; text-align: center; }

@media (max-width: 820px) {
  .study-grid { grid-template-columns: 1fr; }
  .article-title { font-size: 1.6rem; }
  .chapter-fab { left: 16px; bottom: 88px; }
  .chapter-pop { left: 16px; bottom: 140px; width: calc(100vw - 32px); max-height: min(58vh, 480px); }
}

@media (max-width: 640px) {
  .article-head { flex-direction: column; gap: 10px; }
  .note-download { margin-top: 0; }
}

/* 底部有固定进度条：把答疑浮标整体上移，避免压住进度 */
.study-page :deep(.dock) { bottom: 92px; }
</style>
