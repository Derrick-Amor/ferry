/**
 * 时长格式化：全站存储统一用「秒」，只在展示层换算。
 *
 * 三种量级（PRD A-S3-2 / A-S3-4）：
 *   45      → 45 秒
 *   720     → 12 分钟
 *   5400    → 1 小时 30 分钟
 * 不足 1 秒或非法值给「—」，避免页面出现 NaN / null 分钟。
 *
 * 为什么不在这里补零成 `01:30`：章节列表里要与「12 分钟」这类中文文案并排，
 * 冒号格式在中文语境里反而要用户自己换算。
 */
export function formatDuration(seconds) {
  const total = Number(seconds)
  if (!Number.isFinite(total) || total <= 0) return '—'

  const sec = Math.round(total)
  if (sec < 60) return `${sec} 秒`

  if (sec < 3600) {
    const m = Math.floor(sec / 60)
    const s = sec % 60
    // 720 秒要显示「12 分钟」而不是「12 分 0 秒」
    return s === 0 ? `${m} 分钟` : `${m} 分 ${s} 秒`
  }

  const h = Math.floor(sec / 3600)
  const m = Math.floor((sec % 3600) / 60)
  return m === 0 ? `${h} 小时` : `${h} 小时 ${m} 分钟`
}
