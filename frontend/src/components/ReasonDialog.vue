<script setup>
import { computed, ref, watch } from 'vue'

/**
 * 「申请下架」理由输入框。
 *
 * 抽成组件而不是在两个页面各写一遍：`MyPublishedCourses`（课程）与
 * `JobApplicants`（职位）用的是同一个交互——输个可选理由、提交、等审核。
 * 视觉严格照搬 `InterviewStartDialog` 的遮罩 + 对话框结构，
 * 没有引入新的样式体系（`.mask` / `.dialog` 那套变量与圆角都没变）。
 *
 * 理由可以为空：后端 `apply.reason` 是 nullable，管理员看的是「谁申请下架了哪一条」，
 * 理由只是加速审核的补充信息，不是必填项。所以这里不拦空值，只拦「正在提交时重复点」。
 */
const props = defineProps({
  modelValue: { type: Boolean, default: false },
  /** 对话框标题，如「申请下架课程」 */
  title: { type: String, default: '申请下架' },
  /** 目标名称，显示在标题下方，让用户确认自己点的是哪一条 */
  target: { type: String, default: '' },
  /** 补充说明，如「提交后需管理员审核，审核通过前课程仍在架上」 */
  tip: { type: String, default: '' },
  confirmText: { type: String, default: '提交申请' },
  /** 理由标签：下架场景是「下架理由」，删除场景是「删除理由」 */
  reasonLabel: { type: String, default: '下架理由（可选）' },
  /** 理由最大长度：管理员下架/删除要求 ≤500 字 */
  maxlength: { type: Number, default: 500 },
  /**
   * 是否必填。
   *
   * <p>讲师申请下架可以不写理由（后端 apply.reason 可空）；
   * 管理员直接下架/删除必须写（PRD A-A1-2 / A-A2-1），所以这里做成开关而不是全局必填。
   */
  required: { type: Boolean, default: false },
  /** 由父组件控制：请求在飞时禁用按钮，避免重复提交 */
  submitting: { type: Boolean, default: false }
})
const emit = defineEmits(['update:modelValue', 'confirm'])

const reason = ref('')
const error = ref('')

const open = computed({
  get: () => props.modelValue,
  set: v => emit('update:modelValue', v)
})

// 关闭即清空：下次打开不该看到上一次填的理由
watch(() => props.modelValue, v => {
  if (!v) {
    reason.value = ''
    error.value = ''
  }
})

function close() {
  if (props.submitting) return
  open.value = false
}

function confirm() {
  if (props.submitting) return
  const text = reason.value.trim()
  if (props.required && !text) {
    error.value = '请填写理由'
    return
  }
  error.value = ''
  emit('confirm', text)
}
</script>

<template>
  <div v-if="open" class="mask" @click.self="close">
    <div class="dialog" role="dialog" aria-modal="true" :aria-label="title">
      <div class="dialog-head">
        <h3 class="font-display dialog-title">{{ title }}</h3>
        <button class="close" :disabled="submitting" @click="close">×</button>
      </div>

      <p v-if="target" class="target-line">
        目标：<strong>{{ target }}</strong>
      </p>

      <label class="field-label" for="offline-reason">{{ reasonLabel }}</label>
      <textarea
        id="offline-reason"
        v-model="reason"
        class="textarea"
        rows="4"
        :maxlength="maxlength"
        placeholder="例如：课程内容需重新录制，暂时下架整改。"
        :disabled="submitting"
      ></textarea>
      <p class="counter">{{ reason.length }}/{{ maxlength }}</p>
      <p v-if="error" class="error-text">{{ error }}</p>

      <p v-if="tip" class="tip">{{ tip }}</p>

      <div class="dialog-foot">
        <button class="btn btn-ghost" :disabled="submitting" @click="close">取消</button>
        <button class="btn btn-primary" :disabled="submitting" @click="confirm">
          {{ submitting ? '正在提交…' : confirmText }}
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
  width: 100%; max-width: 520px; max-height: calc(100vh - 40px); overflow-y: auto;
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

.target-line { color: var(--text-dim); font-size: 14px; margin: 10px 0 16px; }
.target-line strong { color: var(--text); font-weight: 600; }

.field-label { display: block; color: var(--text-dim); font-size: 13px; margin-bottom: 6px; }
.counter { color: var(--text-faint); font-size: 12px; text-align: right; margin-top: 6px; }
.error-text { color: #b4423a; font-size: 12.5px; margin-top: 4px; }
.tip { color: var(--text-dim); font-size: 12.5px; margin-top: 10px; line-height: 1.6; }

.dialog-foot { display: flex; justify-content: flex-end; gap: 10px; margin-top: 22px; }

@media (max-width: 600px) {
  .dialog { padding: 18px; }
  .dialog-foot { flex-direction: column-reverse; }
  .dialog-foot .btn { width: 100%; }
}
</style>
