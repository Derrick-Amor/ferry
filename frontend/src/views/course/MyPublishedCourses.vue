<script setup>
import { ref, onMounted } from 'vue'
import { useRouter } from 'vue-router'
import { myPublished, offline } from '@/api/course'
import StatusTag from '@/components/StatusTag.vue'
import ReasonDialog from '@/components/ReasonDialog.vue'
import { toast } from '@/utils/toast'

/**
 * 我发布的课程（讲师 / 企业，role=1）。
 *
 * <p>与「我的课程」（学员的已购列表）是两件事，接口也不同：
 * 这里走 `GET /api/course/my-published`，四种状态全返回，
 * 因为申请人在审核通过前必须能看到自己刚交的那条（status=0），
 * 否则会以为提交失败又提一遍。
 */
const router = useRouter()

const courses = ref([])
const loading = ref(true)
const loadError = ref(false)

const dialogOpen = ref(false)
const submitting = ref(false)
const current = ref(null)

/**
 * 本会话内已经提交过下架申请的课程 id。
 *
 * 后端 `/course/offline` 只写一条 apply 记录、不动课程状态（要等管理员审核），
 * 所以提交成功后课程仍然是 status=1，按钮会再次出现。加这一层本地标记是为了
 * 防止同一个课程在本次会话里重复下单两条一模一样的待审申请。
 * 刷新页面后标记会丢——真正的幂等由管理员审核时的「该申请已处理」兜底。
 */
const submitted = ref([])

async function load() {
  loading.value = true
  loadError.value = false
  try {
    courses.value = await myPublished()
  } catch (e) {
    // 失败提示由 request.js 的拦截器负责；这里只记状态，
    // 避免把「请求失败」显示成「你还没有发布过课程」——那是两件完全不同的事
    loadError.value = true
    courses.value = []
  } finally {
    loading.value = false
  }
}
onMounted(load)

/** 只有「已上架」且没提交过的课程可以申请下架；已被管理员软删的课程也不例外 */
function canOffline(c) {
  return c.status === 1 && !c.deleted && !submitted.value.includes(c.id)
}

function askOffline(c) {
  current.value = c
  dialogOpen.value = true
}

async function confirmOffline(reason) {
  if (!current.value) return
  submitting.value = true
  try {
    await offline(current.value.id, reason)
    submitted.value = [...submitted.value, current.value.id]
    dialogOpen.value = false
    toast('下架申请已提交，等待管理员审核', 'success')
    await load()
  } catch (e) {
    // 失败提示由 request.js 的响应拦截器统一 toast，这里只需保持对话框打开让用户重试
  } finally {
    submitting.value = false
  }
}

/** 非「已上架」状态下的操作列文案 */
function inactiveHint(c) {
  if (c.status === 2) return '已下架'
  if (c.status === 3) return '已驳回'
  return '待审核'
}
</script>

<template>
  <div class="container page">
    <h1 class="font-display page-title">我的课程</h1>
    <p class="sub">这里是你发布过的课程。待审核与被驳回的课程也在列表里，审核通过后会自动出现在课程页。</p>

    <div v-if="loading" class="empty">加载中…</div>

    <div v-else-if="loadError" class="empty">
      <p class="empty-title">课程列表加载失败</p>
      <p class="empty-hint">可能是网络或服务暂时不可用，稍后重试一次。</p>
      <button class="btn btn-ghost" style="margin-top:18px" @click="load">重试</button>
    </div>

    <div v-else-if="courses.length">
      <table class="table">
        <thead>
          <tr><th>封面</th><th>课程名</th><th>价格</th><th>状态</th><th>操作</th></tr>
        </thead>
        <tbody>
          <tr v-for="c in courses" :key="c.id">
            <td>
              <div class="cover" :style="c.coverImage ? { backgroundImage: `url(${c.coverImage})` } : {}"></div>
            </td>
            <td>
              <span class="name">{{ c.courseName }}</span>
              <span v-if="c.pendingUpdate" class="tag tag--amber pending-tag">修改待审核</span>
              <div class="meta">{{ c.techSystem || '—' }} · {{ c.courseLevel || '不限' }}</div>
            </td>
            <td>{{ c.isFree ? '免费' : '¥' + c.price }}</td>
            <td>
              <StatusTag :status="c.status" type="course" />
              <span v-if="c.deleted" class="tag tag--slate" style="margin-left:6px">已停开</span>
            </td>
            <td>
              <div class="flex wrap" style="gap:8px">
                <router-link v-if="c.status === 1 && !c.deleted" :to="`/course/edit/${c.id}`" class="btn btn-ghost btn-sm">
                  {{ c.pendingUpdate ? '继续修改' : '编辑课程' }}
                </router-link>
                <!-- 已软删的课程不能再编辑/申请下架，操作列必须给出准确状态 -->
                <span v-if="c.deleted" class="muted-text">已被管理员停开</span>
                <button v-else-if="canOffline(c)" class="btn btn-danger btn-sm" @click="askOffline(c)">申请下架</button>
                <button v-else-if="c.status === 1" class="btn btn-ghost btn-sm" disabled>已申请下架</button>
                <span v-else class="muted-text">{{ inactiveHint(c) }}</span>
              </div>
            </td>
          </tr>
        </tbody>
      </table>
    </div>

    <div v-else class="empty">
      <p class="empty-title">你还没有发布过课程</p>
      <p class="empty-hint">提交课程信息与章节后，管理员审核通过即会上架，学员就能看到并报名。</p>
      <button class="btn btn-primary" style="margin-top:18px" @click="router.push('/course/apply')">去申请上架</button>
    </div>

    <ReasonDialog
      v-model="dialogOpen"
      title="申请下架课程"
      :target="current?.courseName || ''"
      tip="提交后需管理员审核。审核通过前课程仍在架上，学员仍可正常观看。"
      :submitting="submitting"
      @confirm="confirmOffline"
    />
  </div>
</template>

<style scoped>
.sub { color: var(--text-dim); margin-top: -10px; margin-bottom: 24px; font-size: 14px; }

.cover {
  width: 96px; height: 56px; border-radius: var(--radius);
  background: linear-gradient(135deg, #d7e7db, #bfd6c5) center/cover;
}
.name { font-weight: 600; }
.pending-tag { margin-left: 8px; }
.meta { color: var(--text-dim); font-size: 12.5px; margin-top: 4px; }
.muted-text { color: var(--text-faint); font-size: 13px; }

.empty-title { color: var(--text); font-size: 16px; font-weight: 600; margin-bottom: 8px; }
.empty-hint { color: var(--text-dim); font-size: 13.5px; line-height: 1.7; max-width: 420px; margin: 0 auto; }
</style>
