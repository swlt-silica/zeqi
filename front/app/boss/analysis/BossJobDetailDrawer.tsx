"use client"

import { useEffect, useMemo, useRef, useState } from "react"
import { createPortal } from "react-dom"
import Link from "next/link"
import { Button } from "@/components/ui/button"
import { InfoTip, Tooltip } from "@/components/ui/tooltip"
import { handleControlledJobLinkClick } from "@/lib/controlled-browser"
import { extractCleanJobMeta, filterRedundantJobLabels } from "@/lib/job-meta-display"
import {
  Activity,
  AlertTriangle,
  Archive,
  ArrowLeft,
  ArrowUpRight,
  Building2,
  Check,
  ChevronDown,
  ChevronUp,
  Clock,
  Copy,
  ExternalLink,
  FileText,
  Layers,
  Loader2,
  MapPin,
  MessageSquarePlus,
  MoreHorizontal,
  Plus,
  RefreshCw,
  RotateCcw,
  Search,
  ShieldAlert,
  Sparkles,
  Star,
  User,
  X,
} from "lucide-react"
import { AdvisorChatCore } from "@/app/assistant/AdvisorChatCore"
import { useAdvisorSession } from "@/app/assistant/AdvisorSessionProvider"
import AiDeepReportPanel, {
  type AnalysisTask,
  type CompanySnapshot,
  type EvidenceItem,
  type RedFlagItem,
} from "./AiDeepReportPanel"
import JobIntelPanel from "./JobIntelPanel"
import NegotiationCard from "./NegotiationCard"
import { trackerStageLabel, type ApplicationTracker } from "./ApplicationTrackerBar"
import CompanyResearchSection, { type SavedCompanyNotes } from "./CompanyResearchSection"
import { useAiActionConfirm } from "@/app/components/useAiActionConfirm"
import { getPlatformDescriptor, type PlatformId } from "@/lib/platforms"
import { buildExploreUrl, notifyStarsChanged } from "@/lib/explore-search"
import {
  classifyVetoShortcutTargets,
  formatVetoReasonsForDisplay,
  maskVetoReasonForPrivacy,
} from "@/lib/veto-display"
import { usePrivacy } from "@/app/components/PrivacyProvider"
import { API_BASE } from "@/lib/api"
import { getTrackColorStyle, type TrackScoreSummary } from "@/app/preferences/components/job-track-types"
import SoeNoticeScreeningPanel from "@/app/soe/components/SoeNoticeScreeningPanel"
import {
  formatCompanyTierLabel,
  formatDeadlineCountdown,
  formatRecruitmentTypeLabel,
} from "@/app/soe/components/soe-types"

export type JobChangeItem = {
  id?: number
  platform?: string
  sourceRowId?: number
  jobKey?: string
  companyName?: string
  jobName?: string
  fieldName?: string
  changeType: string
  changeLabel?: string
  oldValue?: string | null
  newValue?: string | null
  summary?: string
  detectedAt?: string
}

export type DimensionScore = {
  key: string
  label: string
  axis: string
  status: "SCORED" | "UNKNOWN"
  score?: number | null
  confidence?: string
  reason?: string
}

export type EvaluationSummary = {
  evalStage: string
  totalScore?: number | null
  subjectiveScore?: number | null
  objectiveScore?: number | null
  riskPenalty?: number | null
  grade?: string
  quadrantLabel?: string
  vetoTriggered?: boolean
  vetoReasons?: string[]
  coverageRatio?: number | null
  scoredCount?: number
  totalDimensionCount?: number
  overallConfidence?: string
  recommendReasons?: string[]
  dimensions?: Record<string, DimensionScore>
  stale?: boolean
  modelUsed?: string
  analyzedAt?: string
}

export type CompanyResearchBadge = {
  redFlagCount: number
  highRiskCount: number
  redFlagHighlights?: string[]
  hasUserNotes: boolean
  userNotesPreview?: string | null
  hasCachedResearch?: boolean
  cacheExpired?: boolean
}

export type CrossPlatformJobRef = {
  platform: string
  platformLabel: string
  sourceRowId?: number
  jobName?: string
  salary?: string
  deliveryStatus?: string
  sameRole?: boolean
}

export type BossJob = {
  platform?: string
  id: number
  jobKey?: string
  companyName?: string
  jobName?: string
  salary?: string
  parsedSalaryMedianK?: number | null
  location?: string
  district?: string
  distanceKm?: number | null
  distanceNotApplicable?: boolean | null
  experience?: string
  degree?: string
  hrName?: string
  hrPosition?: string
  hrActiveStatus?: string
  hrStatusObservedAt?: string
  deliveryStatus?: string
  jobUrl?: string
  recruitmentStatus?: string
  companyAddress?: string
  industry?: string
  introduce?: string
  financingStage?: string
  companyScale?: string
  jobDescription?: string
  jobLabels?: string[]
  searchKeywords?: string[]
  sourceType?: string
  sourceExpectId?: string | null
  sourceExpectLabel?: string | null
  platformFavorite?: boolean
  starred?: boolean
  starredAt?: string | null
  createdAt?: string
  firstSeenAt?: string
  lastSeenAt?: string
  lastDetailFetchedAt?: string
  closedAt?: string
  seenCount?: number
  observationStatus?: string
  platformClosed?: boolean
  userIgnored?: boolean
  userArchived?: boolean
  staleArchived?: boolean
  baseline?: boolean
  observedDays?: number | null
  demotedByUnseen?: boolean
  linkInvalid?: boolean
  linkInvalidNote?: string | null
  linkFallback?: boolean
  fallbackExternalUrl?: string | null
  companyActiveJobCount?: number
  responseHeat?: "HOT" | "WARM" | "NORMAL" | "COLD"
  responseHeatLabel?: string
  vacancyStage?: string
  vacancyStageLabel?: string
  hasRecentChanges?: boolean
  recentChanges?: JobChangeItem[]
  preScreen?: EvaluationSummary | null
  aiDeep?: EvaluationSummary | null
  tracker?: ApplicationTracker | null
  crossPlatformMatches?: CrossPlatformJobRef[]
  trackIds?: number[]
  bestTrackId?: number | null
  bestTrackName?: string | null
  bestTrackColor?: string | null
  orphanedTrack?: boolean
  trackScores?: TrackScoreSummary[]
  // 央国企招聘（soe）专属可选元数据
  deadlineAt?: string | null
  recruitmentType?: string | null
  majorRequirements?: string | null
  sourceSubPlatform?: string | null
  officialDomain?: string | null
  entryType?: string | null
  companyNature?: string | null
  companyTier?: string | null
  riskFlags?: string[]
  companyResearchBadge?: CompanyResearchBadge | null
}

export type UserPreferenceHint = {
  homeCity?: string | null
  coreSkills: string[]
  bonusSkills: string[]
  preferredDistricts: string[]
  expectedSalaryMinK?: number | null
  expectedSalaryMaxK?: number | null
  dimensionWeights: Record<string, number>
}

export type DrawerTab = "jd" | "score" | "company" | "ai" | "intel"

type DrawerCompanyResearchState = {
  scopeKey: string
  loading: boolean
  notesLoaded: boolean
  error: string | null
  hasCachedResearch: boolean
  cacheExpired: boolean
  cacheVersion: number
  snapshot: CompanySnapshot | null
  evidences: EvidenceItem[]
  redFlags: RedFlagItem[]
  userNotes: string | null
  userNotesUpdatedAt: string | null
  searchConfigured: boolean
  configuredSearchProvider: string
  zhilianCardSupported: boolean
}

const RISK_HIGHLIGHT_TERMS = [
  "外包",
  "驻场",
  "劳务派遣",
  "派遣",
  "代招",
  "委托招聘",
  "代理招聘",
  "大小周",
  "单休",
  "无双休",
  "调休",
  "出差",
  "倒班",
  "轮班",
  "夜班",
  "高强度加班",
  "抗压能力强",
]

function escapeRegex(s: string): string {
  return s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")
}

