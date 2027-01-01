'use client'

import { useMemo } from 'react'
import { ChevronDown } from 'lucide-react'
import type { ResumeTailorWorkbenchResult } from '@/app/preferences/components/resume-types'

type Line = { kind: 'same' | 'add' | 'remove'; text: string }

// 以相同行作为上下文，不将匹配结果用于改写正文。大文件保留完整前后文本，避免平方级内存。
function diff(before: string, after: string): Line[] {
  const a = before.split(/\r?\n/), b = after.split(/\r?\n/)
  const out: Line[] = []
  const w = b.length + 1
  const matrix = a.length * b.length <= 500000 ? new Uint16Array((a.length+1)*w) : null
  if (matrix) for (let i=a.length-1;i>=0;i--) for(let j=b.length-1;j>=0;j--) {
    matrix[i*w+j] = a[i]===b[j] ? matrix[(i+1)*w+j+1]+1 : Math.max(matrix[(i+1)*w+j],matrix[i*w+j+1])
  }
  let i=0, j=0
  while(i<a.length || j<b.length) {
    if(i<a.length && j<b.length && a[i]===b[j]) { out.push({kind:'same',text:a[i++]}); j++ }
    else if(i<a.length && (!matrix || j===b.length || matrix[(i+1)*w+j]>=matrix[i*w+j+1])) out.push({kind:'remove',text:a[i++]})
    else out.push({kind:'add',text:b[j++]})
  }
  return out
}

export function ReviewChanges({report, after, expanded=false}: {report:ResumeTailorWorkbenchResult; after:string; expanded?:boolean}) {
  const before = report.baseMarkdown
  const lines = useMemo(()=>before!==undefined && before!==null ? diff(before,after) : [],[before,after])
  const warnings = report.warnings ?? []
  return <div className="space-y-2 text-xs leading-5">
    {(warnings.length>0 || !!report.conflictFactIds?.length) && <div role="status" className="rounded-lg bg-amber-500/10 px-3 py-2 text-amber-900 dark:text-amber-200">
      {warnings.map((w,i)=><p key={i} className="privacy-mask">{w}</p>)}
      {!!report.conflictFactIds?.length && <p className="tabular-nums">另有 {report.conflictFactIds.length} 条素材需要核对，本次未自动使用。</p>}
    </div>}
    {lines.length>0 && <details open={expanded} className="group">
      <summary className="flex cursor-pointer flex-wrap items-center gap-2 text-muted-foreground">
        <ChevronDown size={14} className="transition-transform group-open:rotate-180"/>
        <span className="font-medium text-primary">查看改动</span>
        <span className="privacy-mask">{report.changeSummary || '与原稿对比'}</span><span className="ml-auto tabular-nums">{before?.length} → {after.length} 字</span>
      </summary>
      <div className="privacy-mask-strong mt-3 max-h-[44vh] space-y-2 overflow-y-auto break-words">
        {report.changes?.map((c,i)=><details key={i} className="rounded-lg border border-border p-2">
          <summary className="cursor-pointer">{c.rationale || '改写要点 '+(i+1)}</summary>
          <p className="mt-1 text-rose-800 line-through dark:text-rose-200">{c.before}</p>
          <p className="text-emerald-800 dark:text-emerald-200">{c.after}</p>
        </details>)}
        <details open={expanded}>
          <summary className="cursor-pointer py-1 font-medium">完整逐行对比</summary>
          {lines.map((line,i)=><div key={i} className={'whitespace-pre-wrap px-2 py-0.5 '+(line.kind==='remove'
            ?'bg-rose-500/10 text-rose-800 line-through dark:text-rose-200':line.kind==='add'
              ?'bg-emerald-500/10 text-emerald-800 dark:text-emerald-200':'text-muted-foreground')}>
            {line.kind==='add'?'+ ':line.kind==='remove'?'− ':'  '}{line.text}
          </div>)}
        </details>
      </div>
    </details>}
  </div>
}
