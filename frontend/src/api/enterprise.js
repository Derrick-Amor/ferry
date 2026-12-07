import request from '@/utils/request'

export const my = () => request.get('/enterprise/my')
export const updateMy = data => request.put('/enterprise/my', data)
