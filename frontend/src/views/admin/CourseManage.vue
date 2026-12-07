<script setup>
import { ref, reactive, onMounted } from 'vue'
import { courseList, courseStatus, deleteCourse, restoreCourse } from '@/api/admin'
import StatusTag from '@/components/StatusTag.vue'
import Pagination from '@/components/Pagination.vue'
import ReasonDialog from '@/components/ReasonDialog.vue'
import { toast } from '@/utils/toast'

/**
 * 管理端课程管理（A-1 / A-2）。
 *
 * 下架与删除都必须填理由：下架写一条 apply 流水并通知讲师，
 * 删除是软删（行还在、章节还在），已购学员保留学习记录。
 */
const data = ref({ list: [], total: 0 })
const q = reactive({ page: 1, size: 10, keyword: '', status: '', deleted: '' })
const dialog = reactive({ open: false, mode: 'offline', current: null })
const submitting = ref(false)

async function load() {
  const p = { page: q.page, size: q.size }
  if (q.keyword) p.keyword = q.keyword
  if (q.status !== '') p.status = q.status
  // 不传 deleted = 全部（管理端要能看到已删并恢复）
  if (q.deleted !== '') p.deleted = q.deleted
  data.value = await courseList(p)
}
onMounted(load)
function change(page) { q.page = page; load() }

function ask(c, mode) {
  dialog.current = c
  dialog.mode = mode
  dialog.open = true
}

async function confirm(reason) {
  if (!dialog.current) return
  submitting.value = true
  try {
    if (dialog.mode === 'offline') await courseStatus(dialog.current.id, 2, reason)
    else await deleteCourse(dialog.current.id, reason)
    toast(dialog.mode === 'offline' ? '已下架并通知讲师' : '已删除（可恢复）', 'success')
    dialog.open = false
    await load()
  } finally {
    submitting.value = false
  }
}

async function online(c) {
  await courseStatus(c.id, 1)
  toast('已上架', 'success')
  load()
}

async function restore(c) {
  await restoreCourse(c.id)
  toast('已恢复', 'success')
  load()
}
</script>

<template>
  <div>
    <h1 class="font-display page-title">课程管理</h1>

    <div class="flex wrap" style="margin-bottom:18px">
      <input class="input" style="width:220px" v-model="q.keyword" placeholder="搜索课程/讲师" @keyup.enter="q.page=1; load()" />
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
        <thead><tr><th>课程</th><th>讲师</th><th>价格</th><th>报名</th><th>状态</th><th>操作</th></tr></thead>
        <tbody>
          <tr v-for="c in data.list" :key="c.id">
            <td>
              {{ c.courseName }}
              <span v-if="c.deleted" class="tag tag--slate">已删除</span>
            </td>
            <td>{{ c.teacherName || '—' }}</td>
            <td>{{ c.isFree ? '免费' : '¥' + c.price }}</td>
            <td>{{ c.enrollCount }}</td>
            <td><StatusTag :status="c.status" type="course" /></td>
            <td>
              <div class="flex" style="gap:6px; flex-wrap:wrap">
                <template v-if="c.deleted">
                  <button class="btn btn-primary btn-sm" @click="restore(c)">恢复</button>
                </template>
                <template v-else>
                  <button v-if="c.status === 1" class="btn btn-danger btn-sm" @click="ask(c, 'offline')">下架</button>
                  <button v-if="c.status === 2" class="btn btn-primary btn-sm" @click="online(c)">上架</button>
                  <button class="btn btn-ghost btn-sm" @click="ask(c, 'delete')">删除</button>
                </template>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <Pagination :total="data.total" :page="q.page" :size="q.size" @change="change" />
    </div>
    <div v-else class="empty">暂无课程</div>

    <ReasonDialog
      v-model="dialog.open"
      :title="dialog.mode === 'offline' ? '下架课程' : '删除课程'"
      :target="dialog.current?.courseName || ''"
      :reason-label="dialog.mode === 'offline' ? '下架理由（必填）' : '删除理由（必填）'"
      :maxlength="500"
      required
      :confirm-text="dialog.mode === 'offline' ? '确认下架' : '确认删除'"
      :tip="dialog.mode === 'offline'
        ? '下架后课程从列表消失，讲师会收到一条带理由的站内消息。'
        : '删除是软删：课程与章节仍在库里，已购学员保留学习记录，可随时恢复；讲师会收到通知。'"
      :submitting="submitting"
      @confirm="confirm" />
  </div>
</template>
