'use client'

import { useState } from 'react'
import { CheckCircle2, ChevronDown, CircleSlash, Loader2, Sparkles } from 'lucide-react'
import { type ToolTrace } from './advisor-types'

const AUTH_LABELS: Record<string, string> = {
  L1_AUTO_READ: '只读核对',
  L2_EXPLICIT_WRITE: '生成草稿',
  L3_UI_HANDOFF: '人工确认',
}

/**
 * 可视化 Agent 思考与本地工具执行轨迹：
 * - 流式运行中：实时展示已完成的工具核对勾号与当前脉冲状态；
 * - 完成后：优雅收敛为可展开的单行汇总胶囊，保留透明可控的本地执行溯源。
 */
export function AdvisorStepTimeline({
  traces,
  streaming = false,
  hasStreamText = false,
}: {
  traces: ToolTrace[]
  streaming?: boolean
  hasStreamText?: boolean
}) {
  const [expanded, setExpanded] = useState(false)

  if (!streaming && (!traces || traces.length === 0)) return null

  const totalMs = traces.reduce((acc, t) => acc + (Number.isFinite(t.elapsedMs) ? t.elapsedMs : 0), 0)

  if (streaming) {
    return (
      <div className="rounded-2xl border border-primary/20 bg-card/90 px-4 py-3 text-xs shadow-2xs backdrop-blur-md">
        <div className="flex items-center gap-2 font-medium text-primary">
          <Loader2 size={13} className="animate-spin shrink-0" />
          <span>
            {hasStreamText
              ? '已完成资料核对，正在组织回复…'
              : traces.length > 0
                ? '正在结合本地资料继续思考…'
                : '正在分析你的问题并调阅本机资料…'}
          </span>
        </div>
        {traces.length > 0 && (
          <ol className="mt-2.5 space-y-1.5 border-l border-primary/20 pl-3 ml-1.5">
            {traces.map((t, idx) => (
              <li key={`${t.toolName}-${idx}`} className="flex items-center justify-between gap-2 text-[11.5px]">
                <span className="inline-flex items-center gap-1.5 text-foreground/90">
                  {t.ok
                    ? <CheckCircle2 size={12} className="shrink-0 text-emerald-600 dark:text-emerald-400" />
                    : <CircleSlash size={12} className="shrink-0 text-muted-foreground" />}
                  <span>{t.label}</span>
                </span>
                <span className="tabular-nums text-muted-foreground">
                  {t.ok ? `${t.elapsedMs}ms` : '跳过'}
                </span>
              </li>
            ))}
          </ol>
        )}
      </div>
    )
  }

  return (
    <div className="mb-1">
      <button
        type="button"
        aria-expanded={expanded}
        onClick={() => setExpanded(v => !v)}
        className="inline-flex items-center gap-1.5 rounded-full border border-border/80 bg-card/85 px-3 py-1 text-[11.5px] text-muted-foreground shadow-2xs transition-colors hover:border-primary/35 hover:text-foreground"
      >
        <Sparkles size={11} className="text-primary shrink-0" />
        <span>已核对 {traces.length} 项本地资料</span>
        {totalMs > 0 && (
          <span className="tabular-nums text-muted-foreground/80">· {totalMs}ms</span>
        )}
        <ChevronDown size={12} className={`transition-transform ${expanded ? 'rotate-180' : ''}`} />
      </button>

      {expanded && (
        <ol className="mt-2 space-y-1.5 rounded-xl border border-border/75 bg-card/85 px-3.5 py-2.5 text-xs">
          {traces.map((t, idx) => (
            <li key={`${t.toolName}-${idx}`} className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex items-center gap-2 min-w-0">
                {t.ok
                  ? <CheckCircle2 size={13} className="shrink-0 text-emerald-600 dark:text-emerald-400" />
                  : <CircleSlash size={13} className="shrink-0 text-muted-foreground" />}
                <span className="text-foreground/90">{t.label}</span>
                {t.authLevel && AUTH_LABELS[t.authLevel] && (
                  <span className="rounded bg-muted px-1.5 py-0.5 text-[10px] text-muted-foreground">
                    {AUTH_LABELS[t.authLevel]}
                  </span>
                )}
              </div>
              <span className="tabular-nums text-[11px] text-muted-foreground">
                {t.ok ? `${t.elapsedMs}ms` : '跳过'}
              </span>
            </li>
          ))}
        </ol>
      )}
    </div>
  )
}
