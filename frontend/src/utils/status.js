import { COURSE_TYPES } from './options'

// 状态码 -> 文案 + 色调（对应 components.css 里 .tag--<tone>）
const MAP = {
  course:    { 0: ['待审核', 'amber'], 1: ['已上架', 'emerald'], 2: ['已下架', 'rose'], 3: ['已驳回', 'amber'] },
  job:       { 0: ['待审核', 'amber'], 1: ['已上架', 'emerald'], 2: ['已下架', 'rose'], 3: ['已驳回', 'amber'] },
  apply:     { 0: ['待审核', 'amber'], 1: ['已通过', 'emerald'], 2: ['已驳回', 'rose'] },
  order:     { 0: ['待支付', 'amber'], 1: ['已支付', 'emerald'], 2: ['已取消', 'slate'], 3: ['已退款', 'violet'] },
  jobApply:  { 0: ['已投递', 'violet'], 1: ['已查看', 'info'], 2: ['面试邀请', 'emerald'], 3: ['已录用', 'emerald'], 4: ['已拒绝', 'rose'] },
  interview: { 0: ['待开始', 'amber'], 1: ['进行中', 'info'], 2: ['已完成', 'emerald'] },
  user:      { 0: ['已禁用', 'rose'], 1: ['正常', 'emerald'] }
}

export function statusMeta(type, s) {
  const m = MAP[type]?.[s] || ['未知', 'slate']
  return { text: m[0], tone: m[1] }
}

export const ROLE_TEXT = { 0: '学生', 1: '讲师', 2: '管理员', 3: '企业' }

export const APPLY_TYPE_TEXT = { 1: '课程上架', 2: '职位上架', 3: '课程下架', 4: '职位下架', 5: '课程内容修改' }

/**
 * 课程类型文案。
 *
 * <p>必须做成函数，不能在模块加载时用 {@code Object.fromEntries(COURSE_TYPES...)}
 * 快照：{@code COURSE_TYPES} 是后端接口返回后**就地 splice** 的 reactive 数组，
 * 快照会永远停在本地兜底常量上（S-6 遗留）。函数每次调用现查，接口回填后立即可见。
 *
 * @param {number|string} type 课程类型值
 * @returns {string} 文案；未知值返回「课程」
 */
export function courseTypeText(type) {
  const hit = COURSE_TYPES.find(t => t.value === Number(type))
  return hit ? hit.label : '课程'
}
