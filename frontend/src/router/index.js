import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/store/auth'

const routes = [
  { path: '/login', component: () => import('@/views/Login.vue') },
  { path: '/register', component: () => import('@/views/Register.vue') },
  { path: '/forgot', component: () => import('@/views/Forgot.vue') },
  { path: '/', component: () => import('@/views/Home.vue') },
  { path: '/course', component: () => import('@/views/course/CourseList.vue') },
  { path: '/course/apply', component: () => import('@/views/course/CourseApply.vue'), meta: { requiresAuth: true, roles: [1] } },
  // 编辑已有课程：与申请页共用表单，静态段 edit 必须排在 /course/:id 之前
  { path: '/course/edit/:id', component: () => import('@/views/course/CourseApply.vue'), meta: { requiresAuth: true, roles: [1] } },
  // 与 /course/apply 同属 role=1 的讲师入口，放在一起便于对照；
  // 静态段 /my-published 的优先级高于 /course/:id，不会被当成 id
  { path: '/course/my-published', component: () => import('@/views/course/MyPublishedCourses.vue'), meta: { requiresAuth: true, roles: [1] } },
  // 讲师也拥有完整学生能力：可学习、购买、评价、收藏（产品决定 2026-12-06）
  { path: '/course/study/:id', component: () => import('@/views/course/CourseStudy.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/course/:id', component: () => import('@/views/course/CourseDetail.vue') },
  { path: '/assistant', component: () => import('@/views/assistant/AssistantPage.vue'), meta: { requiresAuth: true } },
  { path: '/job', component: () => import('@/views/job/JobList.vue') },
  // 职位发布 / 候选人只属于企业（role=3）：讲师（role=1）只能管课（B4 A-T5-4）
  { path: '/job/apply', component: () => import('@/views/job/JobApply.vue'), meta: { requiresAuth: true, roles: [3] } },
  { path: '/job/applicants', component: () => import('@/views/job/JobApplicants.vue'), meta: { requiresAuth: true, roles: [3] } },
  { path: '/job/my-applications', component: () => import('@/views/job/MyApplications.vue'), meta: { requiresAuth: true, roles: [0] } },
  // 收藏页同时承载课程收藏：讲师也有课程收藏能力，所以独立成 /favorites（role 0/1）
  { path: '/favorites', component: () => import('@/views/job/JobFavorites.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/job/favorites', redirect: '/favorites' },
  { path: '/job/:id', component: () => import('@/views/job/JobDetail.vue') },
  // 面试：列表页必须排在 /interview/:id 之前，否则 "my" 会被当成 id
  { path: '/interview/my', name: 'InterviewList', component: () => import('@/views/interview/InterviewList.vue'), meta: { requiresAuth: true, roles: [0] } },
  { path: '/interview/:id/report', name: 'InterviewReport', component: () => import('@/views/interview/InterviewReport.vue'), meta: { requiresAuth: true, roles: [0] } },
  { path: '/interview/:id', name: 'InterviewSession', component: () => import('@/views/interview/InterviewSession.vue'), meta: { requiresAuth: true, roles: [0] } },
  // 旧页面已随 B14 下线，书签与外部链接统一重定向到新的会话页
  { path: '/job/interview/:id', redirect: to => `/interview/${to.params.id}` },
  { path: '/cart', component: () => import('@/views/Cart.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/order', component: () => import('@/views/order/OrderList.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/order/:id', component: () => import('@/views/order/OrderDetail.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/user', component: () => import('@/views/user/Profile.vue'), meta: { requiresAuth: true } },
  { path: '/notice', component: () => import('@/views/user/NoticeCenter.vue'), meta: { requiresAuth: true } },
  { path: '/enterprise', component: () => import('@/views/enterprise/EnterpriseProfile.vue'), meta: { requiresAuth: true, roles: [3] } },
  { path: '/user/my-apply', component: () => import('@/views/user/MyApply.vue'), meta: { requiresAuth: true } },
  { path: '/user/my-course', component: () => import('@/views/course/MyCourse.vue'), meta: { requiresAuth: true, roles: [0, 1] } },
  { path: '/user/resume', component: () => import('@/views/user/MyResume.vue'), meta: { requiresAuth: true, roles: [0] } },
  {
    path: '/admin', component: () => import('@/views/admin/AdminLayout.vue'),
    meta: { requiresAuth: true, roles: [2] },
    children: [
      { path: '', redirect: '/admin/apply' },
      { path: 'apply', component: () => import('@/views/admin/ApplyAudit.vue') },
      { path: 'users', component: () => import('@/views/admin/UserManage.vue') },
      { path: 'courses', component: () => import('@/views/admin/CourseManage.vue') },
      { path: 'jobs', component: () => import('@/views/admin/JobManage.vue') },
      { path: 'orders', component: () => import('@/views/admin/OrderManage.vue') }
    ]
  },
  { path: '/:pathMatch(.*)*', component: () => import('@/views/NotFound.vue') }
]

const router = createRouter({ history: createWebHistory(), routes })

router.beforeEach(async (to) => {
  const auth = useAuthStore()

  // 有 token 但没有用户信息（刚刷新、或换标签页打开）：补拉一次。
  // 拉失败要区分处理——早先这里 catch 掉什么都不做，结果是：
  // 角色未知 → 带 roles 的页面（购物车、我的订单…）被静默重定向到首页，
  // 用户看到的就是「点了没反应、也说不清哪里错了」。
  let infoFailed = false
  if (auth.isLogin && !auth.userInfo) {
    try {
      await auth.fetchInfo()
    } catch (e) {
      infoFailed = true
    }
  }

  if (to.meta.requiresAuth && !auth.isLogin) {
    return { path: '/login', query: { redirect: to.fullPath } }
  }

  // 角色拿不到：多半是 token 失效或后端短暂不可用。这时去登录页并说明原因，
  // 比默默跳首页有用——用户至少知道该重新登录。
  if (to.meta.roles && auth.role === null && infoFailed) {
    // 必须先清掉失效的 token：否则跳 /login 后，登录页的「已登录就回首页」
    // 规则会立刻把人弹回 /，用户看到的还是「点了没反应」。
    auth.resetLocal()
    return { path: '/login', query: { redirect: to.fullPath, expired: '1' } }
  }

  // 企业端没有课程功能（产品决定）：直接输入课程 URL 也回职位列表，
  // 这样就不需要在课程页里写「企业不能购买/学习」之类的角色判断。
  // 放在 meta.roles 之前：企业访问 /course/** 时先命中这里，去 /job 而不是首页。
  if (auth.role === 3 && to.path.startsWith('/course')) return '/job'
  // 讲师端没有职位功能：职位入口与页面都不出现，直接输入 URL 一律回课程列表
  if (auth.role === 1 && to.path.startsWith('/job')) return '/course'

  if (to.meta.roles && !to.meta.roles.includes(auth.role)) return '/'
  if ((to.path === '/login' || to.path === '/register' || to.path === '/forgot') && auth.isLogin) return '/'
})

export default router
