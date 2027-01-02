'use client'

import Link from 'next/link'
import { useEffect, useRef, useState } from 'react'
import { motion, useReducedMotion } from 'framer-motion'
import {
  ArrowUp, ArrowUpRight, ClipboardCheck, FileText, Image as ImageIcon,
  ImagePlus, Loader2, Sparkles, Square, Target, TrendingUp, Upload, Wand2, X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { isImeSafeEnter } from '@/lib/utils'
import { AdvisorCardList } from './AdvisorCards'
import { AdvisorContextPicker } from './AdvisorContextPicker'
import { AdvisorLiveTicker } from './AdvisorLiveTicker'
import { AdvisorMarkdown } from './AdvisorMarkdown'
import { AdvisorModelPicker } from './AdvisorModelPicker'
import { AdvisorStepTimeline } from './AdvisorStepTimeline'
import { useAdvisorSession } from './AdvisorSessionProvider'
import { type QuickPromptOption } from './advisor-types'
import { ACCEPTED_CHAT_FILE_TYPES } from './chat-attachments'

const SKILL_PILLS = [
  {
    label: '帮我挑岗位',
    sceneHint: 'RECOMMEND_JOBS',
    localFree: true,
    icon: Target,
    prompt: '帮我从本地岗位库里挑出最值得优先投递的 3 个岗位，结合我的简历说明原因和需要注意的风险。',
  },
  {
    label: '帮我改简历',
    sceneHint: 'TAILOR_RESUME',
    localFree: false,
    icon: Wand2,
    prompt: '请先阅读我的当前简历，告诉我最值得优化的 3 处重点，或者结合我的高分岗位帮我定改简历方向。',
  },
  {
    label: '准备面试',
    sceneHint: 'INTERVIEW_PREP',
    localFree: false,
    icon: ClipboardCheck,
    prompt: '请结合我的简历、已确认经历和最近的求职进展，帮我梳理最可能被问到的高频面试追问与回答思路。',
  },
  {
    label: '求职复盘',
    sceneHint: 'REVIEW_PROGRESS',
    localFree: false,
    icon: TrendingUp,
    prompt: '帮我看看最近的求职方向、岗位行情和投递进展，指出最值得调整的下一步行动。',
  },
] as const

const DEFAULT_EMBEDDED_PROMPTS: QuickPromptOption[] = [
  {
    label: '帮我挑 3 个最值得先投的岗位',
    prompt: '帮我从本地岗位库里挑出最值得优先投递的 3 个岗位，结合我的简历说明原因和需要注意的风险。',
    sceneHint: 'RECOMMEND_JOBS',
  },
  {
    label: '结合我的简历与进展，做一次求职复盘',
    prompt: '请按找岗、投递、沟通、面试四个阶段帮我复盘最近 30 天的求职进展，区分我的主动筛选与企业反馈，并给出最优先的 2 条调整建议。',
    sceneHint: 'REVIEW_PROGRESS',
  },
  {
    label: '帮我准备下一场高频面试追问',
    prompt: '请结合我的简历、已确认经历和最近的求职进展，帮我梳理最可能被问到的高频面试追问与值得向 HR 核实的问题。',
    sceneHint: 'INTERVIEW_PREP',
  },
]

type AdvisorChatCoreProps = {
  mode: 'full' | 'embedded'
  onOpenProfile?: () => void
  onNavigateLink?: () => void
  allowClearContext?: boolean
  scrollAutoTrigger?: string | null
}

/**
 * 择栖参谋统一对话核心：
 * - mode="full"：完整工作台（/assistant），包含瓷感欢迎画布、置顶最优先待办、单排技能胶囊与滚动情报带；
 * - mode="embedded"：紧凑嵌入式画布（全局右侧抽屉 / 岗位详情抽屉同容器视图），自动呈现绑定对象与场景快捷问。
 * 两种模式 100% 共享 AdvisorSessionProvider 的单一状态、流式请求、附件与草稿。
 */
export function AdvisorChatCore({
  mode,
  onOpenProfile,
  onNavigateLink,
  allowClearContext = true,
  scrollAutoTrigger,
}: AdvisorChatCoreProps) {
  const reducedMotion = useReducedMotion()
  const {
    brief,
    loadingBrief,
    tracks,
    activeSupportsVision,
    setActiveSupportsVision,
    sessionId,
    messages,
    proposalsById,
    context,
    setContext,
    clearContext,
    switchContextScope,
    draft,
    setDraft,
    attachments,
    setAttachments,
    uploadingAttachment,
    enablingAgent,
    streaming,
    streamText,
    streamTraces,
    streamCards,
    error,
    setError,
    enableAdvisorNow,
    handleIncomingFiles,
    sendMessage,
    cancelStreaming,
    updateProposal,
    setActiveModelName,
    closeDrawer,
  } = useAdvisorSession()

  const [dragActive, setDragActive] = useState(false)
  const bottomRef = useRef<HTMLDivElement>(null)
  const inputRef = useRef<HTMLTextAreaElement>(null)
  const fileInputRef = useRef<HTMLInputElement>(null)
  const dragDepthRef = useRef(0)
  const scrollBehaviorRef = useRef<'smooth' | 'auto'>('smooth')

  useEffect(() => {
    if (scrollAutoTrigger !== undefined) {
      scrollBehaviorRef.current = 'auto'
    }
  }, [scrollAutoTrigger])

  useEffect(() => {
    if (messages.length > 0 || streaming) {
      const behavior = scrollBehaviorRef.current
      scrollBehaviorRef.current = 'smooth'
      bottomRef.current?.scrollIntoView({ behavior, block: 'end' })
    }
  }, [messages.length, streamText, streamCards.length, streaming])

  function handlePaste(e: React.ClipboardEvent<HTMLTextAreaElement>) {
    const dt = e.clipboardData
    if (!dt) return
    const files: File[] = []
    if (dt.items && dt.items.length > 0) {
      for (let i = 0; i < dt.items.length; i++) {
        const item = dt.items[i]
        if (item.kind === 'file') {
          const f = item.getAsFile()
          if (f) files.push(f)
        }
      }
    } else if (dt.files && dt.files.length > 0) {
      for (let i = 0; i < dt.files.length; i++) files.push(dt.files[i])
    }
    if (files.length === 0) return
    const plainText = dt.getData('text/plain')
    if (!plainText || !plainText.trim()) {
      e.preventDefault()
    }
    void handleIncomingFiles(files).then(added => {
      if (added) inputRef.current?.focus()
    })
  }

  function handleDragEnter(e: React.DragEvent<HTMLDivElement>) {
    if (!e.dataTransfer?.types?.includes('Files')) return
    e.preventDefault()
    dragDepthRef.current += 1
    setDragActive(true)
  }

  function handleDragOver(e: React.DragEvent<HTMLDivElement>) {
    if (!e.dataTransfer?.types?.includes('Files')) return
    e.preventDefault()
    e.dataTransfer.dropEffect = 'copy'
  }

  function handleDragLeave(e: React.DragEvent<HTMLDivElement>) {
    if (!e.dataTransfer?.types?.includes('Files')) return
    e.preventDefault()
    dragDepthRef.current = Math.max(0, dragDepthRef.current - 1)
    if (dragDepthRef.current === 0) setDragActive(false)
  }

  function handleDrop(e: React.DragEvent<HTMLDivElement>) {
    if (!e.dataTransfer?.types?.includes('Files')) return
    e.preventDefault()
    dragDepthRef.current = 0
    setDragActive(false)
    const dropped = Array.from(e.dataTransfer.files || [])
    if (dropped.length > 0) {
      void handleIncomingFiles(dropped).then(added => {
        if (added) inputRef.current?.focus()
      })
    }
  }

  const inConversation = messages.length > 0 || streaming
  const advisorDisabled = Boolean(brief && brief.agentEnabled === false)
  const showZeroKeyPill = Boolean(brief && !brief.aiConfigured)
  const activeSessionTitle = brief?.recentSessions?.find(s => s.id === sessionId)?.title || ''
  const isEmbedded = mode === 'embedded'
  const effectiveNavigateLink = onNavigateLink ?? (isEmbedded ? closeDrawer : undefined)
  const showContextChipInConsole = Boolean(context && (!isEmbedded || context.questionId))

  const consoleEl = (
    <form
      className={
        'rounded-[20px] border transition-all ' +
        (inConversation || isEmbedded
          ? 'border-border bg-background/65 dark:bg-background/70 p-2.5 sm:p-3 shadow-[0_2px_12px_rgba(15,23,42,0.04)] dark:shadow-[0_4px_18px_rgba(0,0,0,0.28)] '
          : 'border-border/90 bg-card p-3.5 sm:p-4 shadow-[0_2px_6px_rgba(15,23,42,0.035),0_16px_38px_-14px_rgba(15,23,42,0.12)] dark:shadow-[0_14px_36px_-10px_rgba(0,0,0,0.45)] ring-1 ring-inset ring-white/70 dark:ring-white/[0.04] ') +
        'focus-within:border-primary/55 focus-within:bg-card focus-within:ring-4 focus-within:ring-primary/[0.09]'
      }
      onSubmit={e => { e.preventDefault(); void sendMessage() }}
    >
      {(showContextChipInConsole || attachments.length > 0 || uploadingAttachment) && (
        <div className="mb-2 space-y-1.5 px-1">
          <div className="flex flex-wrap items-center gap-2">
            {showContextChipInConsole && context && (
              <span className="privacy-mask inline-flex items-center gap-1.5 rounded-full border border-primary/20 bg-primary/10 px-2.5 py-0.5 text-xs font-medium text-primary">
                已关联：{context.label}
                {allowClearContext && (
                  <button type="button" aria-label="移除关联上下文" onClick={clearContext} className="hover:opacity-70 cursor-pointer">
                    <X size={12} />
                  </button>
                )}
              </span>
            )}
            {attachments.map(att => (
              att.kind === 'IMAGE' ? (
                <div
                  key={att.id}
                  title={att.name}
                  className="group relative flex items-center gap-2 rounded-xl border border-border bg-muted/35 p-1 pr-2.5"
                >
                  <img
                    src={att.dataUrl}
                    alt={att.name}
                    className="privacy-mask h-10 w-10 rounded-lg object-cover border border-border/60"
                  />
                  <div className="min-w-0 max-w-[140px]">
                    <p className="privacy-mask truncate text-[11.5px] font-medium text-foreground">{att.name}</p>
                    <p className="text-[10.5px] text-muted-foreground">待发送截图</p>
                  </div>
                  <button
                    type="button"
                    aria-label={`移除截图 ${att.name}`}
                    onClick={() => setAttachments(prev => prev.filter(x => x.id !== att.id))}
                    className="ml-0.5 flex h-5 w-5 items-center justify-center rounded-full text-muted-foreground transition-colors hover:bg-muted hover:text-foreground cursor-pointer"
                  >
                    <X size={12} />
                  </button>
                </div>
              ) : (
                <span
                  key={att.id}
                  title={att.warnings.length > 0 ? att.warnings.join('；') : `${att.name}（已脱敏 ${att.charCount} 字）`}
                  className="inline-flex items-center gap-1.5 rounded-xl border border-border bg-muted/40 px-2.5 py-1.5 text-xs text-foreground"
                >
                  <FileText size={13.5} className="shrink-0 text-primary" />
                  <span className="privacy-mask max-w-[170px] truncate font-medium">{att.name}</span>
                  <span className="text-[11px] tabular-nums text-muted-foreground">
                    {att.charCount.toLocaleString()} 字 · 已脱敏
                  </span>
                  <button
                    type="button"
                    aria-label={`移除文档 ${att.name}`}
                    onClick={() => setAttachments(prev => prev.filter(x => x.id !== att.id))}
                    className="ml-0.5 rounded-full p-0.5 text-muted-foreground transition-colors hover:bg-muted hover:text-foreground cursor-pointer"
                  >
                    <X size={12} />
                  </button>
                </span>
              )
            ))}
            {uploadingAttachment && (
              <span className="inline-flex items-center gap-1.5 rounded-xl border border-primary/20 bg-primary/[0.06] px-2.5 py-1.5 text-xs text-primary">
                <Loader2 size={13} className="animate-spin" />
                正在本地解析并脱敏文档…
              </span>
            )}
          </div>
          {attachments.some(a => a.kind === 'IMAGE') && (
            activeSupportsVision === false ? (
              <p className="rounded-lg border border-amber-500/30 bg-amber-500/[0.07] px-2.5 py-1.5 text-[11px] text-amber-800 dark:text-amber-300">
                当前所选模型未开启识图能力，发送前请点击下方模型切换器选择带「识图」标的模型（截图仅本次对话使用且无法自动打码，请确认不含手机号、身份证等隐私）。
              </p>
            ) : (
              <p className="text-[11px] text-muted-foreground">
                提示：截图仅用于本次对话（不写入简历库、不保存原图），无法自动打码，发送前请确认不含手机号、身份证等隐私。
              </p>
            )
          )}
          {attachments.some(a => a.kind === 'DOCUMENT') && !attachments.some(a => a.kind === 'IMAGE') && (
            <p className="text-[11px] text-muted-foreground">
              附带文档已本机脱敏，仅作本次对话参考，不会自动写入简历库（长期保存与反复定制请上传至「简历中心」）。
            </p>
          )}
        </div>
      )}

      <textarea
        ref={inputRef}
        rows={inConversation || isEmbedded ? 2 : 3}
        maxLength={2000}
        aria-label="向择栖参谋提问"
        placeholder={
          isEmbedded
            ? '输入问题，或 Ctrl+V 直接粘贴 HR 聊天截图 / Offer…'
            : '直接交代求职任务，或粘贴截图 / 拖入 PDF、Word 文档（仅本次对话参考，不写入简历库）…'
        }
        className="privacy-mask max-h-36 min-h-[44px] w-full resize-none bg-transparent px-1.5 py-1 text-[14px] leading-6 text-foreground outline-none placeholder:text-muted-foreground/80"
        value={draft}
        onChange={e => setDraft(e.target.value)}
        onPaste={handlePaste}
        onKeyDown={e => {
          if (isImeSafeEnter(e) && !e.shiftKey) {
            e.preventDefault()
            void sendMessage()
          }
        }}
      />

      <input
        ref={fileInputRef}
        type="file"
        multiple
        accept={ACCEPTED_CHAT_FILE_TYPES}
        className="hidden"
        aria-label="选择截图或文档附件"
        onChange={e => {
          const picked = Array.from(e.target.files || [])
          e.target.value = ''
          if (picked.length > 0) {
            void handleIncomingFiles(picked).then(added => {
              if (added) inputRef.current?.focus()
            })
          }
        }}
      />

      <div className="mt-2 flex flex-wrap items-center justify-between gap-2 border-t border-border/60 pt-2">
        <div className="flex flex-wrap items-center gap-1.5 sm:gap-2">
          <AdvisorContextPicker
            disabled={streaming}
            onSelect={picked => {
              switchContextScope(picked)
              inputRef.current?.focus()
            }}
          />

          <button
            type="button"
            disabled={streaming || uploadingAttachment}
            onClick={() => fileInputRef.current?.click()}
            title="附带截图（Ctrl+V 粘贴或拖拽）或 PDF / Word / TXT 文档，仅本次对话参考，不写入简历库"
            className="inline-flex h-8 items-center gap-1.5 rounded-full border border-border/80 bg-card px-2.5 text-xs text-muted-foreground transition-colors hover:border-primary/40 hover:text-foreground disabled:opacity-50 cursor-pointer"
          >
            <ImagePlus size={13.5} className="shrink-0" />
            <span>传图/文件</span>
          </button>

          {showZeroKeyPill ? (
            <div className="inline-flex h-8 items-center gap-1.5 rounded-full border border-border/80 bg-card px-2.5 text-[11px] text-muted-foreground">
              <span className="h-1.5 w-1.5 rounded-full bg-muted-foreground/60" />
              <span>{isEmbedded ? '本机模式' : '当前为本机免费模式'}</span>
              <Link href="/env-config?tab=ai" prefetch={false} className="inline-flex items-center gap-0.5 font-medium text-primary hover:underline">
                开启 AI 能力 <ArrowUpRight size={11} />
              </Link>
            </div>
          ) : brief?.aiConfigured ? (
            <AdvisorModelPicker
              activeModelName={brief.activeModelName}
              disabled={streaming}
              onModelChanged={setActiveModelName}
              onVisionSupportChange={setActiveSupportsVision}
            />
          ) : null}
        </div>

        <div className="flex items-center gap-2">
          {streaming ? (
            <Button
              type="button"
              size="sm"
              variant="outline"
              className="h-8 rounded-full px-3 text-xs gap-1.5"
              onClick={cancelStreaming}
            >
              <Square size={11} />停止
            </Button>
          ) : (
            <Button
              type="submit"
              size="icon"
              aria-label="发送"
              disabled={(!draft.trim() && attachments.length === 0) || uploadingAttachment}
              className="h-8 w-8 sm:h-9 sm:w-9 rounded-full shadow-xs transition-transform active:scale-95"
            >
              <ArrowUp size={15} />
            </Button>
          )}
        </div>
      </div>
    </form>
  )

  const messageStreamEl = (
    <div className={isEmbedded ? 'space-y-4 pb-4' : 'mx-auto max-w-3xl space-y-6 pb-8'}>
      {messages.map(msg => {
        const userAttItems = msg.role === 'user'
          ? (msg.cards || [])
              .filter(c => c.type === 'USER_ATTACHMENTS')
              .flatMap(c => Array.isArray(c.payload?.items) ? (c.payload.items as Array<{ kind?: string; name?: string; charCount?: number; previewUrl?: string }>) : [])
          : []
        return (
          <div key={msg.id} className={msg.role === 'user' ? 'flex justify-end' : 'flex items-start gap-2.5 sm:gap-3'}>
            {msg.role === 'user' ? (
              <div className={`${isEmbedded ? 'max-w-[88%] px-3.5 py-2 text-[13.5px]' : 'max-w-[82%] px-4 py-2.5 text-[14px]'} space-y-2 rounded-2xl rounded-tr-sm border border-primary/20 bg-primary/[0.09] leading-6 text-foreground`}>
                {userAttItems.length > 0 && (
                  <div className="flex flex-wrap items-center gap-2">
                    {userAttItems.map((att, idx) => (
                      att.kind === 'IMAGE' ? (
                        att.previewUrl ? (
                          <div key={idx} className="overflow-hidden rounded-xl border border-primary/20 bg-card/90">
                            <img
                              src={att.previewUrl}
                              alt={att.name || '截图'}
                              className="privacy-mask max-h-32 max-w-[180px] object-cover"
                            />
                          </div>
                        ) : (
                          <span key={idx} className="inline-flex items-center gap-1.5 rounded-lg border border-primary/20 bg-card/85 px-2.5 py-1 text-xs text-foreground">
                            <ImageIcon size={13} className="shrink-0 text-primary" />
                            <span className="privacy-mask max-w-[180px] truncate">{att.name || '截图'}</span>
                          </span>
                        )
                      ) : (
                        <span key={idx} className="inline-flex items-center gap-1.5 rounded-lg border border-primary/20 bg-card/85 px-2.5 py-1 text-xs text-foreground">
                          <FileText size={13} className="shrink-0 text-primary" />
                          <span className="privacy-mask max-w-[180px] truncate">{att.name || '文档'}</span>
                          {att.charCount ? (
                            <span className="text-[11px] tabular-nums text-muted-foreground">{att.charCount.toLocaleString()} 字</span>
                          ) : null}
                        </span>
                      )
                    ))}
                  </div>
                )}
                <div className="privacy-mask whitespace-pre-wrap break-words">{msg.content}</div>
              </div>
            ) : (
              <>
                <span className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-xl border border-primary/20 bg-primary/10 text-primary">
                  <Sparkles size={14} />
                </span>
                <div className="min-w-0 flex-1 space-y-2.5">
                  <AdvisorStepTimeline traces={msg.traces} />
                  {msg.content && (
                    <div className={`rounded-2xl border border-border/80 bg-muted/25 ${isEmbedded ? 'px-4 py-3' : 'px-5 py-4'}`}>
                      <AdvisorMarkdown content={msg.content} />
                    </div>
                  )}
                  <AdvisorCardList
                    cards={msg.cards}
                    proposalsById={proposalsById}
                    tracks={tracks}
                    zeroKeyMode={msg.tierUsed === 'ZERO_KEY'}
                    onTailorJob={(promptText, ctx) => void sendMessage(promptText, ctx)}
                    onReplyPrompt={(prefix, ctx) => {
                      setDraft(prefix)
                      if (ctx) setContext(ctx)
                      inputRef.current?.focus()
                    }}
                    onProposalUpdated={updateProposal}
                    onNavigateLink={effectiveNavigateLink}
                  />
                  {msg.modelUsed && (
                    <div className="flex items-center gap-1.5 px-1 text-[10.5px] text-muted-foreground/80">
                      <FileText size={11} />
                      <span>{msg.modelUsed} · 仅依据本机真实资料生成</span>
                    </div>
                  )}
                </div>
              </>
            )}
          </div>
        )
      })}

      {streaming && (
        <div className="flex items-start gap-2.5 sm:gap-3">
          <span className="mt-0.5 flex h-7 w-7 shrink-0 items-center justify-center rounded-xl border border-primary/20 bg-primary/10 text-primary">
            <Sparkles size={14} />
          </span>
          <div className="min-w-0 flex-1 space-y-2.5">
            <AdvisorStepTimeline traces={streamTraces} streaming hasStreamText={Boolean(streamText)} />
            {streamText && (
              <div className={`rounded-2xl border border-border/80 bg-muted/25 ${isEmbedded ? 'px-4 py-3' : 'px-5 py-4'}`}>
                <AdvisorMarkdown content={streamText} />
              </div>
            )}
            <AdvisorCardList
              cards={streamCards}
              proposalsById={proposalsById}
              tracks={tracks}
              zeroKeyMode={showZeroKeyPill}
              onTailorJob={(promptText, ctx) => void sendMessage(promptText, ctx)}
              onReplyPrompt={(prefix, ctx) => {
                setDraft(prefix)
                if (ctx) setContext(ctx)
                inputRef.current?.focus()
              }}
              onProposalUpdated={updateProposal}
              onNavigateLink={effectiveNavigateLink}
            />
          </div>
        </div>
      )}
      <div ref={bottomRef} />
    </div>
  )

  const dragOverlay = dragActive && !advisorDisabled ? (
    <div className="pointer-events-none absolute inset-3 z-30 flex flex-col items-center justify-center gap-2.5 rounded-2xl border-2 border-dashed border-primary/60 bg-card/92 backdrop-blur-[2px] text-center shadow-sm px-4">
      <span className="flex h-11 w-11 items-center justify-center rounded-2xl bg-primary/12 text-primary">
        <Upload size={20} />
      </span>
      <p className="text-sm font-semibold text-foreground">松开即可附带截图或文档</p>
      <p className="text-xs text-muted-foreground">
        支持 PNG / JPG / WebP 截图及 PDF / Word (.docx) / TXT 文档（自动本机脱敏，仅本次对话参考，不写入简历库）
      </p>
    </div>
  ) : null

  if (isEmbedded) {
    const embeddedPrompts = (context?.quickPrompts && context.quickPrompts.length > 0)
      ? context.quickPrompts
      : DEFAULT_EMBEDDED_PROMPTS

    return (
      <div
        onDragEnter={advisorDisabled ? undefined : handleDragEnter}
        onDragOver={advisorDisabled ? undefined : handleDragOver}
        onDragLeave={advisorDisabled ? undefined : handleDragLeave}
        onDrop={advisorDisabled ? undefined : handleDrop}
        className="relative flex min-h-0 flex-1 flex-col overflow-hidden bg-card"
      >
        {dragOverlay}

        {advisorDisabled ? (
          <div className="flex flex-1 flex-col items-center justify-center gap-3 px-6 text-center">
            <div className="flex h-11 w-11 items-center justify-center rounded-2xl border border-border bg-muted/50 text-muted-foreground">
              <Sparkles size={18} />
            </div>
            <div className="space-y-1">
              <h3 className="text-sm font-semibold text-foreground">择栖参谋已在设置中关闭</h3>
              <p className="text-xs leading-5 text-muted-foreground">
                开启后可随时结合当前岗位、公司或简历直接问答。
              </p>
            </div>
            <Button size="sm" disabled={enablingAgent} onClick={() => void enableAdvisorNow()}>
              {enablingAgent ? '开启中…' : '重新开启择栖参谋'}
            </Button>
          </div>
        ) : (
          <>
            {/* 绑定对象锚点条：让用户一眼看清参谋当前在围绕哪个岗位 / 公司 / 简历工作，绝不串岗 */}
            {context && (
              <div className="shrink-0 border-b border-border/70 bg-muted/30 px-4 py-2.5">
                <div className="flex items-start justify-between gap-2">
                  <div className="min-w-0 space-y-0.5">
                    <p className="privacy-mask truncate text-[13px] font-semibold text-foreground">
                      {context.label}
                    </p>
                    {context.subtitle && (
                      <p className="privacy-mask truncate text-[11.5px] text-muted-foreground">
                        {context.subtitle}
                      </p>
                    )}
                  </div>
                  {allowClearContext && (
                    <button
                      type="button"
                      aria-label="取消关联当前对象"
                      onClick={clearContext}
                      className="shrink-0 rounded-md p-1 text-muted-foreground hover:bg-muted hover:text-foreground cursor-pointer"
                    >
                      <X size={13} />
                    </button>
                  )}
                </div>
              </div>
            )}

            {/* 主内容区：无消息时展示场景快捷问；有消息时展示完整对话流 */}
            <div className="min-h-0 flex-1 overflow-y-auto px-4 pt-3.5 pb-3">
              {!inConversation ? (
                <div className="space-y-3.5 py-2">
                  <div className="space-y-1">
                    <p className="text-xs font-medium text-muted-foreground">
                      {context ? '你可以直接问参谋：' : '随时问择栖参谋：'}
                    </p>
                    <div className="space-y-2">
                      {embeddedPrompts.map(item => (
                        <button
                          key={item.label}
                          type="button"
                          onClick={() => void sendMessage(
                            item.prompt,
                            item.sceneHint
                              ? { ...(context ?? { label: item.label }), sceneHint: item.sceneHint }
                              : undefined
                          )}
                          className="flex w-full items-center justify-between gap-2 rounded-xl border border-border/80 bg-muted/20 px-3.5 py-2.5 text-left text-[13px] text-foreground transition-colors hover:border-primary/45 hover:bg-primary/[0.04] hover:text-primary cursor-pointer"
                        >
                          <span className="leading-5">{item.label}</span>
                          <ArrowUpRight size={14} className="shrink-0 text-muted-foreground" />
                        </button>
                      ))}
                    </div>
                  </div>
                  <p className="rounded-xl border border-border/60 bg-muted/20 px-3 py-2 text-[11.5px] leading-5 text-muted-foreground">
                    小贴士：在下方输入框直接 <span className="font-medium text-foreground">Ctrl + V</span> 粘贴 HR 聊天截图，参谋可提炼作息、试用期、年终奖等一手条款，经你确认后记入岗位档案。
                  </p>
                </div>
              ) : (
                messageStreamEl
              )}
            </div>

            {/* 底部固定输入框 */}
            <div className="shrink-0 border-t border-border/60 bg-card px-4 py-3 space-y-2">
              {error && (
                <div role="alert" className="privacy-mask flex items-center justify-between gap-2 rounded-xl border border-amber-500/30 bg-amber-500/[0.06] px-3 py-1.5 text-xs text-amber-800 dark:text-amber-300">
                  <span>{error}</span>
                  <button type="button" onClick={() => setError('')} aria-label="关闭提示"><X size={13} /></button>
                </div>
              )}
              {consoleEl}
            </div>
          </>
        )}
      </div>
    )
  }

  /* ==================== mode="full"（完整工作台 /assistant） ==================== */
  return (
    <div
      onDragEnter={advisorDisabled ? undefined : handleDragEnter}
      onDragOver={advisorDisabled ? undefined : handleDragOver}
      onDragLeave={advisorDisabled ? undefined : handleDragLeave}
      onDrop={advisorDisabled ? undefined : handleDrop}
      className="relative flex min-h-0 flex-1 flex-col overflow-hidden rounded-[22px] border border-border/85 bg-card shadow-[0_2px_12px_rgba(15,23,42,0.035),0_12px_32px_rgba(15,23,42,0.03)] dark:shadow-[0_12px_36px_rgba(0,0,0,0.28)]"
    >
      {dragOverlay}

      {!inConversation && !advisorDisabled && (
        <>
          <div
            aria-hidden="true"
            className="pointer-events-none absolute inset-0 bg-gradient-to-b from-muted/35 via-muted/20 to-muted/45 dark:from-background/50 dark:via-card dark:to-background/45"
          />
          <div
            aria-hidden="true"
            className="pointer-events-none absolute inset-0"
            style={{
              backgroundImage:
                'radial-gradient(66% 48% at 50% 6%, hsl(var(--primary) / 0.115), transparent 72%), ' +
                'radial-gradient(42% 36% at 50% 56%, hsl(var(--primary) / 0.055), transparent 76%)',
            }}
          />
          <div
            aria-hidden="true"
            className="pointer-events-none absolute inset-0"
            style={{
              backgroundImage: 'radial-gradient(hsl(var(--foreground) / 0.065) 1px, transparent 1px)',
              backgroundSize: '24px 24px',
              maskImage: 'radial-gradient(64% 56% at 50% 42%, black 18%, transparent 78%)',
              WebkitMaskImage: 'radial-gradient(64% 56% at 50% 42%, black 18%, transparent 78%)',
            }}
          />
        </>
      )}

      {advisorDisabled ? (
        <div className="relative z-10 flex flex-1 flex-col items-center justify-center gap-4 px-6 text-center">
          <div className="flex h-12 w-12 items-center justify-center rounded-2xl border border-border bg-muted/50 text-muted-foreground">
            <Sparkles size={20} />
          </div>
          <div className="max-w-md space-y-1.5">
            <h2 className="text-base font-semibold text-foreground">择栖参谋已在设置中关闭</h2>
            <p className="text-xs leading-6 text-muted-foreground">
              已从左侧导航栏隐藏且不会外发任何模型请求。你可以随时在此重新开启，或切到上方「我的资料」管理本机职业档案。
            </p>
          </div>
          <div className="flex flex-wrap items-center justify-center gap-2">
            <Button size="sm" disabled={enablingAgent} onClick={() => void enableAdvisorNow()}>
              {enablingAgent ? '开启中…' : '重新开启择栖参谋'}
            </Button>
            {onOpenProfile && (
              <Button size="sm" variant="outline" onClick={onOpenProfile}>
                查看我的资料
              </Button>
            )}
          </div>
        </div>
      ) : !inConversation ? (
        <div className="relative z-10 min-h-0 flex-1 overflow-y-auto px-5 sm:px-8">
          {loadingBrief && !brief ? (
            <div className="flex h-full items-center justify-center text-sm text-muted-foreground">
              正在整理你的求职进展…
            </div>
          ) : (() => {
            const onboardingHl = brief?.highlights?.find(h => h.kind === 'ONBOARDING')
            const exploreHl = brief?.highlights?.find(h => h.kind === 'EXPLORE')
            const interviewProg = brief?.recentProgress?.find(p => p.kind === 'INTERVIEW')
            const draftProg = brief?.recentProgress?.find(p => p.kind === 'DRAFT_PENDING')

            const pinnedAction = onboardingHl
              ? {
                  tag: '第一步',
                  title: onboardingHl.title,
                  detail: onboardingHl.detail,
                  actionLabel: onboardingHl.actionLabel,
                  href: onboardingHl.href || '/resumes',
                  privacyMask: false,
                  onAction: undefined as (() => void) | undefined,
                }
              : interviewProg
                ? {
                    tag: '即将面试',
                    title: `${interviewProg.company}${interviewProg.title ? ` · ${interviewProg.title}` : ''}`,
                    detail: interviewProg.summary,
                    actionLabel: interviewProg.actionLabel,
                    href: interviewProg.actionType === 'CHAT_PROMPT' ? null : (interviewProg.href || '/offers'),
                    privacyMask: true,
                    onAction: interviewProg.actionType === 'CHAT_PROMPT' && interviewProg.promptText
                      ? () => void sendMessage(interviewProg.promptText!, {
                          label: `${interviewProg.company} · ${interviewProg.title}`,
                          platform: interviewProg.platform || undefined,
                          jobId: interviewProg.jobId || undefined,
                          trackId: interviewProg.trackId || undefined,
                          sceneHint: 'INTERVIEW_PREP',
                        })
                      : undefined,
                  }
                : draftProg
                  ? {
                      tag: '待采纳草稿',
                      title: `${draftProg.company}${draftProg.title ? ` · ${draftProg.title}` : ''}`,
                      detail: draftProg.summary,
                      actionLabel: draftProg.actionLabel,
                      href: draftProg.href || '/resumes?tab=tailored',
                      privacyMask: true,
                      onAction: undefined as (() => void) | undefined,
                    }
                  : exploreHl
                    ? {
                        tag: '下一步',
                        title: exploreHl.title,
                        detail: exploreHl.detail,
                        actionLabel: exploreHl.actionLabel,
                        href: exploreHl.href || '/preferences',
                        privacyMask: false,
                        onAction: undefined as (() => void) | undefined,
                      }
                    : null

            return (
              <div className="mx-auto flex min-h-full max-w-[700px] flex-col justify-center py-8">
                <motion.div
                  initial={reducedMotion ? false : { opacity: 0, y: 10 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.28, ease: 'easeOut' }}
                  className="mb-6 text-center"
                >
                  <div className="relative mx-auto mb-3.5 flex h-11 w-11 items-center justify-center">
                    <span className="relative flex h-11 w-11 items-center justify-center rounded-2xl border border-primary/25 bg-primary/10 text-primary shadow-xs">
                      <Sparkles size={20} />
                    </span>
                  </div>
                  <h2 className="text-2xl font-semibold tracking-tight text-foreground sm:text-[26px]">
                    {onboardingHl
                      ? `${brief?.greeting || '你好'}，先上传第一份简历开始吧`
                      : `${brief?.greeting || '你好'}，今天想先解决哪件事？`}
                  </h2>
                </motion.div>

                {pinnedAction && (
                  <motion.div
                    initial={reducedMotion ? false : { opacity: 0, y: 8 }}
                    animate={{ opacity: 1, y: 0 }}
                    transition={{ duration: 0.24, ease: 'easeOut' }}
                    aria-label="当前最优先行动"
                    className="mb-4 flex flex-wrap items-center justify-between gap-3 rounded-2xl border border-primary/25 bg-card/95 px-4 py-3 shadow-xs"
                  >
                    <div className="min-w-0 flex-1 space-y-0.5">
                      <div className="flex flex-wrap items-center gap-2">
                        <span className="rounded-full bg-primary/12 px-2 py-0.5 text-[11px] font-semibold text-primary">
                          {pinnedAction.tag}
                        </span>
                        <span className={`truncate text-sm font-semibold text-foreground ${pinnedAction.privacyMask ? 'privacy-mask' : ''}`}>
                          {pinnedAction.title}
                        </span>
                      </div>
                      <p className={`text-xs leading-5 text-muted-foreground ${pinnedAction.privacyMask ? 'privacy-mask' : ''}`}>
                        {pinnedAction.detail}
                      </p>
                    </div>
                    {pinnedAction.onAction ? (
                      <Button type="button" size="sm" className="h-8 shrink-0 rounded-full px-3.5 text-xs" onClick={pinnedAction.onAction}>
                        {pinnedAction.actionLabel}
                      </Button>
                    ) : pinnedAction.href ? (
                      <Button size="sm" asChild className="h-8 shrink-0 rounded-full px-3.5 text-xs">
                        <Link href={pinnedAction.href} prefetch={false}>
                          {pinnedAction.actionLabel} <ArrowUpRight size={13} />
                        </Link>
                      </Button>
                    ) : null}
                  </motion.div>
                )}

                {error && (
                  <div role="alert" className="privacy-mask mb-3 flex items-center justify-between gap-2 rounded-xl border border-amber-500/30 bg-amber-500/[0.06] px-4 py-2 text-xs text-amber-800 dark:text-amber-300">
                    <span>{error}</span>
                    <button type="button" onClick={() => setError('')} aria-label="关闭提示"><X size={14} /></button>
                  </div>
                )}

                <motion.div
                  initial={reducedMotion ? false : { opacity: 0, y: 12 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.3, delay: 0.05, ease: 'easeOut' }}
                >
                  {consoleEl}
                </motion.div>

                <motion.div
                  initial={reducedMotion ? false : { opacity: 0, y: 10 }}
                  animate={{ opacity: 1, y: 0 }}
                  transition={{ duration: 0.3, delay: 0.1, ease: 'easeOut' }}
                  className="mt-4 flex flex-wrap items-center justify-center gap-2"
                >
                  {SKILL_PILLS.map(skill => {
                    const Icon = skill.icon
                    const needsAi = showZeroKeyPill && !skill.localFree
                    return (
                      <button
                        key={skill.label}
                        type="button"
                        title={needsAi ? '该功能需在「设置 → AI 模型」开启 AI 能力后使用' : undefined}
                        onClick={() => void sendMessage(skill.prompt, { label: skill.label, sceneHint: skill.sceneHint })}
                        className={`inline-flex items-center gap-1.5 rounded-full border bg-card/95 px-3.5 py-1.5 text-[13px] font-medium shadow-[0_1px_3px_rgba(15,23,42,0.04)] transition-all duration-200 hover:-translate-y-0.5 hover:border-primary/40 hover:bg-card hover:text-primary hover:shadow-sm cursor-pointer ${
                          needsAi
                            ? 'border-border/60 text-muted-foreground'
                            : 'border-border/80 text-foreground/85'
                        }`}
                      >
                        <Icon size={13.5} className={`shrink-0 ${needsAi ? 'text-muted-foreground/75' : 'text-primary/80'}`} />
                        <span>{skill.label}</span>
                        {skill.localFree && showZeroKeyPill && (
                          <span className="rounded-full bg-primary/10 px-1.5 py-0.2 text-[10px] font-medium text-primary">
                            本机免费
                          </span>
                        )}
                        {needsAi && (
                          <span className="rounded-full bg-muted px-1.5 py-0.2 text-[10px] font-normal text-muted-foreground">
                            需开启 AI
                          </span>
                        )}
                      </button>
                    )
                  })}
                </motion.div>

                {brief && (
                  <motion.div
                    initial={reducedMotion ? false : { opacity: 0 }}
                    animate={{ opacity: 1 }}
                    transition={{ duration: 0.35, delay: 0.15 }}
                  >
                    <AdvisorLiveTicker
                      brief={brief}
                      onSendPrompt={(text, ctx) => void sendMessage(text, ctx)}
                      onOpenProfile={onOpenProfile || (() => {})}
                    />
                  </motion.div>
                )}
              </div>
            )
          })()}
        </div>
      ) : (
        <>
          {activeSessionTitle && (
            <div className="flex shrink-0 items-center justify-between border-b border-border/60 px-5 py-2.5 text-xs text-muted-foreground">
              <span className="privacy-mask truncate font-medium text-foreground">{activeSessionTitle}</span>
              <span className="shrink-0 tabular-nums">{messages.length} 条消息</span>
            </div>
          )}

          <div className="min-h-0 flex-1 overflow-y-auto px-4 sm:px-8 pt-4 pb-4">
            {messageStreamEl}
          </div>

          <div className="shrink-0 border-t border-border/60 bg-card px-4 sm:px-8 py-3">
            <div className="mx-auto max-w-3xl space-y-2">
              {error && (
                <div role="alert" className="privacy-mask flex items-center justify-between gap-2 rounded-xl border border-amber-500/30 bg-amber-500/[0.06] px-4 py-2 text-xs text-amber-800 dark:text-amber-300">
                  <span>{error}</span>
                  <button type="button" onClick={() => setError('')} aria-label="关闭提示"><X size={14} /></button>
                </div>
              )}
              {consoleEl}
            </div>
          </div>
        </>
      )}
    </div>
  )
}
