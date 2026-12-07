<script setup>
import { ref, reactive, onMounted } from 'vue'
import { jobList, jobStatus, deleteJob, restoreJob } from '@/api/admin'
import StatusTag from '@/components/StatusTag.vue'
import Pagination from '@/components/Pagination.vue'
import ReasonDialog from '@/components/ReasonDialog.vue'
import { toast } from '@/utils/toast'

/** 管理端职位管理（A-1 / A-2）：下架/删除必带理由，删除为软删可恢复。 */
const data = ref({ list: [], total: 0 })
const q = reactive({ page: 1, size: 10, keyword: '', status: '', deleted: '' })
const dialog = reactive({ open: false, mode: 'offline', current: null })
const submitting = ref(false)

async function load() {
  const p = { page: q.page, size: q.size }
  if (q.keyword) p.keyword = q.keyword
  if (q.status !== '') p.status = q.status
  if (q.deleted !== '') p.deleted = q.deleted
  data.value = await jobList(p)
}
onMounted(load)
function change(page) { q.page = page; load() }

function ask(j, mode) {
  dialog.current = j
  dialog.mode = mode
  dialog.open = true
}

async function confirm(reason) {
  if (!dialog.current) return
  submitting.value = true
  try {
    if (dialog.mode === 'offline') await jobStatus(dialog.current.id, 2, reason)
    else await deleteJob(dialog.current.id, reason)
    toast(dialog.mode === 'offline' ? '已下架并通知发布者' : '已删除（可恢复）', 'success')
    dialog.open = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function online(j) {
  await jobStatus(j.id, 1)
  toast('已上架', 'success')
  load()
}

async function restore(j) {
  await restoreJob(j.id)
  toast('已恢复', 'success')
  load()
}
</script>

<template>
  <div>
    <h1 class="font-display page-title">职位管理</h1>

    <div class="flex wrap" style="margin-bottom:18px">
      <input class="input" style="width:220px" v-model="q.keyword" placeholder="搜索职位/公司" @keyup.enter="q.page=1; load()" />
      <select class="select" style="width:140px" v-model="q.status" @change="q.page=1; load()">
        <option value="">全部状态</option>
        <option :value="0">待审核</option><option :value="1">已上架</option>
        <option :value="2">已下架</option><option :value="3">已驳回</option>
      </select>
      <select class="select" style="width:140px" v-model="q.deleted" @change="q.page=1; load()">
        <option value="">含已删除</option>
        <option :value="false">仅未删除</option>
        <option :value="true">仅已删除</option>
      </select>
    </div>

    <div v-if="data.list.length">
      <table class="table">
        <thead><tr><th>职位</th><th>公司</th><th>薪资</th><th>投递</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="j in data.list" :key="j.id">
            <td>
              {{ j.jobName }}
              <span v-if="j.deleted" class="tag tag--slate">已删除</span>
            </td>
            <td>{{ j.companyName || '—' }}</td>
            <td>{{ j.salaryMin }}–{{ j.salaryMax }}K</td>
            <td>{{ j.applyCount }}</td>
            <td><StatusTag :status="j.status" type="job" /></td>
            <td>
              <div class="flex" style="gap:6px; flex-wrap:wrap">
                <template v-if="j.deleted">
                  <button class="btn btn-primary btn-sm" @click="restore(j)">恢复</button>
                </template>
                <template v-else>
                  <button v-if="j.status === 1" class="btn btn-danger btn-sm" @click="ask(j, 'offline')">下架</button>
                  <button v-if="j.status === 2" class="btn btn-primary btn-sm" @click="online(j)">上架</button>
                  <button class="btn btn-ghost btn-sm" @click="ask(j, 'delete')">删除</button>
                </template>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <Pagination :total="data.total" :page="q.page" :size="q.size" @change="change" />
    </div>
    <div v-else class="empty">暂无职位</div>

    <ReasonDialog
      v-model="dialog.open"
      :title="dialog.mode === 'offline' ? '下架职位' : '删除职位'"
      :target="dialog.current?.jobName || ''"
      :reason-label="dialog.mode === 'offline' ? '下架理由（必填）' : '删除理由（必填）'"
      :maxlength="500"
      required
      :confirm-text="dialog.mode === 'offline' ? '确认下架' : '确认删除'"
      :tip="dialog.mode === 'offline'
        ? '下架后职位从列表消失，候选人状态锁定；发布者会收到一条带理由的站内消息。'
        : '删除是软删：已投递的学员仍能看到投递记录，可随时恢复；发布者与投递过的学员会收到通知。'"
      :submitting="submitting"
      @confirm="confirm" />
  </div>
</template>
