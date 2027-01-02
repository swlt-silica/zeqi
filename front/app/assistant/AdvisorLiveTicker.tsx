'use client'

import Link from 'next/link'
import { useEffect, useMemo, useState, type ReactNode } from 'react'
import { AnimatePresence, motion, useReducedMotion } from 'framer-motion'
import { ArrowUpRight, BookUser, BriefcaseBusiness, ShieldAlert, Sparkles } from 'lucide-react'
import { type ChatContextAttachment, type WorkbenchBrief } from './advisor-types'

/**
 * 轻量数字滚动递增组件：尊重系统 prefers-reduced-motion，无外部依赖。
 */
export function RollingNumber({ value, duration = 560 }: { value: number; duration?: number }) {
  const reduced = useReducedMotion()
  const target = Number.isFinite(value) ? Math.max(0, Math.round(value)) : 0
  const [display, setDisplay] = useState(() => (reduced ? target : 0))

  useEffect(() => {
    if (reduced || target === 0) {
      setDisplay(target)
      return
    }
    let raf = 0
    const start = performance.now()
    const tick = (now: number) => {
      const p = Math.min(1, (now - start) / duration)
      const eased = 1 - Math.pow(1 - p, 3)
      setDisplay(Math.round(target * eased))
      if (p < 1) raf = requestAnimationFrame(tick)
    }
    raf = requestAnimationFrame(tick)
    return () => cancelAnimationFrame(raf)
  }, [target, duration, reduced])

  return <span className="tabular-nums">{display.toLocaleString()}</span>
}

type TickerItem = {
  id: string
  kind: 'highlight' | 'highScore' | 'risk' | 'progress' | 'brain'
  node: ReactNode
  privacyMask?: boolean
  actionLabel: string
  href?: string | null
  onAction?: () => void
}

/**
 * 单行极简短句滚动情报带：
 * 每帧严格控制在 15~22 字以内，彻底消灭省略号截断；
 * 垂直平滑轮播，悬停自动暂停，点击圆点可随时切换。
 */
