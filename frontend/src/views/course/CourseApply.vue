<script setup>
import { reactive, computed, onMounted, ref } from 'vue'
import { useRoute, useRouter } from 'vue-router'
import { applyList, editDetail, submitUpdate, uploadImage } from '@/api/course'
import { toast } from '@/utils/toast'
import { formatDuration } from '@/utils/time'
import { renderMarkdown } from '@/utils/markdown'
import UploadField from '@/components/UploadField.vue'
import { COURSE_TYPES, TECH_SYSTEMS, TECH_DIRECTIONS, COURSE_LEVELS, loadCourseTypes, loadTags } from '@/utils/options'

/**
 * 申请上架课程 / 编辑已有课程（共用一套表单）。
 *
 * 章节支持四种内容（V7）：
 * 1 视频 —— 上传后自动读时长回填，学员看到 90% 自动完成；
 * 2 图文 —— Markdown 学习笔记，正文里可插入图片，学员读到底手动标记完成；
 * 3 图片 —— 单张知识图 / 思维导图，学员看完整张图手动标记完成；
 * 4 附件 —— PDF / Word / PPT / Excel / ZIP，学员下载查看后手动标记完成。
 *
 * 编辑模式（/course/edit/:id）：加载完整章节内容，提交后生成待审核申请；
 * 审核通过前线上仍是旧内容，避免已购学员看到未审核的修改。
 */
const route = useRoute()
const router = useRouter()
const editId = route.params.id ? Number(route.params.id) : null
const isEdit = editId != null

const form = reactive({
  courseName: '', courseType: 1,
  techSystems: [], techDirections: [],
  courseLevel: '初级', isFree: 0, price: '', coverImage: '', description: '', reason: '',
  chapters: []
})

const loadingEdit = ref(false)
const pendingUpdate = ref(false)

/** 时长输入的单位是「分钟」，提交时 ×60 转秒（T-B2-23） */
const MIN_MINUTES = 1
const MAX_MINUTES = 240

const CHAPTER_TYPES = [
  { value: 1, label: '视频', glyph: '▶', hint: '上传视频，学到 90% 自动完成' },
  { value: 2, label: '图文笔记', glyph: '✎', hint: '用 Markdown 写正文，可插入图片' },
  { value: 3, label: '图片', glyph: '▣', hint: '单张知识图 / 思维导图' },
  { value: 4, label: '附件', glyph: '▤', hint: 'PDF / Word / PPT / Excel / ZIP' }
]

let chapterSeq = 0
function newChapter(type) {
  chapterSeq += 1
  return {
    uid: chapterSeq,
    chapterName: '',
    contentType: type,
    // 视频
    minutes: 20,
    videoUrl: '',
    videoDuration: null,
    // 图文
    content: '',
    // 图片 / 附件
    fileUrl: '',
    fileName: '',
    fileSize: null
  }
}

function addChapter(type = 1) {
  form.chapters.push(newChapter(type))
}
function removeChapter(i) { form.chapters.splice(i, 1) }

/** 切换类型不清空已填内容：老师切回来时还在，只在提交时按当前类型取字段 */
function setType(ch, type) { ch.contentType = type }

function toggleSystem(v) {
  const i = form.techSystems.indexOf(v)
  if (i > -1) form.techSystems.splice(i, 1)
  else form.techSystems.push(v)
}

function toggleDirection(v) {
  const i = form.techDirections.indexOf(v)
  if (i > -1) form.techDirections.splice(i, 1)
  else if (form.techDirections.length >= 3) return toast('技术方向最多选择 3 个', 'error')
  else form.techDirections.push(v)
}

/** 视频真实时长回填到「分钟」输入框（A-T3-1：390 秒 → 6.5 分钟） */
function onVideoDuration(ch, seconds) {
  if (!seconds) return
  ch.videoDuration = seconds
  ch.minutes = Math.round((seconds / 60) * 10) / 10
}

function onUploaded(ch, payload, field) {
  ch[field] = payload?.url || ''
  ch.fileName = payload?.name || ''
  ch.fileSize = payload?.size ?? null
}

const videoChapters = computed(() => form.chapters.filter(ch => ch.contentType === 1))
const totalMinutes = computed(() => Math.round(videoChapters.value.reduce((sum, ch) => sum + (Number(ch.minutes) || 0), 0) * 10) / 10)

// ---- 图文正文：预览与插图 ----
const previewOpen = reactive({})
function togglePreview(ch) { previewOpen[ch.uid] = !previewOpen[ch.uid] }

const articleRefs = {}
function setArticleRef(uid, el) { if (el) articleRefs[uid] = el }

