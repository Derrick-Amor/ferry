import request from '@/utils/request'

export const list = params => request.get('/job/list', { params })
export const detail = id => request.get(`/job/${id}`)
export const collect = id => request.post(`/job/collect/${id}`)
export const apply = (id, resumeId) => request.post(`/job/apply/${id}`, null, { params: { resumeId } })
export const applyList = data => request.post('/job/applyList', data)
export const offline = (jobId, reason) => request.post('/job/offline', null, { params: { jobId, reason } })
export const my = () => request.get('/job/my')
export const myApplications = () => request.get('/job/my/applications')
export const myCollections = () => request.get('/job/my/collections')
export const myApplicants = jobId => request.get(`/job/my/applicants/${jobId}`)
export const updateApplicantStatus = (applyId, status) => request.put(`/job/my/applicants/${applyId}`, null, { params: { status } })
