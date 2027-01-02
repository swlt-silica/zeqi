'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import Link from 'next/link'
import {
  Briefcase,
  Building2,
  Clock,
  Loader2,
  MapPin,
  PencilLine,
  RefreshCw,
  Search,
  ShieldAlert,
  Sparkles,
  Star,
  Tag,
} from 'lucide-react'
import { useAdvisorSession } from '@/app/assistant/AdvisorSessionProvider'
import { Button } from '@/components/ui/button'
import { Card, CardContent } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Tooltip } from '@/components/ui/tooltip'
import PlatformBrandLogo from '@/app/components/PlatformBrandLogo'
import { useAiActionConfirm } from '@/app/components/useAiActionConfirm'
import CompanyResearchSection, { type SavedCompanyNotes } from '@/app/boss/analysis/CompanyResearchSection'
import type { CompanySnapshot, EvidenceItem, RedFlagItem } from '@/app/boss/analysis/AiDeepReportPanel'
import type { DrawerTab } from '@/app/boss/analysis/BossJobDetailDrawer'
import { API_BASE } from '@/lib/api'
import { getPlatformDescriptor, normalizePlatformId, type PlatformId } from '@/lib/platforms'
import { isImeSafeEnter } from '@/lib/utils'

type RecentCompanyItem = {
  companyName: string
  industry: string
  cityHint: string
  researchKey: string
  redFlagCount: number
  highRiskCount: number
  hasUserNotes: boolean
  userNotesPreview?: string | null
  hasCachedResearch: boolean
  cacheExpired: boolean
  updatedAt?: string | null
  userNotesUpdatedAt?: string | null
}

