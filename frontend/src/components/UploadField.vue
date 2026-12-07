<script setup>
import { ref, computed } from 'vue'
import { uploadCover, uploadVideo, uploadImage, uploadFile } from '@/api/course'

/**
 * 上传字段（封面 / 视频 / 章节图片 / 章节附件）。
 *
 * 交互：点击选文件、拖入上传、显示进度、回填 URL、可删除重传。
 * 视频上传成功后用 `<video>` 读 metadata 把真实时长抛给父组件回填——
 * 容器内没有 ffmpeg，时长只能由浏览器读。
 * 图片 / 附件上传成功后会抛 `uploaded`（url/size/name），父组件用来回填文件名与大小。
 */
const props = defineProps({
  modelValue: { type: String, default: '' },
  /** cover | video | image | file */
  kind: { type: String, default: 'cover' },
  label: { type: String, default: '' },
  /** 紧凑模式：章节里给每个素材用一个按钮，不铺满整块拖拽区 */
  compact: { type: Boolean, default: false },
  /** 已知文件名（编辑回显 / 父组件持有），没有时从 URL 里猜 */
  fileName: { type: String, default: '' }
})
const emit = defineEmits(['update:modelValue', 'duration', 'uploaded'])

const fileInput = ref(null)
const uploading = ref(false)
const percent = ref(0)
const dragOver = ref(false)
const error = ref('')
const uploadedName = ref('')
const uploadedSize = ref(null)

const isVideo = computed(() => props.kind === 'video')
const isFile = computed(() => props.kind === 'file')

const accept = computed(() => {
  if (isVideo.value) return 'video/mp4,video/webm,video/ogg'
  if (isFile.value) {
    return '.pdf,.doc,.docx,.ppt,.pptx,.xls,.xlsx,.zip,.txt,.md'
  }
  return 'image/jpeg,image/png,image/webp,image/gif'
})

const maxBytes = computed(() => {
  if (isVideo.value) return 200 * 1024 * 1024
  if (isFile.value) return 20 * 1024 * 1024
  if (props.kind === 'cover') return 2 * 1024 * 1024
  return 5 * 1024 * 1024
})

const tooLargeText = computed(() => {
  if (isVideo.value) return '视频文件不能超过 200MB'
  if (isFile.value) return '附件不能超过 20MB'
  if (props.kind === 'cover') return '封面图片不能超过 2MB'
  return '图片不能超过 5MB'
})

const hint = computed(() => {
  if (isVideo.value) return '支持 MP4 / WebM / OGG，最大 200MB'
  if (isFile.value) return '支持 PDF / Word / PPT / Excel / ZIP / TXT / MD，最大 20MB'
  if (props.kind === 'cover') return '支持 JPG / PNG / WebP / GIF，最大 2MB'
  return '支持 JPG / PNG / WebP / GIF，最大 5MB'
})

const pickText = computed(() => {
  if (isVideo.value) return '上传视频'
  if (isFile.value) return '上传附件'
  if (props.kind === 'cover') return '上传封面'
  return '上传图片'
})

const dropTitle = computed(() => (uploading.value ? `上传中 ${percent.value}%` : (isVideo.value ? '点击或拖入视频' : (isFile.value ? '点击或拖入附件' : '点击或拖入图片'))))

/** 文件名：优先上传返回的名字，其次父组件给的，最后从 URL 反推 */
const displayName = computed(() => {
  if (uploadedName.value) return uploadedName.value
  if (props.fileName) return props.fileName
  const url = props.modelValue || ''
  const base = url.split('?')[0].split('/').pop() || ''
  return base || (isFile.value ? '附件已上传' : (isVideo.value ? '视频已上传' : '图片已上传'))
})

function formatSize(bytes) {
  if (bytes == null || !Number.isFinite(Number(bytes))) return ''
  const size = Number(bytes)
  if (size < 1024) return `${size} B`
  if (size < 1024 * 1024) return `${(size / 1024).toFixed(1)} KB`
  return `${(size / 1024 / 1024).toFixed(1)} MB`
}