const imageInput = ref(null)
let insertTarget = null
const insertingImage = ref(false)

function triggerInsertImage(ch) {
  // 预览状态下 DOM 里没有编辑框，直接插到正文末尾
  const el = previewOpen[ch.uid] ? null : articleRefs[ch.uid]
  insertTarget = {
    uid: ch.uid,
    start: el ? el.selectionStart : (ch.content || '').length,
    end: el ? el.selectionEnd : (ch.content || '').length
  }
  imageInput.value?.click()
}

async function onInsertImagePicked(e) {
  const file = e.target.files?.[0]
  e.target.value = ''
  if (!file || !insertTarget) return
  if (file.size > 5 * 1024 * 1024) return toast('图片不能超过 5MB', 'error')
  const ch = form.chapters.find(c => c.uid === insertTarget.uid)
  if (!ch) return
  insertingImage.value = true
  try {
    const res = await uploadImage(file)
    const snippet = `\n\n![${res?.name || file.name}](${res.url})\n\n`
    const text = ch.content || ''
    const start = Math.min(insertTarget.start, text.length)
    const end = Math.min(insertTarget.end, text.length)
    ch.content = text.slice(0, start) + snippet + text.slice(end)
  } catch (err) {
    // 请求层已提示
  } finally {
    insertingImage.value = false
    insertTarget = null
  }
}

// ---- 提交 ----
function buildChapters() {
  return form.chapters.map(ch => {
    const chapterName = (ch.chapterName || '').trim()
    if (ch.contentType === 1) {
      return {
        chapterName,
        contentType: 1,
        duration: Math.round(Number(ch.minutes) * 60),
        videoUrl: (ch.videoUrl || '').trim(),
        // 只有上传过视频才有真实时长；没传时不带这个字段，后端跳过交叉校验
        videoDuration: ch.videoDuration || null
      }
    }
    if (ch.contentType === 2) {
      return { chapterName, contentType: 2, content: (ch.content || '').trim() }
    }
    return {
      chapterName,
      contentType: ch.contentType,
      fileUrl: ch.fileUrl,
      fileName: ch.fileName,
      fileSize: ch.fileSize
    }
  })
}

function validateChapters(chapters) {
  const unnamed = chapters.find(c => !c.chapterName)
  if (unnamed) return '请填写章节名称'

  for (let i = 0; i < chapters.length; i += 1) {
    const ch = chapters[i]
    const label = ch.chapterName || `第 ${i + 1} 章`
    if (ch.contentType === 1) {
      if (!ch.videoUrl) return `视频章节「${label}」请先上传视频`
      if (!Number.isFinite(ch.duration) || ch.duration < 1 || ch.duration > MAX_MINUTES * 60) {
        return `章节「${label}」时长需在 ${MIN_MINUTES} 到 ${MAX_MINUTES} 分钟之间`
      }
      if (ch.videoDuration && Math.abs(ch.duration - ch.videoDuration) > 5) {
        return `章节「${label}」的时长与视频实际时长相差超过 5 秒`
      }
    } else if (ch.contentType === 2) {
      if (!ch.content) return `图文章节「${label}」请填写正文`
    } else if (!ch.fileUrl) {
      return `${ch.contentType === 3 ? '图片' : '附件'}章节「${label}」请先上传${ch.contentType === 3 ? '图片' : '附件'}`
    }
  }
  return ''
}

/** 后端章节 -> 表单章节（编辑模式回填；时长秒转分钟） */
function toChapterForm(ch) {
  chapterSeq += 1
  const type = Number(ch.contentType) || (ch.videoUrl ? 1 : 2)
  const duration = Number(ch.duration) || 0
  return {
    uid: chapterSeq,
    chapterName: ch.chapterName || '',
    contentType: type,
    minutes: type === 1 && duration > 0 ? Math.round((duration / 60) * 10) / 10 : 20,
    videoUrl: ch.videoUrl || '',
    videoDuration: type === 1 && duration > 0 ? duration : null,
    content: ch.content || '',
    fileUrl: ch.fileUrl || '',
    fileName: ch.fileName || '',
    fileSize: ch.fileSize ?? null
  }
}

