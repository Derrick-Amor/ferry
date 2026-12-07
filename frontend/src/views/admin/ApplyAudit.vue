<script setup>
import { ref, reactive, onMounted } from 'vue'
import { pending, audited, audit } from '@/api/apply'
import { courseChange } from '@/api/admin'
import StatusTag from '@/components/StatusTag.vue'
import Pagination from '@/components/Pagination.vue'
import { APPLY_TYPE_TEXT } from '@/utils/status'
import { toast } from '@/utils/toast'

const tab = ref('pending')
const data = ref({ list: [], total: 0 })
const q = reactive({ page: 1, size: 10, status: '' })
const comment = reactive({})

const detailOpen = ref(false)
const detailLoading = ref(false)
const detail = ref(null)
const TYPE_TEXT = { 1: '视频', 2: '图文笔记', 3: '图片', 4: '附件' }

async function openChange(a) {
  detailOpen.value = true
  detailLoading.value = true
  detail.value = null
  try {
    detail.value = await courseChange(a.id)
  } catch (e) {
    toast('修改内容加载失败', 'error')
    detailOpen.value = false
  } finally {
    detailLoading.value = false
  }
}
function typeText(t) { return TYPE_TEXT[t] || '内容' }

async function load() {
  if (tab.value === 'pending') {
    data.value = await pending({ page: q.page, size: q.size })
  } else {
    const p = { page: q.page, size: q.size }
    if (q.status !== '') p.status = q.status
    data.value = await audited(p)
  }
}
onMounted(load)
function switchTab(t) { tab.value = t; q.page = 1; load() }
function change(page) { q.page = page; load() }

async function doAudit(a, pass) {
  await audit({ id: a.id, pass, auditComment: comment[a.id] || '' })
  toast(pass ? '已通过' : '已驳回', 'success')
  load()
}
function fmt(t) { return t ? String(t).replace('T', ' ').slice(0, 19) : '—' }
</script>

<template>
  <div>
    <h1 class="font-display page-title">申请审核</h1>

    <div class="flex" style="margin-bottom:18px">
      <button class="btn btn-sm" :class="tab === 'pending' ? 'btn-primary' : 'btn-ghost'" @click="switchTab('pending')">待审核</button>
      <button class="btn btn-sm" :class="tab === 'audited' ? 'btn-primary' : 'btn-ghost'" @click="switchTab('audited')">已处理</button>
      <select v-if="tab === 'audited'" class="select" style="width:140px" v-model="q.status" @change="q.page=1; load()">
        <option value="">全部</option><option :value="1">已通过</option><option :value="2">已驳回</option>
      </select>
    </div>

    <div v-if="data.list.length">
      <table class="table">
        <thead>
          <tr><th>类型</th><th>申请理由</th><th>状态</th><th>申请时间</th><th v-if="tab === 'pending'">操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="a in data.list" :key="a.id">
            <td><span class="tag tag--violet">{{ APPLY_TYPE_TEXT[a.applyType] || '申请' }}</span></td>
            <td>{{ a.reason || '—' }}</td>
            <td><StatusTag :status="a.status" type="apply" /></td>
            <td>{{ fmt(a.createTime) }}</td>
            <td v-if="tab === 'pending'">
              <div class="flex wrap">
                <button v-if="a.applyType === 5" class="btn btn-ghost btn-sm" @click="openChange(a)">查看修改内容</button>
                <input class="input" style="width:180px" v-model="comment[a.id]" placeholder="审核意见(可选)" />
                <button class="btn btn-primary btn-sm" @click="doAudit(a, true)">通过</button>
                <button class="btn btn-danger btn-sm" @click="doAudit(a, false)">驳回</button>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
      <Pagination :total="data.total" :page="q.page" :size="q.size" @change="change" />
    </div>
    <div v-else class="empty">暂无申请记录</div>

    <!-- 课程修改申请：线上版本 vs 待审核版本 -->
    <div v-if="detailOpen" class="modal-mask" @click.self="detailOpen = false">
      <div class="modal panel">
        <div class="modal-head">
          <h3 class="font-display">课程修改申请</h3>
          <button type="button" class="modal-close" @click="detailOpen = false">×</button>
        </div>
        <div v-if="detailLoading" class="modal-loading">加载中…</div>
        <template v-else-if="detail">
          <p class="apply-reason">申请说明：{{ detail.reason || '—' }}</p>
          <div class="diff-grid">
            <section>
              <h4>线上版本</h4>
              <p>名称：{{ detail.current?.courseName || '—' }}</p>
              <p>价格：{{ detail.current?.isFree ? '免费' : '¥' + detail.current?.price }}</p>
              <p>等级：{{ detail.current?.courseLevel || '不限' }}</p>
              <p class="desc">{{ detail.current?.description || '暂无介绍' }}</p>
            </section>
            <section>
              <h4>待审核版本</h4>
              <p>名称：{{ detail.proposed?.courseName || '—' }}</p>
              <p>价格：{{ detail.proposed?.isFree === 1 ? '免费' : '¥' + detail.proposed?.price }}</p>
              <p>等级：{{ detail.proposed?.courseLevel || '不限' }}</p>
              <p class="desc">{{ detail.proposed?.description || '暂无介绍' }}</p>
              <p>章节：{{ detail.proposed?.chapters?.length || 0 }} 章</p>
              <ol class="chapter-preview">
                <li v-for="(ch, i) in detail.proposed?.chapters || []" :key="i">
                  <span class="chapter-name">{{ i + 1 }}. {{ ch.chapterName }}</span>
                  <span class="chapter-type">{{ typeText(ch.contentType) }}</span>
                  <p v-if="ch.contentType === 2" class="chapter-text">{{ ch.content }}</p>
                  <p v-else-if="ch.contentType >= 3" class="chapter-text">{{ ch.fileName || ch.fileUrl }}</p>
                </li>
              </ol>
            </section>
          </div>
          <p v-if="!detail.proposed" class="muted">该申请的内容快照不可用（可能已被处理）。</p>
        </template>
      </div>
    </div>
  </div>
