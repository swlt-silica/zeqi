export type RuntimeTier = 'NATIVE_TOOLS' | 'JSON_PLAN' | 'DETERMINISTIC_FALLBACK' | 'ZERO_KEY'

export type ToolTrace = {
  toolName: string
  label: string
  authLevel: string
  ok: boolean
  elapsedMs: number
}

export type AgentCard = {
  type:
    | 'JOB_RECOMMENDATIONS'
    | 'TAILOR_CANDIDATE'
    | 'MEMORY_PROPOSAL'
    | 'JOB_INTEL_PROPOSAL'
    | 'COMPANY_BRIEF'
    | 'INTERVIEW_PREP_ACTION'
    | 'FUNNEL_BRIEF'
    | 'UI_HANDOFF'
    | 'USER_ATTACHMENTS'
    | string
  payload: Record<string, unknown>
}

export type ProposalDto = {
  id: string
  sessionId: string | null
  proposalType: 'SAVE_CAREER_FACT' | 'SAVE_MEMORY_NOTE' | 'SAVE_JOB_INTEL' | string
  title: string
  summary: string
  payload: Record<string, unknown>
  status: 'PENDING' | 'APPLIED' | 'REJECTED' | 'UNDONE' | string
  appliedTargetId: string | null
  createdAt: string
  updatedAt: string
}

export type SessionSummary = {
  id: string
  title: string
  messageCount: number
  createdAt: string
  updatedAt: string
  context?: Record<string, unknown>
}

export type ChatMessageDto = {
  id: string
  sessionId: string
  role: 'user' | 'assistant' | string
  content: string
  traces: ToolTrace[]
  cards: AgentCard[]
  tierUsed?: string | null
  modelUsed?: string | null
  createdAt: string
}

export type SessionDetail = {
  session: SessionSummary
  messages: ChatMessageDto[]
  proposals: ProposalDto[]
}

export type TurnResult = {
  sessionId: string
  messageId: string | null
  reply: string
  tierUsed: RuntimeTier
  modelUsed: string
  traces: ToolTrace[]
  cards: AgentCard[]
  cancelled: boolean
  warning?: string | null
}

export type WorkbenchHighlight = {
  kind: string
  title: string
  detail: string
  actionLabel: string
  actionType: 'NAVIGATE' | 'CHAT_PROMPT' | string
  href?: string | null
  promptText?: string | null
}

export type WorkbenchProgressItem = {
  kind: string
  platform?: string | null
  jobId?: number | null
  trackId?: number | null
  company: string
  title: string
  summary: string
  actionLabel: string
  actionType: 'NAVIGATE' | 'CHAT_PROMPT' | string
  href?: string | null
  promptText?: string | null
}

export type WorkbenchBrief = {
  greeting: string
  headline: string
  aiConfigured: boolean
  agentEnabled?: boolean
  activeModelName?: string
  dailyTokenBudget: number
  todayAgentTokens: number
  masterCount: number
  tailoredCount: number
  trackCount: number
  activeMemoryCount?: number
  activeMasterTitle?: string
  recentJobsCount: number
  highScoreJobsCount: number
  riskJobsCount: number
  pendingProposalsCount: number
  highlights: WorkbenchHighlight[]
  recentProgress: WorkbenchProgressItem[]
  recentSessions: SessionSummary[]
}

export type QuickPromptOption = {
  label: string
  prompt: string
  sceneHint?: string
}

export type ChatContextAttachment = {
  label: string
  subtitle?: string
  scopeKey?: string
  companyName?: string
  industry?: string
  city?: string
  platform?: string
  jobId?: number
  trackId?: number
  resumeId?: number
  workspaceId?: number
  draftStage?: 'CANDIDATE' | 'ACCEPTED'
  expectedUpdatedAt?: string
  questionId?: string
  sceneHint?: string
  quickPrompts?: QuickPromptOption[]
}
