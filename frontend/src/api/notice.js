import request from '@/utils/request'

export const list = params => request.get('/notice/list', { params })
export const unreadCount = () => request.get('/notice/unread-count')
export const markRead = id => request.put(`/notice/${id}/read`)
export const markAllRead = () => request.put('/notice/read-all')
