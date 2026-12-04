<script setup>
import { ref, onMounted } from 'vue'
import { my, myApplicants, updateApplicantStatus, offline } from '@/api/job'
import StatusTag from '@/components/StatusTag.vue'
import ReasonDialog from '@/components/ReasonDialog.vue'
import { toast } from '@/utils/toast'

const APPLICANT_STATUS = [
  { value: 0, label: '已投递' },
  { value: 1, label: '已查看' },
  { value: 2, label: '面试邀请' },
  { value: 3, label: '已录用' },
  { value: 4, label: '已拒绝' }
]

const jobs = ref([])
const jobId = ref(null)
const applicants = ref([])

const dialogOpen = ref(false)
const submitting = ref(false)
const currentJob = ref(null)
/** 本会话内已提交过下架申请的职位 id，防止重复生成待审记录（后端只写 apply、不改职位状态） */
const submitted = ref([])

async function loadJobs() {
  // 提交下架申请后要重载列表，此时不能把用户正在看的职位重置回第一条
  const keep = jobId.value
  jobs.value = await my()
  if (!jobs.value.length) {
    jobId.value = null
    applicants.value = []
    return
  }
  jobId.value = keep && jobs.value.some(j => j.id === keep) ? keep : jobs.value[0].id
  await loadApplicants()
}
async function loadApplicants() {
  if (!jobId.value) { applicants.value = []; return }
  applicants.value = await myApplicants(jobId.value)
}
async function onChangeStatus(a, status) {
  await updateApplicantStatus(a.applyId, status)
  a.applyStatus = status
  toast('已更新候选人状态', 'success')
}
function fmt(t) { return t ? String(t).replace('T', ' ').slice(0, 19) : '—' }

function pickJob(id) {
  if (jobId.value === id) return
  jobId.value = id
  loadApplicants()
}

/** 只有「已上架」且没提交过的职位可以申请下架 */
function canOffline(j) {
  return j.status === 1 && !submitted.value.includes(j.id)
}

function askOffline(j) {
  currentJob.value = j
  dialogOpen.value = true
}

async function confirmOffline(reason) {
  if (!currentJob.value) return
  submitting.value = true
  try {
    await offline(currentJob.value.id, reason)
    submitted.value = [...submitted.value, currentJob.value.id]
    dialogOpen.value = false
    toast('下架申请已提交，等待管理员审核', 'success')
    await loadJobs()
  } catch (e) {
    // 失败提示由 request.js 的响应拦截器统一 toast，这里保持对话框打开让用户重试
  } finally {
    submitting.value = false
  }
}

/** 非「已上架」状态下的操作列文案 */
function inactiveHint(j) {
  if (j.status === 2) return '已下架'
  if (j.status === 3) return '已驳回'
  return '待审核'
}

onMounted(loadJobs)
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">候选人管理</h1>

    <div v-if="jobs.length">
      <!-- 我发布的职位：点一行切换下方投递列表，每行带自己的「申请下架」入口 -->
      <div class="panel" style="margin-bottom:18px">
        <p class="text-muted picker-label">我发布的职位（点击切换查看投递）</p>
        <ul class="job-picker">
          <li
            v-for="j in jobs"
            :key="j.id"
            class="job-pick"
            :class="{ active: jobId === j.id }"
          >
            <button type="button" class="job-pick-main" @click="pickJob(j.id)">
              <span class="job-pick-name">{{ j.jobName }}</span>
              <StatusTag :status="j.status" type="job" />
            </button>
            <button v-if="canOffline(j)" class="btn btn-danger btn-sm" @click="askOffline(j)">申请下架</button>
            <button v-else-if="j.status === 1" class="btn btn-ghost btn-sm" disabled>已申请下架</button>
            <span v-else class="muted-text">{{ inactiveHint(j) }}</span>
          </li>
        </ul>
      </div>

      <div v-if="applicants.length">
        <table class="table">
          <thead>
            <tr><th>候选人</th><th>联系方式</th><th>简历</th><th>投递状态</th><th>投递时间</th><th>处理</th></tr>
          </thead>
          <tbody>
            <tr v-for="a in applicants" :key="a.applyId">
              <td>{{ a.nickname || '未设置昵称' }}</td>
              <td>
                <div>{{ a.phone || '—' }}</div>
                <div class="text-muted" style="font-size:12px">{{ a.email || '—' }}</div>
              </td>
              <td>
                <a v-if="a.resumeFileUrl" :href="a.resumeFileUrl" target="_blank" class="link">{{ a.resumeFileName || '查看简历' }}</a>
                <span v-else-if="a.resumeFileName">{{ a.resumeFileName }}</span>
                <span v-else>—</span>
              </td>
              <td><StatusTag :status="a.applyStatus" type="jobApply" /></td>
              <td>{{ fmt(a.applyTime) }}</td>
              <td>
                <select class="select" style="width:112px" :value="a.applyStatus" @change="onChangeStatus(a, Number($event.target.value))">
                  <option v-for="s in APPLICANT_STATUS" :key="s.value" :value="s.value">{{ s.label }}</option>
                </select>
              </td>
            </tr>
          </tbody>
        </table>
      </div>
      <div v-else class="empty">
        <p>该职位还没有人投递</p>
        <p class="empty-hint">职位审核通过并上架后，学生会在「职位」列表看到它；投递记录会自动出现在这里，届时可以在这里改投递状态、查看简历。</p>
      </div>
    </div>
    <div v-else class="empty">
      <p>你还没有发布过职位</p>
      <p class="empty-hint">先把职位信息提交上来，审核通过即会上架，学生才能看到并投递。</p>
      <router-link to="/job/apply"><button class="btn btn-primary" style="margin-top:16px">去申请发布职位</button></router-link>
    </div>

    <ReasonDialog
      v-model="dialogOpen"
      title="申请下架职位"
      :target="currentJob?.jobName || ''"
      tip="提交后需管理员审核。审核通过前职位仍在架上，学生仍可投递。"
      :submitting="submitting"
      @confirm="confirmOffline"
    />
  </div>
</template>

<style scoped>
.link { color: var(--firefly-soft); text-decoration: underline; }

.picker-label { font-size: 13px; margin-bottom: 10px; }
.job-picker { list-style: none; display: flex; flex-direction: column; gap: 8px; }
.job-pick {
  display: flex; align-items: center; gap: 12px;
  padding: 8px 12px; border: 1px solid transparent; border-radius: var(--radius);
}
.job-pick.active { border-color: var(--fern); background: rgba(139, 92, 246, .05); }
.job-pick-main {
  flex: 1; display: flex; align-items: center; gap: 10px;
  background: none; border: none; padding: 0; cursor: pointer; text-align: left;
}
.job-pick-name { font-weight: 600; color: var(--text); }
.muted-text { color: var(--text-faint); font-size: 13px; }
.empty-hint { color: var(--text-dim); font-size: 13.5px; line-height: 1.7; max-width: 460px; margin: 8px auto 0; }
</style>

