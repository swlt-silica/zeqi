'use client'

import Link from 'next/link'
import { useEffect, useState } from 'react'
import {
  AlertTriangle, ArrowUpRight, BookmarkCheck, BriefcaseBusiness, Building2, Check,
  ClipboardList, FileEdit, Loader2, PencilLine, RefreshCw, RotateCcw, Search, Send, ShieldAlert, TrendingUp, Wand2,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import { getInterviewRoundMeta } from '@/lib/interview-rounds'
import { getPlatformDescriptor } from '@/lib/platforms'
import { type AgentCard, type ChatContextAttachment, type ProposalDto } from './advisor-types'
import { card, input, secondary } from './career'

const csrfHeaders = { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }

type JobRecItem = {
  platform?: string
  platformLabel?: string
  jobId?: number
  trackId?: number
  title?: string
  company?: string
  salary?: string
  location?: string
  grade?: string
  totalScore?: number
  riskFlags?: string[]
}

type FollowUpQ = {
  id?: string
  question?: string
  reason?: string
  answer?: string
}

type TailorChangeItem = {
  sourceId?: string
  before?: string
  after?: string
  rationale?: string
}

type TrackOption = {
  id: number
  name: string
}

function JobRecommendationsCard({
  payload, onTailorJob, zeroKeyMode = false, onNavigateLink,
}: {
  payload: Record<string, unknown>
  onTailorJob: (prompt: string, ctx: ChatContextAttachment) => void
  zeroKeyMode?: boolean
  onNavigateLink?: () => void
}) {
  const items = Array.isArray(payload.items) ? (payload.items as JobRecItem[]) : []
  if (!items.length) return null

  return (
    <div className={card + ' overflow-hidden border-border/90'}>
      <header className="flex items-center justify-between border-b border-border/70 bg-muted/30 px-4 py-2.5">
        <span className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
          <BriefcaseBusiness size={14} className="text-primary" />
          筛选出的本地候选岗位
        </span>
        <Link href="/explore" prefetch={false} className="inline-flex items-center gap-0.5 text-[11px] text-primary hover:underline">
          查看全部岗位 <ArrowUpRight size={12} />
        </Link>
      </header>
      <div className="divide-y divide-border/70">
        {items.map((job, idx) => {
          const platform = job.platform || 'boss'
          const routeBase = getPlatformDescriptor(platform).routePath
          const href = job.jobId ? `${routeBase}?tab=jobs&jobId=${job.jobId}` : `${routeBase}?tab=jobs`
          const risks = Array.isArray(job.riskFlags) ? job.riskFlags.slice(0, 2) : []
          return (
            <div key={`${platform}-${job.jobId ?? idx}`} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
              <div className="min-w-0 flex-1 space-y-1">
                <div className="flex flex-wrap items-center gap-2">
                  {job.grade && (
                    <span className="rounded bg-primary/12 px-1.5 py-0.5 text-[11px] font-semibold text-primary">
                      {job.grade}
                    </span>
                  )}
                  <span className="privacy-mask truncate text-sm font-medium text-foreground">
                    {job.title || '目标岗位'}
                  </span>
                  {job.salary && (
                    <span className="privacy-mask-strong text-xs font-semibold tabular-nums text-primary">
                      {job.salary}
                    </span>
                  )}
                </div>
                <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                  <span className="privacy-mask">{job.company || '未知公司'}</span>
                  {job.location && <span className="privacy-mask">· {job.location}</span>}
                  {job.platformLabel && <span>· {job.platformLabel}</span>}
                </div>
                {risks.length > 0 && (
                  <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
                    {risks.map(r => (
                      <span key={r} className="privacy-mask inline-flex items-center gap-1 rounded bg-amber-500/12 px-1.5 py-0.5 text-[11px] text-amber-700 dark:text-amber-300">
                        <AlertTriangle size={11} />{r}
                      </span>
                    ))}
                  </div>
                )}
              </div>
              <div className="flex shrink-0 items-center gap-1.5">
                {!zeroKeyMode && job.jobId && (
                  <Button
                    type="button"
                    size="sm"
                    variant="ghost"
                    className={secondary + ' h-7 px-2.5 text-xs'}
                    onClick={() => onTailorJob(
                      `请针对「${job.company || ''} · ${job.title || ''}」帮我生成一份针对性定制简历草稿。`,
                      {
                        label: `${job.company || ''} · ${job.title || ''}`,
                        platform,
                        jobId: job.jobId,
                        trackId: job.trackId,
                        sceneHint: 'TAILOR_RESUME',
                      }
                    )}
                  >
                    <Wand2 size={12} />针对此岗改简历
                  </Button>
                )}
                <Link
                  href={href}
                  prefetch={false}
                  onClick={() => onNavigateLink?.()}
                  className={
                    zeroKeyMode
                      ? secondary + ' inline-flex h-7 items-center gap-0.5 rounded-md px-2.5 text-xs font-medium'
                      : 'inline-flex h-7 items-center gap-0.5 rounded-md px-2 text-xs text-muted-foreground hover:bg-muted hover:text-foreground'
                  }
                >
                  {zeroKeyMode ? '查看岗位与依据' : '详情'} <ArrowUpRight size={12} />
                </Link>
              </div>
            </div>
          )
        })}
      </div>
      {zeroKeyMode && (
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/70 bg-muted/25 px-4 py-2 text-[11.5px] text-muted-foreground">
          <span>当前为本机免费模式，可直接使用现有简历投递或开启 AI 解锁一岗一策改简历。</span>
          <div className="flex items-center gap-3 shrink-0">
            <Link href="/resumes" prefetch={false} className="text-foreground/85 hover:text-primary hover:underline">
              查看我的简历
            </Link>
            <Link href="/env-config?tab=ai" prefetch={false} className="inline-flex items-center gap-0.5 font-medium text-primary hover:underline">
              开启 AI 能力 <ArrowUpRight size={11} />
            </Link>
          </div>
        </div>
      )}
    </div>
  )
}

function TailorCandidateCard({
  payload, onReplyPrompt,
}: {
  payload: Record<string, unknown>
  onReplyPrompt: (text: string, ctx?: ChatContextAttachment) => void
}) {
  const savedId = typeof payload.savedResumeId === 'number' ? payload.savedResumeId : null
  const savedUpdatedAt = typeof payload.savedResumeUpdatedAt === 'string' && payload.savedResumeUpdatedAt ? payload.savedResumeUpdatedAt : undefined
  const sourceResumeId = typeof payload.sourceResumeId === 'number' ? payload.sourceResumeId : undefined
  const platform = typeof payload.targetPlatform === 'string' && payload.targetPlatform ? payload.targetPlatform : undefined
  const jobId = typeof payload.targetJobId === 'number' ? payload.targetJobId : undefined
  const trackId = typeof payload.targetTrackId === 'number' ? payload.targetTrackId : undefined
  const preservedExisting = payload.preservedExisting === true
  const company = String(payload.targetCompanyName || '')
  const title = String(payload.targetJobTitle || '目标岗位')
  const changeSummary = String(payload.changeSummary || '已生成候选定制稿，尚未覆盖你的原简历')
  const preview = String(payload.tailoredMarkdownPreview || '')
  const changes = Array.isArray(payload.changes) ? (payload.changes as TailorChangeItem[]) : []
  const questions = Array.isArray(payload.followUpQuestions) ? (payload.followUpQuestions as FollowUpQ[]) : []
  const warnings = Array.isArray(payload.warnings) ? (payload.warnings as string[]) : []
  const [expanded, setExpanded] = useState(false)

  return (
    <div className={card + ' overflow-hidden border-primary/25'}>
      <header className="flex flex-wrap items-center justify-between gap-2 border-b border-border/70 bg-primary/[0.04] px-4 py-3">
        <div className="min-w-0">
          <div className="flex flex-wrap items-center gap-1.5 text-xs font-semibold text-primary">
            <FileEdit size={14} />
            {preservedExisting ? '已保留当前定制草稿（未覆盖原手改）' : '定制简历草稿已备好（未覆盖原简历）'}
          </div>
          <p className="privacy-mask mt-0.5 text-sm font-medium text-foreground">
            {company ? `${company} · ` : ''}{title}
          </p>
        </div>
        {savedId && (
          <Button size="sm" asChild className="h-8 text-xs">
            <Link href={`/resumes?tab=tailored&resumeId=${savedId}`} prefetch={false}>
              打开对比并采纳 <ArrowUpRight size={13} />
            </Link>
          </Button>
        )}
      </header>
      <div className="space-y-3 px-4 py-3.5 text-xs">
        <p className="privacy-mask text-muted-foreground">{changeSummary}</p>
        {changes.length > 0 && (
          <ul className="space-y-1.5 rounded-xl border border-border/70 bg-muted/25 px-3 py-2.5">
            {changes.slice(0, 4).map((c, idx) => (
              <li key={idx} className="privacy-mask flex items-start gap-1.5 leading-5 text-foreground/90">
                <span className="mt-1.5 h-1.5 w-1.5 shrink-0 rounded-full bg-primary/70" />
                <span className="min-w-0 flex-1">
                  {c.rationale ? <strong className="font-medium text-foreground">{c.rationale}：</strong> : null}
                  {c.after || c.before || ''}
                </span>
              </li>
            ))}
          </ul>
        )}
        {warnings.length > 0 && (
          <div className="privacy-mask rounded-lg bg-amber-500/10 px-3 py-2 text-amber-800 dark:text-amber-300">
            {warnings[0]}
          </div>
        )}
        {questions.length > 0 && (
          <div className="space-y-1.5 rounded-xl bg-muted/45 p-3">
            <div className="font-medium text-foreground">补充以下细节可直接更新当前草稿（点击直接回答）：</div>
            <ul className="space-y-1.5">
              {questions.slice(0, 3).map((q, idx) => (
                <li key={q.id || idx}>
                  {q.answer ? (
                    <div className="privacy-mask rounded-lg bg-card/80 px-2.5 py-1.5 text-xs leading-5 text-muted-foreground">
                      <span className="mr-1.5 rounded bg-emerald-500/15 px-1.5 py-0.5 text-[10.5px] font-medium text-emerald-700 dark:text-emerald-300">
                        已补充
                      </span>
                      {q.question} → {q.answer}
                    </div>
                  ) : (
                    <button
                      type="button"
                      onClick={() => onReplyPrompt(
                        `关于「${q.question}」我的实际情况是：`,
                        savedId ? {
                          label: `补充追问 · ${company ? company + ' · ' : ''}${title}`,
                          platform,
                          jobId,
                          trackId,
                          resumeId: sourceResumeId,
                          workspaceId: savedId,
                          expectedUpdatedAt: savedUpdatedAt,
                          questionId: q.id,
                          sceneHint: 'TAILOR_RESUME',
                        } : undefined
                      )}
                      className="privacy-mask w-full rounded-lg px-2 py-1.5 text-left text-xs leading-5 text-foreground/90 transition-colors hover:bg-card hover:text-primary"
                    >
                      {idx + 1}. {q.question}
                    </button>
                  )}
                </li>
              ))}
            </ul>
          </div>
        )}
        {preview && (
          <div>
            <button
              type="button"
              onClick={() => setExpanded(!expanded)}
              className="text-xs font-medium text-primary hover:underline"
            >
              {expanded ? '收起草稿片段' : '预览草稿正文片段'}
            </button>
            {expanded && (
              <pre className="privacy-mask mt-2 max-h-60 overflow-y-auto whitespace-pre-wrap break-words rounded-xl bg-muted/40 p-3 font-sans text-xs leading-6 text-foreground/90">
                {preview}
              </pre>
            )}
          </div>
        )}
      </div>
    </div>
  )
}

function MemoryProposalCard({
  payload, liveProposal, tracks = [], onProposalUpdated,
}: {
  payload: Record<string, unknown>
  liveProposal?: ProposalDto
  tracks?: TrackOption[]
  onProposalUpdated: (updated: ProposalDto) => void
}) {
  const proposalId = String(payload.proposalId || liveProposal?.id || '')
  const initialStatus = liveProposal?.status || String(payload.status || 'PENDING')
  const inner = (liveProposal?.payload || (payload.payload as Record<string, unknown>) || {})
  const isFact = (liveProposal?.proposalType || String(payload.proposalType || '')) === 'SAVE_CAREER_FACT'

  const [status, setStatus] = useState(initialStatus)
  const [editing, setEditing] = useState(false)
  const [content, setContent] = useState(String(liveProposal?.summary || payload.content || inner.content || ''))
  const [anchor, setAnchor] = useState(String(inner.experienceAnchor || ''))
  const [scope, setScope] = useState(String(inner.reuseScope || 'ALL_RELATED'))
  const [trackId, setTrackId] = useState<string>(
    inner.trackId != null && Number(inner.trackId) > 0 ? String(inner.trackId) : ''
  )
  const [busy, setBusy] = useState(false)
  const [err, setErr] = useState('')

  useEffect(() => {
    if (!liveProposal) return
    setStatus(liveProposal.status)
    const lp = liveProposal.payload || {}
    const nextContent = String(liveProposal.summary || lp.content || '')
    if (nextContent) setContent(nextContent)
    if (typeof lp.experienceAnchor === 'string') setAnchor(lp.experienceAnchor)
    if (typeof lp.reuseScope === 'string' && lp.reuseScope) setScope(lp.reuseScope)
    if (lp.trackId != null && Number(lp.trackId) > 0) setTrackId(String(lp.trackId))
  }, [liveProposal])

  const selectedTrackName = tracks.find(t => String(t.id) === trackId)?.name
  const missingTrackForScope = isFact && scope === 'TRACK_ONLY' && !trackId

  async function act(endpoint: 'confirm' | 'reject' | 'undo') {
    if (!proposalId || busy) return
    if (endpoint === 'confirm' && missingTrackForScope) {
      setErr('选择「仅指定求职方向」时请先选择一个求职方向，或改为其他复用范围。')
      setEditing(true)
      return
    }
    setBusy(true); setErr('')
    try {
      const body = endpoint === 'confirm'
        ? {
            content: content.trim(),
            experienceAnchor: anchor.trim(),
            reuseScope: scope,
            ...(scope === 'TRACK_ONLY' && trackId ? { trackId: Number(trackId) } : {}),
          }
        : {}
      const res = await fetch(`${API_BASE}/api/agent/proposals/${proposalId}/${endpoint}`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify(body),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok) {
        setErr(data.message || '操作失败，请稍后重试')
        return
      }
      setStatus(data.status)
      setEditing(false)
      onProposalUpdated(data as ProposalDto)
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setBusy(false)
    }
  }

  const scopeDisplayLabel = scope === 'PERSONAL_ONLY'
    ? '仅个人记录（不写入简历）'
    : scope === 'TRACK_ONLY'
      ? (selectedTrackName ? `仅限「${selectedTrackName}」方向` : '仅指定求职方向')
      : '所有相关岗位'

  return (
    <div className={card + ' overflow-hidden border-primary/25 bg-card'}>
      <header className="flex items-center justify-between gap-2 border-b border-border/70 bg-primary/[0.04] px-4 py-2.5">
        <span className="flex items-center gap-1.5 text-xs font-semibold text-primary">
          <BookmarkCheck size={14} />
          {isFact ? '这段经历值得保留' : '这条求职偏好值得记住'}
        </span>
        {status === 'APPLIED' && (
          <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[11px] font-medium text-emerald-700 dark:text-emerald-300">
            已记住
          </span>
        )}
        {status === 'REJECTED' && (
          <span className="text-[11px] text-muted-foreground">仅本次使用</span>
        )}
        {status === 'UNDONE' && (
          <span className="text-[11px] text-muted-foreground">已撤销</span>
        )}
      </header>
      <div className="space-y-2.5 px-4 py-3 text-sm">
        {editing ? (
          <div className="space-y-2.5">
            <textarea
              rows={3}
              maxLength={400}
              className={input}
              value={content}
              onChange={e => setContent(e.target.value)}
            />
            {isFact && (
              <div className="space-y-2">
                <div className="grid gap-2 sm:grid-cols-2">
                  <input
                    className={input}
                    maxLength={120}
                    placeholder="所属公司或职位（选填）"
                    value={anchor}
                    onChange={e => setAnchor(e.target.value)}
                  />
                  <select
                    aria-label="补充经历复用范围"
                    className={input}
                    value={scope}
                    onChange={e => {
                      const nextScope = e.target.value
                      setScope(nextScope)
                      if (nextScope === 'TRACK_ONLY' && !trackId && tracks.length === 1) {
                        setTrackId(String(tracks[0].id))
                      }
                    }}
                  >
                    <option value="ALL_RELATED">所有相关岗位可用</option>
                    <option value="TRACK_ONLY">仅指定求职方向可用</option>
                    <option value="PERSONAL_ONLY">仅个人记录，不写入简历</option>
                  </select>
                </div>
                {scope === 'TRACK_ONLY' && (
                  tracks.length > 0 ? (
                    <select
                      aria-label="指定求职方向"
                      className={input + ' privacy-mask'}
                      value={trackId}
                      onChange={e => setTrackId(e.target.value)}
                    >
                      <option value="">请选择具体的求职方向…</option>
                      {tracks.map(t => (
                        <option key={t.id} value={String(t.id)}>{t.name}</option>
                      ))}
                    </select>
                  ) : (
                    <p className="text-xs text-muted-foreground">
                      暂未配置求职方向，请先前往「求职意向」添加方向或改选其他范围。
                    </p>
                  )
                )}
              </div>
            )}
          </div>
        ) : (
          <>
            <p className="privacy-mask leading-6 text-foreground">{content}</p>
            {isFact && (anchor || scope) && (
              <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
                {anchor && <span className="privacy-mask">所属经历：{anchor}</span>}
                <span className="privacy-mask">使用范围：{scopeDisplayLabel}</span>
              </div>
            )}
          </>
        )}

        {err && <p role="alert" className="text-xs text-rose-700 dark:text-rose-400">{err}</p>}

        {status === 'PENDING' && (
          <div className="flex flex-wrap items-center gap-2 pt-1">
            <Button type="button" size="sm" className="h-7 px-3 text-xs" disabled={busy || !content.trim()} onClick={() => void act('confirm')}>
              <Check size={13} />确认记住
            </Button>
            <Button type="button" size="sm" variant="ghost" className={secondary + ' h-7 px-2.5 text-xs'} disabled={busy} onClick={() => setEditing(!editing)}>
              <PencilLine size={12} />{editing ? '完成修改' : '修改'}
            </Button>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2.5 text-xs text-muted-foreground" disabled={busy} onClick={() => void act('reject')}>
              仅本次使用
            </Button>
          </div>
        )}

        {status === 'APPLIED' && (
          <div className="flex items-center justify-between pt-0.5 text-xs text-muted-foreground">
            <span>以后改简历和准备面试时会自动按需参考，也可随时在「我的资料」修改。</span>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2 text-xs text-muted-foreground hover:text-foreground" disabled={busy} onClick={() => void act('undo')}>
              <RotateCcw size={12} />撤销
            </Button>
          </div>
        )}
      </div>
    </div>
  )
}

type IntelCandidateItem = {
  id: string
  label: string
  fieldKey: string
  value: string
  certainty: 'CONFIRMED' | 'TYPICAL' | 'UNCERTAIN' | string
  selected: boolean
}

const CERTAINTY_META: Record<string, { label: string; cls: string }> = {
  CONFIRMED: { label: '明确', cls: 'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300' },
  TYPICAL: { label: '通常情况', cls: 'bg-amber-500/12 text-amber-700 dark:text-amber-300' },
  UNCERTAIN: { label: '待核实', cls: 'bg-muted text-muted-foreground' },
}

function JobIntelProposalCard({
  payload, liveProposal, onProposalUpdated,
}: {
  payload: Record<string, unknown>
  liveProposal?: ProposalDto
  onProposalUpdated: (updated: ProposalDto) => void
}) {
  const proposalId = String(payload.proposalId || liveProposal?.id || '')
  const initialStatus = liveProposal?.status || String(payload.status || 'PENDING')
  const inner = (liveProposal?.payload || (payload.payload as Record<string, unknown>) || {})
  const company = String(inner.companyName || '')
  const jobTitle = String(inner.jobTitle || '')
  const sourceOriginLabel = String(inner.sourceOriginLabel || '一手沟通信息 · 待本人确认')
  const conflictHint = String(inner.conflictHint || '')
  const platform = String(inner.platform || 'boss')
  const jobId = typeof inner.jobId === 'number' ? inner.jobId : null

  const parseItems = (src: unknown): IntelCandidateItem[] => {
    if (!Array.isArray(src)) return []
    return src.map((raw, idx) => {
      const m = (raw || {}) as Record<string, unknown>
      return {
        id: String(m.id || `intel-${idx + 1}`),
        label: String(m.label || `关键信息 ${idx + 1}`),
        fieldKey: String(m.fieldKey || 'otherTerms'),
        value: String(m.value || ''),
        certainty: String(m.certainty || 'CONFIRMED'),
        selected: m.selected !== false,
      }
    }).filter(it => it.value.trim().length > 0)
  }

  const [status, setStatus] = useState(initialStatus)
  const [editing, setEditing] = useState(false)
  const [items, setItems] = useState<IntelCandidateItem[]>(() => parseItems(inner.items))
  const [note, setNote] = useState(String(liveProposal?.summary || payload.content || inner.content || ''))
  const [busy, setBusy] = useState(false)
  const [reevalBusy, setReevalBusy] = useState(false)
  const [reevalMsg, setReevalMsg] = useState('')
  const [err, setErr] = useState('')

  useEffect(() => {
    if (!liveProposal) return
    setStatus(liveProposal.status)
    const lp = liveProposal.payload || {}
    const parsed = parseItems(lp.items)
    if (parsed.length > 0) setItems(parsed)
    if (liveProposal.summary) setNote(liveProposal.summary)
  }, [liveProposal])

  const selectedCount = items.filter(it => it.selected).length

  async function act(endpoint: 'confirm' | 'reject' | 'undo') {
    if (!proposalId || busy) return
    if (endpoint === 'confirm' && items.length > 0 && selectedCount === 0) {
      setErr('请至少勾选一条要记入档案的岗位信息。')
      return
    }
    setBusy(true); setErr('')
    try {
      const body = endpoint === 'confirm'
        ? (items.length > 0 ? { items } : { content: note.trim() })
        : {}
      const res = await fetch(`${API_BASE}/api/agent/proposals/${proposalId}/${endpoint}`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify(body),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok) {
        setErr(data.message || '操作失败，请稍后重试')
        return
      }
      setStatus(data.status)
      setEditing(false)
      setReevalMsg('')
      onProposalUpdated(data as ProposalDto)
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setBusy(false)
    }
  }

  async function triggerReeval() {
    if (!proposalId || reevalBusy) return
    setReevalBusy(true); setErr(''); setReevalMsg('')
    try {
      const res = await fetch(`${API_BASE}/api/agent/proposals/${proposalId}/reeval`, {
        method: 'POST',
        headers: csrfHeaders,
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok) {
        setErr(data.message || '触发重新评估失败')
        return
      }
      setReevalMsg(String(data.message || '已提交重新评估'))
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setReevalBusy(false)
    }
  }

  return (
    <div className={card + ' overflow-hidden border-primary/25 bg-card'}>
      <header className="flex flex-wrap items-center justify-between gap-2 border-b border-border/70 bg-primary/[0.04] px-4 py-2.5">
        <div className="min-w-0">
          <div className="flex items-center gap-1.5 text-xs font-semibold text-primary">
            <ClipboardList size={14} />
            <span>
              {items.length > 0 ? `发现 ${items.length} 条值得记录的岗位信息` : '发现值得记录的岗位一手情报'}
            </span>
          </div>
          {(company || jobTitle) && (
            <p className="privacy-mask mt-0.5 truncate text-xs font-medium text-foreground">
              {company ? `${company} · ` : ''}{jobTitle}
            </p>
          )}
        </div>
        {status === 'APPLIED' && (
          <span className="rounded-full bg-emerald-500/15 px-2 py-0.5 text-[11px] font-medium text-emerald-700 dark:text-emerald-300">
            已入岗位档案
          </span>
        )}
        {status === 'REJECTED' && (
          <span className="text-[11px] text-muted-foreground">仅本次使用</span>
        )}
        {status === 'UNDONE' && (
          <span className="text-[11px] text-muted-foreground">已撤销</span>
        )}
      </header>

      <div className="space-y-2.5 px-4 py-3 text-xs">
        {conflictHint && status === 'PENDING' && (
          <div className="flex items-start gap-1.5 rounded-lg bg-amber-500/10 px-3 py-2 text-[11.5px] text-amber-800 dark:text-amber-300">
            <AlertTriangle size={13} className="mt-0.5 shrink-0" />
            <span>{conflictHint}</span>
          </div>
        )}

        {items.length > 0 ? (
          <div className="space-y-1.5">
            {items.map((it, idx) => {
              const cert = CERTAINTY_META[it.certainty] || CERTAINTY_META.CONFIRMED
              return (
                <div
                  key={it.id}
                  className={`flex items-start gap-2 rounded-xl border px-3 py-2 ${
                    it.selected ? 'border-border/80 bg-muted/25' : 'border-border/40 bg-muted/10 opacity-60'
                  }`}
                >
                  {status === 'PENDING' && (
                    <input
                      type="checkbox"
                      aria-label={`选择 ${it.label}`}
                      checked={it.selected}
                      onChange={e => {
                        const checked = e.target.checked
                        setItems(prev => prev.map((x, i) => i === idx ? { ...x, selected: checked } : x))
                      }}
                      className="mt-0.5 h-3.5 w-3.5 accent-primary cursor-pointer"
                    />
                  )}
                  <div className="min-w-0 flex-1 space-y-1">
                    <div className="flex flex-wrap items-center gap-1.5">
                      <span className="font-medium text-foreground">{it.label}</span>
                      <span className={`rounded px-1.5 py-0.2 text-[10px] font-medium ${cert.cls}`}>
                        {cert.label}
                      </span>
                    </div>
                    {editing && status === 'PENDING' ? (
                      <input
                        className={input + ' py-1 text-xs'}
                        maxLength={160}
                        value={it.value}
                        onChange={e => {
                          const v = e.target.value
                          setItems(prev => prev.map((x, i) => i === idx ? { ...x, value: v } : x))
                        }}
                      />
                    ) : (
                      <p className="privacy-mask text-foreground/90 leading-5">{it.value}</p>
                    )}
                  </div>
                </div>
              )
            })}
          </div>
        ) : editing && status === 'PENDING' ? (
          <textarea
            rows={3}
            maxLength={1000}
            className={input}
            value={note}
            onChange={e => setNote(e.target.value)}
          />
        ) : (
          <p className="privacy-mask whitespace-pre-wrap leading-5 text-foreground">{note}</p>
        )}

        <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground">
          <span>来源：{sourceOriginLabel}</span>
          <span>仅写入该岗位档案，绝不自动覆盖长期记忆</span>
        </div>

        {err && <p role="alert" className="text-xs text-rose-700 dark:text-rose-400">{err}</p>}
        {reevalMsg && (
          <p role="status" className="rounded-lg bg-primary/10 px-3 py-1.5 text-xs text-primary">
            {reevalMsg}
          </p>
        )}

        {status === 'PENDING' && (
          <div className="flex flex-wrap items-center gap-2 pt-1">
            <Button
              type="button"
              size="sm"
              className="h-7 px-3 text-xs"
              disabled={busy || (items.length > 0 ? selectedCount === 0 : !note.trim())}
              onClick={() => void act('confirm')}
            >
              <Check size={13} />确认记入岗位档案
            </Button>
            <Button type="button" size="sm" variant="ghost" className={secondary + ' h-7 px-2.5 text-xs'} disabled={busy} onClick={() => setEditing(!editing)}>
              <PencilLine size={12} />{editing ? '完成修改' : '修改'}
            </Button>
            <Button type="button" size="sm" variant="ghost" className="h-7 px-2.5 text-xs text-muted-foreground" disabled={busy} onClick={() => void act('reject')}>
              仅本次使用
            </Button>
          </div>
        )}

        {status === 'APPLIED' && (
          <div className="space-y-2 border-t border-border/60 pt-2">
            <p className="text-[11.5px] leading-5 text-muted-foreground">
              已记入该岗位一手情报（未自动消耗重评额度）。当前研判尚未计入这些新条款，可能影响实际时薪与优先级。
            </p>
            <div className="flex flex-wrap items-center justify-between gap-2">
              <div className="flex flex-wrap items-center gap-2">
                <Button
                  type="button"
                  size="sm"
                  className="h-7 px-3 text-xs gap-1"
                  disabled={reevalBusy}
                  onClick={() => void triggerReeval()}
                >
                  {reevalBusy ? <Loader2 size={12} className="animate-spin" /> : <RefreshCw size={12} />}
                  重新评估这个岗位
                </Button>
                {jobId && (
                  <Link
                    href={`${getPlatformDescriptor(platform).routePath}?tab=jobs&jobId=${jobId}`}
                    prefetch={false}
                    className="inline-flex h-7 items-center gap-0.5 rounded-md px-2 text-xs text-primary hover:underline"
                  >
                    查看岗位档案 <ArrowUpRight size={12} />
                  </Link>
                )}
              </div>
              <Button type="button" size="sm" variant="ghost" className="h-7 px-2 text-xs text-muted-foreground hover:text-foreground" disabled={busy} onClick={() => void act('undo')}>
                <RotateCcw size={12} />撤销
              </Button>
            </div>
          </div>
        )}
      </div>
    </div>
  )
}

function CompanyBriefCard({
  payload, zeroKeyMode = false, onFollowUpPrompt, onNavigateLink,
}: {
  payload: Record<string, unknown>
  zeroKeyMode?: boolean
  onFollowUpPrompt?: (prompt: string, ctx: ChatContextAttachment) => void
  onNavigateLink?: () => void
}) {
  const companyName = String(payload.companyName || '')
  if (!companyName) return null
  const industry = typeof payload.industry === 'string' ? payload.industry : ''
  const city = typeof payload.city === 'string' ? payload.city : ''
  const platform = typeof payload.platform === 'string' && payload.platform ? payload.platform : undefined
  const jobId = typeof payload.jobId === 'number' && payload.jobId > 0 ? payload.jobId : undefined
  const trackId = typeof payload.trackId === 'number' && payload.trackId > 0 ? payload.trackId : undefined
  const searchConfigured = payload.searchConfigured === true
  const zhilianCardSupported = payload.zhilianCardSupported === true

  const initialHasCache = payload.hasCachedResearch === true
  const initialExpired = payload.cacheExpired === true
  const initialRedFlagCount = typeof payload.redFlagCount === 'number' ? payload.redFlagCount : 0
  const initialRedFlagTitles = Array.isArray(payload.redFlagTitles) ? (payload.redFlagTitles as string[]) : []
  const localJobsCount = typeof payload.localJobsCount === 'number' ? payload.localJobsCount : 0
  const exploreHref = String(payload.exploreHref || '/explore?tab=company')
  const initialUpdatedAt = typeof payload.updatedAt === 'string' && payload.updatedAt ? payload.updatedAt.slice(0, 10) : ''

  const [hasCache, setHasCache] = useState(initialHasCache)
  const [cacheExpired, setCacheExpired] = useState(initialExpired)
  const [redFlagCount, setRedFlagCount] = useState(initialRedFlagCount)
  const [redFlagTitles, setRedFlagTitles] = useState<string[]>(initialRedFlagTitles)
  const [updatedAt, setUpdatedAt] = useState(initialUpdatedAt)
  const [busy, setBusy] = useState(false)
  const [doneMsg, setDoneMsg] = useState('')
  const [summaryPreview, setSummaryPreview] = useState('')
  const [err, setErr] = useState('')

  const canRunOneClick = (!hasCache || cacheExpired) && (searchConfigured || zhilianCardSupported)
  const zhilianOnly = !searchConfigured && zhilianCardSupported

  async function runCompanyResearchNow() {
    if (busy) return
    setBusy(true)
    setErr('')
    setDoneMsg('')
    try {
      const res = await fetch(`${API_BASE}/api/scoring/company-research/refresh`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify({
          companyName,
          industry: industry || undefined,
          cityHint: city || undefined,
          platform,
          jobId,
          zhilianCardOnly: zhilianOnly || undefined,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || data.success === false) {
        setErr(String(data.message || '背调未返回有效公开来源，请稍后或前往背调页手动核查'))
        return
      }
      const flags = Array.isArray(data.redFlags) ? (data.redFlags as Array<{ title?: string }>) : []
      const evs = Array.isArray(data.evidences) ? data.evidences : []
      const snap = (data.snapshot || {}) as Record<string, unknown>
      setHasCache(true)
      setCacheExpired(false)
      setUpdatedAt('刚刚')
      setRedFlagCount(flags.length)
      setRedFlagTitles(flags.map(f => String(f?.title || '')).filter(Boolean).slice(0, 3))
      const preview = String(snap.reputationSummary || snap.businessSummary || '').trim()
      setSummaryPreview(preview)
      setDoneMsg(
        evs.length > 0
          ? `已完成背调（采集 ${evs.length} 条公开来源${flags.length > 0 ? `，识别 ${flags.length} 条风险线索` : ''}）`
          : String(data.message || '已完成背调并更新缓存')
      )
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className={card + ' overflow-hidden border-border/90 px-4 py-3 text-xs space-y-2.5'}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex items-center gap-1.5 font-semibold text-foreground min-w-0">
          <Building2 size={14} className="shrink-0 text-primary" />
          <span className="privacy-mask truncate">{companyName}</span>
          <span className="rounded-md bg-muted px-1.5 py-0.5 text-[10.5px] font-normal text-muted-foreground tabular-nums">
            {hasCache
              ? (cacheExpired ? `背调缓存已过期 · ${updatedAt}` : (updatedAt === '刚刚' ? '刚完成背调' : `已有背调缓存 · ${updatedAt}`))
              : '暂无联网背调缓存'}
          </span>
        </div>
        <Link href={exploreHref} prefetch={false} onClick={() => onNavigateLink?.()} className="inline-flex shrink-0 items-center gap-0.5 font-medium text-primary hover:underline">
          {hasCache ? '查看完整背调' : '去背调页'} <ArrowUpRight size={12} />
        </Link>
      </div>
      <div className="flex flex-wrap items-center gap-2 text-[11.5px] text-muted-foreground">
        <span className="tabular-nums">本机在招岗位 {localJobsCount} 个</span>
        {redFlagCount > 0 && (
          <span className="inline-flex items-center gap-1 rounded bg-amber-500/12 px-1.5 py-0.5 font-medium text-amber-700 dark:text-amber-300 tabular-nums">
            <ShieldAlert size={11} />风险线索 {redFlagCount} 条
          </span>
        )}
        {payload.hasUserNotes === true && (
          <span className="rounded bg-primary/10 px-1.5 py-0.5 text-primary">含人工备注</span>
        )}
      </div>
      {redFlagTitles.length > 0 && (
        <div className="flex flex-wrap gap-1.5">
          {redFlagTitles.map(t => (
            <span key={t} className="privacy-mask rounded-md border border-amber-500/25 bg-amber-500/[0.06] px-2 py-0.5 text-[11px] text-amber-800 dark:text-amber-300">
              {t}
            </span>
          ))}
        </div>
      )}
      {summaryPreview && (
        <p className="privacy-mask rounded-lg bg-muted/40 px-3 py-2 leading-5 text-foreground/90">
          {summaryPreview}
        </p>
      )}
      {doneMsg && (
        <p role="status" className="privacy-mask rounded-lg bg-emerald-500/10 px-3 py-1.5 text-[11.5px] text-emerald-800 dark:text-emerald-300">
          {doneMsg}
        </p>
      )}
      {err && (
        <p role="alert" className="privacy-mask rounded-lg bg-amber-500/10 px-3 py-1.5 text-[11.5px] text-amber-800 dark:text-amber-300">
          {err}
        </p>
      )}
      {canRunOneClick && (
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/60 pt-2">
          <span className="text-[11px] text-muted-foreground">
            {zhilianOnly
              ? '可免配置拉取该司平台公开企业名片与口碑摘要。'
              : (hasCache ? '背调缓存已过保鲜期，可原地重新查证最新公开信息。' : '确认后由本机触发一次联网背调，不会自动静默消耗额度。')}
          </span>
          <Button
            type="button"
            size="sm"
            className="h-7 px-3 text-xs gap-1"
            disabled={busy}
            onClick={() => void runCompanyResearchNow()}
          >
            {busy ? <Loader2 size={12} className="animate-spin" /> : <Search size={12} />}
            {busy ? '正在查询…' : (zhilianOnly ? '拉取平台企业名片' : (hasCache ? '重新背调' : '一键联网背调'))}
          </Button>
        </div>
      )}
      {doneMsg && !zeroKeyMode && onFollowUpPrompt && (
        <div className="flex flex-wrap items-center gap-2 border-t border-border/60 pt-2">
          <Button
            type="button"
            size="sm"
            variant="ghost"
            className={secondary + ' h-7 px-2.5 text-xs gap-1'}
            onClick={() => onFollowUpPrompt(
              `刚已完成「${companyName}」的最新公司背调，请结合刚查到的公开证据、风险线索和本机岗位，帮我判断这家公司值不值得继续跟进，并给出面试必核实问题。`,
              {
                label: `公司背调 · ${companyName}`,
                companyName,
                industry: industry || undefined,
                city: city || undefined,
                platform,
                jobId,
                trackId,
              }
            )}
          >
            <RefreshCw size={12} />让参谋结合新背调继续分析
          </Button>
        </div>
      )}
    </div>
  )
}

function InterviewPrepActionCard({
  payload, zeroKeyMode = false, onFollowUpPrompt, onNavigateLink,
}: {
  payload: Record<string, unknown>
  zeroKeyMode?: boolean
  onFollowUpPrompt?: (prompt: string, ctx: ChatContextAttachment) => void
  onNavigateLink?: () => void
}) {
  const platform = typeof payload.platform === 'string' && payload.platform ? payload.platform : ''
  const jobId = typeof payload.jobId === 'number' && payload.jobId > 0 ? payload.jobId : null
  if (!platform || !jobId) return null

  const trackId = typeof payload.trackId === 'number' && payload.trackId > 0 ? payload.trackId : undefined
  const companyName = String(payload.companyName || '')
  const jobTitle = String(payload.jobTitle || '目标岗位')
  const roundType = String(payload.roundType || 'GENERAL')
  const roundLabel = String(payload.roundLabel || getInterviewRoundMeta(roundType).label)
  const hasStage1Eval = payload.hasStage1Eval === true
  const initialHasExact = payload.hasExactRoundPrep === true
  const initialIntelUpdated = payload.intelUpdatedAfterPrep === true
  const initialStale = payload.prepStale === true || initialIntelUpdated
  const savedRounds = Array.isArray(payload.savedRounds) ? (payload.savedRounds as string[]) : []
  const routeBase = getPlatformDescriptor(platform).routePath
  const stage2Href = `${routeBase}?tab=advisor&jobId=${jobId}&stage=stage2&round=${encodeURIComponent(roundType)}${trackId ? `&trackId=${trackId}` : ''}`
  // 尚未完成 Stage 1 研判的岗位不在深度研判池中，直达该岗详情页发起研判，避免落到研判池里的其他岗位
  const stage1Href = `${routeBase}?tab=jobs&jobId=${jobId}${trackId ? `&trackId=${trackId}` : ''}`

  const [hasExactPrep, setHasExactPrep] = useState(initialHasExact)
  const [prepStale, setPrepStale] = useState(initialStale)
  const [intelUpdated, setIntelUpdated] = useState(initialIntelUpdated)
  const [busy, setBusy] = useState(false)
  const [queuedStage1, setQueuedStage1] = useState(false)
  const [doneMsg, setDoneMsg] = useState('')
  const [openingPreview, setOpeningPreview] = useState('')
  const [questionCount, setQuestionCount] = useState<number | null>(null)
  const [err, setErr] = useState('')

  const needsGenerate = !hasExactPrep || prepStale

  async function generateRoundPrepNow() {
    if (busy) return
    setBusy(true)
    setErr('')
    setDoneMsg('')
    try {
      const res = await fetch(`${API_BASE}/api/scoring/${encodeURIComponent(platform)}/jobs/${jobId}/interview-prep`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify({
          roundType,
          trackId,
          force: prepStale,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || data.success === false) {
        setErr(String(data.message || '生成该轮面试攻略失败，请前往深度研判页查看'))
        return
      }
      const prep = (data.interviewPrep || {}) as Record<string, unknown>
      const pitch = String(prep.openingPitch || '').trim()
      const qs = Array.isArray(prep.predictedQuestions) ? prep.predictedQuestions.length : 0
      setHasExactPrep(true)
      setPrepStale(false)
      setIntelUpdated(false)
      setOpeningPreview(pitch.length > 140 ? `${pitch.slice(0, 140)}…` : pitch)
      setQuestionCount(qs > 0 ? qs : null)
      setDoneMsg(String(data.message || `已生成「${roundLabel}」完整面试攻略并保存到该岗位档案`))
      if (typeof window !== 'undefined') {
        window.dispatchEvent(new CustomEvent('zeqi:interview-prep-updated', {
          detail: { platform, jobId, trackId, roundType },
        }))
      }
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setBusy(false)
    }
  }

  async function enqueueStage1Now() {
    if (busy) return
    setBusy(true)
    setErr('')
    try {
      const res = await fetch(`${API_BASE}/api/scoring/analysis/tasks`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify({
          platform,
          jobIds: [jobId],
          trackId,
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || data.success === false) {
        setErr(String(data.message || '加入深度研判队列失败，请前往深度研判页手动发起'))
        return
      }
      setQueuedStage1(true)
      setDoneMsg(String(data.message || '已将该岗位加入深度研判队列，研判完成后即可一键生成分轮攻略'))
    } catch {
      setErr('未能连接本机服务，请稍后重试')
    } finally {
      setBusy(false)
    }
  }

  return (
    <div className={card + ' overflow-hidden border-border/90 px-4 py-3 text-xs space-y-2.5'}>
      <div className="flex flex-wrap items-center justify-between gap-2">
        <div className="flex flex-wrap items-center gap-1.5 font-semibold text-foreground min-w-0">
          <ClipboardList size={14} className="shrink-0 text-primary" />
          <span className="privacy-mask truncate">{companyName ? `${companyName} · ` : ''}{jobTitle}</span>
          <span className="rounded-md bg-primary/10 px-1.5 py-0.5 text-[10.5px] font-medium text-primary">
            {roundLabel}
          </span>
          <span className="rounded-md bg-muted px-1.5 py-0.5 text-[10.5px] font-normal text-muted-foreground">
            {hasExactPrep
              ? (intelUpdated ? '已有新情报待更新' : (prepStale ? '本轮攻略待更新' : '已有本轮攻略'))
              : '尚未生成本轮攻略'}
          </span>
        </div>
        <Link href={hasStage1Eval ? stage2Href : stage1Href} prefetch={false} onClick={() => onNavigateLink?.()} className="inline-flex shrink-0 items-center gap-0.5 font-medium text-primary hover:underline">
          {hasStage1Eval ? (hasExactPrep ? '打开完整攻略' : '前往面试攻略页') : '查看岗位详情'} <ArrowUpRight size={12} />
        </Link>
      </div>

      {savedRounds.length > 0 && (
        <div className="flex flex-wrap items-center gap-1.5 text-[11px] text-muted-foreground">
          <span>该岗已存场次：</span>
          {savedRounds.map(r => (
            <span key={r} className="rounded bg-muted/70 px-1.5 py-0.5 text-foreground/85">
              {getInterviewRoundMeta(r).shortLabel}
            </span>
          ))}
        </div>
      )}

      {openingPreview && (
        <div className="rounded-lg bg-muted/40 px-3 py-2 space-y-1">
          <div className="flex items-center justify-between text-[11px] text-muted-foreground">
            <span>本轮开场自我介绍摘要</span>
            {questionCount !== null && <span className="tabular-nums">含 {questionCount} 道高频追问与答法</span>}
          </div>
          <p className="privacy-mask leading-5 text-foreground/90">{openingPreview}</p>
        </div>
      )}

      {doneMsg && (
        <p role="status" className="privacy-mask rounded-lg bg-emerald-500/10 px-3 py-1.5 text-[11.5px] text-emerald-800 dark:text-emerald-300">
          {doneMsg}
        </p>
      )}
      {err && (
        <p role="alert" className="privacy-mask rounded-lg bg-amber-500/10 px-3 py-1.5 text-[11.5px] text-amber-800 dark:text-amber-300">
          {err}
        </p>
      )}

      {!zeroKeyMode && needsGenerate && (
        <div className="flex flex-wrap items-center justify-between gap-2 border-t border-border/60 pt-2">
          <span className="text-[11px] text-muted-foreground">
            {hasStage1Eval
              ? (prepStale
                  ? '岗位研判或一手情报已有更新，可原地刷新并保存本轮完整作战包。'
                  : '点击确认即可按本轮面试官视角生成完整开场白、高频追问、STAR 腹稿与反问清单并持久化保存。')
              : '生成分轮面试攻略前需先完成岗位深度研判，点击即可将该岗加入研判队列。'}
          </span>
          {hasStage1Eval ? (
            <Button
              type="button"
              size="sm"
              className="h-7 px-3 text-xs gap-1"
              disabled={busy}
              onClick={() => void generateRoundPrepNow()}
            >
              {busy ? <Loader2 size={12} className="animate-spin" /> : <Wand2 size={12} />}
              {busy ? '生成攻略中…' : (prepStale ? `更新${getInterviewRoundMeta(roundType).shortLabel}攻略` : `一键生成${getInterviewRoundMeta(roundType).shortLabel}攻略`)}
            </Button>
          ) : !queuedStage1 ? (
            <Button
              type="button"
              size="sm"
              className="h-7 px-3 text-xs gap-1"
              disabled={busy}
              onClick={() => void enqueueStage1Now()}
            >
              {busy ? <Loader2 size={12} className="animate-spin" /> : <RefreshCw size={12} />}
              {busy ? '入队中…' : '先排队做深度研判'}
            </Button>
          ) : null}
        </div>
      )}

      {doneMsg && hasExactPrep && !zeroKeyMode && onFollowUpPrompt && (
        <div className="flex flex-wrap items-center gap-2 border-t border-border/60 pt-2">
          <Button
            type="button"
            size="sm"
            variant="ghost"
            className={secondary + ' h-7 px-2.5 text-xs gap-1'}
            onClick={() => onFollowUpPrompt(
              `刚已生成并保存「${roundLabel}」完整面试攻略，请直接基于这份新攻略挑出最容易被追问翻车的 2 个问题对我进行模拟追问。`,
              {
                label: `${companyName ? `${companyName} · ` : ''}${jobTitle}`,
                platform,
                jobId,
                trackId,
                sceneHint: 'INTERVIEW_PREP',
              }
            )}
          >
            <Check size={12} />基于新攻略模拟追问
          </Button>
        </div>
      )}
    </div>
  )
}

function FunnelBriefCard({ payload }: { payload: Record<string, unknown> }) {
  const delivered = Number(payload.delivered ?? 0)
  const replied = Number(payload.replied ?? 0)
  const interviewed = Number(payload.interviewed ?? 0)
  const offers = Number(payload.offers ?? 0)
  const offersHref = String(payload.offersHref || '/offers')
  return (
    <div className={card + ' overflow-hidden border-border/90 px-4 py-3 text-xs space-y-2.5'}>
      <div className="flex items-center justify-between gap-2">
        <span className="flex items-center gap-1.5 font-semibold text-foreground">
          <TrendingUp size={14} className="text-primary" />
          求职跟进漏斗快照
        </span>
        <Link href={offersHref} prefetch={false} className="inline-flex items-center gap-0.5 font-medium text-primary hover:underline">
          打开面试与 Offer <ArrowUpRight size={12} />
        </Link>
      </div>
      <div className="grid grid-cols-4 gap-2 text-center">
        {[
          { label: '累计跟进', value: delivered },
          { label: '收到回复', value: replied },
          { label: '进入面试', value: interviewed },
          { label: '收获 Offer', value: offers },
        ].map(stat => (
          <div key={stat.label} className="rounded-xl bg-muted/40 px-2 py-2">
            <div className="text-base font-semibold tabular-nums text-foreground">{stat.value}</div>
            <div className="text-[10.5px] text-muted-foreground">{stat.label}</div>
          </div>
        ))}
      </div>
    </div>
  )
}

function UiHandoffCard({ payload, onNavigateLink }: { payload: Record<string, unknown>; onNavigateLink?: () => void }) {
  const company = String(payload.company || '')
  const title = String(payload.jobTitle || '目标岗位')
  const href = String(payload.href || '/boss')
  return (
    <div className={card + ' flex flex-wrap items-center justify-between gap-3 px-4 py-3'}>
      <div className="min-w-0 space-y-0.5">
        <div className="flex items-center gap-1.5 text-xs font-semibold text-primary">
          <Send size={13} />人工确认投递
        </div>
        <p className="privacy-mask text-sm text-foreground">
          {company ? `${company} · ` : ''}{title}（择栖不会自动代投，请进入确认页亲自核对后发送）
        </p>
      </div>
      <Button size="sm" asChild className="h-8 text-xs">
        <Link href={href} prefetch={false} onClick={() => onNavigateLink?.()}>前往确认投递 <ArrowUpRight size={13} /></Link>
      </Button>
    </div>
  )
}

export function AdvisorCardList({
  cards, proposalsById, tracks = [], zeroKeyMode = false, onTailorJob, onReplyPrompt, onProposalUpdated, onNavigateLink,
}: {
  cards: AgentCard[]
  proposalsById: Record<string, ProposalDto>
  tracks?: TrackOption[]
  zeroKeyMode?: boolean
  onTailorJob: (prompt: string, ctx: ChatContextAttachment) => void
  onReplyPrompt: (text: string, ctx?: ChatContextAttachment) => void
  onProposalUpdated: (updated: ProposalDto) => void
  onNavigateLink?: () => void
}) {
  if (!cards || cards.length === 0) return null
  return (
    <div className="space-y-3 pt-1">
      {cards.map((c, idx) => {
        if (c.type === 'JOB_RECOMMENDATIONS') {
          return <JobRecommendationsCard key={`rec-${idx}`} payload={c.payload} zeroKeyMode={zeroKeyMode} onTailorJob={onTailorJob} onNavigateLink={onNavigateLink} />
        }
        if (c.type === 'TAILOR_CANDIDATE') {
          return <TailorCandidateCard key={`tailor-${idx}`} payload={c.payload} onReplyPrompt={onReplyPrompt} />
        }
        if (c.type === 'MEMORY_PROPOSAL') {
          const pid = String(c.payload.proposalId || '')
          return (
            <MemoryProposalCard
              key={`prop-${pid || idx}`}
              payload={c.payload}
              liveProposal={pid ? proposalsById[pid] : undefined}
              tracks={tracks}
              onProposalUpdated={onProposalUpdated}
            />
          )
        }
        if (c.type === 'JOB_INTEL_PROPOSAL') {
          const pid = String(c.payload.proposalId || '')
          return (
            <JobIntelProposalCard
              key={`intel-${pid || idx}`}
              payload={c.payload}
              liveProposal={pid ? proposalsById[pid] : undefined}
              onProposalUpdated={onProposalUpdated}
            />
          )
        }
        if (c.type === 'COMPANY_BRIEF') {
          return (
            <CompanyBriefCard
              key={`company-${idx}`}
              payload={c.payload}
              zeroKeyMode={zeroKeyMode}
              onFollowUpPrompt={onTailorJob}
              onNavigateLink={onNavigateLink}
            />
          )
        }
        if (c.type === 'INTERVIEW_PREP_ACTION') {
          return (
            <InterviewPrepActionCard
              key={`prep-${idx}`}
              payload={c.payload}
              zeroKeyMode={zeroKeyMode}
              onFollowUpPrompt={onTailorJob}
              onNavigateLink={onNavigateLink}
            />
          )
        }
        if (c.type === 'FUNNEL_BRIEF') {
          return <FunnelBriefCard key={`funnel-${idx}`} payload={c.payload} />
        }
        if (c.type === 'UI_HANDOFF') {
          return <UiHandoffCard key={`handoff-${idx}`} payload={c.payload} onNavigateLink={onNavigateLink} />
        }
        return null
      })}
    </div>
  )
}
