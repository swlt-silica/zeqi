'use client'

import {
  createContext, useCallback, useContext, useEffect, useRef, useState, type ReactNode,
} from 'react'
import { usePathname, useRouter } from 'next/navigation'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import { AGENT_ENABLED_CHANGED_EVENT, notifyAgentEnabledChanged } from '@/lib/agent-events'
import {
  type AgentCard, type ChatContextAttachment, type ChatMessageDto,
  type ProposalDto, type SessionDetail, type ToolTrace, type TurnResult, type WorkbenchBrief,
} from './advisor-types'
import {
  MAX_CHAT_DOCS, MAX_CHAT_IMAGES,
  classifyChatFile, extractDocumentAttachment, prepareImageAttachment,
  type PendingAttachment,
} from './chat-attachments'

const csrfHeaders = { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }

export type AdvisorTrackOption = { id: number; name: string }

export function deriveScopeKey(ctx?: ChatContextAttachment | null): string | null {
  if (!ctx) return null
  if (ctx.scopeKey && ctx.scopeKey.trim()) return ctx.scopeKey.trim()
  if (ctx.platform && ctx.jobId && ctx.jobId > 0) {
    return `job:${ctx.platform.trim().toLowerCase()}:${ctx.jobId}`
  }
  if (ctx.companyName && ctx.companyName.trim()) {
    return `company:${ctx.companyName.trim().slice(0, 60)}`
  }
  if (ctx.resumeId && ctx.resumeId > 0) {
    return `resume:${ctx.resumeId}`
  }
  return null
}

function isAdvisorShortcutEvent(
  event: Pick<KeyboardEvent, 'altKey' | 'ctrlKey' | 'metaKey' | 'shiftKey' | 'key' | 'code'>
): boolean {
  return (
    event.altKey &&
    !event.ctrlKey &&
    !event.metaKey &&
    !event.shiftKey &&
    ((event.key || '').toLowerCase() === 'k' || event.code === 'KeyK')
  )
}

export type AdvisorSessionValue = {
  brief: WorkbenchBrief | null
  loadingBrief: boolean
  advisorEnabled: boolean
  tracks: AdvisorTrackOption[]
  activeSupportsVision: boolean | null
  setActiveSupportsVision: (v: boolean | null) => void

  sessionId: string | null
  activeScopeKey: string | null
  intelMutationTick: number
  messages: ChatMessageDto[]
  proposalsById: Record<string, ProposalDto>
  context: ChatContextAttachment | null
  setContext: (ctx: ChatContextAttachment | null) => void
  clearContext: () => void
  switchContextScope: (ctx?: ChatContextAttachment) => void
  draft: string
  setDraft: (v: string) => void
  attachments: PendingAttachment[]
  setAttachments: React.Dispatch<React.SetStateAction<PendingAttachment[]>>
  uploadingAttachment: boolean
  enablingAgent: boolean

  streaming: boolean
  streamText: string
  streamTraces: ToolTrace[]
  streamCards: AgentCard[]
  error: string
  setError: (v: string) => void

  drawerOpen: boolean
  openDrawer: (ctx?: ChatContextAttachment) => void
  closeDrawer: () => void
  activateContextInPlace: (ctx: ChatContextAttachment) => void
  registerInPlaceToggle: (handler: (() => void) | null) => void
  continueInFullPage: (onBeforeNavigate?: () => void) => void

  loadWorkbench: () => Promise<void>
  enableAdvisorNow: () => Promise<void>
  openSession: (id: string) => Promise<boolean>
  deleteSession: (id: string) => Promise<void>
  startNewChat: (keepContext?: boolean) => void
  handleIncomingFiles: (incoming: File[]) => Promise<boolean>
  sendMessage: (overrideText?: string, overrideCtx?: ChatContextAttachment | null) => Promise<void>
  cancelStreaming: () => void
  updateProposal: (updated: ProposalDto) => void
  setActiveModelName: (nextModel: string) => void
}

