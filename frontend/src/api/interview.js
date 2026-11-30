import request from '@/utils/request'
import { getToken } from '@/utils/auth'
import { readSse } from '@/utils/sse'

/**
 * 模拟面试接口层。
 *
 * 7 个接口里 5 个是普通 JSON（走 axios 拦截器，body.code 判定），
 * 2 个是 SSE（`/question`、`/report`，走 fetch + ReadableStream）。
 * SSE 不能用 axios：XHR 拿不到增量文本（与 `api/assistant.js` 同因）。
 */

/** 创建会话：{ jobId, resumeText? } → { interviewId, status, jobName, companyName, city } */
export const create = data => request.post('/interview', data)

/** 会话详情 / 断线续答：GET /api/interview/{id} */
export const detail = id => request.get(`/interview/${id}`)

/** 提交回答：{ seq, answer } → { seq, answerChars, nextAction, followupReason, answeredTopics, totalTopics, aiReply } */
export const answer = (id, data) => request.post(`/interview/${id}/answer`, data)

/** 读取已生成的报告（status=2 才有）：{ legacy, report } / legacy 三字段 */
export const getReport = id => request.get(`/interview/${id}/report`)

/** 我的面试列表：{ total, bestScore, latest, items } */
export const my = (params = {}) => request.get('/interview/my', { params })

/**
 * 出题（SSE）。
 *
 * 事件：meta → delta* → done，异常时 error。
 * `resumed=true` 表示服务端发现库里已有未答轮次，原样返回该题、不新增轮次。
 *
 * @param {number|string} id 面试 id
 * @param {Object} opts
 * @param {'auto'|'swap'} [opts.kind='auto'] 出下一题 / 换掉当前未答题
 * @param {number} [opts.seq] `kind=swap` 时必传，当前未答轮次的 seq
 * @param {AbortSignal} [opts.signal] 用于「停止」按钮
 * @param {(event: string, data: any) => void} opts.onEvent
 */
export function streamQuestion(id, { kind = 'auto', seq, signal, onEvent } = {}) {
  const payload = { kind }
  if (seq != null) payload.seq = seq
  return postSse(`/api/interview/${id}/question`, payload, signal, onEvent)
}

/**
 * 生成报告（SSE）。
 *
 * 正常路径（同步评分已全部完成）只有 meta{total:0} → report → done；
 * 只有存在待补评轮次时才会出现 progress 事件。
 *
 * @param {number|string} id 面试 id
 * @param {Object} opts
 * @param {AbortSignal} [opts.signal]
 * @param {(event: string, data: any) => void} opts.onEvent
 */
export function streamReport(id, { signal, onEvent, force = false } = {}) {
  // force=true 跳过服务端的幂等回放，重新补评那些 grade_status=0/2 的轮次。
  // 只有「上次有题没评上」时才有意义；首次生成不要带，否则每次进报告页都重算。
  const query = force ? '?force=true' : ''
  return postSse(`/api/interview/${id}/report${query}`, {}, signal, onEvent)
}

/**
 * 统一的 SSE POST。
 *
 * 守卫失败时后端在建流之前就返回 JSON（`content-type` 不是 `text/event-stream`），
 * 这里把它转成带后端 message 的 Error；调用方据此显示错误而不是空转。
 */
async function postSse(url, payload, signal, onEvent) {
  const token = getToken()
  const res = await fetch(url, {
    method: 'POST',
    headers: {
      'Content-Type': 'application/json',
      ...(token ? { Authorization: `Bearer ${token}` } : {})
    },
    body: JSON.stringify(payload || {}),
    signal
  })

  const contentType = res.headers.get('content-type') || ''
  if (!res.ok || !contentType.includes('text/event-stream')) {
    const body = await res.json().catch(() => null)
    throw new Error(body?.message || `请求失败（${res.status}）`)
  }

  await readSse(res, onEvent)
}