</template>

<style scoped>
.modal-mask { position: fixed; inset: 0; z-index: 80; background: rgba(0, 0, 0, .35); display: flex; align-items: center; justify-content: center; padding: 20px; }
.modal { width: min(900px, 96vw); max-height: 86vh; overflow-y: auto; padding: 20px 22px; }
.modal-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.modal-head h3 { font-size: 1.2rem; }
.modal-close { border: none; background: transparent; font-size: 1.6rem; line-height: 1; color: var(--text-faint); cursor: pointer; }
.modal-loading { color: var(--text-faint); padding: 30px; text-align: center; }
.apply-reason { color: var(--text-dim); font-size: 13.5px; margin-bottom: 14px; }
.diff-grid { display: grid; grid-template-columns: 1fr 1fr; gap: 18px; }
.diff-grid section { border: 1px solid var(--fern); border-radius: var(--radius); padding: 14px; background: rgba(168, 199, 250, .03); }
.diff-grid h4 { font-size: 14px; color: var(--text); margin-bottom: 8px; }
.diff-grid p { color: var(--text-dim); font-size: 13px; line-height: 1.6; }
.diff-grid .desc { white-space: pre-wrap; max-height: 120px; overflow-y: auto; }
.chapter-preview { margin-top: 8px; padding-left: 0; list-style: none; max-height: 260px; overflow-y: auto; }
.chapter-preview li { border-top: 1px solid var(--fern); padding: 8px 0; }
.chapter-name { color: var(--text); font-size: 13px; font-weight: 600; }
.chapter-type { margin-left: 8px; color: var(--text-faint); font-size: 12px; }
.chapter-text { color: var(--text-faint); font-size: 12px; line-height: 1.6; white-space: pre-wrap; max-height: 80px; overflow-y: auto; margin-top: 4px; }
.muted { color: var(--text-faint); font-size: 13px; }
@media (max-width: 760px) { .diff-grid { grid-template-columns: 1fr; } }
</style>
