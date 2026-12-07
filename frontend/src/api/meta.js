import request from '@/utils/request'

/**
 * 课程类型清单：后端是唯一真相源（T-4）。
 * 前端本地常量只作兜底——两边各维护一份枚举，早晚会有一边先改，
 * 届时用户就能在界面上选到一个注定被服务端拒绝的选项。
 */
export const getCourseTypes = () => request.get('/meta/course-types')

/**
 * 技术体系 / 技术方向清单：与课程类型同理，后端是唯一真相源。
 * 返回 `{ systems, directions, limits }`，前端只拿前两项做兜底覆盖。
 */
export const getTags = () => request.get('/meta/tags')