export function AdvisorLiveTicker({
  brief,
  onSendPrompt,
  onOpenProfile,
}: {
  brief: WorkbenchBrief
  onSendPrompt: (text: string, ctx?: ChatContextAttachment) => void
  onOpenProfile: () => void
}) {
  const reduced = useReducedMotion()
  const [index, setIndex] = useState(0)
  const [paused, setPaused] = useState(false)

  const items = useMemo<TickerItem[]>(() => {
    const list: TickerItem[] = []
    const firstHighlight = brief.highlights?.[0]

    // 1. 优先展示冷启动引导，或精炼版今日动态（绝不拼超长复句）
    if (firstHighlight?.kind === 'ONBOARDING') {
      list.push({
        id: 'hl-onboarding',
        kind: 'highlight',
        node: <>{firstHighlight.title}</>,
        actionLabel: firstHighlight.actionLabel,
        href: firstHighlight.href || '/resumes',
      })
    } else if (firstHighlight?.actionType === 'CHAT_PROMPT' && firstHighlight.promptText) {
      list.push({
        id: 'hl-prompt',
        kind: 'highlight',
        node: <>{firstHighlight.title}</>,
        actionLabel: firstHighlight.actionLabel,
        onAction: () => onSendPrompt(firstHighlight.promptText!, { label: firstHighlight.title, sceneHint: 'RECOMMEND_JOBS' }),
      })
    } else if ((brief.recentJobsCount ?? 0) > 0) {
      list.push({
        id: 'pulse-recent',
        kind: 'highlight',
        node: <>近 24 小时新发现 <strong className="font-semibold text-foreground"><RollingNumber value={brief.recentJobsCount} /></strong> 个岗位</>,
        actionLabel: '查看推荐岗位',
        href: '/explore',
      })
    } else if (firstHighlight) {
      list.push({
        id: 'hl-0',
        kind: 'highlight',
        node: <>{firstHighlight.title}</>,
        actionLabel: firstHighlight.actionLabel,
        href: firstHighlight.href || '/explore',
      })
    }

    // 2. 待筛 S/A 优质岗（短句独立一帧）
    if ((brief.highScoreJobsCount ?? 0) > 0) {
      list.push({
        id: 'pulse-sa',
        kind: 'highScore',
        node: <>库内有 <strong className="font-semibold text-primary"><RollingNumber value={brief.highScoreJobsCount} /></strong> 个 S/A 待筛优质岗</>,
        actionLabel: '帮我挑 3 个',
        onAction: () => onSendPrompt(
          '帮我从本地岗位库里挑出最值得优先投递的 3 个岗位，结合我的简历说明原因和需要注意的风险。',
          { label: '帮我挑 3 个优质岗', sceneHint: 'RECOMMEND_JOBS' }
        ),
      })
    }

    // 3. 近期约面、待采纳草稿、投递复盘与 S/A 深度研判待定稿进展（精炼短句）
    for (let i = 0; i < (brief.recentProgress?.length ?? 0); i++) {
      const p = brief.recentProgress[i]
      const head = p.title ? `${p.company} · ${p.title}` : p.company
      const tag = p.kind === 'INTERVIEW'
        ? '待面试'
        : p.kind === 'DRAFT_PENDING'
          ? '待采纳'
          : p.kind === 'REVIEW'
            ? '待复盘'
            : '待定稿'
      const sceneHint = p.kind === 'TAILOR_PENDING'
        ? 'TAILOR_RESUME'
        : p.kind === 'REVIEW'
          ? 'REVIEW_PROGRESS'
          : 'INTERVIEW_PREP'
      list.push({
        id: `prog-${i}`,
        kind: 'progress',
        privacyMask: true,
        node: (
          <>
            <span className="mr-1.5 rounded bg-primary/10 px-1.5 py-0.2 text-[10.5px] font-medium text-primary">{tag}</span>
            <span>{head}</span>
          </>
        ),
        actionLabel: p.actionLabel,
        href: p.actionType === 'CHAT_PROMPT' ? null : (p.href || '/resumes'),
        onAction: p.actionType === 'CHAT_PROMPT' && p.promptText
          ? () => onSendPrompt(p.promptText!, {
              label: head,
              platform: p.platform || undefined,
              jobId: p.jobId || undefined,
              trackId: p.trackId || undefined,
              sceneHint,
            })
          : undefined,
      })
    }

    // 4. 红线风险拦截统计（短句独立一帧）
    if ((brief.riskJobsCount ?? 0) > 0) {
      list.push({
        id: 'pulse-risk',
        kind: 'risk',
        node: <>已自动标记 <strong className="font-semibold text-foreground"><RollingNumber value={brief.riskJobsCount} /></strong> 个红线风险岗位</>,
        actionLabel: '前往查看',
        href: '/explore',
      })
    }

    // 5. 本机资料连通状态（收进轮播不再占顶部单独一行）
    if ((brief.masterCount ?? 0) > 0) {
      const memCount = brief.activeMemoryCount ?? 0
      list.push({
        id: 'pulse-brain',
        kind: 'brain',
        privacyMask: Boolean(brief.activeMasterTitle),
        node: brief.activeMasterTitle
          ? <>已连通「{brief.activeMasterTitle}」与 {memCount} 条记忆</>
          : <>已连通 {brief.masterCount} 份简历与 {memCount} 条长期记忆</>,
        actionLabel: '我的资料',
        onAction: onOpenProfile,
      })
    }

    return list
  }, [brief, onSendPrompt, onOpenProfile])

  useEffect(() => {
    if (index >= items.length && items.length > 0) {
      setIndex(0)
    }
  }, [items.length, index])

  useEffect(() => {
    if (paused || reduced || items.length <= 1) return
    const timer = window.setInterval(() => {
      setIndex(prev => (prev + 1) % items.length)
    }, 4500)
    return () => window.clearInterval(timer)
  }, [paused, reduced, items.length])

  if (items.length === 0) return null

  const active = items[index % items.length]

  const renderIcon = (kind: TickerItem['kind']) => {
    if (kind === 'risk') return <ShieldAlert size={13} className="shrink-0 text-amber-600 dark:text-amber-400" />
    if (kind === 'progress') return <BriefcaseBusiness size={13} className="shrink-0 text-primary" />
    if (kind === 'brain') return <BookUser size={13} className="shrink-0 text-primary" />
    return <Sparkles size={13} className="shrink-0 text-primary" />
  }

  return (
    <div
      onMouseEnter={() => setPaused(true)}
      onMouseLeave={() => setPaused(false)}
      onFocusCapture={() => setPaused(true)}
      onBlurCapture={() => setPaused(false)}
      className="mx-auto mt-5 flex h-10 w-full max-w-[560px] items-center gap-2.5 rounded-full border border-border/80 bg-card/90 px-3.5 text-xs shadow-[0_1px_4px_rgba(15,23,42,0.035)] transition-colors hover:border-primary/35 hover:bg-card"
    >
      <span className="relative flex h-2 w-2 shrink-0" aria-hidden="true">
        <span className="relative inline-flex h-2 w-2 rounded-full bg-primary" />
      </span>

      <div className="relative min-w-0 flex-1 overflow-hidden">
        <AnimatePresence mode="wait" initial={false}>
          <motion.div
            key={active.id}
            initial={reduced ? { opacity: 1 } : { opacity: 0, y: 10 }}
            animate={{ opacity: 1, y: 0 }}
            exit={reduced ? { opacity: 0 } : { opacity: 0, y: -10 }}
            transition={{ duration: 0.24, ease: 'easeOut' }}
            className="flex items-center justify-between gap-2.5"
          >
            <div className="flex min-w-0 flex-1 items-center gap-1.5">
              {renderIcon(active.kind)}
              <span className={`truncate text-[12.5px] text-foreground/85 ${active.privacyMask ? 'privacy-mask' : ''}`}>
                {active.node}
              </span>
            </div>

            {active.onAction ? (
              <button
                type="button"
                onClick={active.onAction}
                className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-primary/10 px-2.5 py-0.5 text-[11.5px] font-medium text-primary transition-colors hover:bg-primary/15 cursor-pointer"
              >
                {active.actionLabel}
                <ArrowUpRight size={12} />
              </button>
            ) : active.href ? (
              <Link
                href={active.href}
                prefetch={false}
                className="inline-flex shrink-0 items-center gap-0.5 rounded-full bg-primary/10 px-2.5 py-0.5 text-[11.5px] font-medium text-primary transition-colors hover:bg-primary/15"
              >
                {active.actionLabel}
                <ArrowUpRight size={12} />
              </Link>
            ) : null}
          </motion.div>
        </AnimatePresence>
      </div>

      {items.length > 1 && (
        <div className="flex shrink-0 items-center gap-1 pl-0.5" role="tablist" aria-label="动态情报切换">
          {items.map((item, i) => (
            <button
              key={item.id}
              type="button"
              role="tab"
              aria-selected={i === index % items.length}
              aria-label={`切换到第 ${i + 1} 条动态`}
              onClick={() => setIndex(i)}
              className={`h-1.5 rounded-full transition-all cursor-pointer ${
                i === index % items.length
                  ? 'w-3.5 bg-primary'
                  : 'w-1.5 bg-muted-foreground/35 hover:bg-muted-foreground/60'
              }`}
            />
          ))}
        </div>
      )}
    </div>
  )
}