async function loadForEdit() {
  loadingEdit.value = true
  try {
    const data = await editDetail(editId)
    const c = data.course || {}
    Object.assign(form, {
      courseName: c.courseName || '',
      courseType: c.courseType || 1,
      techSystems: Array.isArray(c.techSystems) && c.techSystems.length
        ? [...c.techSystems] : (c.techSystem ? [c.techSystem] : []),
      techDirections: Array.isArray(c.techDirections) && c.techDirections.length
        ? [...c.techDirections] : (c.techDirection ? [c.techDirection] : []),
      courseLevel: c.courseLevel || '初级',
      isFree: c.isFree === 1 ? 1 : 0,
      price: c.price ?? '',
      coverImage: c.coverImage || '',
      description: c.description || '',
      reason: '',
      chapters: (data.chapters || []).map(toChapterForm)
    })
    pendingUpdate.value = !!data.pendingUpdate
  } catch (e) {
    toast('课程加载失败或无权编辑', 'error')
    router.replace('/course/my-published')
  } finally {
    loadingEdit.value = false
  }
}

onMounted(() => {
  loadCourseTypes()
  loadTags()
  if (isEdit) loadForEdit()
})

async function submit() {
  if (!form.courseName) return toast('请填写课程名称', 'error')
  if (!form.techSystems.length) return toast('请至少选择一个技术体系', 'error')
  if (form.techDirections.length > 3) return toast('技术方向最多选择 3 个', 'error')
  if (!form.isFree && (form.price === '' || Number(form.price) <= 0)) {
    return toast('付费课程请填写大于 0 的价格', 'error')
  }

  const chapters = buildChapters()
  const problem = validateChapters(chapters)
  if (problem) return toast(problem, 'error')

  const payload = {
    ...form,
    // 旧单值列保留双写，给还没切到多值标签的读路径兜底
    techSystem: form.techSystems[0],
    techDirection: form.techDirections[0] || '',
    chapters,
    price: form.price === '' ? null : Number(form.price)
  }
  if (isEdit) {
    await submitUpdate(editId, payload)
    toast('修改申请已提交，等待管理员审核', 'success')
    router.push('/course/my-published')
    return
  }
  await applyList(payload)
  toast('申请已提交，等待审核', 'success')
  Object.assign(form, {
    courseName: '', courseType: 1, techSystems: [], techDirections: [],
    price: '', coverImage: '', description: '', reason: '', isFree: 0, chapters: []
  })
}
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">{{ isEdit ? '编辑课程' : '申请课程上架' }}</h1>
    <p v-if="isEdit" class="edit-tip">修改提交后需管理员审核；审核期间线上仍展示原内容，已购学员不受影响。</p>
    <div v-if="loadingEdit" class="panel form-card loading-card">课程加载中…</div>
    <div v-else class="panel form-card">
      <div v-if="isEdit && pendingUpdate" class="pending-banner">
        该课程已有待审核的修改；再次提交会覆盖上一次申请。
      </div>
      <div class="grid two">
        <div class="field"><label>课程名称</label><input class="input" v-model="form.courseName" /></div>
        <div class="field" v-if="form.isFree === 0"><label>价格(元)</label><input class="input" v-model="form.price" type="number" min="0" /></div>
      </div>

      <div class="field"><label>课程类型</label>
        <div class="chips">
          <button v-for="t in COURSE_TYPES" :key="t.value" class="chip" :class="{ active: form.courseType === t.value }" @click="form.courseType = t.value">{{ t.label }}</button>
        </div>
      </div>

      <div class="field">
        <label>技术体系（可多选，至少 1 个）</label>
        <div class="chips">
          <button v-for="s in TECH_SYSTEMS" :key="s" class="chip" :class="{ active: form.techSystems.includes(s) }" @click="toggleSystem(s)">{{ s }}</button>
        </div>
      </div>

      <div class="field">
        <label>技术方向（可多选，最多 3 个）</label>
        <div class="chips">
          <button v-for="d in TECH_DIRECTIONS" :key="d" class="chip" :class="{ active: form.techDirections.includes(d) }" @click="toggleDirection(d)">{{ d }}</button>
        </div>
      </div>

      <div class="field"><label>课程等级</label>
        <div class="chips">
          <button v-for="l in COURSE_LEVELS" :key="l" class="chip" :class="{ active: form.courseLevel === l }" @click="form.courseLevel = l">{{ l }}</button>
        </div>
      </div>

      <div class="field"><label>是否免费</label>
        <div class="chips">
          <button class="chip" :class="{ active: form.isFree === 1 }" @click="form.isFree = 1">免费</button>
          <button class="chip" :class="{ active: form.isFree === 0 }" @click="form.isFree = 0">付费</button>
        </div>
      </div>

      <UploadField v-model="form.coverImage" kind="cover" label="课程封面（上传，≤2MB）" />

      <div class="field">
        <label>课程章节</label>
        <p class="chapter-help">
          视频章节学到 90% 自动完成；图文、图片、附件章节由学员在内容末尾手动标记完成。
          每章内容类型可自由组合，按添加顺序展示。
        </p>

        <div v-for="(ch, i) in form.chapters" :key="ch.uid" class="chapter-card">
          <div class="chapter-head">
            <span class="chapter-no font-display">{{ String(i + 1).padStart(2, '0') }}</span>
            <input class="input chapter-name" v-model="ch.chapterName" placeholder="章节名称" />
            <button type="button" class="btn btn-ghost btn-sm" @click="removeChapter(i)">删除</button>
          </div>

          <div class="type-tabs">
            <button v-for="t in CHAPTER_TYPES" :key="t.value" type="button"
                    class="type-tab" :class="{ active: ch.contentType === t.value }"
                    @click="setType(ch, t.value)">
              <span class="type-glyph">{{ t.glyph }}</span>{{ t.label }}
            </button>
            <span class="type-hint">{{ CHAPTER_TYPES.find(t => t.value === ch.contentType)?.hint }}</span>
          </div>

          <!-- 视频：上传 + 分钟数（上传后自动回填） -->
          <div v-if="ch.contentType === 1" class="chapter-body">
            <UploadField compact kind="video" :model-value="ch.videoUrl"
                         @update:model-value="v => { ch.videoUrl = v; if (!v) ch.videoDuration = null }"
                         @duration="s => onVideoDuration(ch, s)" />
            <div class="duration-row">
              <label class="mini-label">章节时长</label>
              <input class="input minutes" type="number" min="1" :max="MAX_MINUTES" v-model.number="ch.minutes" />
              <span class="unit">分钟</span>
              <span v-if="ch.videoDuration" class="video-meta">视频实际 {{ formatDuration(ch.videoDuration) }}</span>
            </div>
          </div>

          <!-- 图文：Markdown 编辑 + 预览 + 插图 -->
          <div v-else-if="ch.contentType === 2" class="chapter-body">
            <div class="md-toolbar">
              <button type="button" class="btn btn-ghost btn-sm" :disabled="insertingImage" @click="triggerInsertImage(ch)">
                {{ insertingImage ? '上传中…' : '插入图片' }}
              </button>
              <button type="button" class="btn btn-ghost btn-sm" @click="togglePreview(ch)">
                {{ previewOpen[ch.uid] ? '继续编辑' : '预览效果' }}
              </button>
              <span class="md-count">{{ (ch.content || '').length }} 字</span>
            </div>
            <textarea v-if="!previewOpen[ch.uid]" :ref="el => setArticleRef(ch.uid, el)"
                      class="textarea article-editor" v-model="ch.content"
                      placeholder="支持 Markdown：## 小标题、- 列表、**加粗**、`代码`、![图片](地址)"></textarea>
            <div v-else class="article-preview" v-html="renderMarkdown(ch.content)"></div>
          </div>

          <!-- 图片：单图上传 -->
          <div v-else-if="ch.contentType === 3" class="chapter-body">
            <UploadField kind="image" label="章节图片（≤5MB）"
                         :model-value="ch.fileUrl" :file-name="ch.fileName"
                         @update:model-value="v => ch.fileUrl = v"
                         @uploaded="p => onUploaded(ch, p, 'fileUrl')" />
          </div>

          <!-- 附件：单个文件 -->
          <div v-else class="chapter-body">
            <UploadField kind="file" label="章节附件（≤20MB）"
                         :model-value="ch.fileUrl" :file-name="ch.fileName"
                         @update:model-value="v => ch.fileUrl = v"
                         @uploaded="p => onUploaded(ch, p, 'fileUrl')" />
          </div>
        </div>

        <div class="add-row">
          <button type="button" class="btn btn-ghost btn-sm" @click="addChapter(1)">+ 视频章节</button>
          <button type="button" class="btn btn-ghost btn-sm" @click="addChapter(2)">+ 图文笔记</button>
          <button type="button" class="btn btn-ghost btn-sm" @click="addChapter(3)">+ 图片</button>
          <button type="button" class="btn btn-ghost btn-sm" @click="addChapter(4)">+ 附件</button>
        </div>
        <p v-if="form.chapters.length" class="sum-hint">
          共 {{ form.chapters.length }} 章<span v-if="videoChapters.length"> · 视频 {{ videoChapters.length }} 节 · {{ totalMinutes }} 分钟</span>
        </p>
      </div>

      <div class="field"><label>课程介绍</label><textarea class="textarea" v-model="form.description"></textarea></div>
      <div class="field">
        <label>{{ isEdit ? '修改说明（选填）' : '上架理由' }}</label>
        <textarea class="textarea" v-model="form.reason"
                  :placeholder="isEdit ? '简单说明这次修改了哪些内容，方便管理员审核' : ''"></textarea>
      </div>
      <button class="btn btn-primary" :disabled="loadingEdit" @click="submit">
        {{ isEdit ? '提交修改审核' : '提交申请' }}
      </button>
    </div>

    <!-- 图文插图：隐藏的全局选择器，插入到当前光标处 -->
    <input ref="imageInput" type="file" accept="image/jpeg,image/png,image/webp,image/gif" class="hidden-input" @change="onInsertImagePicked" />
  </div>