const AdvisorSessionContext = createContext<AdvisorSessionValue | null>(null)

/**
 * 全局唯一的「择栖参谋」单实例状态与会话归属中心：
 * - 完整页（/assistant）、全局右侧抽屉（Alt+K / 面试Offer / 简历 / 查公司）与岗位详情抽屉同容器参谋视图
 *   100% 共享此单一实例，杜绝并行双流冲突与切页丢草稿；
 * - 严格按 scopeKey（job:platform:id / resume:id / company:name）路由会话：同岗续聊、切岗自动开新话题防串岗。
 */
export function AdvisorSessionProvider({ children }: { children: ReactNode }) {
  const pathname = usePathname()
  const router = useRouter()

  const [brief, setBrief] = useState<WorkbenchBrief | null>(null)
  const [loadingBrief, setLoadingBrief] = useState(true)
  const [advisorEnabled, setAdvisorEnabled] = useState(true)
  const [tracks, setTracks] = useState<AdvisorTrackOption[]>([])
  const [activeSupportsVision, setActiveSupportsVision] = useState<boolean | null>(null)

  const [sessionId, setSessionId] = useState<string | null>(null)
  const [activeScopeKey, setActiveScopeKey] = useState<string | null>(null)
  const [messages, setMessages] = useState<ChatMessageDto[]>([])
  const [proposalsById, setProposalsById] = useState<Record<string, ProposalDto>>({})
  const [context, setContext] = useState<ChatContextAttachment | null>(null)
  const [draft, setDraft] = useState('')
  const [attachments, setAttachments] = useState<PendingAttachment[]>([])
  const [uploadingAttachment, setUploadingAttachment] = useState(false)
  const [enablingAgent, setEnablingAgent] = useState(false)

  const [streaming, setStreaming] = useState(false)
  const [streamText, setStreamText] = useState('')
  const [streamTraces, setStreamTraces] = useState<ToolTrace[]>([])
  const [streamCards, setStreamCards] = useState<AgentCard[]>([])
  const [error, setError] = useState('')
  const [drawerOpen, setDrawerOpen] = useState(false)
  const [intelMutationTick, setIntelMutationTick] = useState(0)

  const activeRunId = useRef<string | null>(null)
  const abortRef = useRef<AbortController | null>(null)
  const scopeSeqRef = useRef(0)
  const inPlaceToggleRef = useRef<(() => void) | null>(null)
  const prevPathnameRef = useRef(pathname)

  const loadWorkbench = useCallback(async () => {
    try {
      const res = await fetch(`${API_BASE}/api/agent/workbench`, { cache: 'no-store' })
      if (res.ok) {
        const raw = await res.json()
        if (raw && typeof raw.greeting === 'string') {
          const nextBrief: WorkbenchBrief = {
            ...raw,
            highlights: Array.isArray(raw.highlights) ? raw.highlights : [],
            recentProgress: Array.isArray(raw.recentProgress) ? raw.recentProgress : [],
            recentSessions: Array.isArray(raw.recentSessions) ? raw.recentSessions : [],
          }
          setBrief(nextBrief)
          if (typeof nextBrief.agentEnabled === 'boolean') {
            setAdvisorEnabled(nextBrief.agentEnabled)
          }
        }
      }
    } catch {
      // 启动瞬态错误静默降级，绝不阻塞主界面
    } finally {
      setLoadingBrief(false)
    }
  }, [])

  const loadTracks = useCallback(async () => {
    try {
      const res = await fetch(`${API_BASE}/api/tracks`, { cache: 'no-store' })
      if (!res.ok) return
      const data = await res.json()
      if (data && Array.isArray(data.tracks)) {
        setTracks((data.tracks as Array<{ id?: number; name?: string }>)
          .filter(t => typeof t.id === 'number' && typeof t.name === 'string')
          .map(t => ({ id: t.id!, name: t.name! })))
      }
    } catch {}
  }, [])

  useEffect(() => {
    void loadWorkbench()
    void loadTracks()
    const onEnabledChanged = (ev: Event) => {
      const custom = ev as CustomEvent<boolean>
      if (typeof custom.detail === 'boolean') {
        setAdvisorEnabled(custom.detail)
        setBrief(prev => prev ? { ...prev, agentEnabled: custom.detail } : prev)
        if (!custom.detail) setDrawerOpen(false)
      }
    }
    window.addEventListener(AGENT_ENABLED_CHANGED_EVENT, onEnabledChanged)
    return () => window.removeEventListener(AGENT_ENABLED_CHANGED_EVENT, onEnabledChanged)
  }, [loadWorkbench, loadTracks])

  useEffect(() => {
    if (!brief?.aiConfigured) {
      setActiveSupportsVision(null)
      return
    }
    let cancelled = false
    void fetch(`${API_BASE}/api/agent/models`, { cache: 'no-store' })
      .then(r => r.ok ? r.json() : null)
      .then(data => {
        if (!cancelled && data && typeof data.activeSupportsVision === 'boolean') {
          setActiveSupportsVision(data.activeSupportsVision)
        }
      })
      .catch(() => {})
    return () => { cancelled = true }
  }, [brief?.aiConfigured, brief?.activeModelName])

  // 路由切换（含点抽屉内卡片跳转他页或进入 /assistant 完整页）时自动收起快捷抽屉，避免遮挡目标页右侧
  useEffect(() => {
    const pathChanged = prevPathnameRef.current !== pathname
    prevPathnameRef.current = pathname
    if ((pathChanged || pathname === '/assistant') && drawerOpen) {
      setDrawerOpen(false)
    }
  }, [pathname, drawerOpen])

  // 全局 Alt+K 快捷键：岗位详情抽屉开着时优先原位切换其内嵌参谋（绝不叠开双抽屉），其余页面一键呼出或收起全局抽屉
  useEffect(() => {
    const onKeyDown = (event: KeyboardEvent) => {
      if (!advisorEnabled || !isAdvisorShortcutEvent(event)) return
      const target = event.target as HTMLElement | null
      const tag = target?.tagName?.toLowerCase()
      if (tag === 'input' || tag === 'textarea' || target?.isContentEditable) return
      event.preventDefault()
      if (event.repeat) return
      if (pathname === '/assistant') return
      if (inPlaceToggleRef.current) {
        setDrawerOpen(false)
        inPlaceToggleRef.current()
        return
      }
      setDrawerOpen(prev => !prev)
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [advisorEnabled, pathname])

  const registerInPlaceToggle = useCallback((handler: (() => void) | null) => {
    inPlaceToggleRef.current = handler
  }, [])

  const cancelStreaming = useCallback(() => {
    if (activeRunId.current) {
      const rid = activeRunId.current
      activeRunId.current = null
      void fetch(`${API_BASE}/api/agent/chat/${rid}/cancel`, { method: 'POST', headers: csrfHeaders }).catch(() => {})
    }
    abortRef.current?.abort()
    abortRef.current = null
    setStreaming(false)
    setStreamText('')
    setStreamTraces([])
    setStreamCards([])
    setUploadingAttachment(false)
  }, [])

  const startNewChat = useCallback((keepContext = false) => {
    cancelStreaming()
    scopeSeqRef.current += 1
    setSessionId(null)
    setMessages([])
    setProposalsById({})
    if (!keepContext) {
      setContext(null)
      setActiveScopeKey(null)
    }
    setDraft('')
    setAttachments([])
    setError('')
  }, [cancelStreaming])

  const openSession = useCallback(async (id: string) => {
    cancelStreaming()
    const seq = ++scopeSeqRef.current
    setError('')
    setDraft('')
    setAttachments([])
    try {
      const res = await fetch(`${API_BASE}/api/agent/sessions/${id}`, { cache: 'no-store' })
      if (!res.ok) throw new Error()
      const det: SessionDetail = await res.json()
      if (seq !== scopeSeqRef.current) return false
      setSessionId(det.session.id)
      setMessages(det.messages || [])
      const map: Record<string, ProposalDto> = {}
      for (const p of det.proposals || []) map[p.id] = p
      setProposalsById(map)
      const rawCtx = det.session.context && typeof det.session.context === 'object' ? det.session.context : null
      const sk = rawCtx && typeof rawCtx.scopeKey === 'string' && rawCtx.scopeKey.trim()
        ? rawCtx.scopeKey.trim()
        : null
      setActiveScopeKey(sk)
      if (rawCtx && (rawCtx.jobId || rawCtx.companyName || rawCtx.resumeId || sk)) {
        const company = typeof rawCtx.companyName === 'string' ? rawCtx.companyName : undefined
        const platform = typeof rawCtx.platform === 'string' ? rawCtx.platform : undefined
        const jobId = typeof rawCtx.jobId === 'number' ? rawCtx.jobId : undefined
        const trackId = typeof rawCtx.trackId === 'number' ? rawCtx.trackId : undefined
        const resumeId = typeof rawCtx.resumeId === 'number' ? rawCtx.resumeId : undefined
        const workspaceId = typeof rawCtx.workspaceId === 'number' ? rawCtx.workspaceId : undefined
        const rawStage = typeof rawCtx.draftStage === 'string' ? rawCtx.draftStage.trim().toUpperCase() : ''
        const draftStage = rawStage === 'CANDIDATE' || rawStage === 'ACCEPTED' ? rawStage : undefined
        const industry = typeof rawCtx.industry === 'string' ? rawCtx.industry : undefined
        const city = typeof rawCtx.city === 'string' ? rawCtx.city : undefined
        const fallbackLabel = typeof rawCtx.label === 'string' && rawCtx.label.trim()
          ? rawCtx.label.trim()
          : (company ? (jobId ? `${company} · 岗位 #${jobId}` : `公司 · ${company}`)
            : (resumeId ? `我的简历 #${resumeId}` : (det.session.title || '历史对话上下文')))
        setContext({
          label: fallbackLabel,
          scopeKey: sk || undefined,
          companyName: company,
          industry,
          city,
          platform,
          jobId,
          trackId,
          resumeId,
          workspaceId,
          draftStage,
        })
      } else {
        setContext(null)
      }
      return true
    } catch {
      if (seq === scopeSeqRef.current) {
        setError('未能加载该历史对话，请稍后重试。')
      }
      return false
    }
  }, [cancelStreaming])

  const clearContext = useCallback(() => {
    scopeSeqRef.current += 1
    setContext(null)
    if (activeScopeKey) {
      cancelStreaming()
      setActiveScopeKey(null)
      setSessionId(null)
      setMessages([])
      setProposalsById({})
      setAttachments([])
    }
  }, [activeScopeKey, cancelStreaming])

  const deleteSession = useCallback(async (id: string) => {
    await fetch(`${API_BASE}/api/agent/sessions/${id}`, { method: 'DELETE', headers: csrfHeaders }).catch(() => {})
    if (sessionId === id) startNewChat(false)
    await loadWorkbench()
  }, [sessionId, startNewChat, loadWorkbench])

  /**
   * 上下文归属切换核心：
   * - 同 scopeKey 再次进入：若当前已在该 scope 保持不动，否则自动恢复该对象最近一次对话；
   * - 切换到新岗位/新公司/新简历：立即隔离并开启干净新话题，绝不串岗或混入上一家的薪资/诉求。
   */
  const switchContextScope = useCallback((ctx?: ChatContextAttachment) => {
    if (!ctx) return
    const nextScope = deriveScopeKey(ctx)
    const normalizedCtx: ChatContextAttachment = {
      ...ctx,
      scopeKey: nextScope || ctx.scopeKey,
    }
    setContext(normalizedCtx)
    setError('')

    if (!nextScope) return
    if (nextScope === activeScopeKey) {
      return
    }

    const switchingFromAnotherScope = Boolean(activeScopeKey && activeScopeKey !== nextScope)
    cancelStreaming()
    const seq = ++scopeSeqRef.current
    setActiveScopeKey(nextScope)
    setSessionId(null)
    setMessages([])
    setProposalsById({})
    setAttachments([])
    if (switchingFromAnotherScope) setDraft('')

    void fetch(`${API_BASE}/api/agent/sessions/by-context?scopeKey=${encodeURIComponent(nextScope)}`, { cache: 'no-store' })
      .then(r => r.ok ? r.json() : null)
      .then(data => {
        if (seq !== scopeSeqRef.current || !data || !data.found || !data.session) return
        setSessionId(data.session.id)
        setMessages(Array.isArray(data.messages) ? data.messages : [])
        const map: Record<string, ProposalDto> = {}
        for (const p of (Array.isArray(data.proposals) ? data.proposals : []) as ProposalDto[]) {
          map[p.id] = p
        }
        setProposalsById(map)
      })
      .catch(() => {})
  }, [activeScopeKey, cancelStreaming, messages.length, sessionId])

  const openDrawer = useCallback((ctx?: ChatContextAttachment) => {
    if (!advisorEnabled) return
    void loadWorkbench()
    if (ctx) switchContextScope(ctx)
    setDrawerOpen(true)
  }, [advisorEnabled, loadWorkbench, switchContextScope])

  const closeDrawer = useCallback(() => {
    setDrawerOpen(false)
  }, [])

  const activateContextInPlace = useCallback((ctx: ChatContextAttachment) => {
    if (!advisorEnabled) return
    setDrawerOpen(false)
    void loadWorkbench()
    switchContextScope(ctx)
  }, [advisorEnabled, loadWorkbench, switchContextScope])

  const continueInFullPage = useCallback((onBeforeNavigate?: () => void) => {
    setDrawerOpen(false)
    onBeforeNavigate?.()
    router.push('/assistant')
  }, [router])

  const enableAdvisorNow = useCallback(async () => {
    if (enablingAgent) return
    setEnablingAgent(true)
    try {
      const res = await fetch(`${API_BASE}/api/agent/settings`, {
        method: 'PUT',
        headers: csrfHeaders,
        body: JSON.stringify({ agentEnabled: true }),
      })
      if (res.ok) {
        setAdvisorEnabled(true)
        setBrief(prev => prev ? { ...prev, agentEnabled: true } : prev)
        notifyAgentEnabledChanged(true)
      }
    } finally {
      setEnablingAgent(false)
    }
  }, [enablingAgent])

  const handleIncomingFiles = useCallback(async (incoming: File[]) => {
    if (!incoming.length || streaming) return false
    const startSeq = scopeSeqRef.current
    setError('')
    let imgCount = attachments.filter(a => a.kind === 'IMAGE').length
    let docCount = attachments.filter(a => a.kind === 'DOCUMENT').length
    const added: PendingAttachment[] = []
    const errors: string[] = []
    const needsDocUpload = incoming.some(f => classifyChatFile(f) === 'DOCUMENT')
    if (needsDocUpload) setUploadingAttachment(true)
    try {
      for (const file of incoming) {
        if (startSeq !== scopeSeqRef.current) return false
        const kind = classifyChatFile(file)
        if (kind === 'LEGACY_DOC') {
          errors.push(`「${file.name}」为旧版 .doc 格式，请在 Word/WPS 中另存为 .docx 或 .pdf 后再拖入`)
          continue
        }
        if (kind === 'UNSUPPORTED') {
          errors.push(`暂不支持「${file.name || '该文件'}」，支持 PNG/JPG/WebP 截图与 PDF/DOCX/TXT/MD 文档`)
          continue
        }
        if (kind === 'IMAGE') {
          if (imgCount >= MAX_CHAT_IMAGES) {
            errors.push(`单次最多附带 ${MAX_CHAT_IMAGES} 张截图`)
            continue
          }
          try {
            const img = await prepareImageAttachment(file)
            if (startSeq !== scopeSeqRef.current) return false
            added.push(img)
            imgCount++
          } catch (e) {
            errors.push((e as Error)?.message || `图片「${file.name}」处理失败`)
          }
        } else {
          if (docCount >= MAX_CHAT_DOCS) {
            errors.push(`单次最多附带 ${MAX_CHAT_DOCS} 份文档`)
            continue
          }
          try {
            const doc = await extractDocumentAttachment(file)
            if (startSeq !== scopeSeqRef.current) return false
            added.push(doc)
            docCount++
          } catch (e) {
            errors.push((e as Error)?.message || `文档「${file.name}」读取失败`)
          }
        }
      }
      if (startSeq !== scopeSeqRef.current) return false
      if (added.length > 0) {
        setAttachments(prev => [...prev, ...added])
      }
      if (errors.length > 0) {
        setError(errors[0])
      }
      return added.length > 0
    } finally {
      if (needsDocUpload && startSeq === scopeSeqRef.current) setUploadingAttachment(false)
    }
  }, [attachments, streaming])

  const sendMessage = useCallback(async (overrideText?: string, overrideCtx?: ChatContextAttachment | null) => {
    const rawText = (overrideText ?? draft).trim()
    const clearDraft = overrideText === undefined
    const pendingAtts = clearDraft ? attachments : []
    if ((!rawText && pendingAtts.length === 0) || streaming || uploadingAttachment) return

    const hasImgs = pendingAtts.some(a => a.kind === 'IMAGE')
    const hasDocs = pendingAtts.some(a => a.kind === 'DOCUMENT')
    const text = rawText || (
      hasImgs && hasDocs
        ? '请结合附带的截图与文档内容，以及我的求职情况给出直接建议。'
        : hasImgs
          ? '请帮我分析附带截图中的关键信息，并结合我的求职情况给出建议。'
          : '请帮我解读附带的文档内容，并结合我的简历与求职方向给出实用建议。'
    )
    const ctx: ChatContextAttachment | null = overrideCtx !== undefined
      ? (overrideCtx === null
          ? null
          : {
              ...(overrideCtx.jobId
                ? { resumeId: context?.resumeId }
                : (context ?? {})),
              ...overrideCtx,
            })
      : context

    // 推进序号守卫：立即作废任何在途的 /by-context 或历史会话慢加载回包，绝不覆写刚发出的新消息
    scopeSeqRef.current += 1

    const overrideScope = overrideCtx ? deriveScopeKey(overrideCtx) : null
    // 推荐卡跨岗改简历（从 A 岗切到 B 岗）：不把 B 岗混写进 A 岗会话，也不让下一句回弹回 A 岗，而是直接切到 B 岗新会话并同步绑定 B 岗上下文
    const isCrossJobPivot = Boolean(
      overrideCtx?.jobId && !overrideCtx.questionId && activeScopeKey && activeScopeKey.startsWith('job:') && overrideScope && overrideScope !== activeScopeKey
    )
    const effectiveScopeKey = deriveScopeKey(ctx) || activeScopeKey
    const requestSessionId = isCrossJobPivot ? null : sessionId

    setError('')
    if (isCrossJobPivot && ctx) {
      setSessionId(null)
      setProposalsById({})
      setDraft('')
      setAttachments([])
      setUploadingAttachment(false)
      setActiveScopeKey(effectiveScopeKey)
      setContext({
        label: ctx.label,
        subtitle: ctx.subtitle,
        scopeKey: effectiveScopeKey || undefined,
        platform: ctx.platform,
        jobId: ctx.jobId,
        trackId: ctx.trackId,
        resumeId: ctx.resumeId,
        companyName: ctx.companyName,
      })
    } else if (!clearDraft && overrideCtx?.jobId && !overrideCtx.questionId && ctx) {
      // 从通用对话 / 简历会话点推荐卡改某岗简历时，同步把后续对话锚定到该岗位并隔离旧草稿/附件（去掉单次 TAILOR_RESUME 权限提示）
      if (effectiveScopeKey && effectiveScopeKey !== activeScopeKey) {
        setDraft('')
        setAttachments([])
      }
      setActiveScopeKey(effectiveScopeKey)
      setContext({
        label: ctx.label,
        subtitle: ctx.subtitle,
        scopeKey: effectiveScopeKey || undefined,
        platform: ctx.platform,
        jobId: ctx.jobId,
        trackId: ctx.trackId,
        resumeId: ctx.resumeId,
        companyName: ctx.companyName,
      })
    }
    if (clearDraft) {
      setDraft('')
      setAttachments([])
      // 保留由业务页锚定的 scope 上下文（如岗位详情/抽屉），同时消费掉一次性的追问与改稿 sceneHint 授权
      if (context && !activeScopeKey) setContext(null)
      else if (context?.questionId || context?.sceneHint) {
        setContext({ ...context, questionId: undefined, expectedUpdatedAt: undefined, sceneHint: undefined })
      }
    }
    setStreaming(true)
    setStreamText('')
    setStreamTraces([])
    setStreamCards([])

    const optimisticCards: AgentCard[] = pendingAtts.length > 0
      ? [{
          type: 'USER_ATTACHMENTS',
          payload: {
            items: pendingAtts.map(a => (
              a.kind === 'IMAGE'
                ? { kind: 'IMAGE', name: a.name, previewUrl: a.dataUrl }
                : { kind: 'DOCUMENT', name: a.name, charCount: a.charCount }
            )),
          },
        }]
      : []

    const optimisticUser: ChatMessageDto = {
      id: 'tmp-u-' + Date.now(),
      sessionId: requestSessionId || '',
      role: 'user',
      content: text,
      traces: [],
      cards: optimisticCards,
      createdAt: new Date().toISOString(),
    }
    setMessages(prev => isCrossJobPivot ? [optimisticUser] : [...prev, optimisticUser])

    const controller = new AbortController()
    abortRef.current = controller
    const body = {
      sessionId: requestSessionId,
      message: text,
      sceneHint: ctx?.sceneHint || null,
      platform: ctx?.platform || null,
      jobId: ctx?.jobId || null,
      trackId: ctx?.trackId || null,
      resumeId: ctx?.resumeId || null,
      workspaceId: ctx?.workspaceId || null,
      draftStage: ctx?.draftStage || null,
      expectedUpdatedAt: ctx?.expectedUpdatedAt || null,
      questionId: ctx?.questionId || null,
      companyName: ctx?.companyName || null,
      industry: ctx?.industry || null,
      city: ctx?.city || null,
      contextLabel: ctx?.label || null,
      scopeKey: effectiveScopeKey || null,
      attachments: pendingAtts.length > 0
        ? pendingAtts.map(a => (
            a.kind === 'IMAGE'
              ? { kind: 'IMAGE', name: a.name, mimeType: a.mimeType, dataUrl: a.dataUrl }
              : { kind: 'DOCUMENT', name: a.name, text: a.text }
          ))
        : null,
    }

    try {
      const res = await fetch(`${API_BASE}/api/agent/chat/stream`, {
        method: 'POST',
        headers: { ...csrfHeaders, Accept: 'text/event-stream' },
        body: JSON.stringify(body),
        signal: controller.signal,
      })
      if (!res.ok) {
        const errObj = await res.json().catch(() => ({}))
        throw new Error(errObj.message || '参谋暂时无法响应，请稍后重试。')
      }
      const reader = res.body?.getReader()
      if (!reader) throw new Error('流式连接中断')

      const decoder = new TextDecoder()
      let buffer = ''
      let doneResult: TurnResult | null = null

      const processBlock = (rawBlock: string) => {
        let evName = 'message'
        const dataLines: string[] = []
        for (const line of rawBlock.split(/\r?\n/)) {
          if (line.startsWith('event:')) evName = line.slice(6).trim()
          else if (line.startsWith('data:')) dataLines.push(line.slice(5).trim())
        }
        const dataStr = dataLines.join('\n')
        if (!dataStr) return
        try {
          const parsed = JSON.parse(dataStr)
          if (evName === 'start' && parsed.runId) {
            activeRunId.current = String(parsed.runId)
          } else if (evName === 'trace') {
            setStreamTraces(prev => [...prev, parsed as ToolTrace])
          } else if (evName === 'card') {
            setStreamCards(prev => [...prev, parsed as AgentCard])
          } else if (evName === 'delta' && parsed.text) {
            setStreamText(prev => prev + String(parsed.text))
          } else if (evName === 'done') {
            doneResult = parsed as TurnResult
          } else if (evName === 'error') {
            setError(parsed.message || '参谋处理失败')
          }
        } catch {}
      }

      while (true) {
        const { done, value } = await reader.read()
        if (done) break
        buffer += decoder.decode(value, { stream: true })
        const parts = buffer.split(/\r?\n\r?\n/)
        buffer = parts.pop() || ''
        for (const p of parts) if (p.trim()) processBlock(p)
      }
      if (buffer.trim()) processBlock(buffer)

      if (doneResult) {
        const r = doneResult as TurnResult
        setSessionId(r.sessionId)
        if (effectiveScopeKey) setActiveScopeKey(effectiveScopeKey)
        if (!r.cancelled && (r.reply || r.cards.length > 0)) {
          setMessages(prev => [
            ...prev,
            {
              id: r.messageId || ('msg-' + Date.now()),
              sessionId: r.sessionId,
              role: 'assistant',
              content: r.reply,
              traces: r.traces || [],
              cards: r.cards || [],
              tierUsed: r.tierUsed,
              modelUsed: r.modelUsed,
              createdAt: new Date().toISOString(),
            },
          ])
        }
        if (r.warning && !r.cancelled) {
          setError(r.warning)
        }
        void loadWorkbench()
      }
    } catch (e) {
      if ((e as Error)?.name !== 'AbortError') {
        setError((e as Error)?.message || '连接中断，请稍后重试。')
      }
    } finally {
      activeRunId.current = null
      abortRef.current = null
      setStreaming(false)
      setStreamText('')
      setStreamTraces([])
      setStreamCards([])
    }
  }, [activeScopeKey, attachments, context, draft, loadWorkbench, sessionId, streaming, uploadingAttachment])

  const updateProposal = useCallback((updated: ProposalDto) => {
    setProposalsById(prev => ({ ...prev, [updated.id]: updated }))
    if (updated.proposalType === 'SAVE_JOB_INTEL' && (updated.status === 'APPLIED' || updated.status === 'UNDONE')) {
      setIntelMutationTick(t => t + 1)
    }
    void loadWorkbench()
  }, [loadWorkbench])

  const setActiveModelName = useCallback((nextModel: string) => {
    setBrief(prev => (prev ? { ...prev, activeModelName: nextModel } : prev))
  }, [])

  return (
    <AdvisorSessionContext.Provider
      value={{
        brief,
        loadingBrief,
        advisorEnabled,
        tracks,
        activeSupportsVision,
        setActiveSupportsVision,
        sessionId,
        activeScopeKey,
        intelMutationTick,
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
        drawerOpen,
        openDrawer,
        closeDrawer,
        activateContextInPlace,
        registerInPlaceToggle,
        continueInFullPage,
        loadWorkbench,
        enableAdvisorNow,
        openSession,
        deleteSession,
        startNewChat,
        handleIncomingFiles,
        sendMessage,
        cancelStreaming,
        updateProposal,
        setActiveModelName,
      }}
    >
      {children}
    </AdvisorSessionContext.Provider>
  )
}

export function useAdvisorSession() {
  const ctx = useContext(AdvisorSessionContext)
  if (!ctx) throw new Error('useAdvisorSession must be used inside AdvisorSessionProvider')
  return ctx
}
