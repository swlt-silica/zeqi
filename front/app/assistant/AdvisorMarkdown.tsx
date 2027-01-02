'use client'

import React from 'react'

function renderInline(text: string): React.ReactNode[] {
  const tokens = text.split(/(\*\*[^*]+\*\*|`[^`]+`)/g)
  return tokens.map((part, idx) => {
    if (!part) return null
    if (part.startsWith('**') && part.endsWith('**') && part.length > 4) {
      return (
        <strong key={idx} className="font-semibold text-foreground">
          {part.slice(2, -2)}
        </strong>
      )
    }
    if (part.startsWith('`') && part.endsWith('`') && part.length > 2) {
      return (
        <code
          key={idx}
          className="rounded-md bg-muted px-1.5 py-0.5 font-mono text-[12px] text-primary"
        >
          {part.slice(1, -1)}
        </code>
      )
    }
    return <React.Fragment key={idx}>{part}</React.Fragment>
  })
}

/**
 * 择栖参谋轻量化安全 Markdown 渲染器（零 dangerouslySetInnerHTML、零重依赖）：
 * 支持标题、有序/无序列表、加粗、行内代码、引用块、分隔线与简易表格，
 * 全面兼容四套主题并原生支持 Alt+P 全局隐私遮蔽。
 */
export function AdvisorMarkdown({ content }: { content: string }) {
  const normalized = (content || '').replace(/\r\n/g, '\n').trim()
  if (!normalized) return null

  const lines = normalized.split('\n')
  const blocks: React.ReactNode[] = []
  let bulletItems: string[] = []
  let orderedItems: string[] = []
  let tableRows: string[][] = []
  let keySeq = 0

  const flushBullets = () => {
    if (!bulletItems.length) return
    const items = bulletItems
    bulletItems = []
    blocks.push(
      <ul key={`ul-${keySeq++}`} className="my-2 space-y-1.5 pl-4">
        {items.map((item, idx) => (
          <li key={idx} className="relative pl-2 text-[14px] leading-7 text-foreground/95">
            <span className="absolute -left-2.5 top-[11px] h-1.5 w-1.5 rounded-full bg-primary/75" />
            {renderInline(item)}
          </li>
        ))}
      </ul>
    )
  }

  const flushOrdered = () => {
    if (!orderedItems.length) return
    const items = orderedItems
    orderedItems = []
    blocks.push(
      <ol key={`ol-${keySeq++}`} className="my-2 list-decimal space-y-1.5 pl-5 text-[14px] leading-7 text-foreground/95 marker:font-medium marker:text-primary/80">
        {items.map((item, idx) => (
          <li key={idx} className="pl-1">
            {renderInline(item)}
          </li>
        ))}
      </ol>
    )
  }

  const flushTable = () => {
    if (!tableRows.length) return
    const rows = tableRows
    tableRows = []
    const [header, ...body] = rows
    blocks.push(
      <div key={`tbl-${keySeq++}`} className="my-2.5 overflow-x-auto rounded-xl border border-border/80">
        <table className="w-full border-collapse text-left text-xs">
          <thead>
            <tr className="border-b border-border/80 bg-muted/50">
              {header.map((cell, i) => (
                <th key={i} className="px-3 py-2 font-semibold text-foreground">
                  {renderInline(cell)}
                </th>
              ))}
            </tr>
          </thead>
          <tbody className="divide-y divide-border/60">
            {body.map((row, rIdx) => (
              <tr key={rIdx} className="bg-card/60">
                {row.map((cell, cIdx) => (
                  <td key={cIdx} className="px-3 py-2 leading-5 text-foreground/90">
                    {renderInline(cell)}
                  </td>
                ))}
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    )
  }

  const flushAll = () => {
    flushBullets()
    flushOrdered()
    flushTable()
  }

  for (const raw of lines) {
    const line = raw.trim()
    if (!line) {
      flushAll()
      continue
    }

    // 表格行：| a | b |
    if (line.startsWith('|') && line.endsWith('|') && line.split('|').length >= 3) {
      flushBullets()
      flushOrdered()
      const cells = line.slice(1, -1).split('|').map(c => c.trim())
      const isDivider = cells.every(c => /^:?-{2,}:?$/.test(c))
      if (!isDivider) {
        tableRows.push(cells)
      }
      continue
    }
    flushTable()

    if (/^-{3,}$/.test(line) || /^\*{3,}$/.test(line)) {
      flushAll()
      blocks.push(<hr key={`hr-${keySeq++}`} className="my-3 border-border/75" />)
      continue
    }

    if (line.startsWith('### ')) {
      flushAll()
      blocks.push(
        <h3 key={`h3-${keySeq++}`} className="mt-3 mb-1 text-[14.5px] font-semibold text-foreground">
          {renderInline(line.slice(4).trim())}
        </h3>
      )
      continue
    }
    if (line.startsWith('## ')) {
      flushAll()
      blocks.push(
        <h2 key={`h2-${keySeq++}`} className="mt-3.5 mb-1.5 text-[15px] font-semibold text-foreground">
          {renderInline(line.slice(3).trim())}
        </h2>
      )
      continue
    }
    if (line.startsWith('# ')) {
      flushAll()
      blocks.push(
        <h1 key={`h1-${keySeq++}`} className="mt-3 mb-2 text-base font-bold text-foreground">
          {renderInline(line.slice(2).trim())}
        </h1>
      )
      continue
    }

    if (line.startsWith('> ')) {
      flushAll()
      blocks.push(
        <blockquote
          key={`bq-${keySeq++}`}
          className="my-2 rounded-r-xl border-l-3 border-primary/70 bg-muted/40 px-3.5 py-2 text-[13px] leading-6 text-muted-foreground"
        >
          {renderInline(line.slice(2).trim())}
        </blockquote>
      )
      continue
    }

    if (/^[-*•]\s+/.test(line)) {
      flushOrdered()
      bulletItems.push(line.replace(/^[-*•]\s+/, '').trim())
      continue
    }

    if (/^\d+[.)]\s+/.test(line)) {
      flushBullets()
      orderedItems.push(line.replace(/^\d+[.)]\s+/, '').trim())
      continue
    }

    flushAll()
    blocks.push(
      <p key={`p-${keySeq++}`} className="my-1.5 text-[14px] leading-7 text-foreground/95">
        {renderInline(line)}
      </p>
    )
  }

  flushAll()

  return <div className="privacy-mask break-words space-y-0.5">{blocks}</div>
}
