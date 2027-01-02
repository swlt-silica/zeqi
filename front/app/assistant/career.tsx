'use client'

import { useEffect, useId, useRef, type ReactNode } from 'react'
import { X } from 'lucide-react'
import { Button } from '@/components/ui/button'

export const natures = { SOCIAL: '全职', CAMPUS: '校招', INTERN: '实习', PART_TIME: '兼职' }
export const priorities = { PRIMARY: '主攻', BACKUP: '备选', LATER: '暂缓' }
export const scopeLabels = { ALL_RELATED: '所有相关岗位', TRACK_ONLY: '仅指定方向', PERSONAL_ONLY: '仅个人记录' }
export const categories = {
  CAREER_FACT: '职业经历素材', PROFILE_STAGE: '职业阶段', PREFERENCE_EXPLICIT: '求职偏好',
  PREFERENCE_IMPLICIT: '偏好线索', RESUME_EVOLUTION: '简历调整', CAREER_CONCERN: '职业顾虑',
  MARKET_INSIGHT: '市场观察', SEARCH_STRATEGY: '求职策略', FOLLOW_UP: '跟进事项', SESSION_SUMMARY: '沟通小结',
}
export const sources: Record<string, string> = {
  USER_MANUAL: '手工记录', RESUME_EXTRACTED: '简历原文', QA_CONFIRMED: '追问确认',
  AI_PROPOSED: '待核对线索', CHAT_EXTRACTED: '沟通整理', BEHAVIOR_INFERRED: '行为线索', SYSTEM_RULE: '本机整理',
}

export type Scope = keyof typeof scopeLabels
export type Section = keyof Profile
export type Direction = { name: string; preferredJobNatures: (keyof typeof natures)[]; priority: keyof typeof priorities }
export type Salary = { unit: 'MONTHLY_K' | 'DAILY_CNY'; min: number | null; max: number | null }
export type Profile = {
  stageSummary: string
  skillAssets: { strengths: string; gaps: string }
  targetDirections: Direction[]
  marketAnchor: Salary[]
  actionRoadmap: { nearTerm: string; longTerm: string }
}
export type Dossier = {
  profile: Profile; version: number; linkedTrackIds: number[]; lockedSections: Section[]
  changeSummary: string; updatedAt: string
}
export type TrackSummary = {
  id: number; name: string
  enabled?: boolean; isDefault?: boolean; city?: string
  salaryMinK?: number | null; salaryMaxK?: number | null
  jobNatures?: string[]; resumeId?: number | null
}
export type MasterPreview = {
  id: number; title: string; updatedAt: string
  active?: boolean; summaryText?: string; skills?: string[]; roles?: string[]
  yearsOfExperience?: number | null; degree?: string; homeCity?: string
}
export type AiProfileDraft = {
  stageSummary: string; strengths: string; gaps: string
  sourceMasterId: number; sourceMasterTitle: string; modelUsed: string
}
export type Entry = {
  id: string; title: string; content: string; category: keyof typeof categories
  status: 'PROPOSED' | 'ACTIVE'; ttlTier: 'PERMANENT' | 'STAGE' | 'EPHEMERAL'
  trackId: number | null; sourceType: string; locked: boolean; needsRecheck: boolean
  updatedAt: string; expiresAt: string | null; reviewAfterAt: string | null
  factMeta: null | {
    sourceResumeId: number | null; sourceResumeUpdatedAt: string | null
    experienceAnchor: string; originalSnippet: string; factOrigin: string; reuseScope: Scope
  }
}
export type HealthCheck = 'pending' | 'expired' | 'review' | 'recheck'
export type ManagePanel = 'health' | 'snapshots' | 'history' | null
export type Workspace = {
  health?: {
    pending: number; expired: number; review: number; recheck: number; duplicates: number
    conversions: { revision: string; title?: string | null; contacted: number; replies: number; interviews: number; offers: number }[]
  }
  revision: number; observedAt: string; current: Dossier | null; history: Dossier[]
  tracks: TrackSummary[]; masters: MasterPreview[]; entries: Entry[]
  snapshots: { id: string; triggerType: string; summary: string; itemCount: number; createdAt: string }[]
  aiConfigured?: boolean
}
export type Change = { path: string; method?: 'POST' | 'PUT' | 'DELETE'; body?: unknown; success?: string }
export type PromptTone = 'info' | 'warning' | 'danger'
export type Actions = {
  data: Workspace; busy: boolean; error: string; clearError: () => void
  reload: () => Promise<void>
  save: (change: Change) => Promise<boolean>
  ask: (title: string, message: string, change: Change, tone?: PromptTone) => void
}

export const date = (s?: string | null) => (s ? s.slice(0, 16).replace('T', ' ') : '')
export const card = 'rounded-2xl border border-border bg-card shadow-sm'
export const secondary = 'border border-border bg-card text-foreground hover:bg-muted'
export const input = 'privacy-mask w-full min-w-0 rounded-lg border border-input bg-background/50 px-3 py-2 text-sm font-normal text-foreground outline-none focus:ring-2 focus:ring-ring/40 disabled:opacity-60'
export const caption = 'flex flex-col gap-1.5 text-sm font-medium'
export const iconAction = 'inline-flex h-8 w-8 shrink-0 items-center justify-center rounded-lg text-muted-foreground transition-colors hover:bg-muted hover:text-foreground disabled:opacity-40'

export function formatSalaryRange(min?: number | null, max?: number | null) {
  if (min && max) return `${min}–${max}K`
  if (min) return `${min}K 起`
  if (max) return `最高 ${max}K`
  return ''
}

export function Editor({ title, close, busy, error, children }: {
  title: string; close: () => void; busy: boolean; error: string; children: ReactNode
}) {
  const ref = useRef<HTMLDialogElement>(null)
  const headingId = useId()
  useEffect(() => {
    const dialog = ref.current
    if (!dialog) return
    if (!dialog.open) dialog.showModal()
    return () => { if (dialog.open) dialog.close() }
  }, [])
  return (
    <dialog
      ref={ref}
      aria-labelledby={headingId}
      className="m-auto max-h-[88vh] w-[min(92vw,600px)] overflow-y-auto rounded-2xl border border-border bg-card text-foreground shadow-xl backdrop:bg-foreground/30"
      onCancel={e => { e.preventDefault(); if (!busy) close() }}
    >
      <header className="sticky top-0 z-10 flex items-center justify-between border-b border-border bg-card px-6 py-4">
        <h1 id={headingId} className="text-base font-semibold">{title}</h1>
        <button type="button" className={iconAction} onClick={close} disabled={busy} aria-label="关闭"><X size={17} /></button>
      </header>
      {error && <p role="alert" className="sticky top-[61px] z-10 border-b border-destructive/15 bg-card px-6 py-3 text-sm text-rose-700 dark:text-rose-400">{error}</p>}
      <div className="p-6">{children}</div>
    </dialog>
  )
}

export function SubmitRow({ close, busy, disabled, label = '保存' }: {
  close: () => void; busy: boolean; disabled?: boolean; label?: string
}) {
  return (
    <div className="flex justify-end gap-2 border-t border-border pt-4">
      <Button type="button" variant="ghost" onClick={close} disabled={busy}>取消</Button>
      <Button type="submit" disabled={busy || disabled}>{busy ? '正在保存…' : label}</Button>
    </div>
  )
}
