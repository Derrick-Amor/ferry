/**
 * SSE 增量读取工具（面试链路专用）。
 *
 * 为什么不复用 `api/assistant.js` 里的解析：那段代码把「事件名 → 具体回调」
 * 写死在 dispatch 里，助教链路只有 citations/delta/done 三种事件；面试链路
 * 有 meta/delta/done/progress/report/error 六种，且未来还可能加。把协议解析
 * 抽成「只负责切块与解析，事件语义交给调用方」的通用函数，两条链路各自演进，
 * 互不回退（架构 §1.2 取舍 2）。
 *
 * 协议要点：
 *   - 事件以空行分隔，块内 `event:` 给事件名、`data:` 给负载；
 *   - 后端所有 `data` 都是单行 JSON（SseEmitter.send 一个对象）；
 *   - 末块可能不带结尾空行，读到流结束时需要补处理一次。
 *
 * @param {Response} response `fetch` 返回且 `content-type` 为 `text/event-stream`
 * @param {(event: string, data: any) => void} onEvent 每解析出一个事件回调一次；
 *        `data` 已 JSON.parse，解析失败时回落为原始字符串
 * @returns {Promise<void>} 流正常读完即 resolve；调用方需要中断时用 AbortSignal
 */
export async function readSse(response, onEvent) {
  if (!response || !response.body) throw new Error('当前浏览器不支持流式响应')

  const reader = response.body.getReader()
  const decoder = new TextDecoder('utf-8')
  let buffer = ''

  try {
    while (true) {
      const { value, done } = await reader.read()
      if (done) break
      buffer += decoder.decode(value, { stream: true })
      // 兼容 CRLF：后端目前发 \n\n，但代理层改写行尾时不该让整页失效
      buffer = buffer.replace(/\r\n/g, '\n')

      let boundary
      while ((boundary = buffer.indexOf('\n\n')) >= 0) {
        const raw = buffer.slice(0, boundary)
        buffer = buffer.slice(boundary + 2)
        const evt = parseBlock(raw)
        // onEvent 抛错视为「调用方要求中止」：交给下面的 catch 释放连接后上抛
        if (evt) onEvent(evt.event, evt.data)
      }
    }

    // 流结束时 buffer 里可能还剩最后一个没有空行收尾的事件
    const tail = parseBlock(buffer)
    if (tail) onEvent(tail.event, tail.data)
  } catch (e) {
    reader.cancel().catch(() => {})
    throw e
  }
}

/**
 * 解析单个 SSE 事件块。
 *
 * @param {string} raw 原始块（不含空行分隔符）
 * @returns {{event: string, data: any}|null} 没有 data 行时返回 null（注释块/心跳）
 */
function parseBlock(raw) {
  let event = 'message'
  const dataLines = []

  for (const line of raw.split('\n')) {
    if (!line || line.startsWith(':')) continue
    if (line.startsWith('event:')) {
      event = line.slice(6).trim()
    } else if (line.startsWith('data:')) {
      let text = line.slice(5)
      // SSE 规范：`data:` 后允许一个空格，不属于内容
      if (text.startsWith(' ')) text = text.slice(1)
      dataLines.push(text)
    }
  }

  if (!dataLines.length) return null

  const joined = dataLines.join('\n')
  try {
    return { event, data: JSON.parse(joined) }
  } catch {
    // 契约要求 data 全 JSON；万一后端发了纯文本，也不吞掉，交给调用方判断
    return { event, data: joined }
  }
}
