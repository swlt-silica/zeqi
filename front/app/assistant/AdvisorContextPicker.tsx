'use client'

import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import { BriefcaseBusiness, FileText, Loader2, Paperclip, Search } from 'lucide-react'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { API_BASE } from '@/lib/api'
import { type ChatContextAttachment } from './advisor-types'

type PickerResume = {
  id: number
  title: string
  active?: boolean
  resumeKind?: string
  generatedOrigin?: string
}

type PickerJob = {
  platform: string
  jobId: number
  trackId?: number
  jobName?: string
  companyName?: string
  salary?: string
  grade?: string
}

type PopoverPos = {
  left: number
  top?: number
  bottom?: number
  width: number
}

/**
 * 控制台左下角「+ 关联」上下文挂载器：
 * 通过 Portal 挂载并按视口自动翻转定位，避免在 1280×800 欢迎页被父容器裁切；
 * 每次打开即时刷新本机简历与高分岗位清单，确保新上传简历与新采集岗位立即可选。
 */
export function AdvisorContextPicker({
  onSelect,
  disabled = false,
}: {
  onSelect: (ctx: ChatContextAttachment) => void
  disabled?: boolean
}) {
  const { privacyMode } = usePrivacy()
  const [open, setOpen] = useState(false)
  const [tab, setTab] = useState<'jobs' | 'resumes'>('jobs')
  const [query, setQuery] = useState('')
  const [loading, setLoading] = useState(false)
  const [resumes, setResumes] = useState<PickerResume[]>([])
  const [jobs, setJobs] = useState<PickerJob[]>([])
  const [pos, setPos] = useState<PopoverPos | null>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const menuRef = useRef<HTMLDivElement>(null)

  const updatePosition = () => {
    const el = triggerRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    const width = Math.min(window.innerWidth - 16, 340)
    const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))
    const spaceAbove = rect.top - 12
    const spaceBelow = window.innerHeight - rect.bottom - 12
    const preferUp = spaceAbove >= 340 || spaceAbove >= spaceBelow
    if (preferUp) {
      setPos({ left, bottom: window.innerHeight - rect.top + 8, width })
    } else {
      setPos({ left, top: rect.bottom + 8, width })
    }
  }

  useLayoutEffect(() => {
    if (!open) return
    updatePosition()
    window.addEventListener('resize', updatePosition)
    window.addEventListener('scroll', updatePosition, true)
    return () => {
      window.removeEventListener('resize', updatePosition)
      window.removeEventListener('scroll', updatePosition, true)
    }
  }, [open])

  useEffect(() => {
    if (!open) return
    const onOutside = (e: MouseEvent) => {
      const target = e.target as Node
      if (triggerRef.current?.contains(target) || menuRef.current?.contains(target)) return
      setOpen(false)
    }
    const onKey = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        e.preventDefault()
        e.stopPropagation()
        setOpen(false)
      }
    }
    document.addEventListener('mousedown', onOutside)
    document.addEventListener('keydown', onKey)
    return () => {
      document.removeEventListener('mousedown', onOutside)
      document.removeEventListener('keydown', onKey)
    }
  }, [open])

  async function loadLatest() {
    setLoading(true)
    try {
      const [resR, resJ] = await Promise.all([
        fetch(`${API_BASE}/api/resumes`, { cache: 'no-store' }).then(r => r.ok ? r.json() : null).catch(() => null),
        fetch(`${API_BASE}/api/resumes/tailor-jobs?limit=24`, { cache: 'no-store' }).then(r => r.ok ? r.json() : null).catch(() => null),
      ])
      if (resR && Array.isArray(resR.resumes)) {
        const masters = (resR.resumes as PickerResume[]).filter(r => (r.resumeKind || 'MASTER') !== 'TAILORED')
        setResumes(masters)
      }
      if (resJ && Array.isArray(resJ.jobs)) {
        setJobs(resJ.jobs as PickerJob[])
      }
    } finally {
      setLoading(false)
    }
  }

  const filteredJobs = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return jobs.slice(0, 12)
    return jobs.filter(j =>
      `${j.companyName || ''} ${j.jobName || ''}`.toLowerCase().includes(q)
    ).slice(0, 12)
  }, [jobs, query])

  const filteredResumes = useMemo(() => {
    const q = query.trim().toLowerCase()
    if (!q) return resumes
    return resumes.filter(r => (r.title || '').toLowerCase().includes(q))
  }, [resumes, query])

  return (
    <div className="relative">
      <button
        ref={triggerRef}
        type="button"
        disabled={disabled}
        aria-expanded={open}
        aria-label="关联本地岗位或简历"
        onClick={() => {
          const next = !open
          setOpen(next)
          if (next) void loadLatest()
        }}
        className="inline-flex h-8 items-center gap-1.5 rounded-full border border-border/80 bg-background/70 px-3 text-xs font-medium text-foreground/85 transition-colors hover:border-primary/40 hover:bg-primary/[0.06] hover:text-primary disabled:opacity-45 cursor-pointer"
      >
        <Paperclip size={13} />
        <span>关联</span>
      </button>

      {open && pos && typeof document !== 'undefined' && createPortal(
        <div
          ref={menuRef}
          role="region"
          aria-label="选择要关联的本机资料"
          style={{
            position: 'fixed',
            left: pos.left,
            top: pos.top,
            bottom: pos.bottom,
            width: pos.width,
            zIndex: 10010,
          }}
          className="overflow-hidden rounded-2xl border border-border bg-card shadow-2xl"
        >
          <div className="flex items-center justify-between gap-2 border-b border-border/75 bg-muted/30 px-3 py-2">
            <div className="inline-flex rounded-lg bg-muted/70 p-0.5 text-[11px]">
              <button
                type="button"
                onClick={() => setTab('jobs')}
                className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 font-medium transition-colors cursor-pointer ${
                  tab === 'jobs' ? 'bg-card text-foreground shadow-2xs' : 'text-muted-foreground hover:text-foreground'
                }`}
              >
                <BriefcaseBusiness size={12} />高分岗位
              </button>
              <button
                type="button"
                onClick={() => setTab('resumes')}
                className={`inline-flex items-center gap-1 rounded-md px-2.5 py-1 font-medium transition-colors cursor-pointer ${
                  tab === 'resumes' ? 'bg-card text-foreground shadow-2xs' : 'text-muted-foreground hover:text-foreground'
                }`}
              >
                <FileText size={12} />我的简历
              </button>
            </div>
            <span className="text-[10.5px] text-muted-foreground">点击插入上下文</span>
          </div>

          <div className="border-b border-border/60 px-3 py-2">
            <div className="relative">
              <Search size={12} className="pointer-events-none absolute left-2.5 top-1/2 -translate-y-1/2 text-muted-foreground" />
              <input
                type="text"
                disabled={privacyMode}
                value={query}
                onChange={e => setQuery(e.target.value)}
                placeholder={tab === 'jobs' ? '筛选公司或岗位名…' : '筛选简历名称…'}
                className="privacy-mask-strong w-full rounded-lg border border-input bg-background/60 py-1.5 pl-7 pr-2.5 text-xs text-foreground outline-none focus:ring-2 focus:ring-ring/40 disabled:opacity-50"
              />
            </div>
          </div>

          <div className="max-h-56 overflow-y-auto p-1.5">
            {loading && jobs.length === 0 && resumes.length === 0 ? (
              <div className="flex items-center justify-center gap-1.5 py-8 text-xs text-muted-foreground">
                <Loader2 size={13} className="animate-spin text-primary" />
                正在读取本机资料…
              </div>
            ) : tab === 'jobs' ? (
              filteredJobs.length > 0 ? (
                <div className="space-y-0.5">
                  {filteredJobs.map(j => (
                    <button
                      key={`${j.platform}-${j.jobId}`}
                      type="button"
                      onClick={() => {
                        onSelect({
                          label: `${j.companyName || '目标公司'} · ${j.jobName || '目标岗位'}`,
                          platform: j.platform,
                          jobId: j.jobId,
                          trackId: j.trackId,
                        })
                        setOpen(false)
                      }}
                      className="flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs transition-colors hover:bg-primary/[0.07] cursor-pointer"
                    >
                      <div className="min-w-0 flex-1">
                        <div className="flex items-center gap-1.5">
                          {j.grade && (
                            <span className="rounded bg-primary/12 px-1.5 py-0.2 text-[10px] font-semibold text-primary shrink-0">
                              {j.grade}
                            </span>
                          )}
                          <span className="privacy-mask truncate font-medium text-foreground">
                            {j.jobName || '未命名岗位'}
                          </span>
                        </div>
                        <div className="privacy-mask mt-0.5 truncate text-[11px] text-muted-foreground">
                          {j.companyName || '未知公司'}
                        </div>
                      </div>
                      {j.salary && (
                        <span className="privacy-mask-strong shrink-0 text-[11px] font-semibold tabular-nums text-primary">
                          {j.salary}
                        </span>
                      )}
                    </button>
                  ))}
                </div>
              ) : (
                <p className="py-8 text-center text-xs text-muted-foreground">暂无可关联的本地岗位</p>
              )
            ) : filteredResumes.length > 0 ? (
              <div className="space-y-0.5">
                {filteredResumes.map(r => (
                  <button
                    key={r.id}
                    type="button"
                    onClick={() => {
                      onSelect({
                        label: `简历 · ${r.title}`,
                        resumeId: r.id,
                      })
                      setOpen(false)
                    }}
                    className="flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs transition-colors hover:bg-primary/[0.07] cursor-pointer"
                  >
                    <span className="privacy-mask truncate font-medium text-foreground">{r.title}</span>
                    {r.active && (
                      <span className="rounded-full bg-primary/10 px-2 py-0.5 text-[10px] font-medium text-primary shrink-0">
                        默认
                      </span>
                    )}
                  </button>
                ))}
              </div>
            ) : (
              <p className="py-8 text-center text-xs text-muted-foreground">暂未上传简历</p>
            )}
          </div>
        </div>,
        document.body
      )}
    </div>
  )
}
