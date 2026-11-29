<script setup>
import { computed, ref, watch } from 'vue'
import { create } from '@/api/interview'
import { toast } from '@/utils/toast'

/**
 * 「开始前（可跳过）」对话框。
 *
 * 简历是可选输入：贴了就用它出更贴合项目的题，不贴就按岗位描述出题。
 * 上限 8000 字由后端强制（超了 400），前端只做计数与禁用，避免用户白等一次往返。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  // 至少需要 jobId / jobName / companyName 三个字段
  job: { type: Object, default: () => ({}) }
})
const emit = defineEmits(['update:modelValue', 'started'])

const MAX_RESUME = 8000

const resumeText = ref('')
const submitting = ref(false)
const error = ref('')

const open = computed({
  get: () => props.modelValue,
  set: v => emit('update:modelValue', v)
})

const chars = computed(() => resumeText.value.length)
const tooLong = computed(() => chars.value > MAX_RESUME)
const empty = computed(() => !resumeText.value.trim())

// 空简历时按钮文案改成更诚实的说法，避免用户以为「开始面试」会带上什么默认简历
const primaryText = computed(() => (empty.value ? '不填简历，直接开始' : '开始面试'))

// 关闭即清空：下次打开不该看到上一次粘贴的长文，也不占内存
watch(() => props.modelValue, v => {
  if (!v) {
    resumeText.value = ''
    error.value = ''
    submitting.value = false
  }
})

function close() {
  if (submitting.value) return
  open.value = false
}

async function start() {
  if (submitting.value || tooLong.value) return
  if (!props.job?.id) {
    error.value = '职位信息不完整，请刷新页面后重试'
    return
  }

  submitting.value = true
  error.value = ''
  try {
    // 空简历就不带这个字段：后端把缺失与空串都当「没有简历」，但少一个字段更干净
    const payload = { jobId: props.job.id }
    const text = resumeText.value.trim()
    if (text) payload.resumeText = text

    const data = await create(payload)
    toast('面试已创建，开始第 1 题', 'success')
    open.value = false
    emit('started', data.interviewId)
  } catch (e) {
    error.value = e.message || '创建面试失败，请稍后重试'
  } finally {
    submitting.value = false
  }
}
</script>

<template>
  <div v-if="open" class="mask" @click.self="close">
    <div class="dialog" role="dialog" aria-modal="true" aria-label="开始模拟面试">
      <div class="dialog-head">
        <h3 class="font-display dialog-title">开始前（可跳过）</h3>
        <button class="close" :disabled="submitting" @click="close">×</button>
      </div>

      <p class="job-line">
        岗位：<strong>{{ job.jobName || '—' }}</strong>
        <span class="dot">·</span>
        {{ job.companyName || '—' }}
      </p>

      <label class="field-label" for="resume-input">粘贴简历文本（可选，≤8000 字）</label>
      <textarea
        id="resume-input"
        v-model="resumeText"
        class="textarea resume"
        rows="8"
        placeholder="把简历里的项目、技术栈、实习经历贴进来，AI 会顺着这些内容追问。"
        :disabled="submitting"
      ></textarea>

      <div class="counter-row">
        <span class="tip">贴上简历，AI 会更针对你的项目经历提问。</span>
        <span class="counter" :class="{ over: tooLong }">{{ chars }}/{{ MAX_RESUME }}</span>
      </div>
      <p v-if="tooLong" class="over-tip">超出 {{ chars - MAX_RESUME }} 字，请精简后再开始。</p>

      <p v-if="error" class="error">{{ error }}</p>

      <div class="dialog-foot">
        <button class="btn btn-ghost" :disabled="submitting" @click="close">取消</button>
        <button class="btn btn-primary" :disabled="tooLong || submitting" @click="start">
          {{ submitting ? '正在创建…' : primaryText }}
        </button>
      </div>
    </div>
  </div>
</template>

<style scoped>
.mask {
  position: fixed; inset: 0; z-index: 100; padding: 20px;
  background: rgba(23, 48, 31, .35);
  display: flex; align-items: center; justify-content: center;
}
.dialog {
  width: 100%; max-width: 560px; max-height: calc(100vh - 40px); overflow-y: auto;
  background: #fff; border-radius: 16px; padding: 24px;
  box-shadow: 0 20px 60px rgba(0, 0, 0, .2);
}
.dialog-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; }
.dialog-title { font-size: 1.2rem; }
.close {
  border: none; background: none; color: var(--text-faint);
  font-size: 24px; line-height: 1; cursor: pointer;
}
.close:disabled { opacity: .4; cursor: not-allowed; }

.job-line { color: var(--text-dim); font-size: 14px; margin: 10px 0 18px; }
.job-line strong { color: var(--text); font-weight: 600; }
.dot { margin: 0 4px; color: var(--text-faint); }

.field-label { display: block; color: var(--text-dim); font-size: 13px; margin-bottom: 6px; }
.resume { min-height: 180px; resize: vertical; line-height: 1.7; }

.counter-row { display: flex; align-items: baseline; justify-content: space-between; gap: 12px; margin-top: 8px; }
.tip { color: var(--text-faint); font-size: 12.5px; }
.counter { color: var(--text-faint); font-size: 12px; flex-shrink: 0; }
.counter.over { color: #dc2626; }
.over-tip { color: #dc2626; font-size: 12.5px; margin-top: 4px; }

.error { color: #dc2626; font-size: 13px; margin-top: 12px; }

.dialog-foot { display: flex; justify-content: flex-end; gap: 10px; margin-top: 22px; }

@media (max-width: 600px) {
  .dialog { padding: 18px; }
  .dialog-foot { flex-direction: column-reverse; }
  .dialog-foot .btn { width: 100%; }
}
</style>