</template>

<style scoped>
/* A-T2-5：宽屏不超过 980px；窄屏占满（容器自带内边距，375 视口下内容宽 ≥335） */
.form-card { width: 100%; max-width: 980px; margin: 0 auto; }
.edit-tip { max-width: 980px; margin: -8px auto 14px; color: var(--text-faint); font-size: 13px; line-height: 1.6; }
.pending-banner { border: 1px solid rgba(217, 154, 43, .45); background: rgba(217, 154, 43, .08); color: var(--text-dim); border-radius: var(--radius); padding: 10px 12px; font-size: 13px; margin-bottom: 14px; }
.loading-card { color: var(--text-faint); font-size: 14px; padding: 40px; text-align: center; }
.grid.two { display: grid; grid-template-columns: 1fr 1fr; gap: 14px; }
.chapter-help { color: var(--text-faint); font-size: 12.5px; line-height: 1.6; margin: 2px 0 12px; }
.chapter-card { border: 1px solid var(--fern); border-radius: var(--radius); padding: 12px; margin-bottom: 12px; background: rgba(255, 255, 255, .35); }
.chapter-head { display: flex; gap: 10px; margin-bottom: 10px; align-items: center; }
.chapter-no { color: var(--text-faint); font-size: 1.05rem; width: 2rem; text-align: center; }
.chapter-name { flex: 1; }
.type-tabs { display: flex; gap: 6px; align-items: center; flex-wrap: wrap; margin-bottom: 10px; }
.type-tab { border: 1px solid var(--fern); background: transparent; color: var(--text-dim); border-radius: 999px; padding: 5px 12px; font-size: 12.5px; cursor: pointer; transition: all .18s; }
.type-tab:hover { border-color: var(--firefly-soft); color: var(--text); }
.type-tab.active { border-color: var(--firefly-soft); background: rgba(79, 116, 184, .16); color: var(--text); }
.type-glyph { margin-right: 5px; color: var(--firefly-soft); }
.type-hint { color: var(--text-faint); font-size: 12px; margin-left: 4px; }
.chapter-body { padding-left: 2px; }
.duration-row { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; }
.mini-label { color: var(--text-dim); font-size: 12.5px; }
.minutes { width: 100px; }
.unit { color: var(--text-faint); font-size: 12.5px; }
.video-meta { color: var(--text-faint); font-size: 12px; }
.md-toolbar { display: flex; align-items: center; gap: 8px; flex-wrap: wrap; margin-bottom: 6px; }
.md-count { color: var(--text-faint); font-size: 12px; margin-left: auto; }
.article-editor { min-height: 180px; font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: 13px; line-height: 1.7; }
.article-preview { border: 1px solid var(--fern); border-radius: var(--radius); padding: 14px 16px; min-height: 120px; max-height: 420px; overflow: auto; color: var(--text-dim); line-height: 1.8; }
.article-preview :deep(h2), .article-preview :deep(h3), .article-preview :deep(h4) { color: var(--text); margin: 14px 0 8px; }
.article-preview :deep(img) { max-width: 100%; border-radius: 8px; }
.article-preview :deep(pre) { background: rgba(0, 0, 0, .35); padding: 10px 12px; border-radius: 8px; overflow: auto; }
.article-preview :deep(code) { background: rgba(168, 199, 250, .12); padding: 1px 5px; border-radius: 4px; font-size: 12.5px; }
.article-preview :deep(blockquote) { border-left: 3px solid var(--firefly-soft); padding-left: 10px; color: var(--text-faint); margin: 10px 0; }
.add-row { display: flex; gap: 8px; flex-wrap: wrap; }
.sum-hint { color: var(--text-faint); font-size: 12.5px; margin-top: 6px; }
.hidden-input { display: none; }

@media (max-width: 640px) {
  .grid.two { grid-template-columns: 1fr; }
  .chapter-head .input { width: 100% !important; }
  .chapter-head { flex-wrap: wrap; }
}
</style>
