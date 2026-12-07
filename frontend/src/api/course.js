import request from '@/utils/request'

export const list = params => request.get('/course/list', { params })
export const detail = id => request.get(`/course/${id}`)
export const collect = id => request.post(`/course/collect/${id}`)
export const study = id => request.get(`/course/study/${id}`)

/** 逐章播放位置上报（秒）。后端到 90% 自动完成，返回 { progress, completed } */
export const reportChapter = data => request.post('/course/progress/chapter', data)

/** 手动标记无视频章节完成；有视频的章节后端会拒绝 */
export const completeChapter = (chapterId, courseId) => request.post(`/course/chapter/${chapterId}/complete`, { courseId })

/** 课程评价列表（公开） */
export const reviews = (id, params) => request.get(`/course/${id}/reviews`, { params })

/** 提交 / 修改课程评价：{ score, content, anonymous } */
export const submitReview = (id, data) => request.post(`/course/${id}/review`, data)

/**
 * 上传课程封面（≤2MB）。
 * onProgress 用于进度条；不传时行为与普通请求一致。
 */
export const uploadCover = (file, onProgress) => upload('/course/upload/cover', file, onProgress)

/** 上传课程视频（≤200MB） */
export const uploadVideo = (file, onProgress) => upload('/course/upload/video', file, onProgress)

/** 上传图文章节内嵌图片（≤5MB） */
export const uploadImage = (file, onProgress) => upload('/course/upload/image', file, onProgress)

/** 上传章节附件（≤20MB，PDF/Word/PPT/Excel/ZIP/TXT/MD） */
export const uploadFile = (file, onProgress) => upload('/course/upload/file', file, onProgress)

function upload(url, file, onProgress) {
  const form = new FormData()
  form.append('file', file)
  return request.post(url, form, {
    headers: { 'Content-Type': 'multipart/form-data' },
    // 大文件走默认 15s 超时会在慢网络下必然失败；按体积放宽到最长 10 分钟
    timeout: Math.max(15000, Math.ceil(file.size / (200 * 1024)) * 1000),
    onUploadProgress: e => {
      if (onProgress && e.total) onProgress(Math.round((e.loaded * 100) / e.total))
    }
  })
}
export const applyList = data => request.post('/course/applyList', data)
/** 讲师编辑课程：返回完整章节（含图文正文 / 附件地址） */
export const editDetail = id => request.get(`/course/edit/${id}`)
/** 讲师提交课程内容修改（V8）：生成待审核申请，审核通过前线上仍是旧内容 */
export const submitUpdate = (id, data) => request.post(`/course/update/${id}`, data)
export const offline = (courseId, reason) => request.post('/course/offline', null, { params: { courseId, reason } })
export const mine = () => request.get('/course/mine')
export const myPublished = () => request.get('/course/my-published')
export const myCollections = () => request.get('/course/my/collections')
