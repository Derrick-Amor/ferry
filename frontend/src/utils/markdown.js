/**
 * 极简 Markdown 渲染（课程图文 / 学习笔记）。
 *
 * <p>为什么自己写：项目里没有任何 Markdown 依赖，章节正文只用到标题、列表、代码、
 * 引用、图片和链接这几样；为它们引一个库不划算，而直接 v-html 用户输入又不安全。
 *
 * <p><b>安全约定（改之前先读）</b>：
 * <ol>
 *   <li>先整体转义 HTML，再按 Markdown 规则拼标签——正文里写 &lt;script&gt; 只会显示成文字。</li>
 *   <li>链接 / 图片地址只放行 http(s) 与站内绝对路径（/uploads/…），
 *       {@code javascript:}、{@code data:} 一律降级成纯文本。</li>
 *   <li>不处理内联 HTML、不处理表格——用不到，且每多一条规则就多一个 XSS 面。</li>
 * </ol>
 */

const ESCAPE_MAP = {
  '&': '&amp;',
  '<': '&lt;',
  '>': '&gt;',
  '"': '&quot;',
  "'": '&#39;'
}

export function escapeHtml(value) {
  return String(value == null ? '' : value).replace(/[&<>"']/g, c => ESCAPE_MAP[c])
}

/** 只允许 http(s) 与站内绝对路径；其余返回空串，由调用方降级成纯文本 */
function safeUrl(raw) {
  const url = String(raw || '').trim()
  if (!url) return ''
  if (!/^(https?:\/\/|\/)/i.test(url)) return ''
  // 协议相对地址（//host/x）会绕过站内限制，直接拒绝
  if (url.startsWith('//')) return ''
  if (/[\s"'<>`\\]/.test(url)) return ''
  return url
}

/** 行内元素：代码、图片、链接、加粗、斜体、删除线 */
function inline(text) {
  const codes = []
  let s = text.replace(/`([^`\n]+)`/g, (m, code) => {
    codes.push(`<code>${code}</code>`)
    return `\u0000C${codes.length - 1}\u0000`
  })

  s = s.replace(/!\[([^\]]*)\]\(([^)\s]+)\)/g, (m, alt, url) => {
    const safe = safeUrl(url)
    return safe ? `<img src="${safe}" alt="${alt}" loading="lazy">` : alt
  })
  s = s.replace(/\[([^\]]+)\]\(([^)\s]+)\)/g, (m, label, url) => {
    const safe = safeUrl(url)
    return safe ? `<a href="${safe}" target="_blank" rel="noopener noreferrer">${label}</a>` : label
  })
  s = s.replace(/\*\*([^*\n]+)\*\*/g, '<strong>$1</strong>')
  s = s.replace(/(^|[^*])\*([^*\n]+)\*/g, '$1<em>$2</em>')
  s = s.replace(/~~([^~\n]+)~~/g, '<del>$1</del>')

  // 去掉空 token 残留的换行，避免代码块后被撑出一行空白
  s = s.replace(/\u0000C(\d+)\u0000/g, (m, i) => codes[Number(i)])
  return s.replace(/\n/g, '<br>')
}

/** 段落内是否还有块级语法（用于把连续行并成一个段落） */
function isBlockStart(line) {
  return /^(#{1,6})\s+/.test(line)
    || /^(```|~~~)/.test(line)
    || /^\s*([-*+])\s+/.test(line)
    || /^\s*\d{1,2}[.)]\s+/.test(line)
    || /^>\s?/.test(line)
    || /^\s*(---+|\*\*\*+|___+)\s*$/.test(line)
}

/**
 * 渲染 Markdown 为 HTML 字符串。
 *
 * @param {string} source 原始 Markdown
 * @returns {string} 已转义、可直接 v-html 的 HTML
 */
export function renderMarkdown(source) {
  if (!source) return ''
  const lines = String(source).replace(/\r\n?/g, '\n').split('\n')
  const out = []
  let listType = ''
  let i = 0

  const closeList = () => {
    if (listType) {
      out.push(`</${listType}>`)
      listType = ''
    }
  }

  while (i < lines.length) {
    const line = lines[i]

    // 围栏代码块：内部只转义，不再走行内规则
    const fence = line.match(/^\s*(```|~~~)\s*[\w-]*\s*$/)
    if (fence) {
      closeList()
      const code = []
      i += 1
      while (i < lines.length && !lines[i].trim().startsWith(fence[1])) {
        code.push(lines[i])
        i += 1
      }
      i += 1
      out.push(`<pre class="md-code"><code>${escapeHtml(code.join('\n'))}</code></pre>`)
      continue
    }

    if (!line.trim()) {
      closeList()
      i += 1
      continue
    }

    const heading = line.match(/^(#{1,6})\s+(.*)$/)
    if (heading) {
      closeList()
      const level = Math.min(6, heading[1].length + 1)
      out.push(`<h${level}>${inline(escapeHtml(heading[2].trim()))}</h${level}>`)
      i += 1
      continue
    }

    if (/^\s*(---+|\*\*\*+|___+)\s*$/.test(line)) {
      closeList()
      out.push('<hr>')
      i += 1
      continue
    }

    if (/^>\s?/.test(line)) {
      closeList()
      const buf = []
      while (i < lines.length && /^>\s?/.test(lines[i])) {
        buf.push(escapeHtml(lines[i].replace(/^>\s?/, '')))
        i += 1
      }
      out.push(`<blockquote>${inline(buf.join('\n'))}</blockquote>`)
      continue
    }

    const ul = line.match(/^\s*[-*+]\s+(.*)$/)
    const ol = line.match(/^\s*\d{1,2}[.)]\s+(.*)$/)
    if (ul || ol) {
      const type = ul ? 'ul' : 'ol'
      if (listType && listType !== type) closeList()
      if (!listType) {
        listType = type
        out.push(`<${type}>`)
      }
      out.push(`<li>${inline(escapeHtml((ul || ol)[1]))}</li>`)
      i += 1
      continue
    }

    // 段落：连续的非空行合为一段，块级语法或空行处截断
    closeList()
    const buf = []
    while (i < lines.length && lines[i].trim() && !isBlockStart(lines[i])) {
      buf.push(lines[i])
      i += 1
    }
    // 防御：如果第一行就命中块级语法却走到这里，至少推进一行，避免死循环
    if (!buf.length) {
      buf.push(lines[i])
      i += 1
    }
    out.push(`<p>${inline(escapeHtml(buf.join('\n')))}</p>`)
  }

  closeList()
  return out.join('\n')
}
