import request from '@/utils/request'

export const userList = params => request.get('/admin/user/list', { params })
export const userStatus = (id, status) => request.put(`/admin/user/status/${id}`, null, { params: { status } })
export const orderList = params => request.get('/admin/order/list', { params })
export const courseList = params => request.get('/admin/course/list', { params })
export const courseStatus = (id, status, reason) => request.put(`/admin/course/status/${id}`, null, { params: { status, reason } })
export const jobList = params => request.get('/admin/job/list', { params })
export const jobStatus = (id, status, reason) => request.put(`/admin/job/status/${id}`, null, { params: { status, reason } })

/** 软删 / 恢复（DELETE 带 body：axios 用 data 字段传） */
export const deleteCourse = (id, reason) => request.delete(`/admin/course/${id}`, { data: { reason } })
export const deleteJob = (id, reason) => request.delete(`/admin/job/${id}`, { data: { reason } })
export const restoreCourse = id => request.put(`/admin/course/${id}/restore`)
export const restoreJob = id => request.put(`/admin/job/${id}/restore`)

/** 查看课程内容修改申请：线上版本 + 待审核新内容 */
export const courseChange = id => request.get(`/admin/course-change/${id}`)