type CompanyResearchLookupState = {
  scopeKey: string
  companyName: string
  cityHint: string
  industry: string
  researchKey: string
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

type LocalCompanyJobItem = {
  platform: string
  platformLabel: string
  id: number
  jobKey?: string
  companyName?: string
  jobName?: string
  salary?: string
  location?: string
  industry?: string
  experience?: string
  degree?: string
  deliveryStatus?: string
  observationStatus?: string
  platformClosed?: boolean
  starred?: boolean
  lastSeenAt?: string | null
}

type LocalCompanyJobsState = {
  loading: boolean
  error: string | null
  companyName: string
  totalCount: number
  activeCount: number
  closedCount: number
  deliveredCount: number
  starredCount: number
  salaryMinK: number | null
  salaryMedianK: number | null
  salaryMaxK: number | null
  cities: string[]
  industries: string[]
  industryCities: Record<string, string[]>
  platformCounts: Record<string, number>
  items: LocalCompanyJobItem[]
}

function makeScopeKey(companyName: string, industry: string, cityHint: string): string {
  return JSON.stringify([companyName.trim(), industry.trim(), cityHint.trim()])
}

export default function CompanyLookupTab({
  initialCompany = '',
  initialCity = '',
  initialIndustry = '',
  refreshTick = 0,
  onOpenJobDetail,
  onNotice,
}: {
  initialCompany?: string
  initialCity?: string
  initialIndustry?: string
  refreshTick?: number
  onOpenJobDetail: (platform: PlatformId, rowId: number, trackId?: number | null, tab?: DrawerTab) => void
  onNotice: (notice: { success: boolean; text: string } | null) => void
}) {
  const [companyInput, setCompanyInput] = useState(initialCompany)
  const [cityInput, setCityInput] = useState(initialCity)
  const [industryInput, setIndustryInput] = useState(initialIndustry)

  const [recentList, setRecentList] = useState<RecentCompanyItem[]>([])
  const [loadingRecent, setLoadingRecent] = useState(false)
  const [relatedVariants, setRelatedVariants] = useState<RecentCompanyItem[]>([])

  const [research, setResearch] = useState<CompanyResearchLookupState | null>(null)
  const [localJobs, setLocalJobs] = useState<LocalCompanyJobsState | null>(null)
  const [refreshingScope, setRefreshingScope] = useState<string | null>(null)
  const [jobsExpanded, setJobsExpanded] = useState(true)

  const { confirmAiAction, aiConfirmDialog } = useAiActionConfirm()
  const { advisorEnabled, openDrawer: openAdvisorDrawer } = useAdvisorSession()
  const researchSeqRef = useRef(0)
  const localJobsSeqRef = useRef(0)
  const variantsSeqRef = useRef(0)
  const activeScopeRef = useRef<string>('')
  const activeQueryRef = useRef<{ companyName: string; cityHint: string; industry: string } | null>(null)
  const initialAutoTriggeredRef = useRef<string>('')
  const lastHandledRefreshTickRef = useRef(0)

  const loadRecentCompanies = useCallback(async () => {
    setLoadingRecent(true)
    try {
      const res = await fetch(`${API_BASE}/api/scoring/company-research/recent?limit=12`, {
        cache: 'no-store',
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data.success && Array.isArray(data.items)) {
        setRecentList(data.items as RecentCompanyItem[])
      }
    } catch {
      // ignore transient error
    } finally {
      setLoadingRecent(false)
    }
  }, [])

  useEffect(() => {
    void loadRecentCompanies()
  }, [loadRecentCompanies])

  const executeLookup = useCallback(
    async (rawCompany: string, rawCity = '', rawIndustry = '', options?: { silent?: boolean }) => {
      const name = rawCompany.trim()
      const city = rawCity.trim()
      const industry = rawIndustry.trim()
      if (!name) {
        if (!options?.silent) {
          onNotice({ success: false, text: '请先输入要核查的公司名称' })
        }
        return
      }
      const scopeKey = makeScopeKey(name, industry, city)
      const switchedTarget = activeScopeRef.current !== scopeKey
      const rSeq = ++researchSeqRef.current
      const lSeq = ++localJobsSeqRef.current
      const vSeq = ++variantsSeqRef.current
      activeScopeRef.current = scopeKey
      activeQueryRef.current = { companyName: name, cityHint: city, industry }

      if (!options?.silent) {
        setCompanyInput(name)
        setCityInput(city)
        setIndustryInput(industry)
        onNotice(null)
      }
      if (switchedTarget) {
        setRelatedVariants([])
      }

      if (!options?.silent) {
        setResearch((prev) =>
          prev && prev.scopeKey === scopeKey
            ? { ...prev, loading: true, error: null }
            : {
                scopeKey,
                companyName: name,
                cityHint: city,
                industry,
                researchKey: '',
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
                configuredSearchProvider: 'NONE',
                zhilianCardSupported: false,
              }
        )
        setLocalJobs((prev) =>
          prev && !switchedTarget
            ? { ...prev, loading: true, error: null }
            : {
                loading: true,
                error: null,
                companyName: name,
                totalCount: 0,
                activeCount: 0,
                closedCount: 0,
                deliveredCount: 0,
                starredCount: 0,
                salaryMinK: null,
                salaryMedianK: null,
                salaryMaxK: null,
                cities: [],
                industries: [],
                industryCities: {},
                platformCounts: {},
                items: [],
              }
        )
      }

      const researchParams = new URLSearchParams({ companyName: name })
      if (city) researchParams.set('cityHint', city)
      if (industry) researchParams.set('industry', industry)

      const localParams = new URLSearchParams({ companyName: name })
      if (city) localParams.set('cityHint', city)

      const variantParams = new URLSearchParams({ companyName: name, limit: '8', exactEntity: 'true' })

      const [resResearch, resLocal, resVariants] = await Promise.allSettled([
        fetch(`${API_BASE}/api/scoring/company-research?${researchParams.toString()}`, { cache: 'no-store' }),
        fetch(`${API_BASE}/api/scoring/company-research/local-jobs?${localParams.toString()}`, { cache: 'no-store' }),
        fetch(`${API_BASE}/api/scoring/company-research/recent?${variantParams.toString()}`, { cache: 'no-store' }),
      ])

      if (rSeq === researchSeqRef.current) {
        if (resResearch.status === 'fulfilled') {
          const data = await resResearch.value.json().catch(() => null)
          if (rSeq === researchSeqRef.current) {
            if (resResearch.value.ok && data?.success) {
              const snap = (data.snapshot as CompanySnapshot | null) ?? null
              setResearch({
                scopeKey,
                companyName: String(data.companyName || name),
                cityHint: city,
                industry,
                researchKey: String(data.researchKey || ''),
                loading: false,
                notesLoaded: true,
                error: null,
                hasCachedResearch: Boolean(data.hasCachedResearch),
                cacheExpired: Boolean(data.cacheExpired),
                cacheVersion: Number(data.cacheVersion ?? 0),
                snapshot: snap,
                evidences: Array.isArray(data.evidences) ? (data.evidences as EvidenceItem[]) : [],
                redFlags: Array.isArray(data.redFlags) ? (data.redFlags as RedFlagItem[]) : [],
                userNotes: typeof data.userNotes === 'string' && data.userNotes.trim() ? data.userNotes : null,
                userNotesUpdatedAt: typeof data.userNotesUpdatedAt === 'string' ? data.userNotesUpdatedAt : null,
                searchConfigured: Boolean(data.searchConfigured),
                configuredSearchProvider: String(data.configuredSearchProvider || 'NONE'),
                zhilianCardSupported: Boolean(data.zhilianCardSupported),
              })
            } else {
              setResearch((prev) =>
                prev && prev.scopeKey === scopeKey
                  ? { ...prev, loading: false, error: data?.message || `读取背调失败（HTTP ${resResearch.value.status}）` }
                  : prev
              )
            }
          }
        } else {
          setResearch((prev) =>
            prev && prev.scopeKey === scopeKey
              ? { ...prev, loading: false, error: '连接后端服务失败，请检查服务是否在线' }
              : prev
          )
        }
      }

      if (lSeq === localJobsSeqRef.current) {
        if (resLocal.status === 'fulfilled') {
          const localData = await resLocal.value.json().catch(() => null)
          if (lSeq === localJobsSeqRef.current) {
            if (resLocal.value.ok && localData?.success) {
              setLocalJobs({
                loading: false,
                error: null,
                companyName: String(localData.companyName || name),
                totalCount: Number(localData.totalCount ?? 0),
                activeCount: Number(localData.activeCount ?? 0),
                closedCount: Number(localData.closedCount ?? 0),
                deliveredCount: Number(localData.deliveredCount ?? 0),
                starredCount: Number(localData.starredCount ?? 0),
                salaryMinK: typeof localData.salaryMinK === 'number' ? localData.salaryMinK : null,
                salaryMedianK: typeof localData.salaryMedianK === 'number' ? localData.salaryMedianK : null,
                salaryMaxK: typeof localData.salaryMaxK === 'number' ? localData.salaryMaxK : null,
                cities: Array.isArray(localData.cities) ? localData.cities : [],
                industries: Array.isArray(localData.industries) ? localData.industries : [],
                industryCities:
                  localData.industryCities && typeof localData.industryCities === 'object'
                    ? (localData.industryCities as Record<string, string[]>)
                    : {},
                platformCounts:
                  localData.platformCounts && typeof localData.platformCounts === 'object'
                    ? localData.platformCounts
                    : {},
                items: Array.isArray(localData.items) ? (localData.items as LocalCompanyJobItem[]) : [],
              })
            } else {
              const errMsg = localData?.message || `读取本机历史足迹失败（HTTP ${resLocal.value.status}）`
              setLocalJobs((prev) => (prev ? { ...prev, loading: false, error: errMsg } : null))
            }
          }
        } else {
          setLocalJobs((prev) =>
            prev ? { ...prev, loading: false, error: '连接后端服务失败，无法读取本机历史足迹' } : null
          )
        }
      }

      if (vSeq === variantsSeqRef.current) {
        if (resVariants.status === 'fulfilled') {
          const vData = await resVariants.value.json().catch(() => null)
          if (vSeq === variantsSeqRef.current) {
            if (resVariants.value.ok && vData?.success && Array.isArray(vData.items)) {
              setRelatedVariants(vData.items as RecentCompanyItem[])
            } else if (!options?.silent) {
              setRelatedVariants([])
            }
          }
        } else if (!options?.silent) {
          setRelatedVariants([])
        }
      }
    },
    [onNotice]
  )

  useEffect(() => {
    const trimmed = initialCompany.trim()
    if (!trimmed) return
    const sig = makeScopeKey(trimmed, initialIndustry, initialCity)
    if (initialAutoTriggeredRef.current === sig) return
    initialAutoTriggeredRef.current = sig
    void executeLookup(trimmed, initialCity, initialIndustry)
  }, [initialCompany, initialCity, initialIndustry, executeLookup])

  // 当从本页打开的岗位抽屉修改了人工备注、刷新了背调、变更了星标或投递状态时，静默回刷当前公司与近期列表
  useEffect(() => {
    if (!refreshTick || refreshTick === lastHandledRefreshTickRef.current) return
    lastHandledRefreshTickRef.current = refreshTick
    void loadRecentCompanies()
    const cur = activeQueryRef.current
    if (cur && cur.companyName) {
      setResearch((prev) => (prev ? { ...prev, notesLoaded: false, error: null } : prev))
      void executeLookup(cur.companyName, cur.cityHint, cur.industry, { silent: true })
    }
  }, [refreshTick, executeLookup, loadRecentCompanies])

  const runRefreshCompany = async (zhilianCardOnly: boolean) => {
    if (!research || !research.companyName.trim() || refreshingScope === research.scopeKey || research.loading) return
    const targetScope = research.scopeKey
    const targetCompany = research.companyName
    const targetCity = research.cityHint
    const targetIndustry = research.industry
    try {
      setRefreshingScope(targetScope)
      const res = await fetch(`${API_BASE}/api/scoring/company-research/refresh`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          companyName: targetCompany,
          cityHint: targetCity,
          industry: targetIndustry,
          zhilianCardOnly,
        }),
      })
      const data = await res.json().catch(() => ({}))
      onNotice({
        success: Boolean(data.success),
        text: data.message || (data.success ? '公司背调缓存已刷新' : '刷新公司背调失败'),
      })
      if (data.success) {
        if (activeScopeRef.current === targetScope) {
          researchSeqRef.current += 1
          const nextSnap = (data.snapshot as CompanySnapshot | null) ?? null
          setResearch((prev) => {
            if (!prev || prev.scopeKey !== targetScope) return prev
            return {
              ...prev,
              loading: false,
              notesLoaded: Boolean(nextSnap) || prev.notesLoaded,
              error: null,
              hasCachedResearch: Boolean(nextSnap),
              cacheExpired: false,
              cacheVersion: Number(data.cacheVersion ?? nextSnap?.cacheVersion ?? prev.cacheVersion ?? 1),
              snapshot: nextSnap,
              evidences: Array.isArray(data.evidences) ? (data.evidences as EvidenceItem[]) : [],
              redFlags: Array.isArray(data.redFlags) ? (data.redFlags as RedFlagItem[]) : [],
              userNotes: nextSnap ? (nextSnap.userNotes ?? null) : prev.userNotes,
              userNotesUpdatedAt: nextSnap ? (nextSnap.userNotesUpdatedAt ?? null) : prev.userNotesUpdatedAt,
            }
          })
        }
        void loadRecentCompanies()
      }
    } catch {
      onNotice({ success: false, text: '刷新公司背调失败，请检查后端连接' })
    } finally {
      setRefreshingScope((prev) => (prev === targetScope ? null : prev))
    }
  }

  const requestRefreshCompany = () => {
    if (!research || !research.companyName.trim() || refreshingScope === research.scopeKey || research.loading) return
    if (!research.searchConfigured && research.zhilianCardSupported) {
      void runRefreshCompany(true)
      return
    }
    const isRefresh = Boolean(research.hasCachedResearch)
    confirmAiAction({
      title: isRefresh ? '确认刷新公司联网背调？' : '确认仅背调该公司？',
      description: `将联网检索「${research.companyName}」公开信息${research.zhilianCardSupported ? '与智联公司/职Q名片' : ''}并更新 14 天缓存，不运行全量 10 维 AI 评分，也不会级联重跑该公司其他岗位。`,
      note: '按当前设置使用已开启的联网背调引擎查询企业公开信息。',
      confirmLabel: isRefresh ? '确认刷新' : '开始背调',
      onConfirm: () => void runRefreshCompany(false),
    })
  }

  const isRefreshingThis = Boolean(research && refreshingScope === research.scopeKey)
  const canRefresh = Boolean(
    research && !research.error && (research.searchConfigured || research.zhilianCardSupported)
  )
  const refreshLabel = research?.searchConfigured
    ? research.hasCachedResearch
      ? '刷新公司背调'
      : '仅背调该公司'
    : research?.snapshot?.platformCard
    ? '刷新智联名片'
    : '拉取智联名片与面经'

  const otherVariants = research
    ? relatedVariants.filter((v) => v.researchKey && v.researchKey !== research.researchKey)
    : []

  const platformSummaryEntries = localJobs ? Object.entries(localJobs.platformCounts) : []

  return (
    <div className="space-y-3.5">
      {/* 1. 极简查公司输入卡 + 近期背调/备注快捷列表 */}
      <Card className="border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] shadow-xs">
        <CardContent className="p-4 space-y-3">
          <div className="flex flex-wrap items-center gap-2">
            <div className="relative flex-[1.6] min-w-[200px]">
              <Building2 className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-muted-foreground" />
              <Input
                value={companyInput}
                onChange={(e) => setCompanyInput(e.target.value)}
                onKeyDown={(e) => {
                  if (isImeSafeEnter(e)) {
                    void executeLookup(companyInput, cityInput, industryInput)
                  }
                }}
                placeholder="输入任意公司名（内推 / HR 来电 / 宣讲会均可直接查）"
                className="h-9 pl-8 text-xs sm:text-sm privacy-mask"
              />
            </div>

            <div className="relative w-32 sm:w-36">
              <MapPin className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-muted-foreground" />
              <Input
                value={cityInput}
                onChange={(e) => setCityInput(e.target.value)}
                onKeyDown={(e) => {
                  if (isImeSafeEnter(e)) {
                    void executeLookup(companyInput, cityInput, industryInput)
                  }
                }}
                placeholder="城市（可选）"
                className="h-9 pl-8 text-xs sm:text-sm"
              />
            </div>

            <div className="relative w-36 sm:w-40">
              <Tag className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 h-3.5 w-3.5 text-muted-foreground" />
              <Input
                value={industryInput}
                onChange={(e) => setIndustryInput(e.target.value)}
                onKeyDown={(e) => {
                  if (isImeSafeEnter(e)) {
                    void executeLookup(companyInput, cityInput, industryInput)
                  }
                }}
                placeholder="行业（可选）"
                className="h-9 pl-8 text-xs sm:text-sm"
              />
            </div>

            <Button
              type="button"
              size="sm"
              disabled={!companyInput.trim() || Boolean(research?.loading)}
              onClick={() => void executeLookup(companyInput, cityInput, industryInput)}
              className="h-9 px-4 text-xs bg-primary hover:bg-primary/90 text-primary-foreground shrink-0"
            >
              {research?.loading ? (
                <>
                  <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" />
                  查询中…
                </>
              ) : (
                <>
                  <Search className="mr-1.5 h-3.5 w-3.5" />
                  查询公司背调
                </>
              )}
            </Button>
          </div>

          {/* 近期已背调 / 已记备注公司快捷回看 */}
          <div className="flex flex-wrap items-center gap-1.5 text-xs">
            <span className="inline-flex items-center gap-1 text-[11px] text-muted-foreground mr-0.5 shrink-0">
              <Clock className="h-3 w-3" />
              近期背调 / 备注：
            </span>
            {loadingRecent && recentList.length === 0 ? (
              <span className="text-[11px] text-muted-foreground">读取中…</span>
            ) : recentList.length === 0 ? (
              <span className="text-[11px] text-muted-foreground">
                暂无缓存记录，输入公司名即可 0-Key 一键核查、记录备注或按需联网背调
              </span>
            ) : (
              recentList.map((item) => {
                const sub = [item.cityHint, item.industry].filter(Boolean).join('·')
                const active = Boolean(research?.researchKey && research.researchKey === item.researchKey)
                return (
                  <Tooltip
                    key={item.researchKey || `${item.companyName}-${sub}`}
                    content={
                      <div className="space-y-0.5 text-[11px]">
                        <div className="font-semibold text-white privacy-mask">
                          {item.companyName}
                          {sub ? `（${sub}）` : ''}
                        </div>
                        {item.redFlagCount > 0 && (
                          <div className="text-amber-200">已发现 {item.redFlagCount} 条背调风险线索</div>
                        )}
                        {item.hasUserNotes && item.userNotesPreview && (
                          <div className="text-slate-200 privacy-mask">备注：{item.userNotesPreview}</div>
                        )}
                      </div>
                    }
                  >
                    <button
                      type="button"
                      onClick={() => void executeLookup(item.companyName, item.cityHint, item.industry)}
                      className={`inline-flex items-center gap-1 rounded-full border px-2.5 py-0.5 text-[11px] transition-colors cursor-pointer ${
                        active
                          ? 'border-primary bg-primary/12 text-primary font-medium'
                          : 'border-slate-200/80 dark:border-white/12 bg-slate-50/80 dark:bg-white/[0.04] text-foreground/85 hover:border-primary/45 hover:text-primary'
                      }`}
                    >
                      <span className="max-w-[140px] truncate privacy-mask">{item.companyName}</span>
                      {sub && <span className="text-[10px] text-muted-foreground max-w-[80px] truncate">· {sub}</span>}
                      {item.redFlagCount > 0 && (
                        <ShieldAlert
                          className={`h-3 w-3 shrink-0 ${
                            item.highRiskCount > 0 ? 'text-rose-600 dark:text-rose-400' : 'text-amber-600 dark:text-amber-400'
                          }`}
                        />
                      )}
                      {item.hasUserNotes && <PencilLine className="h-2.5 w-2.5 shrink-0 text-teal-600 dark:text-teal-400" />}
                    </button>
                  </Tooltip>
                )
              })
            )}
          </div>
        </CardContent>
      </Card>

      {/* 2. 查询结果区 */}
      {!research ? (
        <Card className="border-dashed border-slate-200/90 dark:border-white/12 bg-white/60 dark:bg-[#171d29]/60">
          <CardContent className="py-10 px-6 text-center space-y-2">
            <div className="mx-auto flex h-10 w-10 items-center justify-center rounded-xl bg-primary/10 text-primary">
              <Building2 className="h-5 w-5" />
            </div>
            <div className="text-sm font-semibold text-foreground">输入公司名，直接查底细、看本机历史岗、记避坑备注</div>
            <p className="text-xs text-muted-foreground max-w-lg mx-auto leading-5">
              无需先采集到岗位即可使用：免 Key 支持一键直达知乎 / 小红书 / 脉脉 / 牛客 / 爱企查 / 企查查核查、
              自动聚合本机 7 平台同社在招与投递记录、命中智联本地企业时可免 Key 拉取职Q员工口碑；开启模型联网后可一键做单公司背调。
            </p>
          </CardContent>
        </Card>
      ) : (
        <div className="space-y-3.5">
          {/* 若存在同公司其他 (城市/行业) 精确缓存或备注记录，提供 1 键直达，避免找不到抽屉里记过的备注 */}
          {otherVariants.length > 0 && (
            <div className="flex flex-wrap items-center gap-1.5 rounded-xl border border-teal-500/25 bg-teal-500/[0.06] px-3.5 py-2 text-xs">
              <span className="text-teal-800 dark:text-teal-200 font-medium shrink-0">
                本机还有该公司的其他城市/行业记录（点击直切对应缓存与备注）：
              </span>
              {otherVariants.map((v) => {
                const sub = [v.cityHint || '不限城市', v.industry || '不限行业'].join(' · ')
                const label =
                  v.companyName && v.companyName !== research.companyName
                    ? `${v.companyName}（${sub}）`
                    : sub
                return (
                  <button
                    key={v.researchKey}
                    type="button"
                    onClick={() => void executeLookup(v.companyName, v.cityHint, v.industry)}
                    className="inline-flex items-center gap-1 rounded-full border border-teal-500/35 bg-white dark:bg-[#171d29] px-2.5 py-0.5 text-[11px] font-medium text-teal-800 dark:text-teal-200 hover:bg-teal-500/12 transition-colors cursor-pointer"
                  >
                    <span>{label}</span>
                    {v.redFlagCount > 0 && <ShieldAlert className="h-3 w-3 text-amber-600 dark:text-amber-400" />}
                    {v.hasUserNotes && <PencilLine className="h-2.5 w-2.5 text-teal-600 dark:text-teal-400" />}
                  </button>
                )
              })}
            </div>
          )}

          {/* 核心公司背调与快捷核查面板（直接复用岗位抽屉同源组件） */}
          <Card className="border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] shadow-xs">
            <CardContent className="p-4">
              {research.loading && !research.hasCachedResearch && !research.userNotes ? (
                <div className="flex items-center gap-2 py-6 justify-center text-xs text-muted-foreground">
                  <Loader2 className="h-4 w-4 animate-spin text-primary" />
                  <span>正在读取「{research.companyName}」背调缓存与人工备注…</span>
                </div>
              ) : (
                <CompanyResearchSection
                  title={`${research.companyName} · 公司背调与快捷核查`}
                  companyName={research.companyName}
                  industry={research.industry}
                  location={research.cityHint}
                  snapshot={research.snapshot}
                  evidences={research.evidences}
                  redFlags={research.redFlags}
                  cacheExpired={research.cacheExpired}
                  userNotes={research.userNotes}
                  userNotesUpdatedAt={research.userNotesUpdatedAt}
                  notesDisabledReason={
                    !research.notesLoaded
                      ? research.error
                        ? '同步最新备注失败，请先点击「重试」加载后再编辑，以免覆盖已有记录'
                        : '正在同步最新备注，请稍候片刻后再编辑…'
                      : null
                  }
                  headerAction={
                    <div className="flex flex-wrap items-center gap-1.5">
                      {advisorEnabled && research.companyName && (
                        <button
                          type="button"
                          onClick={() =>
                            openAdvisorDrawer({
                              label: `公司背调 · ${research.companyName}`,
                              subtitle: [research.industry, research.cityHint].filter(Boolean).join(' · ') || undefined,
                              companyName: research.companyName,
                              industry: research.industry || undefined,
                              city: research.cityHint || undefined,
                              scopeKey: `company:${research.scopeKey}`,
                              quickPrompts: [
                                {
                                  label: '结合已有背调和本地岗位，分析这家公司值不值得去',
                                  prompt: `请查阅「${research.companyName}」已有的公司背调缓存、本地历史岗位和用户备注，客观评估这家公司是否靠谱、哪些信息已核实、哪些仍待确认。`,
                                },
                                {
                                  label: '去这家公司面试前，最应该核实哪 3 个问题',
                                  prompt: `结合「${research.companyName}」现有的背调线索与信息缺口，告诉我面试或沟通时最应该向 HR 核实的 3 个关键问题。`,
                                },
                              ],
                            })
                          }
                          className="inline-flex items-center gap-1 rounded-md border border-primary/35 bg-primary/[0.06] px-2.5 py-1 text-[11px] font-medium text-primary hover:bg-primary/12 transition-colors cursor-pointer"
                        >
                          <Sparkles className="h-3 w-3" />
                          <span>问参谋</span>
                        </button>
                      )}
                      {research.error ? (
                        <button
                          type="button"
                          onClick={() => void executeLookup(research.companyName, research.cityHint, research.industry)}
                          className="inline-flex items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2.5 py-1 text-[11px] font-medium text-muted-foreground hover:text-foreground cursor-pointer"
                        >
                          <RefreshCw className="h-3 w-3" /> 重试
                        </button>
                      ) : canRefresh ? (
                        <Tooltip
                          content={
                            research.searchConfigured
                              ? '仅更新该公司 14 天背调缓存，不跑全量 AI 评分，也不级联重跑同社其他岗位'
                              : '免 Key 直采智联公开公司主页与职Q职场名片（靠谱分、作息、员工点评与面经）'
                          }
                        >
                          <button
                            type="button"
                            disabled={isRefreshingThis || research.loading}
                            onClick={requestRefreshCompany}
                            className="inline-flex items-center gap-1 rounded-md border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection px-2.5 py-1 text-[11px] font-medium text-foreground/85 hover:border-primary/60 hover:text-primary transition-colors disabled:opacity-50 cursor-pointer"
                          >
                            <RefreshCw className={`h-3 w-3 ${isRefreshingThis ? 'animate-spin' : ''}`} />
                            {isRefreshingThis ? '背调中...' : refreshLabel}
                          </button>
                        </Tooltip>
                      ) : null}
                    </div>
                  }
                  emptyNotice={
                    research.error ? (
                      <span className="text-amber-700 dark:text-amber-300">
                        读取背调缓存失败（{research.error}），仍可直接使用下方快捷核查。
                      </span>
                    ) : research.searchConfigured ? (
                      '暂未缓存该公司公开背调。可点右上角「仅背调该公司」单独联网查口碑与风险，或先用下方快捷核查并记录人工备注。'
                    ) : research.zhilianCardSupported ? (
                      '本机智联库已匹配到该公司企业标识：0-Key 下可直接点右上角「拉取智联名片与面经」免 Key 查职Q口碑，也可使用下方快捷核查并记录备注。'
                    ) : (
                      <>
                        0-Key 模式下可直接用下方一键核查自查公司口碑，并沉淀「人工背调备注」（同城同行业岗位自动复用）。如需一键自动联网背调，可在{' '}
                        <Link href="/env-config?tab=ai" className="text-primary hover:underline font-medium">
                          设置 → 模型与服务
                        </Link>{' '}
                        开启模型原生联网。
                      </>
                    )
                  }
                  onNotesSaved={(saved: SavedCompanyNotes) => {
                    const targetScope = research.scopeKey
                    if (activeScopeRef.current === targetScope) {
                      researchSeqRef.current += 1
                    }
                    setResearch((prev) => {
                      if (!prev || prev.scopeKey !== targetScope) return prev
                      const nextNotes = saved.userNotes.trim() ? saved.userNotes.trim() : null
                      return {
                        ...prev,
                        loading: false,
                        notesLoaded: true,
                        error: null,
                        userNotes: nextNotes,
                        userNotesUpdatedAt: saved.updatedAt,
                        snapshot: prev.snapshot
                          ? { ...prev.snapshot, userNotes: nextNotes, userNotesUpdatedAt: saved.updatedAt }
                          : null,
                      }
                    })
                    onNotice({ success: true, text: saved.message })
                    void loadRecentCompanies()
                  }}
                />
              )}
            </CardContent>
          </Card>

          {/* 本机 7 平台同社历史足迹（0-Key 只读聚合） */}
          {localJobs && (
            <Card className="border-slate-200/80 dark:border-white/10 bg-white dark:bg-[#171d29] shadow-xs">
              <CardContent className="p-4 space-y-3">
                <div className="flex flex-wrap items-center justify-between gap-2">
                  <div className="flex flex-wrap items-center gap-2 text-xs">
                    <span className="inline-flex items-center gap-1.5 font-semibold text-foreground text-sm">
                      <Briefcase className="h-4 w-4 text-primary" />
                      本机 7 平台同社历史足迹
                    </span>
                    {localJobs.loading ? (
                      <span className="inline-flex items-center gap-1 text-muted-foreground">
                        <Loader2 className="h-3 w-3 animate-spin" /> 扫描中…
                      </span>
                    ) : localJobs.error ? (
                      <span className="inline-flex items-center gap-2 text-[11.5px] text-amber-700 dark:text-amber-300">
                        <span>{localJobs.error}</span>
                        <button
                          type="button"
                          onClick={() => void executeLookup(research.companyName, research.cityHint, research.industry)}
                          className="inline-flex items-center gap-1 rounded border border-amber-500/40 px-1.5 py-0.5 text-[10.5px] font-medium hover:bg-amber-500/10 cursor-pointer"
                        >
                          <RefreshCw className="h-2.5 w-2.5" /> 重试
                        </button>
                      </span>
                    ) : localJobs.totalCount > 0 ? (
                      <div className="flex flex-wrap items-center gap-1.5 text-[11.5px] text-muted-foreground">
                        <span>
                          共 <strong className="text-foreground tabular-nums">{localJobs.totalCount}</strong> 岗
                        </span>
                        <span>· 在招 {localJobs.activeCount}</span>
                        {localJobs.closedCount > 0 && <span>· 已停招 {localJobs.closedCount}</span>}
                        {localJobs.deliveredCount > 0 && (
                          <span className="text-emerald-700 dark:text-emerald-300 font-medium privacy-mask">
                            · 已投 {localJobs.deliveredCount}
                          </span>
                        )}
                        {localJobs.starredCount > 0 && (
                          <span className="text-amber-700 dark:text-amber-300 font-medium">
                            · 已关注 {localJobs.starredCount}
                          </span>
                        )}
                        {localJobs.salaryMedianK != null && (
                          <span className="rounded bg-primary/10 px-1.5 py-0.5 text-[11px] font-medium text-primary tabular-nums privacy-mask">
                            挂牌月薪中位 {localJobs.salaryMedianK}K
                            {localJobs.salaryMinK != null && localJobs.salaryMaxK != null
                              ? `（${localJobs.salaryMinK}–${localJobs.salaryMaxK}K）`
                              : ''}
                          </span>
                        )}
                      </div>
                    ) : (
                      <span className="text-[11.5px] text-muted-foreground">
                        本机 7 平台暂未采集到该公司岗位，不影响使用上方一键核查、人工备注与联网背调
                      </span>
                    )}
                  </div>

                  {localJobs.totalCount > 0 && (
                    <button
                      type="button"
                      onClick={() => setJobsExpanded((v) => !v)}
                      className="text-[11.5px] text-muted-foreground hover:text-foreground cursor-pointer"
                    >
                      {jobsExpanded ? '收起岗位列表' : `展开 ${localJobs.items.length} 条岗位`}
                    </button>
                  )}
                </div>

                {!localJobs.loading && localJobs.totalCount > 0 && (
                  <>
                    {(platformSummaryEntries.length > 0 || localJobs.industries.length > 0) && (
                      <div className="flex flex-wrap items-center gap-1.5 text-[11px]">
                        {platformSummaryEntries.map(([label, cnt]) => (
                          <span
                            key={label}
                            className="rounded-md bg-slate-100 dark:bg-white/[0.06] px-2 py-0.5 text-muted-foreground tabular-nums"
                          >
                            {label} {cnt}
                          </span>
                        ))}
                        {!industryInput.trim() && localJobs.industries.length > 0 && (
                          <span className="text-muted-foreground ml-1">按本机行业精确对齐：</span>
                        )}
                        {!industryInput.trim() &&
                          localJobs.industries.slice(0, 4).map((ind) => {
                            const matchedCities = localJobs.industryCities?.[ind] || []
                            const targetCity =
                              cityInput.trim() || (matchedCities.length === 1 ? matchedCities[0] : '')
                            return (
                              <button
                                key={ind}
                                type="button"
                                onClick={() => void executeLookup(research.companyName, targetCity, ind)}
                                className="rounded-full border border-slate-200 dark:border-white/15 px-2 py-0.5 text-[10.5px] text-foreground/80 hover:border-primary/50 hover:text-primary cursor-pointer"
                              >
                                {ind}
                              </button>
                            )
                          })}
                      </div>
                    )}

                    {jobsExpanded && (
                      <div className="divide-y divide-slate-200/70 dark:divide-white/8 rounded-xl border border-slate-200/75 dark:border-white/10 overflow-hidden">
                        {localJobs.items.map((job) => {
                          const pid = normalizePlatformId(job.platform)
                          const desc = getPlatformDescriptor(pid)
                          return (
                            <div
                              key={`${job.platform}:${job.id}`}
                              onClick={() => onOpenJobDetail(pid, job.id, null, 'company')}
                              className="flex flex-wrap items-center justify-between gap-2 px-3 py-2 text-xs bg-white dark:bg-[#171d29] hover:bg-slate-50/90 dark:hover:bg-white/[0.04] transition-colors cursor-pointer"
                            >
                              <div className="flex items-center gap-2 min-w-0 flex-1">
                                <PlatformBrandLogo
                                  platform={pid}
                                  description={job.platformLabel || desc.displayName}
                                  className="h-[18px] w-[18px] rounded-[4px] shrink-0"
                                />
                                <span className="font-medium text-foreground truncate">{job.jobName || '未命名岗位'}</span>
                                {job.platformClosed && (
                                  <span className="rounded bg-slate-200/80 dark:bg-white/10 px-1.5 py-0.2 text-[10px] text-muted-foreground shrink-0">
                                    已停招
                                  </span>
                                )}
                                {job.deliveryStatus && job.deliveryStatus !== '未投递' && (
                                  <span className="rounded bg-emerald-500/12 px-1.5 py-0.2 text-[10px] font-medium text-emerald-700 dark:text-emerald-300 shrink-0 privacy-mask">
                                    {job.deliveryStatus}
                                  </span>
                                )}
                                {job.starred && <Star className="h-3 w-3 fill-amber-500 text-amber-500 shrink-0" />}
                              </div>
                              <div className="flex items-center gap-2.5 text-[11.5px] shrink-0">
                                <span className="font-semibold text-primary tabular-nums privacy-mask">
                                  {job.salary || '面议'}
                                </span>
                                {job.location && (
                                  <span className="text-muted-foreground max-w-[110px] truncate">{job.location}</span>
                                )}
                                {job.experience && (
                                  <span className="text-muted-foreground hidden sm:inline">{job.experience}</span>
                                )}
                              </div>
                            </div>
                          )
                        })}
                      </div>
                    )}
                  </>
                )}
              </CardContent>
            </Card>
          )}
        </div>
      )}

      {aiConfirmDialog}
    </div>
  )
}