function pick() {
  if (!uploading.value) fileInput.value?.click()
}

function onPick(e) {
  const file = e.target.files?.[0]
  if (file) doUpload(file)
  e.target.value = ''
}

function onDrop(e) {
  e.preventDefault()
  dragOver.value = false
  const file = e.dataTransfer.files?.[0]
  if (file) doUpload(file)
}

async function doUpload(file) {
  error.value = ''
  // 前端先挡一次体积：200MB 传完再被后端拒，用户白等好几分钟
  if (file.size > maxBytes.value) {
    error.value = tooLargeText.value
    return
  }
  uploading.value = true
  percent.value = 0
  try {
    const uploader = isVideo.value
      ? uploadVideo
      : (isFile.value ? uploadFile : (props.kind === 'cover' ? uploadCover : uploadImage))
    const res = await uploader(file, p => { percent.value = p })
    uploadedName.value = res?.name || file.name
    uploadedSize.value = res?.size ?? file.size
    emit('update:modelValue', res.url)
    emit('uploaded', { url: res.url, size: uploadedSize.value, name: uploadedName.value })
    if (isVideo.value) readDuration(res.url)
  } catch (e) {
    // 失败提示由 request.js 拦截器统一 toast
  } finally {
    uploading.value = false
  }
}

/** 读出视频真实时长（秒）并抛给父组件；读不到说明视频不可播放，当场提示 */
function readDuration(url) {
  const probe = document.createElement('video')
  probe.preload = 'metadata'
  probe.onloadedmetadata = () => {
    const seconds = Math.round(probe.duration)
    if (Number.isFinite(seconds) && seconds > 0) emit('duration', seconds)
    probe.removeAttribute('src')
  }
  probe.onerror = () => { error.value = '视频无法加载，请确认文件可播放' }
  probe.src = url
}

function onPreviewMeta(e) {
  if (!isVideo.value) return
  const seconds = Math.round(e.target.duration)
  if (Number.isFinite(seconds) && seconds > 0) emit('duration', seconds)
}

function clear() {
  emit('update:modelValue', '')
  emit('uploaded', { url: '', size: null, name: '' })
  uploadedName.value = ''
  uploadedSize.value = null
  error.value = ''
}
</script>

<template>
  <div class="upload-field">
    <label v-if="label" class="field-label">{{ label }}</label>

    <!-- 紧凑：已有文件时只留一行名字 + 重传 -->
    <div v-if="modelValue && compact" class="compact-done">
      <span class="compact-name">{{ displayName }}</span>
      <span v-if="uploadedSize" class="compact-size">{{ formatSize(uploadedSize) }}</span>
      <button type="button" class="btn btn-ghost btn-sm" @click="clear">重传</button>
      <!-- 隐藏的播放器只用于读 metadata（编辑回显时回填时长） -->
      <video v-if="isVideo" class="hidden-video" :src="modelValue" preload="metadata" @loadedmetadata="onPreviewMeta"></video>
    </div>

    <div v-else-if="modelValue" class="preview">
      <div v-if="kind === 'cover' || kind === 'image'" class="cover-preview" :style="{ backgroundImage: `url(${modelValue})` }"></div>
      <video v-else-if="isVideo" class="video-preview" :src="modelValue" controls preload="metadata" @loadedmetadata="onPreviewMeta"></video>
      <div v-else class="file-preview">
        <span class="file-badge">{{ (displayName.split('.').pop() || 'FILE').toUpperCase().slice(0, 4) }}</span>
        <div class="file-meta">
          <span class="file-name">{{ displayName }}</span>
          <span v-if="uploadedSize" class="file-size">{{ formatSize(uploadedSize) }}</span>
        </div>
      </div>
      <div class="preview-actions">
        <span class="preview-name">{{ displayName }}</span>
        <button type="button" class="btn btn-ghost btn-sm" @click="clear">删除重传</button>
      </div>
    </div>

    <div v-else-if="compact" class="compact-pick">
      <button type="button" class="btn btn-ghost btn-sm" :disabled="uploading" @click="pick">
        {{ uploading ? `上传中 ${percent}%` : pickText }}
      </button>
      <span class="compact-hint">{{ uploading ? '' : (isVideo ? '可选，上传后自动读取时长' : hint) }}</span>
      <div v-if="uploading" class="progress compact-progress"><span :style="{ width: percent + '%' }"></span></div>
    </div>

    <div v-else
         class="dropzone"
         :class="{ over: dragOver }"
         role="button"
         tabindex="0"
         @click="pick"
         @keydown.enter.prevent="pick"
         @keydown.space.prevent="pick"
         @dragover.prevent="dragOver = true"
         @dragleave.prevent="dragOver = false"
         @drop="onDrop">
      <span class="drop-icon">{{ isVideo ? '▶' : (isFile ? '▤' : '＋') }}</span>
      <p class="drop-title">{{ dropTitle }}</p>
      <p class="drop-hint">{{ hint }}</p>
      <div v-if="uploading" class="progress"><span :style="{ width: percent + '%' }"></span></div>
    </div>

    <input ref="fileInput" type="file" class="hidden-input" :accept="accept" @change="onPick" />
    <p v-if="error" class="error-text">{{ error }}</p>
  </div>
