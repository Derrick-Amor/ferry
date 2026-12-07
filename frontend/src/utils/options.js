// 平台所有「类型/分类」下拉选项，申请页与列表筛选共用，保证一致。
import { reactive } from 'vue'
import { getCourseTypes, getTags } from '@/api/meta'

/**
 * 课程类型（后端存 Integer）。
 *
 * 这里是**兜底常量**，不是真相源：真正的清单由后端 `GET /api/meta/course-types` 提供。
 * 用 `reactive` 包起来是为了让 `v-for="t in COURSE_TYPES"` 在接口返回后自动重渲染，
 * 否则调用方 import 到的是个普通数组，运行时替换对已渲染的页面无效。
 *
 * 顺序与文案刻意与后端一致（1理论 … 8竞赛训练），接口失败时用户看到的仍是这一份。
 */
export const COURSE_TYPES = reactive([
  { value: 1, label: '理论' },
  { value: 2, label: '实训' },
  { value: 3, label: '认证' },
  { value: 4, label: '实战项目' },
  { value: 5, label: '公开课' },
  { value: 6, label: '直播课' },
  { value: 7, label: '企业内训' },
  { value: 8, label: '竞赛训练' }
])

/** 只发起一次：多个页面同时 onMounted 时共用同一个 Promise，避免重复请求 */
let courseTypesLoading = null

/**
 * 拉取后端课程类型清单并就地覆盖兜底常量。
 *
 * 三条设计约束：
 * 1. **绝不在模块加载时调用**：options.js 被 8 个页面引用，一进来就发请求会让
 *    每个页面首屏多一次网络往返，且失败时还要处理「模块级 await」的问题。
 * 2. **就地 splice，不重新赋值**：`COURSE_TYPES` 是 `const` 导出的引用，
 *    外部（如 utils/status.js 的 courseTypeText）已经捕获了它；
 *    换成一个新数组会让那边永远停在旧值。
 * 3. **失败静默兜底**：拿不到清单就继续用本地常量，不 toast ——
 *    用户此刻的诉求是发布课程，不是知道枚举接口挂了。
 *
 * @returns {Promise<Array<{value:number,label:string}>>} 覆盖后的清单（失败则是兜底常量）
 */
export function loadCourseTypes() {
  if (courseTypesLoading) return courseTypesLoading
  courseTypesLoading = getCourseTypes()
    .then(list => {
      if (!Array.isArray(list) || !list.length) return COURSE_TYPES
      const normalized = list
        .filter(t => t && t.value != null && t.label)
        .map(t => ({ value: Number(t.value), label: String(t.label) }))
      if (normalized.length) COURSE_TYPES.splice(0, COURSE_TYPES.length, ...normalized)
      return COURSE_TYPES
    })
    .catch(() => COURSE_TYPES)
  return courseTypesLoading
}

// 技术体系（后端存 String）
export const TECH_SYSTEMS = reactive([
  'Java', 'Python', '前端', '大数据', '人工智能', '云计算',
  '网络安全', '嵌入式', '数据库', '测试运维', '移动开发',
  '区块链', '物联网', '游戏开发'
])

// 技术方向（后端存 String）
export const TECH_DIRECTIONS = reactive([
  'Web后端', 'Web前端', '移动端', '桌面端', '算法', '数据分析',
  '云原生', 'DevOps', '信息安全', '嵌入式系统', '游戏引擎', '软件测试'
])

let tagsLoading = null

/**
 * 拉取后端标签清单并就地覆盖本地兜底常量。
 * 与 loadCourseTypes 同样的三条约束：不在模块加载时请求、就地 splice、失败静默。
 */
export function loadTags() {
  if (tagsLoading) return tagsLoading
  tagsLoading = getTags()
    .then(res => {
      if (Array.isArray(res?.systems) && res.systems.length) {
        TECH_SYSTEMS.splice(0, TECH_SYSTEMS.length, ...res.systems.map(String))
      }
      if (Array.isArray(res?.directions) && res.directions.length) {
        TECH_DIRECTIONS.splice(0, TECH_DIRECTIONS.length, ...res.directions.map(String))
      }
      return res
    })
    .catch(() => null)
  return tagsLoading
}

// 课程等级（后端存 String）
export const COURSE_LEVELS = ['入门', '初级', '中级', '高级', '专家']

// 职位类别（后端存 String）
export const JOB_CATEGORIES = [
  '前端', '后端', '算法', '数据', '设计', '产品', '运营', '市场',
  '销售', '测试', '运维', '职能/HR', '财务', '客服', '教育'
]

// 学历要求（后端存 String，空串表示不限）
export const EDUCATIONS = ['不限', '大专', '本科', '硕士', '博士']

// 经验要求（后端存 String，空串表示不限）
export const EXPERIENCES = ['不限', '应届', '1-3年', '3-5年', '5-10年', '10年以上']