function isAsciiWord(s: string): boolean {
  return /^[a-zA-Z0-9_+#.-]+$/.test(s)
}

function renderHighlightedJd(
  text: string,
  coreSkills: string[],
  bonusSkills: string[]
) {
  if (!text) return null
  type TermSpec = { term: string; lower: string; kind: "core" | "bonus" | "risk"; ascii: boolean }
  const seen = new Set<string>()
  const specs: TermSpec[] = []

  const addTerms = (list: string[], kind: "core" | "bonus" | "risk") => {
    for (const raw of list) {
      const t = (raw || "").trim()
      if (t.length < 2) continue
      const lower = t.toLowerCase()
      if (seen.has(lower)) continue
      seen.add(lower)
      specs.push({ term: t, lower, kind, ascii: isAsciiWord(t) })
    }
  }

  addTerms(coreSkills, "core")
  addTerms(bonusSkills, "bonus")
  addTerms(RISK_HIGHLIGHT_TERMS, "risk")

  if (specs.length === 0) {
    return <div className="whitespace-pre-wrap text-sm leading-7 text-foreground/90">{text}</div>
  }

  specs.sort((a, b) => b.term.length - a.term.length)
  const kindMap = new Map(specs.map((s) => [s.lower, s.kind]))
  const pattern = specs
    .map((s) => (s.ascii ? `(?<![a-zA-Z0-9_])${escapeRegex(s.term)}(?![a-zA-Z0-9_])` : escapeRegex(s.term)))
    .join("|")

  let regex: RegExp
  try {
    regex = new RegExp(`(${pattern})`, "gi")
  } catch {
    return <div className="whitespace-pre-wrap text-sm leading-7 text-foreground/90">{text}</div>
  }

  const parts = text.split(regex)
  return (
    <div className="whitespace-pre-wrap text-sm leading-7 text-foreground/90">
      {parts.map((part, i) => {
        if (!part) return null
        const kind = kindMap.get(part.toLowerCase())
        if (!kind) return <span key={i}>{part}</span>
        const cls =
          kind === "core"
            ? "rounded bg-emerald-500/20 px-1 py-0.5 font-semibold text-emerald-900 dark:text-emerald-200"
            : kind === "bonus"
            ? "rounded bg-cyan-500/20 px-1 py-0.5 font-medium text-cyan-900 dark:text-cyan-200"
            : "rounded bg-rose-500/20 px-1 py-0.5 font-semibold text-rose-900 dark:text-rose-200"
        return (
          <mark key={i} className={cls}>
            {part}
          </mark>
        )
      })}
    </div>
  )
}

function formatDateTime(s?: string) {
  if (!s) return "-"
  return s.replace("T", " ").slice(0, 16)
}

function gradeBadgeClass(grade?: string) {
  switch (grade) {
    case "S":
      return "bg-emerald-500 text-white"
    case "A":
      return "bg-blue-500 text-white"
    case "B":
      return "bg-cyan-500 text-white"
    case "C":
      return "bg-amber-500 text-white"
    case "D":
      return "bg-red-500 text-white"
    default:
      return "bg-slate-400 text-white"
  }
}

function changeTypeBadgeClass(changeType?: string) {
  switch (changeType) {
    case "SALARY_UP":
    case "REQ_RELAXED":
      return "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300 border-emerald-500/30"
    case "SALARY_DOWN":
    case "CLOSED":
      return "bg-rose-500/15 text-rose-700 dark:text-rose-300 border-rose-500/30"
    case "REQ_TIGHTENED":
    case "HR_COOLED":
      return "bg-amber-500/15 text-amber-800 dark:text-amber-300 border-amber-500/30"
    case "REOPENED":
    case "HR_WARMED":
      return "bg-sky-500/15 text-sky-700 dark:text-sky-300 border-sky-500/30"
    case "JD_UPDATED":
      return "bg-violet-500/15 text-violet-700 dark:text-violet-300 border-violet-500/30"
    default:
      return "bg-slate-100 text-slate-700 dark:bg-white/10 dark:text-slate-300 border-slate-200 dark:border-white/15"
  }
}

function vacancyStageBadgeClass(stage?: string) {
  switch (stage) {
    case "FRESH_HOT":
      return "bg-emerald-500/15 text-emerald-700 dark:text-emerald-300"
    case "FRESH":
      return "bg-teal-500/15 text-teal-700 dark:text-teal-300"
    case "BASELINE":
      return "bg-indigo-500/12 text-indigo-700 dark:text-indigo-300"
    case "LONG_ACTIVE":
      return "bg-amber-500/15 text-amber-800 dark:text-amber-300"
    case "ZOMBIE_RISK":
      return "bg-rose-500/15 text-rose-700 dark:text-rose-300"
    case "CLOSED":
      return "bg-slate-200 text-slate-600 dark:bg-white/10 dark:text-slate-300"
    default:
      return "bg-slate-100 text-slate-700 dark:bg-white/10 dark:text-slate-300"
  }
}

export default function BossJobDetailDrawer({
  platform = "boss",
  job,
  selectedTrackId = null,
  activeTab,
  onTabChange,
  currentIndex,
  totalOnPage,
  onPrev,
  onNext,
  onClose,
  prefHint,
  deliveringId,
  updatingObsId,
  blacklistingCompany,
  ignoreDisabledReason,
  onDeliver,
  onMarkDelivered,
  onUnmarkDelivered,
  originalJobUrl,
  originalJobUrlFallback = false,
  onFetchOriginalJd,
  fetchingOriginalJd = false,
  originalJdError,
  autoFetchSkipHint,
  onToggleIgnore,
  onMarkClosed,
  onBlacklistCompany,
  onQueueAiDeep,
  aiTaskForTrack,
  aiReportRefreshKey = 0,
  onReportNotice,
  onTrackerChanged,
  onCompanyNotesChanged,
  onCompanyResearchRefreshed,
  onSoeJobsImported,
  onToggleStar,
  disableEnterAnimation,
}: {
  platform?: PlatformId
  job: BossJob | null
  selectedTrackId?: number | null
  activeTab: DrawerTab
  onTabChange: (tab: DrawerTab) => void
  currentIndex: number
  totalOnPage: number
  onPrev: () => void
  onNext: () => void
  onClose: () => void
  prefHint: UserPreferenceHint
  deliveringId: number | null
  updatingObsId: number | null
  blacklistingCompany: string | null
  ignoreDisabledReason?: string
  onDeliver?: (job: BossJob, customGreeting?: string, explicitTrackId?: number | null) => void
  onMarkDelivered?: (job: BossJob) => void
  onUnmarkDelivered?: (job: BossJob) => void
  originalJobUrl?: string
  originalJobUrlFallback?: boolean
  onFetchOriginalJd?: () => void
  fetchingOriginalJd?: boolean
  originalJdError?: string | null
  autoFetchSkipHint?: string | null
  onOpenOfferFollow?: () => void
  onToggleIgnore: (job: BossJob) => void
  onMarkClosed?: (job: BossJob) => void
  onBlacklistCompany: (companyName?: string) => void
  onQueueAiDeep: (jobs: BossJob[], forceRefreshCompany?: boolean, explicitTrackId?: number | null) => void
  aiTaskForTrack?: (trackId: number | null) => AnalysisTask | null
  aiReportRefreshKey?: number
  onReportNotice?: (notice: { success: boolean; text: string }) => void
  onTrackerChanged?: (jobId: number, next: ApplicationTracker | null) => void
  onCompanyNotesChanged?: (jobId: number, notes: SavedCompanyNotes) => void
  onCompanyResearchRefreshed?: (jobId: number) => void
  onSoeJobsImported?: () => void
  onToggleStar?: (job: BossJob, nextStarred: boolean, explicitTrackId?: number | null) => void | Promise<void>
  disableEnterAnimation?: boolean
}) {
  const { privacyMode } = usePrivacy()
  const { confirmAiAction, aiConfirmDialog } = useAiActionConfirm()
  const {
    advisorEnabled,
    drawerOpen: globalAdvisorDrawerOpen,
    intelMutationTick,
    activateContextInPlace,
    registerInPlaceToggle,
    continueInFullPage,
    startNewChat,
    messages: advisorMessages,
    streaming: advisorStreaming,
  } = useAdvisorSession()
  const [advisorView, setAdvisorView] = useState(false)
  const advisorViewRef = useRef(advisorView)
  advisorViewRef.current = advisorView
  const openAdvisorRef = useRef<() => void>(() => {})
  const platformDesc = getPlatformDescriptor(platform)
  const [copiedField, setCopiedField] = useState<string | null>(null)
  const initialTrackId = selectedTrackId ?? job?.bestTrackId ?? job?.trackScores?.[0]?.trackId ?? null
  const [viewTrackId, setViewTrackId] = useState(initialTrackId)
  const [trackOverrideJob, setTrackOverrideJob] = useState<BossJob | null>(null)
  const [loadingTrackView, setLoadingTrackView] = useState(false)
  const [intelRefreshTick, setIntelRefreshTick] = useState(0)
  const [companyReloadTick, setCompanyReloadTick] = useState(0)
  const [companyResearch, setCompanyResearch] = useState<DrawerCompanyResearchState | null>(null)
  const [refreshingCompanyScope, setRefreshingCompanyScope] = useState<string | null>(null)
  const [localStarOverride, setLocalStarOverride] = useState<{ key: string; starred: boolean } | null>(null)
  const [localTrackerOverride, setLocalTrackerOverride] = useState<{ key: string; tracker: ApplicationTracker | null } | null>(null)
  const [togglingStar, setTogglingStar] = useState(false)
  const [showFooterMoreMenu, setShowFooterMoreMenu] = useState(false)
  const [showDeliverSplitMenu, setShowDeliverSplitMenu] = useState(false)
  const footerMoreRef = useRef<HTMLDivElement | null>(null)
  const deliverSplitRef = useRef<HTMLDivElement | null>(null)
  const trackViewSeqRef = useRef(0)
  const companyReqSeqRef = useRef(0)
  const companyScopeKey = job?.companyName?.trim()
    ? JSON.stringify([platform, job.id, job.companyName.trim(), job.industry ?? "", job.location ?? ""])
    : ""
  const activeCompanyScopeRef = useRef(companyScopeKey)
  activeCompanyScopeRef.current = companyScopeKey

  const currentStarKey = job ? `${platform}:${job.id}` : ""
  const isJobStarred =
    localStarOverride && localStarOverride.key === currentStarKey
      ? localStarOverride.starred
      : Boolean(job?.starred)

  const handleStarButtonClick = async () => {
    if (!job || togglingStar) return
    const nextStarred = !isJobStarred
    setTogglingStar(true)
    setLocalStarOverride({ key: currentStarKey, starred: nextStarred })
    try {
      if (onToggleStar) {
        await onToggleStar(job, nextStarred, viewTrackId ?? selectedTrackId ?? null)
      } else {
        const res = await fetch(`${API_BASE}/api/scoring/stars/toggle`, {
          method: "POST",
          headers: { "Content-Type": "application/json" },
          body: JSON.stringify({
            platform,
            sourceRowId: job.id,
            jobKey: job.jobKey,
            starred: nextStarred,
            trackId: viewTrackId ?? selectedTrackId ?? null,
          }),
        })
        const data = await res.json().catch(() => ({}))
        if (!res.ok || !data.success) {
          setLocalStarOverride({ key: currentStarKey, starred: !nextStarred })
          onReportNotice?.({ success: false, text: data.message || "更新星标状态失败" })
        } else {
          notifyStarsChanged(typeof data.starredCount === "number" ? data.starredCount : undefined)
          onReportNotice?.({ success: true, text: nextStarred ? "已加入「我关注的岗位」" : "已取消关注" })
        }
      }
    } catch (err) {
      setLocalStarOverride({ key: currentStarKey, starred: !nextStarred })
      const msg = err instanceof Error && err.message ? err.message : "更新星标状态失败，请检查后端连接"
      onReportNotice?.({ success: false, text: msg })
    } finally {
      setTogglingStar(false)
    }
  }

  useEffect(() => {
    setLocalStarOverride(null)
  }, [platform, job?.id, job?.starred])

  useEffect(() => {
    setLocalTrackerOverride(null)
  }, [platform, job?.id, job?.tracker, job?.deliveryStatus])

  useEffect(() => {
    trackViewSeqRef.current += 1
    setViewTrackId(initialTrackId)
    setTrackOverrideJob(null)
    setLoadingTrackView(false)
    setShowFooterMoreMenu(false)
    setShowDeliverSplitMenu(false)
    setAdvisorView(false)
  }, [platform, job?.id, initialTrackId])

  useEffect(() => {
    if (!job || activeTab !== "company" || !companyScopeKey) return
    const targetScope = companyScopeKey
    const reqSeq = ++companyReqSeqRef.current
    const controller = new AbortController()
    const params = new URLSearchParams()
    params.set("companyName", job.companyName!.trim())
    if (job.industry) params.set("industry", job.industry)
    if (job.location) params.set("cityHint", job.location)
    params.set("platform", platform)
    params.set("jobId", String(job.id))
    if (job.jobKey) params.set("jobKey", job.jobKey)
    if (job.jobUrl) params.set("jobUrl", job.jobUrl)

    setCompanyResearch((prev) =>
      prev && prev.scopeKey === targetScope
        ? { ...prev, loading: true, error: null }
        : {
            scopeKey: targetScope,
            loading: true,
            notesLoaded: false,
            error: null,
            hasCachedResearch: false,
            cacheExpired: false,
            cacheVersion: 0,
            snapshot: null,
            evidences: [],
            redFlags: [],
            userNotes: null,
            userNotesUpdatedAt: null,
            searchConfigured: false,
            configuredSearchProvider: "NONE",
            zhilianCardSupported: platform === "zhilian",
          }
    )

    void (async () => {
      try {
        const res = await fetch(`${API_BASE}/api/scoring/company-research?${params.toString()}`, {
          cache: "no-store",
          signal: controller.signal,
        })
        const data = await res.json().catch(() => ({}))
        if (controller.signal.aborted || reqSeq !== companyReqSeqRef.current || activeCompanyScopeRef.current !== targetScope) {
          return
        }
        if (!res.ok || !data.success) {
          setCompanyResearch((prev) => ({
            scopeKey: targetScope,
            loading: false,
            notesLoaded: prev && prev.scopeKey === targetScope ? prev.notesLoaded : false,
            error: typeof data.message === "string" && data.message ? data.message : `HTTP ${res.status}`,
            hasCachedResearch: prev && prev.scopeKey === targetScope ? prev.hasCachedResearch : false,
            cacheExpired: prev && prev.scopeKey === targetScope ? prev.cacheExpired : false,
            cacheVersion: prev && prev.scopeKey === targetScope ? prev.cacheVersion : 0,
            snapshot: prev && prev.scopeKey === targetScope ? prev.snapshot : null,
            evidences: prev && prev.scopeKey === targetScope ? prev.evidences : [],
            redFlags: prev && prev.scopeKey === targetScope ? prev.redFlags : [],
            userNotes: prev && prev.scopeKey === targetScope ? prev.userNotes : null,
            userNotesUpdatedAt: prev && prev.scopeKey === targetScope ? prev.userNotesUpdatedAt : null,
            searchConfigured: prev && prev.scopeKey === targetScope ? prev.searchConfigured : false,
            configuredSearchProvider: prev && prev.scopeKey === targetScope ? prev.configuredSearchProvider : "NONE",
            zhilianCardSupported: prev && prev.scopeKey === targetScope ? prev.zhilianCardSupported : platform === "zhilian",
          }))
          return
        }
        setCompanyResearch({
          scopeKey: targetScope,
          loading: false,
          notesLoaded: true,
          error: null,
          hasCachedResearch: Boolean(data.hasCachedResearch),
          cacheExpired: Boolean(data.cacheExpired),
          cacheVersion: Number(data.cacheVersion ?? 0),
          snapshot: (data.snapshot as CompanySnapshot | null) ?? null,
          evidences: Array.isArray(data.evidences) ? (data.evidences as EvidenceItem[]) : [],
          redFlags: Array.isArray(data.redFlags) ? (data.redFlags as RedFlagItem[]) : [],
          userNotes: typeof data.userNotes === "string" ? data.userNotes : null,
          userNotesUpdatedAt: typeof data.userNotesUpdatedAt === "string" ? data.userNotesUpdatedAt : null,
          searchConfigured: Boolean(data.searchConfigured),
          configuredSearchProvider: typeof data.configuredSearchProvider === "string" ? data.configuredSearchProvider : "NONE",
          zhilianCardSupported: Boolean(data.zhilianCardSupported),
        })
      } catch (err) {
        if (controller.signal.aborted || reqSeq !== companyReqSeqRef.current || activeCompanyScopeRef.current !== targetScope) {
          return
        }
        setCompanyResearch((prev) => ({
          scopeKey: targetScope,
          loading: false,
          notesLoaded: prev && prev.scopeKey === targetScope ? prev.notesLoaded : false,
          error: err instanceof Error && err.message ? err.message : "加载公司背调缓存失败",
          hasCachedResearch: prev && prev.scopeKey === targetScope ? prev.hasCachedResearch : false,
          cacheExpired: prev && prev.scopeKey === targetScope ? prev.cacheExpired : false,
          cacheVersion: prev && prev.scopeKey === targetScope ? prev.cacheVersion : 0,
          snapshot: prev && prev.scopeKey === targetScope ? prev.snapshot : null,
          evidences: prev && prev.scopeKey === targetScope ? prev.evidences : [],
          redFlags: prev && prev.scopeKey === targetScope ? prev.redFlags : [],
          userNotes: prev && prev.scopeKey === targetScope ? prev.userNotes : null,
          userNotesUpdatedAt: prev && prev.scopeKey === targetScope ? prev.userNotesUpdatedAt : null,
          searchConfigured: prev && prev.scopeKey === targetScope ? prev.searchConfigured : false,
          configuredSearchProvider: prev && prev.scopeKey === targetScope ? prev.configuredSearchProvider : "NONE",
          zhilianCardSupported: prev && prev.scopeKey === targetScope ? prev.zhilianCardSupported : platform === "zhilian",
        }))
      }
    })()

    return () => controller.abort()
  }, [activeTab, platform, job?.id, companyScopeKey, aiReportRefreshKey, companyReloadTick])

  useEffect(() => {
    if (!showFooterMoreMenu && !showDeliverSplitMenu) return
    const handleOutside = (e: MouseEvent) => {
      const target = e.target as Node
      if (showFooterMoreMenu && !footerMoreRef.current?.contains(target)) {
        setShowFooterMoreMenu(false)
      }
      if (showDeliverSplitMenu && !deliverSplitRef.current?.contains(target)) {
        setShowDeliverSplitMenu(false)
      }
    }
    document.addEventListener("mousedown", handleOutside)
    return () => document.removeEventListener("mousedown", handleOutside)
  }, [showFooterMoreMenu, showDeliverSplitMenu])

  const handleSwitchDrawerTrack = async (nextTrackId: number) => {
    if (!job || nextTrackId === viewTrackId) return
    const reqSeq = ++trackViewSeqRef.current
    const targetJobId = job.id
    setLoadingTrackView(true)
    try {
      const res = await fetch(
        `${API_BASE}/api/scoring/${platform}/recommendations/${targetJobId}?trackId=${nextTrackId}`,
        { cache: "no-store" }
      )
      const data = await res.json().catch(() => ({}))
      if (reqSeq !== trackViewSeqRef.current) return
      if (res.ok && data.success && data.item) {
        setTrackOverrideJob(data.item as BossJob)
        setViewTrackId(nextTrackId)
      }
    } catch {
      // 静默回退到基础快照
    } finally {
      if (reqSeq === trackViewSeqRef.current) {
        setLoadingTrackView(false)
      }
    }
  }

  useEffect(() => {
    if (!job) return
    const handleKeyDown = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null
      const inInput =
        target &&
        (target.tagName === "INPUT" || target.tagName === "TEXTAREA" || target.tagName === "SELECT" || target.isContentEditable)
      if (e.key === "Escape") {
        if (e.defaultPrevented || globalAdvisorDrawerOpen) return
        e.preventDefault()
        if (advisorView) {
          setAdvisorView(false)
          return
        }
        if (showFooterMoreMenu || showDeliverSplitMenu) {
          setShowFooterMoreMenu(false)
          setShowDeliverSplitMenu(false)
          return
        }
        onClose()
      } else if (!inInput && !advisorView && e.key === "ArrowUp") {
        e.preventDefault()
        onPrev()
      } else if (!inInput && !advisorView && e.key === "ArrowDown") {
        e.preventDefault()
        onNext()
      }
    }
    window.addEventListener("keydown", handleKeyDown)
    return () => window.removeEventListener("keydown", handleKeyDown)
  }, [job, onClose, onPrev, onNext, showFooterMoreMenu, showDeliverSplitMenu, advisorView, globalAdvisorDrawerOpen])

  // 岗位详情打开期间接管 Alt+K：原地切进/切出本抽屉内的参谋视图，绝不叠开第二抽屉（用 ref 判断，避免 updater 内跨组件 setState）
  useEffect(() => {
    if (!job || !advisorEnabled) return
    registerInPlaceToggle(() => {
      if (advisorViewRef.current) setAdvisorView(false)
      else openAdvisorRef.current()
    })
    return () => registerInPlaceToggle(null)
  }, [job, advisorEnabled, registerInPlaceToggle])

  const jdRendered = useMemo(() => {
    if (!job?.jobDescription) return null
    return renderHighlightedJd(job.jobDescription, prefHint.coreSkills, prefHint.bonusSkills)
  }, [job?.jobDescription, prefHint.coreSkills, prefHint.bonusSkills])

  const copyText = async (label: string, content?: string) => {
    if (!content) return
    try {
      await navigator.clipboard.writeText(content)
      setCopiedField(label)
      setTimeout(() => setCopiedField(null), 1600)
    } catch {
      const ta = document.createElement("textarea")
      ta.value = content
      document.body.appendChild(ta)
      ta.select()
      document.execCommand("copy")
      document.body.removeChild(ta)
      setCopiedField(label)
      setTimeout(() => setCopiedField(null), 1600)
    }
  }

  if (!job || typeof document === "undefined") return null

  const hasTrackOverride = Boolean(trackOverrideJob && trackOverrideJob.id === job.id)
  const effectiveTracker =
    localTrackerOverride && localTrackerOverride.key === currentStarKey
      ? localTrackerOverride.tracker
      : job.tracker ?? null
  // 切换求职方向时仅替换方向维度评分快照；投递状态、跟进记录、忽略与停招状态始终以最新 job prop 为真源
  const activeJob: BossJob = hasTrackOverride
    ? {
        ...job,
        preScreen: trackOverrideJob!.preScreen,
        aiDeep: trackOverrideJob!.aiDeep,
        bestTrackId: trackOverrideJob!.bestTrackId ?? job.bestTrackId,
        bestTrackName: trackOverrideJob!.bestTrackName ?? job.bestTrackName,
        bestTrackColor: trackOverrideJob!.bestTrackColor ?? job.bestTrackColor,
        trackScores:
          job.trackScores && job.trackScores.length > 0
            ? job.trackScores
            : trackOverrideJob!.trackScores,
        tracker: effectiveTracker,
      }
    : effectiveTracker !== job.tracker
    ? { ...job, tracker: effectiveTracker }
    : job
  const handleDrawerTrackerChanged = (jobId: number, next: ApplicationTracker | null) => {
    if (jobId === job.id) {
      setLocalTrackerOverride({ key: currentStarKey, tracker: next })
    }
    onTrackerChanged?.(jobId, next)
  }
  const trackerStageUpper = (effectiveTracker?.stage || "").trim().toUpperCase()
  const isDelivered = job.deliveryStatus === "已投递"
  const deliveryStatusLabel = isDelivered
    ? platform === "soe"
      ? "已网申"
      : platformDesc.deliveryMode === "CHAT_GREETING"
      ? "已打招呼"
      : "已投递"
    : job.deliveryStatus || "未投递"
  // 仅当跟进已进入进阶阶段（已沟通/已约面/面试中/Offer/未通过/已放弃）时优先展示阶段；
  // 阶段仍为 APPLIED 时须结合真实 deliveryStatus，避免未投递仅记笔记或撤销投递保留笔记时顶部误显「已打招呼」
  const headerStatusLabel =
    effectiveTracker && trackerStageUpper && trackerStageUpper !== "APPLIED"
      ? effectiveTracker.stageLabel || trackerStageLabel(effectiveTracker.stage, platform)
      : deliveryStatusLabel
  const effectiveTrackId = viewTrackId ?? activeJob.bestTrackId ?? selectedTrackId
  const aiTask = aiTaskForTrack?.(effectiveTrackId) ?? null
  const pre = activeJob.preScreen
  const grade = pre?.grade || "-"
  const isIgnored = Boolean(job.userIgnored) || job.observationStatus === "IGNORED"
  const isClosed = Boolean(job.platformClosed) || job.observationStatus === "CLOSED_CONFIRMED"
  const explicitFallbackHref = originalJobUrlFallback && originalJobUrl ? originalJobUrl : null
  const jobFallbackHref = job.linkFallback && job.fallbackExternalUrl ? job.fallbackExternalUrl : null
  const effectiveLinkFallback = Boolean(explicitFallbackHref || jobFallbackHref)
  const effectiveExternalHref = explicitFallbackHref || jobFallbackHref || originalJobUrl || job.jobUrl || null
  const effectiveFallbackHref = explicitFallbackHref || jobFallbackHref || null
  const dimensionList = pre?.dimensions ? Object.values(pre.dimensions) : []
  const trackScores = job.trackScores && job.trackScores.length > 0 ? job.trackScores : (activeJob.trackScores ?? [])

  const handleOpenAdvisorView = () => {
    if (!advisorEnabled) return
    const company = (job.companyName || "").trim()
    const role = (job.jobName || "").trim()
    const advisorGrade = activeJob.aiDeep?.grade || grade
    const subtitleParts = [
      job.location?.trim(),
      job.salary?.trim(),
      advisorGrade && advisorGrade !== "-" ? `${advisorGrade} 级` : "",
    ].filter(Boolean)
    const targetTitle = company ? `${company} · ${role || "该岗位"}` : role || "该岗位"
    activateContextInPlace({
      label: targetTitle,
      subtitle: subtitleParts.join(" · ") || undefined,
      platform,
      jobId: job.id,
      trackId: effectiveTrackId ?? undefined,
      companyName: company || undefined,
      industry: job.industry?.trim() || undefined,
      city: job.location?.split(/[·\-\s,/]+/)[0]?.trim() || undefined,
      scopeKey: `job:${platform}:${job.id}`,
      quickPrompts: [
        {
          label: "这家公司和这个岗位值得投吗？",
          prompt: `请结合我的简历、岗位要求与已有的公司背调信息，评估「${targetTitle}」是否值得投递，指出核心匹配点与需要留意的风险。`,
        },
        {
          label: "这个岗位有哪些隐藏风险或需要向 HR 核实的点？",
          prompt: `请帮我检查「${targetTitle}」的 JD 描述、公司背调和已知情报，列出最值得向 HR 核实的 3 个关键问题。`,
        },
        {
          label: "帮我针对这个岗位改简历",
          prompt: `请针对「${targetTitle}」结合我的简历生成岗位定制草稿，并只基于我的真实经历优化表述。`,
          sceneHint: "TAILOR_RESUME",
        },
      ],
    })
    setAdvisorView(true)
  }
  openAdvisorRef.current = handleOpenAdvisorView

  return createPortal(
    <div
      className="fixed inset-0 z-[9990] flex justify-end bg-black/35 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-label="岗位详情核对抽屉"
      onMouseDown={(e) => {
        if (e.target === e.currentTarget) onClose()
      }}
    >
      <div
        className={`relative flex h-full w-full max-w-[650px] flex-col bg-white dark:bg-neutral-900 shadow-2xl border-l border-slate-200 dark:border-white/15${
          disableEnterAnimation ? "" : " animate-in slide-in-from-right duration-200"
        }`}
      >
        {/* 同容器视图切换：切到参谋时通过 hidden 保留详情 DOM，确保返回后 JD 滚动位置、未保存笔记、方向视角与列表筛选 100% 不丢失 */}
        <div className={advisorView && advisorEnabled ? "hidden" : "flex min-h-0 flex-1 flex-col"}>
        {/* 顶部导航条：上一条 / 下一条 + 关闭 */}
        <div className="flex items-center justify-between gap-2 border-b border-slate-200/80 dark:border-white/10 px-5 py-3 bg-slate-50/80 dark:bg-white/5">
          <div className="flex items-center gap-2 text-xs text-muted-foreground">
            <div className="inline-flex items-center rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection overflow-hidden">
              <Tooltip content="上一条（键盘 ↑）">
                <button
                  type="button"
                  disabled={currentIndex <= 0}
                  onClick={onPrev}
                  className="inline-flex items-center gap-0.5 px-2 py-1 hover:bg-slate-100 dark:hover:bg-white/10 disabled:opacity-35"
                >
                  <ChevronUp className="h-3.5 w-3.5" /> 上一条
                </button>
              </Tooltip>
              <span className="w-px h-4 bg-slate-200 dark:bg-white/15" />
              <Tooltip content="下一条（键盘 ↓）">
                <button
                  type="button"
                  disabled={currentIndex < 0 || currentIndex >= totalOnPage - 1}
                  onClick={onNext}
                  className="inline-flex items-center gap-0.5 px-2 py-1 hover:bg-slate-100 dark:hover:bg-white/10 disabled:opacity-35"
                >
                  下一条 <ChevronDown className="h-3.5 w-3.5" />
                </button>
              </Tooltip>
            </div>
            {currentIndex >= 0 && (
              <Tooltip content="支持键盘 ↑ / ↓ 切换岗位，Esc 关闭抽屉">
                <span className="tabular-nums cursor-help">
                  {currentIndex + 1} / {totalOnPage}
                </span>
              </Tooltip>
            )}
          </div>
          <div className="flex items-center gap-1.5">
            <Tooltip content={isJobStarred ? "已加入「我关注的岗位」，点击取消关注" : "星标关注此岗位，统一汇入探索寻岗「我关注的岗位」"}>
              <button
                type="button"
                disabled={togglingStar}
                onClick={() => void handleStarButtonClick()}
                className={`inline-flex h-7 items-center gap-1 rounded-lg border px-2 text-xs font-medium transition-colors ${
                  isJobStarred
                    ? "border-amber-400/60 bg-amber-500/15 text-amber-700 dark:text-amber-300 hover:bg-amber-500/25"
                    : "border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection text-muted-foreground hover:border-amber-400/60 hover:text-amber-600"
                }`}
              >
                <Star className={`h-3.5 w-3.5 ${isJobStarred ? "fill-amber-500 text-amber-500" : ""}`} />
                <span>{isJobStarred ? "已关注" : "关注"}</span>
              </button>
            </Tooltip>
            <Tooltip content="带入公司、岗位和城市去「探索寻岗」跨平台找同岗与比薪资">
              <Link
                href={buildExploreUrl({
                  company: job.companyName,
                  role: job.jobName,
                  city: job.location?.split(/[·\-\s,/]+/)[0] || undefined,
                  autoLocal: true,
                })}
                className="inline-flex h-7 items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 text-xs text-muted-foreground hover:border-primary/45 hover:text-primary transition-colors"
              >
                <Search className="h-3 w-3" />
                <span>找同岗</span>
              </Link>
            </Tooltip>
            {advisorEnabled && (
              <Tooltip content="在同一抽屉内直接问择栖参谋，返回后保留阅读位置与未保存笔记">
                <button
                  type="button"
                  onClick={handleOpenAdvisorView}
                  className="inline-flex h-7 items-center gap-1 rounded-lg border border-primary/35 bg-primary/[0.06] px-2 text-xs font-medium text-primary hover:bg-primary/12 transition-colors cursor-pointer"
                >
                  <Sparkles className="h-3 w-3" />
                  <span>问参谋</span>
                </button>
              </Tooltip>
            )}
            {effectiveExternalHref && (
              <Tooltip
                content={
                  effectiveLinkFallback
                    ? `原岗链接已失效或已停招，将在择栖专用窗口打开${platformDesc.shortLabel}求职进展/聊天页核对`
                    : `在择栖专用窗口中打开${platformDesc.shortLabel}原页（保持登录态不顶号）`
                }
              >
                <a
                  href={effectiveExternalHref}
                  target="_blank"
                  rel="noopener noreferrer"
                  onClick={(e) => handleControlledJobLinkClick(e, effectiveExternalHref, platform)}
                  className={`inline-flex h-7 items-center gap-1 rounded-lg border px-2 text-xs transition-colors ${
                    effectiveLinkFallback
                      ? "border-amber-400/60 bg-amber-500/10 text-amber-800 dark:text-amber-300 hover:bg-amber-500/20"
                      : "border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection text-muted-foreground hover:border-blue-400 hover:text-blue-600"
                  }`}
                >
                  <span>{effectiveLinkFallback ? "去平台核对" : "原页"}</span>
                  <ExternalLink className="h-3 w-3" />
                </a>
              </Tooltip>
            )}
            <Tooltip content="关闭抽屉（Esc）">
              <button
                type="button"
                onClick={onClose}
                aria-label="关闭抽屉"
                className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-muted-foreground hover:bg-slate-200/70 dark:hover:bg-white/10 hover:text-foreground"
              >
                <X className="h-4 w-4" />
              </button>
            </Tooltip>
          </div>
        </div>

        {/* 岗位摘要头部 */}
        <div className="px-5 pt-4 pb-3 border-b border-slate-200/80 dark:border-white/10 space-y-2.5">
          {trackScores.length > 1 && (
            <div className="flex flex-wrap items-center gap-1.5 pb-1.5 border-b border-slate-100 dark:border-white/10 text-[11px]">
              <span className="text-muted-foreground font-medium shrink-0">多岗评分视角：</span>
              {trackScores.map((ts) => {
                const active = viewTrackId === ts.trackId
                const color = getTrackColorStyle(ts.colorTag)
                return (
                  <button
                    key={ts.trackId}
                    type="button"
                    disabled={loadingTrackView}
                    onClick={() => void handleSwitchDrawerTrack(ts.trackId)}
                    className={`inline-flex items-center gap-1 rounded-full border px-2 py-0.5 text-[11px] font-medium transition-colors ${
                      active
                        ? color.activePill
                        : "border-slate-200 dark:border-white/15 bg-white dark:bg-white/5 text-foreground/80 hover:border-teal-400"
                    }`}
                  >
                    <span className={`h-1.5 w-1.5 rounded-full ${active ? "bg-white" : color.dot}`} />
                    <span>{ts.trackName}</span>
                    {ts.preGrade && (
                      <span className="tabular-nums opacity-90">
                        {ts.preGrade} {ts.preScore != null ? ts.preScore.toFixed(0) : ""}
                      </span>
                    )}
                  </button>
                )
              })}
              {loadingTrackView && <Loader2 className="h-3 w-3 animate-spin text-teal-600" />}
            </div>
          )}
          <div className="flex items-start justify-between gap-3">
            <div className="min-w-0 flex-1">
              <div className="flex flex-wrap items-center gap-1.5">
                {(() => {
                  const hasAiHeaderScore = activeJob.aiDeep?.totalScore != null
                  const headerGrade = hasAiHeaderScore
                    ? activeJob.aiDeep?.grade ||
                      (activeJob.aiDeep!.totalScore! >= 85
                        ? "S"
                        : activeJob.aiDeep!.totalScore! >= 72
                        ? "A"
                        : activeJob.aiDeep!.totalScore! >= 58
                        ? "B"
                        : activeJob.aiDeep!.totalScore! >= 45
                        ? "C"
                        : "D")
                    : grade
                  const headerScore = hasAiHeaderScore ? activeJob.aiDeep!.totalScore! : pre?.totalScore
                  return (
                    <Tooltip
                      content={
                        activeJob.orphanedTrack
                          ? "该岗位所属求职方向已删除，无当前方向评分（仅保留为历史记录）"
                          : hasAiHeaderScore
                          ? `AI 深度复评：${headerGrade} 级 · ${headerScore!.toFixed(1)} 分${
                              pre?.totalScore != null ? `（对照规则初筛 ${grade} 级 · ${pre.totalScore.toFixed(1)} 分）` : ""
                            }`
                          : `规则初筛：${grade} 级 · ${pre?.totalScore != null ? `${pre.totalScore.toFixed(1)} 分` : "待评分"}（已核对 ${
                              pre?.scoredCount ?? 0
                            }/${pre?.totalDimensionCount ?? 10} 项条件）`
                      }
                    >
                      <span
                        className={`inline-flex h-6 min-w-6 items-center justify-center gap-1 rounded-md px-1.5 text-xs font-bold shrink-0 tabular-nums ${gradeBadgeClass(headerGrade)}`}
                      >
                        {hasAiHeaderScore && <Sparkles className="h-3 w-3 shrink-0" />}
                        <span>
                          {headerGrade} {headerScore != null ? headerScore.toFixed(1) : ""}
                        </span>
                      </span>
                    </Tooltip>
                  )
                })()}
                <h2 className="text-lg font-bold text-foreground leading-snug break-words mr-0.5">
                  {job.jobName || "未命名岗位"}
                </h2>
                {job.orphanedTrack && (
                  <Tooltip content="该岗位原属求职方向已删除，仅作为历史记录保留，不参与当前方向推荐与统计">
                    <span className="inline-flex items-center rounded-full border border-slate-300/90 dark:border-white/15 bg-slate-100 dark:bg-white/10 px-2 py-0.5 text-[11px] font-medium text-slate-600 dark:text-slate-300 shrink-0">
                      已失效方向
                    </span>
                  </Tooltip>
                )}
                {job.vacancyStageLabel && (
                  <Tooltip
                    content={
                      pre?.dimensions?.job_freshness?.score != null
                        ? `岗位新鲜度与活跃度 ${pre.dimensions.job_freshness.score.toFixed(0)} 分${
                            pre.dimensions.job_freshness.reason ? ` · ${pre.dimensions.job_freshness.reason}` : ""
                          }`
                        : job.vacancyStageLabel
                    }
                  >
                    <span
                      className={`inline-flex items-center rounded-full px-2 py-0.5 text-[11px] font-medium shrink-0 ${vacancyStageBadgeClass(job.vacancyStage)}`}
                    >
                      {job.vacancyStageLabel}
                    </span>
                  </Tooltip>
                )}
                <span className="inline-flex items-center gap-1 rounded-full bg-emerald-500/10 text-emerald-700 dark:text-emerald-300 px-2 py-0.5 text-[11px] shrink-0">
                  <Clock className="h-3 w-3" />
                  {job.staleArchived && !(job.platformClosed && !job.userArchived)
                    ? "久未见已收起"
                    : job.userArchived
                    ? "已归档停招"
                    : isClosed
                    ? "平台已关闭"
                    : isIgnored
                    ? "已忽略"
                    : job.observationStatus === "UNSEEN_RECENTLY"
                    ? "近期未见"
                    : job.observedDays != null
                    ? `在招 ${job.observedDays} 天`
                    : "首次采集"}
                </span>
                {job.linkInvalid && (() => {
                  const isMissingJobNumber = Boolean(job.linkInvalidNote?.includes("缺少完整职位编号"))
                  return (
                    <Tooltip content={job.linkInvalidNote || "实测原平台岗位链接返回 404（页面不存在），未能确认停招，原页入口已自动回退到平台进展页"}>
                      <span className="inline-flex items-center gap-1 rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 border border-amber-400/40 px-2 py-0.5 text-[11px] font-medium shrink-0">
                        <AlertTriangle className="h-3 w-3" />
                        {isMissingJobNumber ? "缺职位编号" : "原链失效(404)"}
                      </span>
                    </Tooltip>
                  )
                })()}
                {job.hasRecentChanges && (job.recentChanges?.length ?? 0) > 0 && (
                  <button
                    type="button"
                    onClick={() => onTabChange("company")}
                    className="inline-flex items-center gap-1 rounded-full bg-violet-500/12 text-violet-700 dark:text-violet-300 px-2 py-0.5 text-[11px] font-medium hover:bg-violet-500/20 transition-colors shrink-0"
                  >
                    <Activity className="h-3 w-3" />
                    异动 {job.recentChanges!.length}
                  </button>
                )}
                {job.sourceType === "PLATFORM_EXPECT_FEED" && (
                  <Tooltip content={job.sourceExpectLabel ? `来自平台自选期望推荐流：${job.sourceExpectLabel}` : "来自平台自选期望推荐流"}>
                    <span className="inline-flex items-center rounded-full bg-[#00BEBD]/14 text-[#008483] dark:text-[#2dd4bf] px-2 py-0.5 text-[11px] font-medium shrink-0">
                      平台推荐
                    </span>
                  </Tooltip>
                )}
                {(job.platformFavorite ?? (job.sourceType === "PLATFORM_FAVORITE")) && (
                  <Tooltip content="该岗位位于你的平台「收藏 / 感兴趣」列表中">
                    <span className="inline-flex items-center gap-0.5 rounded-full bg-amber-500/15 text-amber-800 dark:text-amber-300 px-2 py-0.5 text-[11px] font-medium shrink-0">
                      <Star className="h-3 w-3 fill-current" />
                      已收藏
                    </span>
                  </Tooltip>
                )}
              </div>
              <div className="mt-1.5 flex flex-wrap items-center gap-x-2.5 gap-y-1 text-xs text-muted-foreground">
                <span className="font-semibold text-foreground">{job.companyName || "-"}</span>
                {job.industry && <span>· {job.industry}</span>}
                {job.financingStage && <span>· {job.financingStage}</span>}
                {job.companyScale && <span>· {job.companyScale}</span>}
                {(job.searchKeywords?.length ?? 0) > 0 && (
                  <span className="inline-flex flex-wrap items-center gap-1 ml-0.5">
                    {job.searchKeywords!.map((kw) => (
                      <Tooltip key={kw} content="采集该岗位时命中的搜索关键词">
                        <span className="rounded-md bg-[#00BEBD]/12 text-[#008483] dark:text-[#2dd4bf] px-1.5 py-0.2 text-[10.5px] font-medium">
                          # {kw}
                        </span>
                      </Tooltip>
                    ))}
                  </span>
                )}
              </div>
            </div>
            <div className="text-right shrink-0">
              <div className="text-lg font-bold text-orange-600 dark:text-orange-400 tabular-nums privacy-mask">
                {job.salary || "面议"}
              </div>
              <div className="text-[11px] text-muted-foreground mt-0.5">
                {headerStatusLabel}
              </div>
            </div>
          </div>

          {/* 关键元信息徽章行（商业平台展示地点/经验/学历/HR；央国企展示官网域名/招考类型/专业/截止倒计时） */}
          <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
            {(() => {
              const cleanMeta = extractCleanJobMeta(job.location, job.district, job.experience, job.degree)
              return (
                <>
                  <span className="inline-flex items-center gap-1 rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-foreground/85">
                    <MapPin className="h-3 w-3 text-blue-500" />
                    {cleanMeta.location}
                  </span>
                  {cleanMeta.experience && (
                    <span className="rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-foreground/85">
                      {cleanMeta.experience}
                    </span>
                  )}
                  {cleanMeta.degree && (
                    <span className="rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-foreground/85">
                      {cleanMeta.degree}
                    </span>
                  )}
                </>
              )
            })()}
            {platform === "soe" ? (
              <>
                {job.entryType === "NOTICE" && (
                  <span className="rounded-full bg-indigo-500/15 text-indigo-700 dark:text-indigo-300 px-2.5 py-0.5 font-medium">
                    官方公告
                  </span>
                )}
                {formatRecruitmentTypeLabel(job.recruitmentType) && (
                  <span className="rounded-full bg-teal-500/15 text-teal-800 dark:text-teal-200 px-2.5 py-0.5 font-medium">
                    {formatRecruitmentTypeLabel(job.recruitmentType)}
                  </span>
                )}
                {(formatCompanyTierLabel(job.companyTier) || job.companyNature) && (
                  <span className="rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-foreground/85">
                    {formatCompanyTierLabel(job.companyTier) || job.companyNature}
                  </span>
                )}
                {job.officialDomain && (
                  <Tooltip content="防钓鱼官方核验域名，网申前请核对浏览器地址栏">
                    <span className="rounded-full bg-emerald-500/12 text-emerald-800 dark:text-emerald-200 px-2.5 py-0.5 font-mono text-[10.5px]">
                      官网: {job.officialDomain}
                    </span>
                  </Tooltip>
                )}
                {(() => {
                  const ddl = formatDeadlineCountdown(job.deadlineAt)
                  if (!ddl) return null
                  return (
                    <span
                      className={`rounded-full px-2.5 py-0.5 font-medium ${
                        ddl.expired
                          ? "bg-slate-200 text-slate-600 dark:bg-white/10 dark:text-slate-300"
                          : ddl.urgent
                          ? "bg-rose-500/15 text-rose-700 dark:text-rose-300"
                          : "bg-amber-500/12 text-amber-800 dark:text-amber-200"
                      }`}
                    >
                      {ddl.label}（{ddl.dateStr}）
                    </span>
                  )
                })()}
                {job.majorRequirements && (
                  <span className="rounded-full bg-blue-500/10 text-blue-800 dark:text-blue-200 px-2.5 py-0.5">
                    专业：{job.majorRequirements}
                  </span>
                )}
              </>
            ) : (job.hrName || job.hrPosition || job.hrActiveStatus) ? (
              <Tooltip
                content={
                  job.hrActiveStatus
                    ? `上次观测状态：${job.hrActiveStatus}${
                        job.hrStatusObservedAt ? `（${formatDateTime(job.hrStatusObservedAt)}）` : ""
                      }`
                    : undefined
                }
              >
                <span className="inline-flex items-center gap-1 rounded-full bg-slate-100 dark:bg-white/10 px-2.5 py-0.5 text-foreground/85">
                  <User className="h-3 w-3 text-teal-500" />
                  {job.hrName || "HR"}
                  {job.hrPosition ? ` · ${job.hrPosition}` : ""}
                  {job.hrActiveStatus ? ` · ${job.hrActiveStatus}` : ""}
                </span>
              </Tooltip>
            ) : null}
          </div>

          {/* 央国企 0-Key 用工风险警示（劳务派遣 / 第三方签约 / 第三方代招 / 外包 / 收费字样） */}
          {platform === "soe" && job.riskFlags && job.riskFlags.length > 0 && (
            <div className="rounded-lg border border-rose-500/40 bg-rose-500/10 px-3 py-2 text-xs text-rose-700 dark:text-rose-300 flex items-start gap-2">
              <AlertTriangle className="h-4 w-4 shrink-0 mt-0.5" />
              <div>
                <span className="font-semibold">0-Key 用工风险提示：</span>
                检测到「{job.riskFlags.join(" / ")}」字样，请仔细核对劳动合同签署主体与用工性质后再决定是否报名。
              </div>
            </div>
          )}

          {/* 红线告警（如有） */}
          {pre?.vetoTriggered && (() => {
            const rawReasons = pre.vetoReasons || []
            const displayReasons = formatVetoReasonsForDisplay(rawReasons, privacyMode)
            const { showBlacklistLink, showRedlineLink } = classifyVetoShortcutTargets(rawReasons)
            const redlineHref = viewTrackId != null
              ? `/preferences?trackId=${viewTrackId}&tab=redlines`
              : "/preferences?tab=redlines"
            return (
              <div className="rounded-lg border border-red-500/35 bg-red-500/10 px-3 py-2 text-xs text-red-700 dark:text-red-300 flex flex-wrap items-start justify-between gap-2">
                <div className="flex items-start gap-2 min-w-0 flex-1">
                  <ShieldAlert className="h-4 w-4 shrink-0 mt-0.5" />
                  <div className="min-w-0">
                    <span className="font-semibold">触发硬性红线（自动降为 D）：</span>
                    <span>{displayReasons.join("；") || "命中黑名单或红线过滤规则"}</span>
                  </div>
                </div>
                <div className="flex items-center gap-2 shrink-0 pl-6 sm:pl-0">
                  {(showBlacklistLink || showRedlineLink) && (
                    <Link
                      href={redlineHref}
                      onClick={onClose}
                      className="inline-flex items-center gap-0.5 rounded-md border border-red-500/30 bg-white/75 dark:bg-black/25 px-2 py-0.5 text-[11px] font-medium text-red-700 dark:text-red-200 hover:bg-white dark:hover:bg-black/40 transition-colors"
                    >
                      {showBlacklistLink && showRedlineLink
                        ? "管理黑名单与红线"
                        : showBlacklistLink
                          ? "管理黑名单"
                          : "调整红线"}
                    </Link>
                  )}
                </div>
              </div>
            )
          })()}

          {/* Phase 5-C：跨平台同公司 / 同岗位关联提示（防重复投递 + 薪资对照） */}
          {job.crossPlatformMatches && job.crossPlatformMatches.length > 0 && (() => {
            const hasDeliveredSameRole = job.crossPlatformMatches.some(
              (m) => m.sameRole && m.deliveryStatus === "已投递"
            )
            return (
              <div
                className={`rounded-lg border px-3 py-2 text-xs space-y-1.5 ${
                  hasDeliveredSameRole
                    ? "border-amber-500/45 bg-amber-500/12 text-amber-900 dark:text-amber-200"
                    : "border-indigo-500/25 bg-indigo-500/[0.06] text-foreground"
                }`}
              >
                <div className="flex items-center gap-1.5 font-semibold">
                  <Layers className={`h-3.5 w-3.5 shrink-0 ${hasDeliveredSameRole ? "text-amber-600 dark:text-amber-400" : "text-indigo-500"}`} />
                  <span>
                    {hasDeliveredSameRole
                      ? "防重投提醒：你在其他平台已投递该公司相似岗位"
                      : "跨平台发现同公司关联岗位（公司背调缓存自动共享）"}
                  </span>
                </div>
                <div className="flex flex-wrap gap-1.5">
                  {job.crossPlatformMatches.map((m, idx) => {
                    const peerDesc = getPlatformDescriptor(m.platform)
                    const peerDelivered = m.deliveryStatus === "已投递"
                    const href = m.sourceRowId
                      ? `${peerDesc.routePath}?tab=jobs&jobId=${m.sourceRowId}`
                      : `${peerDesc.routePath}?tab=jobs`
                    return (
                      <Link
                        key={`${m.platform}-${m.sourceRowId ?? idx}`}
                        href={href}
                        onClick={onClose}
                        className={`inline-flex items-center gap-1.5 rounded-md border px-2 py-0.5 text-[11px] transition-colors hover:opacity-90 ${
                          m.sameRole && peerDelivered
                            ? "border-amber-500/50 bg-amber-500/20 text-amber-950 dark:text-amber-100 font-semibold"
                            : m.sameRole
                            ? "border-indigo-500/35 bg-white dark:bg-white/10 text-indigo-700 dark:text-indigo-200 font-medium"
                            : "border-slate-200/80 dark:border-white/15 bg-white/80 dark:bg-white/5 text-muted-foreground"
                        }`}
                      >
                        <span className="font-semibold">{m.platformLabel}</span>
                        <span>{m.sameRole ? "同岗" : "同社"}</span>
                        {m.jobName && <span className="max-w-[140px] truncate">· {m.jobName}</span>}
                        {m.salary && <span className="tabular-nums opacity-85">{m.salary}</span>}
                        {peerDelivered && (
                          <span className="rounded bg-emerald-500/20 px-1 py-0.2 text-[10px] font-semibold text-emerald-800 dark:text-emerald-200">
                            已投
                          </span>
                        )}
                      </Link>
                    )
                  })}
                </div>
              </div>
            )
          })()}

          {/* 5 个内部视图标签（含 Phase 3 AI 深度报告与 M3 一手情报/谈薪） */}
          <div className="flex flex-wrap items-center gap-1 pt-1">
            {([
              { key: "jd", label: "招聘 JD", icon: FileText },
              {
                key: "score",
                label: pre?.totalScore != null ? `规则初筛 (${pre.totalScore.toFixed(0)})` : "规则初筛",
                icon: Star,
              },
              { key: "company", label: job.hasRecentChanges ? "公司与异动" : "公司与观测", icon: Building2 },
              {
                key: "ai",
                label:
                  activeJob.aiDeep?.totalScore != null
                    ? `AI 复评 (${activeJob.aiDeep.totalScore.toFixed(0)})`
                    : "AI 深度复评",
                icon: Sparkles,
              },
              { key: "intel", label: "情报与谈薪", icon: MessageSquarePlus },
            ] as const).map((t) => {
              const Icon = t.icon
              const active = activeTab === t.key
              const aiBusy =
                t.key === "ai" &&
                Boolean(aiTask && (aiTask.status === "QUEUED" || aiTask.status === "COLLECTING" || aiTask.status === "ANALYZING"))
              return (
                <button
                  key={t.key}
                  type="button"
                  onClick={() => onTabChange(t.key)}
                  className={`inline-flex items-center gap-1.5 rounded-lg px-2.5 py-1.5 text-xs font-medium transition-colors ${
                    active
                      ? t.key === "ai"
                        ? "bg-violet-600 text-white shadow-sm"
                        : "bg-blue-600 text-white shadow-sm"
                      : t.key === "ai" && activeJob.aiDeep?.totalScore != null
                      ? "bg-violet-500/10 text-violet-700 dark:text-violet-300 hover:bg-violet-500/20"
                      : "text-muted-foreground hover:bg-slate-100 dark:hover:bg-white/10 hover:text-foreground"
                  }`}
                >
                  {aiBusy ? <Loader2 className="h-3.5 w-3.5 animate-spin" /> : <Icon className="h-3.5 w-3.5" />}
                  {t.label}
                  {t.key === "ai" && activeJob.aiDeep?.stale && (
                    <Tooltip content="偏好、简历或背调已更新，建议重评">
                      <span className="h-1.5 w-1.5 rounded-full bg-amber-400" />
                    </Tooltip>
                  )}
                </button>
              )
            })}
          </div>
        </div>

        {/* 主滚动内容区 */}
        <div className="flex-1 overflow-y-auto px-5 py-4 space-y-4">
          {activeTab === "jd" && (
            <>
              {/* 命中理由快速摘要 */}
              {pre?.recommendReasons && pre.recommendReasons.length > 0 && (
                <div className="flex flex-wrap gap-1.5">
                  {pre.recommendReasons.map((r, i) => (
                    <span
                      key={i}
                      className={`rounded-full px-2.5 py-0.5 text-[11px] font-medium ${
                        r.includes("风险") || r.includes("偏低") || r.includes("外包")
                          ? "bg-amber-500/15 text-amber-800 dark:text-amber-300"
                          : "bg-blue-500/10 text-blue-700 dark:text-blue-300"
                      }`}
                    >
                      {maskVetoReasonForPrivacy(r, privacyMode)}
                    </span>
                  ))}
                </div>
              )}

              {/* 岗位标签（过滤与经验/学历/地点重复的元信息，避免双显） */}
              {(() => {
                const displayLabels = filterRedundantJobLabels(job.jobLabels, {
                  experience: job.experience,
                  degree: job.degree,
                  location: job.location,
                  district: job.district,
                })
                if (displayLabels.length === 0) return null
                return (
                  <div className="flex flex-wrap items-center gap-1.5">
                    <span className="text-[11px] text-muted-foreground">岗位标签：</span>
                    {displayLabels.map((lbl, i) => (
                      <span
                        key={i}
                        className="rounded border border-slate-200 dark:border-white/15 bg-slate-50 dark:bg-white/5 px-2 py-0.5 text-[11px] text-foreground/80"
                      >
                        {lbl}
                      </span>
                    ))}
                  </div>
                )
              })()}

              {/* 央国企公告拆岗 / 附件岗位表按简历一键筛岗 */}
              {platform === "soe" && (
                <SoeNoticeScreeningPanel
                  key={`soe-screen:${job.id}:${effectiveTrackId ?? "default"}`}
                  jobId={job.id}
                  trackId={effectiveTrackId}
                  isNotice={job.entryType === "NOTICE"}
                  noticeTitle={job.jobName}
                  noticeUrl={job.jobUrl}
                  officialDomain={job.officialDomain ?? undefined}
                  onImported={onSoeJobsImported}
                />
              )}

              {/* JD 正文（顶部内置极简操作头，高亮图例收纳至 InfoTip） */}
              <div className="rounded-xl border border-slate-200/80 dark:border-white/10 bg-white dark:bg-blacksection p-4 space-y-2.5">
                <div className="flex items-center justify-between gap-2 pb-2 border-b border-slate-100 dark:border-white/10 text-[11px] text-muted-foreground">
                  <span className="inline-flex items-center gap-1.5 font-medium text-foreground/85">
                    <span>职位描述原文</span>
                    <InfoTip
                      label="JD 关键词高亮图例"
                      content={
                        <div className="space-y-1">
                          <div className="flex items-center gap-1.5">
                            <span className="h-2.5 w-2.5 rounded-sm bg-emerald-400 inline-block" /> 绿底：命中核心技能
                          </div>
                          <div className="flex items-center gap-1.5">
                            <span className="h-2.5 w-2.5 rounded-sm bg-cyan-400 inline-block" /> 青底：命中加分技能
                          </div>
                          <div className="flex items-center gap-1.5">
                            <span className="h-2.5 w-2.5 rounded-sm bg-rose-400 inline-block" /> 红底：外包/单休/倒班等常见风险词
                          </div>
                        </div>
                      }
                    />
                  </span>
                  <div className="flex items-center gap-2.5">
                    {jdRendered && onFetchOriginalJd && (
                      <Tooltip content="按需只读访问原岗页面一次，核验是否仍在招或链接是否失效（404 将自动回退平台进展页）">
                        <button
                          type="button"
                          onClick={onFetchOriginalJd}
                          disabled={fetchingOriginalJd}
                          className="inline-flex items-center gap-1 font-medium text-muted-foreground hover:text-primary disabled:opacity-45 cursor-pointer"
                        >
                          {fetchingOriginalJd && <Loader2 aria-hidden="true" className="h-3 w-3 animate-spin" />}
                          {fetchingOriginalJd ? "核验中..." : "核验原页"}
                        </button>
                      </Tooltip>
                    )}
                    <button
                      type="button"
                      onClick={() => copyText("jd", job.jobDescription)}
                      disabled={!job.jobDescription}
                      className="inline-flex items-center gap-1 font-medium text-blue-600 dark:text-blue-400 hover:underline disabled:opacity-40"
                    >
                      {copiedField === "jd" ? <Check className="h-3.5 w-3.5" /> : <Copy className="h-3.5 w-3.5" />}
                      {copiedField === "jd" ? "已复制" : "复制 JD"}
                    </button>
                  </div>
                </div>
                {(() => {
                  const persistentInvalidText = job.linkInvalid
                    ? job.linkInvalidNote || "原平台链接返回 404（页面不存在），未能确认停招，请前往原平台核对"
                    : null
                  const alertText = originalJdError || persistentInvalidText
                  if (!alertText) return null
                  return (
                    <div
                      role="status"
                      className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-amber-400/40 bg-amber-500/10 px-3 py-2 text-xs text-amber-800 dark:text-amber-200"
                    >
                      <span className="inline-flex items-center gap-1.5">
                        <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                        <span>{alertText}</span>
                      </span>
                      {effectiveFallbackHref && (
                        <a
                          href={effectiveFallbackHref}
                          target="_blank"
                          rel="noopener noreferrer"
                          onClick={(e) => handleControlledJobLinkClick(e, effectiveFallbackHref, platform)}
                          className="inline-flex items-center gap-1 font-medium underline underline-offset-2 hover:opacity-80 shrink-0"
                        >
                          <span>去平台核对</span>
                          <ExternalLink className="h-3 w-3" />
                        </a>
                      )}
                    </div>
                  )
                })()}
                {jdRendered ? (
                  jdRendered
                ) : (
                  <div className="flex flex-col items-center gap-2 py-8 text-xs text-muted-foreground text-center px-4">
                    <p>
                      {fetchingOriginalJd
                        ? "正在拉取原岗完整 JD 正文并重算规则评分..."
                        : job.observationStatus === "CLOSED_CONFIRMED"
                        ? "原平台已确认该岗位停招或下线，暂无法拉取完整 JD 正文"
                        : job.linkInvalid
                        ? (job.linkInvalidNote?.includes("缺少完整职位编号")
                          ? "该记录缺少完整职位编号，暂无法直接拉取原岗 JD，可先点击「同步进展」尝试补齐或前往原平台核对"
                          : "原平台链接已失效（404），未能确认停招，可前往原平台核对或重新核验原页")
                        : job.userArchived && !job.staleArchived
                        ? "该岗位已手动标记为停招，暂未抓取到完整 JD 正文"
                        : (job.starred || (job.platformFavorite ?? (job.sourceType === "PLATFORM_FAVORITE")))
                        ? "该收藏/关注岗位暂未拉取到完整 JD 正文"
                        : "该岗位暂无抓取到完整 JD 正文"}
                    </p>
                    {!fetchingOriginalJd && autoFetchSkipHint && !originalJdError && !job.linkInvalid && job.observationStatus !== "CLOSED_CONFIRMED" && (
                      <p role="status" className="text-[11px] text-amber-700/90 dark:text-amber-300/90 max-w-sm">
                        {autoFetchSkipHint}
                      </p>
                    )}
                    {onFetchOriginalJd && (
                      <Button
                        type="button"
                        size="sm"
                        variant={job.observationStatus === "CLOSED_CONFIRMED" || job.linkInvalid ? "outline" : "default"}
                        onClick={onFetchOriginalJd}
                        disabled={fetchingOriginalJd}
                      >
                        {fetchingOriginalJd && <Loader2 aria-hidden="true" className="mr-1 h-3.5 w-3.5 animate-spin" />}
                        {fetchingOriginalJd
                          ? "正在拉取原岗 JD..."
                          : job.observationStatus === "CLOSED_CONFIRMED" || job.linkInvalid
                          ? "重新核验原页"
                          : "拉取原岗 JD"}
                      </Button>
                    )}
                  </div>
                )}
              </div>
            </>
          )}

          {activeTab === "score" && (
            <>
              <div className="grid grid-cols-2 sm:grid-cols-4 gap-2.5 text-center">
                <div className="rounded-xl border border-slate-200 dark:border-white/10 p-3 bg-slate-50/70 dark:bg-white/5">
                  <div className="text-[11px] text-muted-foreground">规则总分</div>
                  <div className="text-xl font-bold text-blue-600 dark:text-blue-400 tabular-nums mt-0.5">
                    {pre?.totalScore != null ? pre.totalScore.toFixed(1) : "-"}
                  </div>
                </div>
                <div className="rounded-xl border border-slate-200 dark:border-white/10 p-3 bg-slate-50/70 dark:bg-white/5">
                  <div className="text-[11px] text-muted-foreground">主观匹配</div>
                  <div className="text-xl font-bold tabular-nums mt-0.5">
                    {pre?.subjectiveScore != null ? pre.subjectiveScore.toFixed(1) : "-"}
                  </div>
                </div>
                <div className="rounded-xl border border-slate-200 dark:border-white/10 p-3 bg-slate-50/70 dark:bg-white/5">
                  <div className="text-[11px] text-muted-foreground">客观质量</div>
                  <div className="text-xl font-bold tabular-nums mt-0.5">
                    {pre?.objectiveScore != null ? pre.objectiveScore.toFixed(1) : "-"}
                  </div>
                </div>
                <div className="rounded-xl border border-slate-200 dark:border-white/10 p-3 bg-slate-50/70 dark:bg-white/5">
                  <div className="text-[11px] text-muted-foreground">风险扣分</div>
                  <div className="text-xl font-bold text-rose-500 tabular-nums mt-0.5">
                    {pre?.riskPenalty ? `-${pre.riskPenalty.toFixed(1)}` : "0"}
                  </div>
                </div>
              </div>

              <div className="space-y-2.5">
                {dimensionList.length === 0 ? (
                  <div className="py-8 text-center text-xs text-muted-foreground">
                    {activeJob.orphanedTrack
                      ? "该岗位所属求职方向已删除，无当前方向评分明细（仅保留为历史记录）"
                      : "暂无评分明细"}
                  </div>
                ) : (() => {
                  const scoredDims = dimensionList.filter((d) => d.status === "SCORED" && d.score != null)
                  const unscoredDims = dimensionList.filter((d) => !(d.status === "SCORED" && d.score != null))
                  return (
                    <>
                      {scoredDims.map((d) => {
                        const weight = prefHint.dimensionWeights[d.key]
                        const scoreVal = d.score!
                        const barColor =
                          scoreVal >= 80
                            ? "bg-emerald-500"
                            : scoreVal >= 60
                            ? "bg-blue-500"
                            : "bg-amber-500"
                        return (
                          <div
                            key={d.key}
                            className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3 space-y-1.5"
                          >
                            <div className="flex items-center justify-between gap-2 text-xs">
                              <div className="flex items-center gap-1.5 min-w-0">
                                <span className="font-semibold text-foreground">{d.label}</span>
                                <span className="rounded bg-slate-100 dark:bg-white/10 px-1.5 py-0.5 text-[10px] text-muted-foreground">
                                  {d.axis === "SUBJECTIVE" ? "主观" : "客观"}
                                </span>
                                {weight != null && (
                                  <span className="rounded bg-amber-500/15 text-amber-700 dark:text-amber-300 px-1.5 py-0.5 text-[10px] font-medium tabular-nums">
                                    权重 {weight}★
                                  </span>
                                )}
                              </div>
                              <span
                                className={`font-bold tabular-nums shrink-0 ${
                                  scoreVal >= 80
                                    ? "text-emerald-600 dark:text-emerald-400"
                                    : scoreVal < 55
                                    ? "text-amber-600 dark:text-amber-400"
                                    : "text-foreground"
                                }`}
                              >
                                {scoreVal.toFixed(0)} 分
                              </span>
                            </div>
                            <div className="h-1.5 w-full rounded-full bg-slate-100 dark:bg-white/10 overflow-hidden">
                              <div className={`h-full rounded-full ${barColor}`} style={{ width: `${Math.min(100, Math.max(4, scoreVal))}%` }} />
                            </div>
                            <div className="text-[11.5px] text-muted-foreground leading-5">
                              {d.reason || "-"}
                            </div>
                          </div>
                        )
                      })}

                      {unscoredDims.length > 0 && (
                        <div className="rounded-xl border border-dashed border-slate-200/90 dark:border-white/12 bg-slate-50/70 dark:bg-white/[0.03] p-3 space-y-2">
                          <div className="flex items-center gap-1.5 text-[11px] font-semibold text-muted-foreground">
                            <span>待 AI 深度查证（{unscoredDims.length} 维）</span>
                            <InfoTip content="以下维度在纯规则预筛阶段缺乏足够客观证据，送入 AI 深度分析后将结合 JD 与背调自动补全。" />
                          </div>
                          <div className="flex flex-wrap gap-1.5">
                            {unscoredDims.map((d) => {
                              const weight = prefHint.dimensionWeights[d.key]
                              return (
                                <Tooltip
                                  key={d.key}
                                  content={
                                    <div className="space-y-0.5">
                                      <div className="font-semibold text-white">
                                        {d.label}（{d.axis === "SUBJECTIVE" ? "主观" : "客观"}
                                        {weight != null ? ` · 权重 ${weight}★` : ""}）
                                      </div>
                                      <div className="text-slate-300 text-[11px]">
                                        {d.reason || "当前预筛阶段无足够客观证据，送入 AI 深度分析后将自动补全"}
                                      </div>
                                    </div>
                                  }
                                >
                                  <span className="inline-flex items-center gap-1 rounded-full border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2.5 py-0.5 text-[11px] text-muted-foreground cursor-help">
                                    <span>{d.label}</span>
                                    {weight != null && <span className="text-[10px] opacity-75">{weight}★</span>}
                                  </span>
                                </Tooltip>
                              )
                            })}
                          </div>
                        </div>
                      )}
                    </>
                  )
                })()}
              </div>
            </>
          )}

          {activeTab === "company" && (() => {
            const currentCompanyData =
              companyResearch && companyResearch.scopeKey === companyScopeKey ? companyResearch : null
            const isRefreshingThisCompany = Boolean(companyScopeKey && refreshingCompanyScope === companyScopeKey)

            const runRefreshDrawerCompany = async (zhilianCardOnly = false) => {
              if (!job.companyName?.trim() || isRefreshingThisCompany || currentCompanyData?.loading) return
              const targetScope = companyScopeKey
              const targetJob = job
              const prevSearchConfigured = currentCompanyData?.searchConfigured ?? false
              const prevSearchProvider = currentCompanyData?.configuredSearchProvider ?? "NONE"
              const prevZhilianSupported = currentCompanyData?.zhilianCardSupported ?? (platform === "zhilian")
              try {
                setRefreshingCompanyScope(targetScope)
                const res = await fetch(`${API_BASE}/api/scoring/company-research/refresh`, {
                  method: "POST",
                  headers: { "Content-Type": "application/json" },
                  body: JSON.stringify({
                    companyName: targetJob.companyName,
                    industry: targetJob.industry || "",
                    cityHint: targetJob.location || "",
                    platform,
                    jobId: String(targetJob.id),
                    jobKey: targetJob.jobKey || "",
                    jobUrl: targetJob.jobUrl || "",
                    zhilianCardOnly,
                  }),
                })
                const data = await res.json().catch(() => ({}))
                onReportNotice?.({
                  success: Boolean(data.success),
                  text: data.message || (data.success ? "公司背调缓存已刷新" : "刷新公司背调失败"),
                })
                if (data.success) {
                  if (activeCompanyScopeRef.current === targetScope) {
                    // 仅在仍停留当前公司时递增请求序号，防止同公司在途旧 GET 覆盖新版缓存且不误杀新公司读取
                    companyReqSeqRef.current += 1
                    const nextSnap = (data.snapshot as CompanySnapshot | null) ?? null
                    setCompanyResearch((prev) => {
                      const samePrev = prev && prev.scopeKey === targetScope ? prev : null
                      return {
                        scopeKey: targetScope,
                        loading: false,
                        notesLoaded: Boolean(nextSnap) || Boolean(samePrev?.notesLoaded),
                        error: null,
                        hasCachedResearch: Boolean(nextSnap),
                        cacheExpired: false,
                        cacheVersion: Number(data.cacheVersion ?? nextSnap?.cacheVersion ?? samePrev?.cacheVersion ?? 1),
                        snapshot: nextSnap,
                        evidences: Array.isArray(data.evidences) ? (data.evidences as EvidenceItem[]) : [],
                        redFlags: Array.isArray(data.redFlags) ? (data.redFlags as RedFlagItem[]) : [],
                        userNotes: nextSnap ? (nextSnap.userNotes ?? null) : (samePrev?.userNotes ?? null),
                        userNotesUpdatedAt: nextSnap
                          ? (nextSnap.userNotesUpdatedAt ?? null)
                          : (samePrev?.userNotesUpdatedAt ?? null),
                        searchConfigured: samePrev
                          ? samePrev.searchConfigured
                          : prevSearchConfigured || Boolean(nextSnap?.webSearchEnabled),
                        configuredSearchProvider: samePrev ? samePrev.configuredSearchProvider : prevSearchProvider,
                        zhilianCardSupported: samePrev ? samePrev.zhilianCardSupported : prevZhilianSupported,
                      }
                    })
                  }
                  onCompanyResearchRefreshed?.(targetJob.id)
                }
              } catch {
                onReportNotice?.({ success: false, text: "刷新公司背调失败，请检查后端连接" })
              } finally {
                setRefreshingCompanyScope((prev) => (prev === targetScope ? null : prev))
              }
            }

            const requestRefreshDrawerCompany = () => {
              if (!job.companyName?.trim() || isRefreshingThisCompany || currentCompanyData?.loading) return
              if (!currentCompanyData?.searchConfigured && currentCompanyData?.zhilianCardSupported) {
                void runRefreshDrawerCompany(true)
                return
              }
              const isRefresh = Boolean(currentCompanyData?.hasCachedResearch)
              confirmAiAction({
                title: isRefresh ? "确认刷新公司联网背调？" : "确认仅背调该公司？",
                description: `将联网检索「${job.companyName}」公开信息${currentCompanyData?.zhilianCardSupported ? "与智联公司/职Q名片" : ""}并更新 14 天缓存，不运行全量 10 维 AI 评分，也不会级联重跑该公司其他岗位。`,
                note: "按当前设置使用已开启的联网背调引擎查询企业公开信息。",
                confirmLabel: isRefresh ? "确认刷新" : "开始背调",
                onConfirm: () => void runRefreshDrawerCompany(false),
              })
            }

            const notesDisabledReason =
              currentCompanyData && !currentCompanyData.notesLoaded && currentCompanyData.error
                ? "读取原有备注失败，请先点击右上角「重试」加载后再编辑，以免覆盖已有记录"
                : null

            const canRefreshCompany = Boolean(
              currentCompanyData && (currentCompanyData.searchConfigured || currentCompanyData.zhilianCardSupported)
            )
            const refreshButtonLabel = currentCompanyData?.searchConfigured
              ? currentCompanyData.hasCachedResearch
                ? "刷新公司背调"
                : "仅背调该公司"
              : currentCompanyData?.snapshot?.platformCard
              ? "刷新智联名片"
              : "拉取智联名片与面经"

            const showCompanyLoading =
              !currentCompanyData ||
              (currentCompanyData.loading && !currentCompanyData.hasCachedResearch && !currentCompanyData.userNotes)

            return (
            <div className="space-y-4">
              {/* 0-Key 前置公司背调、快捷核查与人工备注 */}
              {job.companyName?.trim() && (
                showCompanyLoading ? (
                  <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-3.5 flex items-center gap-2 text-xs text-muted-foreground">
                    <Loader2 className="h-3.5 w-3.5 animate-spin text-indigo-500 shrink-0" />
                    <span>读取公司背调缓存与人工备注中...</span>
                  </div>
                ) : (
                  <CompanyResearchSection
                    compact
                    title="公司背调与快捷核查"
                    platform={platform}
                    companyName={job.companyName}
                    industry={job.industry}
                    location={job.location}
                    snapshot={currentCompanyData?.snapshot ?? null}
                    evidences={currentCompanyData?.evidences ?? []}
                    redFlags={currentCompanyData?.redFlags ?? []}
                    cacheExpired={Boolean(currentCompanyData?.cacheExpired)}
                    userNotes={currentCompanyData?.userNotes ?? null}
                    userNotesUpdatedAt={currentCompanyData?.userNotesUpdatedAt ?? null}
                    notesDisabledReason={notesDisabledReason}
                    headerAction={
                      currentCompanyData?.error ? (
                        <button
                          type="button"
                          onClick={() => setCompanyReloadTick((t) => t + 1)}
                          className="inline-flex items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 py-0.5 text-[11px] font-medium text-muted-foreground hover:text-foreground cursor-pointer"
                        >
                          <RefreshCw className="h-3 w-3" /> 重试
                        </button>
                      ) : canRefreshCompany ? (
                        <Tooltip
                          content={
                            currentCompanyData?.searchConfigured
                              ? "仅更新该公司 14 天背调缓存，不跑全量 AI 评分，也不级联重跑同社其他岗位"
                              : "免 Key 直采智联公开公司主页与职Q职场名片（靠谱分、作息、员工点评与面经）"
                          }
                        >
                          <button
                            type="button"
                            disabled={isRefreshingThisCompany || Boolean(currentCompanyData?.loading)}
                            onClick={requestRefreshDrawerCompany}
                            className="inline-flex items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 py-0.5 text-[11px] font-medium text-foreground/85 hover:border-indigo-400/60 hover:text-indigo-700 dark:hover:text-indigo-300 transition-colors disabled:opacity-50 cursor-pointer"
                          >
                            <RefreshCw className={`h-3 w-3 ${isRefreshingThisCompany ? "animate-spin" : ""}`} />
                            {isRefreshingThisCompany ? "背调中..." : refreshButtonLabel}
                          </button>
                        </Tooltip>
                      ) : undefined
                    }
                    emptyNotice={
                      currentCompanyData?.error ? (
                        <span className="text-amber-700 dark:text-amber-300">
                          读取背调缓存失败（{currentCompanyData.error}），仍可直接使用下方快捷核查；人工备注请先点击「重试」加载后再编辑，以免覆盖已有记录。
                        </span>
                      ) : currentCompanyData?.searchConfigured ? (
                        "暂未缓存该公司公开背调。可点右上角「仅背调该公司」单独拉取（不消耗全量 AI 评分额度），或先用下方快捷核查并记录人工备注。"
                      ) : currentCompanyData?.zhilianCardSupported ? (
                        "0-Key 模式下可直接点右上角「拉取智联名片与面经」（免 Key 公开直采），也可使用下方快捷核查并记录人工背调备注。"
                      ) : (
                        <>
                          0-Key 模式下可直接用下方一键核查自查公司口碑，并记录「人工背调备注」（同城同行业岗位自动复用）。如需自动联网背调，可在{" "}
                          <Link href="/env-config?tab=ai" className="text-blue-600 dark:text-blue-400 hover:underline font-medium">
                            设置 → 模型与服务
                          </Link>{" "}
                          开启模型原生联网。
                        </>
                      )
                    }
                    onNotesSaved={(notes) => {
                      if (activeCompanyScopeRef.current === companyScopeKey) {
                        companyReqSeqRef.current += 1
                      }
                      setCompanyResearch((prev) => {
                        if (!prev || prev.scopeKey !== companyScopeKey) return prev
                        const nextNotes = notes.userNotes.trim() ? notes.userNotes.trim() : null
                        return {
                          ...prev,
                          loading: false,
                          notesLoaded: true,
                          userNotes: nextNotes,
                          userNotesUpdatedAt: notes.updatedAt,
                          snapshot: prev.snapshot
                            ? { ...prev.snapshot, userNotes: nextNotes, userNotesUpdatedAt: notes.updatedAt }
                            : null,
                        }
                      })
                      onCompanyNotesChanged?.(job.id, notes)
                      onReportNotice?.({ success: true, text: notes.message })
                    }}
                  />
                )
              )}

              {/* 观测时效档案 */}
              <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-4 space-y-2.5">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="text-xs font-semibold text-foreground flex items-center gap-1.5">
                    <Clock className="h-3.5 w-3.5 text-blue-500" /> 岗位观测与时效档案
                    {job.vacancyStageLabel && (
                      <span className={`rounded-full px-2 py-0.5 text-[10.5px] font-medium ${vacancyStageBadgeClass(job.vacancyStage)}`}>
                        {job.vacancyStageLabel}
                      </span>
                    )}
                  </div>
                  {(!isClosed || job.userArchived) && onMarkClosed && (
                    <Tooltip content="标记该岗位已完成招聘或停招并归档，后续自动复扫不再点击详情页">
                      <button
                        type="button"
                        disabled={updatingObsId != null}
                        onClick={() => onMarkClosed(job)}
                        className="inline-flex items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 py-1 text-[11px] font-medium text-muted-foreground hover:text-rose-600 hover:border-rose-400/50 transition-colors disabled:opacity-45"
                      >
                        <Archive className="h-3 w-3" />
                        {updatingObsId === job.id
                          ? "更新中..."
                          : job.staleArchived
                          ? "恢复到推荐池"
                          : job.userArchived
                          ? "取消手动归档"
                          : "标记已停招"}
                      </button>
                    </Tooltip>
                  )}
                </div>
                <div className="grid grid-cols-2 gap-2.5 text-xs">
                  <div className="rounded-lg bg-slate-50 dark:bg-white/5 p-2.5">
                    <div className="text-[11px] text-muted-foreground">首次发现时间 / 来源</div>
                    <div className="font-medium tabular-nums mt-0.5 flex flex-wrap items-center gap-1.5">
                      <span>{formatDateTime(job.firstSeenAt || job.createdAt)}</span>
                      <span
                        className={`rounded px-1.5 py-0.5 text-[10px] font-medium ${
                          job.baseline
                            ? "bg-indigo-500/12 text-indigo-700 dark:text-indigo-300"
                            : "bg-emerald-500/12 text-emerald-700 dark:text-emerald-300"
                        }`}
                      >
                        {job.baseline ? "建库基线" : "增量新发现"}
                      </span>
                    </div>
                  </div>
                  <div className="rounded-lg bg-slate-50 dark:bg-white/5 p-2.5">
                    <div className="text-[11px] text-muted-foreground">最近扫描确认</div>
                    <div className="font-medium tabular-nums mt-0.5">{formatDateTime(job.lastSeenAt)}</div>
                  </div>
                  <div className="rounded-lg bg-slate-50 dark:bg-white/5 p-2.5">
                    <div className="text-[11px] text-muted-foreground">持续观测天数 / 次数</div>
                    <div className="font-medium tabular-nums mt-0.5">
                      {job.observedDays != null ? `${job.observedDays} 天` : "待多次扫描"} · 扫到 {job.seenCount ?? 1} 次
                    </div>
                  </div>
                  <div className="rounded-lg bg-slate-50 dark:bg-white/5 p-2.5">
                    <div className="text-[11px] text-muted-foreground">同社在招 / 响应热度</div>
                    <div className="font-medium mt-0.5">
                      同社 {job.companyActiveJobCount ?? 1} 岗 · {job.responseHeatLabel || "常规"}
                    </div>
                  </div>
                  {job.lastDetailFetchedAt && (
                    <div className="rounded-lg bg-slate-50 dark:bg-white/5 p-2.5">
                      <div className="text-[11px] text-muted-foreground">上次详情抓取（24h 冷却）</div>
                      <div className="font-medium tabular-nums mt-0.5">{formatDateTime(job.lastDetailFetchedAt)}</div>
                    </div>
                  )}
                  {isClosed && job.closedAt && (
                    <div className="rounded-lg bg-rose-500/8 border border-rose-500/20 p-2.5">
                      <div className="text-[11px] text-rose-700 dark:text-rose-300">确认停招归档时间</div>
                      <div className="font-medium tabular-nums text-rose-700 dark:text-rose-300 mt-0.5">{formatDateTime(job.closedAt)}</div>
                    </div>
                  )}
                </div>
              </div>

              {/* 复扫变更与生命周期时间轴 */}
              <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-4 space-y-2.5">
                <div className="flex items-center justify-between gap-2">
                  <span className="text-xs font-semibold text-foreground flex items-center gap-1.5">
                    <Activity className="h-3.5 w-3.5 text-violet-500" />
                    <span>复扫变更与生命周期时间轴</span>
                    <InfoTip content="后续复扫若监测到薪资涨跌、经验/学历门槛调整、JD 改写、HR 活跃度变化或停招/重开，将自动按时间记录在此。" />
                  </span>
                  <span className="text-[11px] text-muted-foreground tabular-nums">
                    {job.recentChanges && job.recentChanges.length > 0 ? `共 ${job.recentChanges.length} 条记录` : "暂无条件变动"}
                  </span>
                </div>
                {job.recentChanges && job.recentChanges.length > 0 && (
                  <div className="space-y-2">
                    {job.recentChanges.map((ch, idx) => (
                      <div
                        key={ch.id ?? `${ch.changeType}-${ch.detectedAt}-${idx}`}
                        className="rounded-lg border border-slate-200/75 dark:border-white/10 bg-slate-50/70 dark:bg-white/5 px-3 py-2 text-xs space-y-1"
                      >
                        <div className="flex flex-wrap items-center justify-between gap-2">
                          <span className={`inline-flex items-center rounded-full border px-2 py-0.5 text-[10.5px] font-semibold ${changeTypeBadgeClass(ch.changeType)}`}>
                            {ch.changeLabel || ch.changeType}
                          </span>
                          <span className="text-[11px] text-muted-foreground tabular-nums">
                            {formatDateTime(ch.detectedAt)}
                          </span>
                        </div>
                        <div className="text-foreground/90 leading-5">
                          {ch.summary || `${ch.oldValue || "-"} → ${ch.newValue || "-"}`}
                        </div>
                        {ch.changeType === "JD_UPDATED" &&
                          ((ch.newValue && ch.newValue.startsWith("新增：")) ||
                            (ch.oldValue && ch.oldValue.startsWith("移除："))) && (
                            <div className="mt-1.5 space-y-1 text-[11px] leading-4">
                              {ch.newValue && ch.newValue.startsWith("新增：") && (
                                <div className="rounded-md border border-emerald-500/25 bg-emerald-500/[0.08] px-2 py-1 text-emerald-800 dark:text-emerald-300">
                                  <span className="font-semibold mr-1">+</span>
                                  {ch.newValue}
                                </div>
                              )}
                              {ch.oldValue && ch.oldValue.startsWith("移除：") && (
                                <div className="rounded-md border border-rose-500/25 bg-rose-500/[0.08] px-2 py-1 text-rose-700 dark:text-rose-300">
                                  <span className="font-semibold mr-1">-</span>
                                  {ch.oldValue}
                                </div>
                              )}
                            </div>
                          )}
                      </div>
                    ))}
                  </div>
                )}
              </div>

              {/* 公司基本信息 */}
              <div className="rounded-xl border border-slate-200/85 dark:border-white/10 p-4 space-y-2.5 text-xs">
                <div className="flex items-center justify-between">
                  <span className="font-semibold text-foreground flex items-center gap-1.5">
                    <Building2 className="h-3.5 w-3.5 text-indigo-500" /> 公司详情与办公地址
                  </span>
                  {job.introduce && (
                    <button
                      type="button"
                      onClick={() => copyText("company", job.introduce)}
                      className="inline-flex items-center gap-1 text-[11px] text-blue-600 dark:text-blue-400 hover:underline"
                    >
                      {copiedField === "company" ? <Check className="h-3 w-3" /> : <Copy className="h-3 w-3" />}
                      {copiedField === "company" ? "已复制" : "复制简介"}
                    </button>
                  )}
                </div>
                <div className="text-muted-foreground">
                  <strong className="text-foreground">办公地址：</strong>
                  {job.companyAddress || job.location || "未提供"}
                </div>
                <div className="text-muted-foreground">
                  <strong className="text-foreground">招聘状态：</strong>
                  {job.recruitmentStatus || "正常在招"}
                </div>
                <div className="pt-2 border-t border-slate-100 dark:border-white/10 whitespace-pre-wrap leading-6 text-foreground/85">
                  {job.introduce || "暂无公司介绍"}
                </div>
              </div>
            </div>
            )
          })()}

          {activeTab === "ai" && (
            <AiDeepReportPanel
              key={`${platform}:${job.id}:${viewTrackId ?? "default"}`}
              platform={platform}
              job={activeJob}
              trackId={effectiveTrackId}
              prefHint={prefHint}
              activeTask={aiTask}
              refreshKey={aiReportRefreshKey}
              deliveringId={deliveringId}
              onStartAnalysis={(target, forceRefresh) => onQueueAiDeep([target], forceRefresh, effectiveTrackId)}
              onDeliverWithGreeting={
                onDeliver && platformDesc.supportsSingleDeliver
                  ? (target, greeting) => onDeliver(target, greeting, effectiveTrackId)
                  : undefined
              }
              onReportNotice={onReportNotice}
              onTrackerChanged={handleDrawerTrackerChanged}
              onCompanyNotesChanged={onCompanyNotesChanged}
              onCompanyResearchRefreshed={onCompanyResearchRefreshed}
            />
          )}

          {activeTab === "intel" && (
            <div className="space-y-5">
              <JobIntelPanel
                key={`intel:${platform}:${job.id}:${effectiveTrackId ?? "default"}`}
                platform={platform}
                jobId={job.id}
                trackId={effectiveTrackId}
                refreshKey={aiReportRefreshKey + intelRefreshTick + intelMutationTick}
                onIntelChanged={() => setIntelRefreshTick((tick) => tick + 1)}
                onReevalQueued={(msg) => {
                  onReportNotice?.({ success: true, text: msg })
                  onTabChange("ai")
                }}
              />
              <div className="border-t border-slate-200/80 dark:border-white/10 pt-4">
                <div className="text-xs font-semibold text-foreground mb-3">谈薪议价与有效时薪测算</div>
                <NegotiationCard
                  key={`neg:${platform}:${job.id}:${effectiveTrackId ?? "default"}`}
                  platform={platform}
                  jobId={job.id}
                  trackId={effectiveTrackId}
                  refreshKey={aiReportRefreshKey + intelRefreshTick + intelMutationTick}
                  onFactsSaved={() => setIntelRefreshTick((tick) => tick + 1)}
                />
              </div>
            </div>
          )}
        </div>

        {/* 底部吸顶操作栏（单行左右分区：左低频负向操作，右主决策动作，永不折行） */}
        {(() => {
          const hasAiReport = activeJob.aiDeep?.totalScore != null
          const isAiRunning = Boolean(
            aiTask && (aiTask.status === "QUEUED" || aiTask.status === "COLLECTING" || aiTask.status === "ANALYZING")
          )
          const showSplitDeliver = Boolean(
            onDeliver && platform !== "soe" && platformDesc.supportsSingleDeliver && !isDelivered && !isClosed && onMarkDelivered
          )
          return (
            <div className="flex items-center justify-between gap-2 border-t border-slate-200/85 dark:border-white/10 bg-slate-50/90 dark:bg-neutral-900 px-5 py-3 shrink-0">
              {/* 左侧：忽略 + ⋯ 更多低频/危险操作 */}
              <div className="flex items-center gap-1.5 shrink-0">
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  disabled={updatingObsId != null || isClosed || (!isIgnored && Boolean(ignoreDisabledReason))}
                  onClick={() => onToggleIgnore(job)}
                  title={!isIgnored ? ignoreDisabledReason : undefined}
                  className="h-8 px-2.5 text-xs disabled:pointer-events-auto"
                >
                  {isClosed ? "已关闭" : updatingObsId === job.id ? "..." : isIgnored ? "恢复" : "忽略"}
                </Button>
                <div ref={footerMoreRef} className="relative">
                  <button
                    type="button"
                    aria-label="更多岗位操作"
                    aria-expanded={showFooterMoreMenu}
                    aria-haspopup="menu"
                    onClick={() => {
                      setShowDeliverSplitMenu(false)
                      setShowFooterMoreMenu((v) => !v)
                    }}
                    className={`inline-flex h-8 w-8 items-center justify-center rounded-md border text-xs transition-colors cursor-pointer ${
                      showFooterMoreMenu
                        ? "border-primary/50 bg-primary/10 text-primary"
                        : "border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection text-muted-foreground hover:text-foreground hover:border-slate-300"
                    }`}
                  >
                    <MoreHorizontal className="h-4 w-4" />
                  </button>
                  {showFooterMoreMenu && (
                    <div
                      role="menu"
                      className="absolute bottom-full left-0 mb-1.5 z-30 w-48 rounded-xl border border-slate-200 dark:border-white/15 bg-white dark:bg-neutral-900 shadow-2xl p-1.5 text-xs space-y-0.5 animate-in fade-in zoom-in-95 duration-150"
                    >
                      {isDelivered && onUnmarkDelivered && (
                        <button
                          type="button"
                          role="menuitem"
                          disabled={loadingTrackView || deliveringId != null}
                          onClick={() => {
                            setShowFooterMoreMenu(false)
                            onUnmarkDelivered(activeJob)
                          }}
                          className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-amber-700 dark:text-amber-300 hover:bg-amber-500/10 disabled:opacity-45 cursor-pointer"
                        >
                          <RotateCcw className="h-3.5 w-3.5 shrink-0" />
                          <span>
                            {platform === "soe"
                              ? "撤销已网申（恢复未投）"
                              : platformDesc.deliveryMode === "CHAT_GREETING"
                              ? "撤销已打招呼（恢复未投）"
                              : "撤销已投递（恢复未投）"}
                          </span>
                        </button>
                      )}
                      <button
                        type="button"
                        role="menuitem"
                        disabled={!job.companyName || blacklistingCompany != null}
                        onClick={() => {
                          setShowFooterMoreMenu(false)
                          onBlacklistCompany(job.companyName)
                        }}
                        className="flex w-full items-center gap-2 rounded-lg px-2.5 py-1.5 text-left text-rose-600 dark:text-rose-400 hover:bg-rose-500/10 disabled:opacity-45 cursor-pointer"
                      >
                        <AlertTriangle className="h-3.5 w-3.5 shrink-0" />
                        <span>拉黑该公司</span>
                      </button>
                    </div>
                  )}
                </div>
              </div>

              {/* 右侧：AI 辅助（按需） + 主投递动作 */}
              <div className="flex items-center gap-2 min-w-0">
                {!hasAiReport && !(isAiRunning && activeTab === "ai") && (
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={loadingTrackView}
                    onClick={() => {
                      onTabChange("ai")
                      if (!isAiRunning) {
                        onQueueAiDeep([activeJob], false, effectiveTrackId)
                      }
                    }}
                    className="h-8 px-2.5 text-xs border-primary/35 text-primary hover:bg-primary/10 shrink-0"
                  >
                    {isAiRunning ? (
                      <Loader2 className="mr-1 h-3.5 w-3.5 animate-spin" />
                    ) : (
                      <Sparkles className="mr-1 h-3.5 w-3.5" />
                    )}
                    {isAiRunning ? "AI 分析中…" : "AI 深度分析"}
                  </Button>
                )}

                <Link
                  href={`/resumes?tab=tailor&platform=${encodeURIComponent(platform)}&jobId=${job.id}${effectiveTrackId != null && effectiveTrackId > 0 ? `&trackId=${effectiveTrackId}` : ""}`}
                  className="inline-flex h-8 items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2.5 text-xs font-medium text-foreground/85 hover:border-primary/40 hover:text-primary transition-colors shrink-0"
                  title="在简历中心基于你的简历原版生成该岗位的 AI 简历优化方案"
                >
                  <FileText className="h-3.5 w-3.5" />
                  AI 简历优化
                </Link>

                {platform === "soe" || platformDesc.deliveryMode === "EXTERNAL_LINK_ONLY" || !platformDesc.supportsSingleDeliver ? (
                  <>
                    {(onMarkDelivered || (platform === "soe" && onDeliver)) && (
                      isDelivered && onUnmarkDelivered ? (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          disabled={loadingTrackView || deliveringId != null}
                          onClick={() => onUnmarkDelivered(activeJob)}
                          title={`点击撤销「${platform === "soe" ? "已网申" : platformDesc.deliverDoneLabel}」标记并恢复为未投递`}
                          className="h-8 px-2.5 text-xs shrink-0 text-emerald-700 dark:text-emerald-300 border-emerald-500/40 hover:bg-amber-500/10 hover:text-amber-700 hover:border-amber-500/40"
                        >
                          {deliveringId === job.id
                            ? "撤销中..."
                            : platform === "soe"
                            ? "✓ 已网申 · 撤销"
                            : `✓ ${platformDesc.deliverDoneLabel} · 撤销`}
                        </Button>
                      ) : (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          disabled={loadingTrackView || deliveringId != null || isDelivered || isClosed}
                          onClick={() =>
                            onMarkDelivered
                              ? onMarkDelivered(activeJob)
                              : onDeliver?.(activeJob, undefined, effectiveTrackId)
                          }
                          title={
                            platform === "soe"
                              ? "标记为已网申并加入「面试与 Offer」追踪"
                              : `已在${platformDesc.shortLabel}原页投递？手动标记已投递并加入「面试与 Offer」追踪`
                          }
                          className={`h-8 px-2.5 text-xs shrink-0 ${
                            isDelivered ? "text-emerald-700 dark:text-emerald-300 border-emerald-500/40" : ""
                          }`}
                        >
                          {deliveringId === job.id
                            ? "标记中..."
                            : isDelivered
                            ? platform === "soe"
                              ? "✓ 已网申"
                              : `✓ ${platformDesc.deliverDoneLabel}`
                            : platform === "soe"
                            ? "标记已网申"
                            : "标记已投递"}
                        </Button>
                      )
                    )}
                    {effectiveExternalHref && (
                      <Button asChild size="sm" className="h-8 px-3.5 text-xs bg-primary hover:bg-primary/90 text-primary-foreground shrink-0">
                        <a
                          href={effectiveExternalHref}
                          target="_blank"
                          rel="noopener noreferrer"
                          onClick={(e) => handleControlledJobLinkClick(e, effectiveExternalHref, platform)}
                        >
                          {effectiveLinkFallback ? "去平台核对" : platformDesc.externalLinkFallbackLabel} <ExternalLink aria-hidden="true" className="ml-1 h-3.5 w-3.5" />
                        </a>
                      </Button>
                    )}
                  </>
                ) : showSplitDeliver ? (
                  <div ref={deliverSplitRef} className="relative inline-flex h-8 items-center rounded-md bg-primary text-primary-foreground shadow-sm shrink-0">
                    <button
                      type="button"
                      disabled={loadingTrackView || deliveringId != null}
                      onClick={() => {
                        setShowDeliverSplitMenu(false)
                        onDeliver?.(activeJob, undefined, effectiveTrackId)
                      }}
                      className="inline-flex h-full items-center rounded-l-md px-3 text-xs font-medium hover:bg-primary/90 disabled:opacity-50 transition-colors cursor-pointer"
                    >
                      {deliveringId === job.id
                        ? `${platformDesc.deliverActionLabel}中...`
                        : `一键${platformDesc.deliverActionLabel}`}
                    </button>
                    <span className="h-4 w-px bg-primary-foreground/25" aria-hidden="true" />
                    <button
                      type="button"
                      aria-label="更多投递方式"
                      aria-expanded={showDeliverSplitMenu}
                      aria-haspopup="menu"
                      disabled={loadingTrackView || deliveringId != null}
                      onClick={() => {
                        setShowFooterMoreMenu(false)
                        setShowDeliverSplitMenu((v) => !v)
                      }}
                      className="inline-flex h-full items-center justify-center rounded-r-md px-1.5 hover:bg-primary/90 disabled:opacity-50 transition-colors cursor-pointer"
                    >
                      <ChevronDown className={`h-3.5 w-3.5 transition-transform ${showDeliverSplitMenu ? "rotate-180" : ""}`} />
                    </button>
                    {showDeliverSplitMenu && (
                      <div
                        role="menu"
                        className="absolute bottom-full right-0 mb-1.5 z-30 w-52 rounded-xl border border-slate-200 dark:border-white/15 bg-white dark:bg-neutral-900 text-foreground shadow-2xl p-1.5 text-xs animate-in fade-in zoom-in-95 duration-150"
                      >
                        <button
                          type="button"
                          role="menuitem"
                          disabled={loadingTrackView || deliveringId != null}
                          onClick={() => {
                            setShowDeliverSplitMenu(false)
                            onMarkDelivered?.(activeJob)
                          }}
                          className="flex w-full items-start gap-2 rounded-lg px-2.5 py-1.5 text-left hover:bg-slate-100 dark:hover:bg-white/10 disabled:opacity-50 cursor-pointer"
                        >
                          <Check className="mt-0.5 h-3.5 w-3.5 shrink-0 text-emerald-600 dark:text-emerald-400" />
                          <span className="min-w-0">
                            <span className="block font-medium text-foreground">
                              {platformDesc.deliveryMode === "CHAT_GREETING" ? "标记已打招呼" : "标记已投递"}
                            </span>
                            <span className="block text-[11px] text-muted-foreground">
                              已在{platformDesc.shortLabel}原页操作？同步状态并跟进
                            </span>
                          </span>
                        </button>
                      </div>
                    )}
                  </div>
                ) : isDelivered && onUnmarkDelivered ? (
                  <div ref={deliverSplitRef} className="relative inline-flex shrink-0">
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={loadingTrackView || deliveringId != null}
                      aria-expanded={showDeliverSplitMenu}
                      aria-haspopup="menu"
                      onClick={() => {
                        setShowFooterMoreMenu(false)
                        setShowDeliverSplitMenu((v) => !v)
                      }}
                      title={
                        effectiveTracker && (effectiveTracker.stage || "").trim().toUpperCase() !== "APPLIED"
                          ? "此按钮仅代表已打招呼/投递标记，点击可撤销（已有跟进进展将自动保留）"
                          : "点击可撤销当前已标记状态"
                      }
                      className="h-8 px-3 text-xs shrink-0 border-slate-300/90 dark:border-white/15 bg-slate-100/90 dark:bg-white/10 text-foreground/80 hover:bg-slate-200/80 dark:hover:bg-white/15 gap-1 cursor-pointer"
                    >
                      <span>
                        {deliveringId === job.id
                          ? "处理中..."
                          : `✓ ${platformDesc.deliveryMode === "CHAT_GREETING" ? "已打招呼" : platformDesc.deliverDoneLabel}`}
                      </span>
                      <ChevronDown className={`h-3.5 w-3.5 text-muted-foreground transition-transform ${showDeliverSplitMenu ? "rotate-180" : ""}`} />
                    </Button>
                    {showDeliverSplitMenu && (
                      <div
                        role="menu"
                        className="absolute bottom-full right-0 mb-1.5 z-30 w-56 rounded-xl border border-slate-200 dark:border-white/15 bg-white dark:bg-neutral-900 text-foreground shadow-2xl p-1.5 text-xs animate-in fade-in zoom-in-95 duration-150"
                      >
                        <button
                          type="button"
                          role="menuitem"
                          disabled={loadingTrackView || deliveringId != null}
                          onClick={() => {
                            setShowDeliverSplitMenu(false)
                            onUnmarkDelivered(activeJob)
                          }}
                          className="flex w-full items-start gap-2 rounded-lg px-2.5 py-1.5 text-left hover:bg-amber-500/10 disabled:opacity-50 cursor-pointer"
                        >
                          <RotateCcw className="mt-0.5 h-3.5 w-3.5 shrink-0 text-amber-600 dark:text-amber-400" />
                          <span className="min-w-0">
                            <span className="block font-medium text-amber-800 dark:text-amber-300">
                              {platformDesc.deliveryMode === "CHAT_GREETING" ? "撤销已打招呼" : "撤销已投递"}
                            </span>
                            <span className="block text-[11px] text-muted-foreground">
                              恢复为未投递，已有跟进进展和笔记将自动保留
                            </span>
                          </span>
                        </button>
                      </div>
                    )}
                  </div>
                ) : onDeliver ? (
                  <Button
                    type="button"
                    size="sm"
                    disabled={loadingTrackView || deliveringId != null || isDelivered || isClosed}
                    onClick={() => onDeliver(activeJob, undefined, effectiveTrackId)}
                    className={`h-8 px-3.5 text-xs shrink-0 ${
                      isDelivered
                        ? "bg-slate-200 dark:bg-white/15 text-muted-foreground"
                        : "bg-primary hover:bg-primary/90 text-primary-foreground"
                    }`}
                  >
                    {deliveringId === job.id
                      ? `${platformDesc.deliverActionLabel}中...`
                      : isDelivered
                      ? `✓ ${platformDesc.deliveryMode === "CHAT_GREETING" ? "已打招呼" : platformDesc.deliverDoneLabel}`
                      : platformDesc.supportsSingleDeliver
                      ? `一键${platformDesc.deliverActionLabel}`
                      : platformDesc.externalLinkFallbackLabel}
                  </Button>
                ) : onMarkDelivered || effectiveExternalHref ? (
                  <>
                    {onMarkDelivered && !isClosed && (
                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        disabled={loadingTrackView || deliveringId != null || isDelivered}
                        onClick={() => onMarkDelivered(activeJob)}
                        title={`已在${platformDesc.shortLabel}原页手动投递？点此同步为已投递并加入投后追踪`}
                        className="h-8 px-2.5 text-xs border-emerald-500/40 text-emerald-700 dark:text-emerald-300 hover:bg-emerald-500/10 shrink-0"
                      >
                        {deliveringId === job.id ? "标记中..." : isDelivered ? "✓ 已投递" : "标记已投递"}
                      </Button>
                    )}
                    {effectiveExternalHref && (
                      <Button asChild size="sm" className="h-8 px-3 text-xs shrink-0">
                        <a
                          href={effectiveExternalHref}
                          target="_blank"
                          rel="noopener noreferrer"
                          onClick={(e) => handleControlledJobLinkClick(e, effectiveExternalHref, platform)}
                          title={
                            effectiveLinkFallback
                              ? `原岗链接已失效或已停招，将在择栖专用窗口打开${platformDesc.shortLabel}求职进展/聊天页核对`
                              : `在择栖专用窗口中打开${platformDesc.shortLabel}原页（保持登录态不顶号）`
                          }
                        >
                          {effectiveLinkFallback ? "去平台核对" : "去原平台查看"} <ExternalLink aria-hidden="true" className="ml-1 h-3.5 w-3.5" />
                        </a>
                      </Button>
                    )}
                  </>
                ) : null}
              </div>
            </div>
          )
        })()}
        </div>

        {advisorView && advisorEnabled && (
          <div className="flex min-h-0 flex-1 flex-col" aria-label="岗位详情参谋视图">
            <div className="flex shrink-0 items-center justify-between gap-2 border-b border-slate-200/80 dark:border-white/10 px-4 py-3 bg-slate-50/80 dark:bg-white/5">
              <button
                type="button"
                onClick={() => setAdvisorView(false)}
                className="inline-flex h-7 items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2.5 text-xs font-medium text-foreground hover:border-primary/45 hover:text-primary transition-colors cursor-pointer"
              >
                <ArrowLeft className="h-3.5 w-3.5" />
                <span>返回岗位详情</span>
              </button>
              <div className="flex items-center gap-1.5">
                {(advisorMessages.length > 0 || advisorStreaming) && (
                  <button
                    type="button"
                    onClick={() => startNewChat(true)}
                    className="inline-flex h-7 items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 text-xs text-muted-foreground hover:border-primary/40 hover:text-foreground transition-colors cursor-pointer"
                  >
                    <Plus className="h-3 w-3" />
                    <span>新话题</span>
                  </button>
                )}
                <button
                  type="button"
                  onClick={() => continueInFullPage(onClose)}
                  className="inline-flex h-7 items-center gap-1 rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2 text-xs text-muted-foreground hover:border-primary/45 hover:text-primary transition-colors cursor-pointer"
                >
                  <span>在完整页继续</span>
                  <ArrowUpRight className="h-3 w-3" />
                </button>
                <Tooltip content="关闭抽屉">
                  <button
                    type="button"
                    onClick={onClose}
                    aria-label="关闭抽屉"
                    className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-muted-foreground hover:bg-slate-200/70 dark:hover:bg-white/10 hover:text-foreground cursor-pointer"
                  >
                    <X className="h-4 w-4" />
                  </button>
                </Tooltip>
              </div>
            </div>
            <AdvisorChatCore mode="embedded" allowClearContext={false} onNavigateLink={onClose} />
          </div>
        )}
        {aiConfirmDialog}
      </div>
    </div>,
    document.body
  )
}