</template>

<style scoped>
.upload-field { margin-bottom: 14px; }
.field-label { display: block; color: var(--text-dim); font-size: 13px; margin-bottom: 6px; }
.dropzone {
  border: 1.5px dashed var(--fern-strong, #b9cbbf); border-radius: var(--radius-card, 14px);
  padding: 22px 16px; text-align: center; cursor: pointer;
  background: rgba(168, 199, 250, .03); transition: border-color .2s, background .2s;
}
.dropzone:hover, .dropzone.over { border-color: var(--firefly-soft); background: rgba(168, 199, 250, .07); }
.drop-icon { font-size: 1.6rem; color: var(--firefly-soft); }
.drop-title { color: var(--text); font-size: 14px; margin-top: 6px; }
.drop-hint { color: var(--text-faint); font-size: 12px; margin-top: 4px; }
.progress { height: 5px; border-radius: 999px; background: var(--fern); overflow: hidden; margin-top: 12px; }
.progress span { display: block; height: 100%; background: var(--firefly); transition: width .2s; }

.preview { border: 1px solid var(--fern); border-radius: var(--radius-card, 14px); overflow: hidden; }
.cover-preview { height: 150px; background: linear-gradient(135deg, #d7e7db, #bfd6c5) center/cover; }
.video-preview { width: 100%; max-height: 220px; background: #000; display: block; }
.file-preview { display: flex; align-items: center; gap: 12px; padding: 16px 14px; background: rgba(168, 199, 250, .04); }
.file-badge { flex: 0 0 auto; min-width: 44px; height: 44px; border-radius: 10px; display: flex; align-items: center; justify-content: center; background: rgba(168, 199, 250, .12); color: var(--firefly-soft); font-size: 11px; font-weight: 700; letter-spacing: .02em; }
.file-meta { display: flex; flex-direction: column; gap: 3px; min-width: 0; }
.file-name { color: var(--text); font-size: 13.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.file-size { color: var(--text-faint); font-size: 12px; }
.preview-actions { display: flex; align-items: center; justify-content: space-between; gap: 10px; padding: 8px 10px; }
.preview-name { color: var(--text-dim); font-size: 12.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; }
.hidden-input { display: none; }
.compact-done { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.compact-name { color: var(--text-dim); font-size: 12.5px; overflow: hidden; text-overflow: ellipsis; white-space: nowrap; max-width: 260px; }
.compact-size { color: var(--text-faint); font-size: 12px; }
.compact-pick { display: flex; align-items: center; gap: 10px; flex-wrap: wrap; }
.compact-hint { color: var(--text-faint); font-size: 12px; }
.compact-progress { flex: 1 1 120px; margin-top: 0; }
.hidden-video { display: none; }
.error-text { color: #b4423a; font-size: 12.5px; margin-top: 6px; }
</style>
