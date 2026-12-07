import request from '@/utils/request'

export const register = data => request.post('/user/register', data)
export const login = data => request.post('/user/login', data)
export const forgotPassword = data => request.post('/user/forgotPassword', data)
export const sendPasswordResetCode = data => request.post('/user/passwordResetCode', data)
export const resetPassword = data => request.post('/user/resetPassword', data)
export const getInfo = () => request.get('/user/info')
export const updateInfo = data => request.put('/user/info', data)
export const logout = () => request.post('/user/logout')

/**
 * 上传头像。multipart 的 Content-Type 交给浏览器生成（它会带上 boundary），
 * 手动写 'multipart/form-data' 反而会丢掉 boundary，后端解析不到文件。
 */
export const uploadAvatar = file => {
  const form = new FormData()
  form.append('file', file)
  return request.post('/user/avatar', form)
}
