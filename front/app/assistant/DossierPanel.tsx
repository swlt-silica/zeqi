'use client'

import Link from 'next/link'
import { useState, type ReactNode } from 'react'
import {
  ArrowUpRight, Compass, FileText, Loader2, LockKeyhole, LockKeyholeOpen,
  PencilLine, Sparkles,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import {
  type Actions, type AiProfileDraft, type Profile, type Section,
  Editor, SubmitRow, caption, card, date, formatSalaryRange, iconAction, input, natures, secondary,
} from './career'

const emptyProfile: Profile = {
  stageSummary: '',
  skillAssets: { strengths: '', gaps: '' },
  targetDirections: [],
  marketAnchor: [],
  actionRoadmap: { nearTerm: '', longTerm: '' },
}

const muted = 'text-xs leading-5 text-muted-foreground'

function ProfileEditor({
  data, save, busy, error, close, initialDraft, aiBanner,
}: Actions & {
  close: () => void
  initialDraft?: Partial<Profile>
  aiBanner?: { title: string; modelUsed?: string } | null
}) {
  const existing = data.current?.profile || emptyProfile
  const [p, set] = useState<Profile>({
    stageSummary: initialDraft?.stageSummary ?? existing.stageSummary ?? '',
    skillAssets: {
      strengths: initialDraft?.skillAssets?.strengths ?? existing.skillAssets?.strengths ?? '',
      gaps: initialDraft?.skillAssets?.gaps ?? existing.skillAssets?.gaps ?? '',
    },
    // 保留旧版已存方向和薪资，不在编辑器中重复录入，避免覆盖历史数据。
    targetDirections: existing.targetDirections || [],
    marketAnchor: existing.marketAnchor || [],
    actionRoadmap: {
      nearTerm: initialDraft?.actionRoadmap?.nearTerm ?? existing.actionRoadmap?.nearTerm ?? '',
      longTerm: initialDraft?.actionRoadmap?.longTerm ?? existing.actionRoadmap?.longTerm ?? '',
    },
  })
  const locked = data.current?.lockedSections || []
  const hasRoadmap = !!(p.actionRoadmap.nearTerm.trim() || p.actionRoadmap.longTerm.trim())

  function sectionHeader(key: Section, label: string) {
    const isLocked = locked.includes(key)
    return (
      <div className="mb-1.5 flex items-center justify-between gap-2">
        <legend className="flex items-center gap-1.5 text-sm font-semibold text-foreground">
          {label}
          {isLocked && <LockKeyhole size={13} className="text-primary" />}
        </legend>
        {data.current && (
          <button
            type="button"
            disabled={busy}
            onClick={() => void save({ path: '/dossier/lock/' + key, success: isLocked ? '已解除板块锁定' : '已锁定该板块' })}
            className="inline-flex items-center gap-1 rounded-md px-2 py-0.5 text-xs text-muted-foreground transition-colors hover:bg-muted hover:text-foreground disabled:opacity-40"
          >
            {isLocked ? <><LockKeyholeOpen size={12} />解锁</> : <><LockKeyhole size={12} />锁定</>}
          </button>
        )}
      </div>
    )
  }

  function group(key: Section, label: string, content: ReactNode) {
    const isLocked = locked.includes(key)
    return (
      <fieldset disabled={isLocked || busy} className="min-w-0 space-y-2">
        {sectionHeader(key, label)}
        {content}
      </fieldset>
    )
  }

  return (
    <Editor
      title={aiBanner ? '核对 AI 提炼的职业画像' : data.current ? '编辑职业画像' : '保存职业画像'}
      close={close}
      busy={busy}
      error={error}
    >
      <form
        className="space-y-5"
        onSubmit={async e => {
          e.preventDefault()
          if (await save({ path: '/dossier', method: 'PUT', body: p, success: '职业画像已保存' })) close()
        }}
      >
        {aiBanner ? (
          <div className="rounded-xl border border-primary/20 bg-primary/[0.05] px-4 py-3 text-xs leading-5 text-foreground/90">
            <p className="font-medium text-primary">
              已基于简历「<span className="privacy-mask">{aiBanner.title}</span>」生成草稿（尚未写入档案）
            </p>
            <p className="mt-1 text-muted-foreground">
              请按实际情况核对调整后再保存。如果同时投递跨度较大的多个方向，建议填写共性定位或精简留空。
            </p>
          </div>
        ) : (
          <p className={muted}>
            写清你的阶段定位与核心优势即可，深度研判与打招呼会自动参考。求职方向与薪资预期直接沿用「求职意向」，无需重复填写。
          </p>
        )}

        {group('stageSummary', '职业阶段与定位', (
          <textarea
            aria-label="职业阶段与定位"
            rows={3}
            maxLength={800}
            value={p.stageSummary}
            className={input}
            placeholder="例如：4 年社区零售门店与私域运营经验，擅长微信群维护、促销活动落地与一线排班带教。"
            onChange={e => set({ ...p, stageSummary: e.target.value })}
          />
        ))}

        {group('skillAssets', '核心优势与待补能力', (
          <div className="grid gap-3 sm:grid-cols-2">
            <label className={caption}>
              <span className="text-xs font-medium text-muted-foreground">核心优势</span>
              <textarea
                className={input}
                rows={4}
                maxLength={1200}
                value={p.skillAssets.strengths}
                placeholder="列出有真实经历支撑的强项或高频技能"
                onChange={e => set({ ...p, skillAssets: { ...p.skillAssets, strengths: e.target.value } })}
              />
            </label>
            <label className={caption}>
              <span className="text-xs font-medium text-muted-foreground">待补能力（选填）</span>
              <textarea
                className={input}
                rows={4}
                maxLength={1200}
                value={p.skillAssets.gaps}
                placeholder="简历中暂未体现或近期想补强的方向"
                onChange={e => set({ ...p, skillAssets: { ...p.skillAssets, gaps: e.target.value } })}
              />
            </label>
          </div>
        ))}

        <details open={hasRoadmap} className="rounded-xl border border-border/80 bg-muted/25 px-4 py-3">
          <summary className="cursor-pointer select-none text-xs font-medium text-muted-foreground hover:text-foreground">
            行动计划（选填 · 近期与长远目标）
          </summary>
          <div className="mt-3">
            {group('actionRoadmap', '行动计划', (
              <div className="grid gap-3 sm:grid-cols-2">
                <label className={caption}>
                  <span className="text-xs font-medium text-muted-foreground">近期计划</span>
                  <textarea
                    className={input}
                    rows={2}
                    maxLength={1200}
                    value={p.actionRoadmap.nearTerm}
                    onChange={e => set({ ...p, actionRoadmap: { ...p.actionRoadmap, nearTerm: e.target.value } })}
                  />
                </label>
                <label className={caption}>
                  <span className="text-xs font-medium text-muted-foreground">长远目标</span>
                  <textarea
                    className={input}
                    rows={2}
                    maxLength={1200}
                    value={p.actionRoadmap.longTerm}
                    onChange={e => set({ ...p, actionRoadmap: { ...p.actionRoadmap, longTerm: e.target.value } })}
                  />
                </label>
              </div>
            ))}
          </div>
        </details>

        <SubmitRow busy={busy} close={close} label={aiBanner ? '确认保存画像' : '保存画像'} />
      </form>
    </Editor>
  )
}

export function DossierPanel(props: Actions) {
  const { data, busy, clearError } = props
  const { privacyMode } = usePrivacy()
  const [editing, setEditing] = useState(false)
  const [draftInit, setDraftInit] = useState<Partial<Profile> | undefined>(undefined)
  const [aiBanner, setAiBanner] = useState<{ title: string; modelUsed?: string } | null>(null)
  const [aiBusy, setAiBusy] = useState(false)
  const [aiError, setAiError] = useState('')
  const [selectedMasterId, setSelectedMasterId] = useState<number>(data.masters[0]?.id || 0)

  const activeMaster = data.masters.find(m => m.id === selectedMasterId) || data.masters[0] || null
  const d = data.current
  const aiReady = !!data.aiConfigured && data.masters.length > 0

  function openManualEditor(prefillFromMaster = false) {
    clearError()
    setAiError('')
    setAiBanner(null)
    if (prefillFromMaster && activeMaster && !d) {
      setDraftInit({
        stageSummary: activeMaster.summaryText || '',
        skillAssets: { strengths: (activeMaster.skills || []).join('、'), gaps: '' },
      })
    } else {
      setDraftInit(undefined)
    }
    setEditing(true)
  }

  async function handleAiDraft() {
    if (aiBusy || busy || !activeMaster) return
    clearError()
    setAiError('')
    setAiBusy(true)
    try {
      const res = await fetch(API_BASE + '/api/career/dossier/ai-draft', {
        method: 'POST',
        headers: { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE },
        body: JSON.stringify({ masterId: activeMaster.id }),
      })
      const payload = await res.json().catch(() => ({}))
      if (!res.ok) {
        setAiError(payload.message || 'AI 提炼失败，请稍后重试或手动填写。')
        return
      }
      const draft = payload as AiProfileDraft
      setDraftInit({
        stageSummary: draft.stageSummary || '',
        skillAssets: { strengths: draft.strengths || '', gaps: draft.gaps || '' },
      })
      setAiBanner({ title: draft.sourceMasterTitle || activeMaster.title, modelUsed: draft.modelUsed })
      setEditing(true)
    } catch {
      setAiError('未能连接本机服务，请稍后重试。')
    } finally {
      setAiBusy(false)
    }
  }

  const previewMetaBits = activeMaster
    ? [
        ...(activeMaster.roles || []).slice(0, 1),
        activeMaster.yearsOfExperience != null && activeMaster.yearsOfExperience > 0 ? `${activeMaster.yearsOfExperience} 年经验` : '',
        activeMaster.degree || '',
        activeMaster.homeCity || '',
      ].filter(Boolean)
    : []

  const skillsToShow = (activeMaster?.skills || []).slice(0, 8)
  const hasSavedGaps = !!(d?.profile.skillAssets.gaps && d.profile.skillAssets.gaps.trim())
  const hasSavedStrengths = !!(d?.profile.skillAssets.strengths && d.profile.skillAssets.strengths.trim())
  const hasSavedRoadmap = !!(d?.profile.actionRoadmap.nearTerm?.trim() || d?.profile.actionRoadmap.longTerm?.trim())

  return (
    <section className={card + ' overflow-hidden'}>
      <div className="space-y-4 px-6 py-5">
        <div className="flex flex-wrap items-center justify-between gap-3">
          <div className="flex min-w-0 flex-wrap items-center gap-2.5">
            <Compass size={17} className="shrink-0 text-primary" />
            <h2 className="text-sm font-semibold tracking-tight text-foreground">
              {d || activeMaster ? '我的职业画像' : '建立职业画像'}
            </h2>
            {d ? (
              <span className="rounded-md bg-muted px-2 py-0.5 text-[11px] tabular-nums text-muted-foreground">
                更新于 {date(d.updatedAt)}
              </span>
            ) : activeMaster ? (
              <span className="rounded-md bg-muted/80 px-2 py-0.5 text-[11px] font-medium text-muted-foreground">
                已自动读取简历 · 无需建档
              </span>
            ) : null}
            {data.masters.length > 1 && (
              <select
                aria-label="选择预览或提炼的简历"
                disabled={privacyMode || aiBusy || busy}
                value={activeMaster?.id || ''}
                onChange={e => setSelectedMasterId(Number(e.target.value))}
                className="privacy-mask max-w-[260px] truncate rounded-lg border border-border bg-background/60 px-2.5 py-1 text-xs text-foreground outline-none focus:ring-2 focus:ring-ring/40"
              >
                {data.masters.map(m => (
                  <option key={m.id} value={m.id}>{m.active ? `${m.title}（默认）` : m.title}</option>
                ))}
              </select>
            )}
          </div>

          <div className="flex shrink-0 items-center gap-2">
            {data.masters.length > 0 && (
              <Button
                size="sm"
                variant="ghost"
                className={secondary}
                disabled={busy || aiBusy || !aiReady}
                title={!data.aiConfigured ? '请先在「设置 → AI 模型」中配置模型' : `基于简历「${activeMaster?.title || ''}」提炼一句职业定位`}
                onClick={() => void handleAiDraft()}
              >
                {aiBusy ? <Loader2 size={14} className="animate-spin" /> : <Sparkles size={14} />}
                {aiBusy ? '正在提炼…' : 'AI 提炼'}
              </Button>
            )}
            {(d || activeMaster) && (
              <Button
                size="sm"
                variant="ghost"
                className={secondary}
                disabled={busy || aiBusy}
                onClick={() => openManualEditor(!d)}
              >
                <PencilLine size={14} />
                {d ? '编辑' : '微调定位'}
              </Button>
            )}
          </div>
        </div>

        {aiError && (
          <p role="alert" className="rounded-lg border border-destructive/20 bg-destructive/5 px-3 py-2 text-xs text-rose-700 dark:text-rose-400">
            {aiError}
          </p>
        )}

        {d ? (
          <div className="space-y-4">
            <p className="privacy-mask whitespace-pre-wrap break-words text-[15px] leading-7 text-foreground">
              {d.profile.stageSummary || <span className="text-sm text-muted-foreground">尚未填写职业阶段与定位，可点击「AI 提炼」或「编辑」补充。</span>}
            </p>

            {(hasSavedStrengths || hasSavedGaps) && (
              <div className={'grid gap-4 border-t border-border/60 pt-3.5 ' + (hasSavedStrengths && hasSavedGaps ? 'sm:grid-cols-2' : '')}>
                {hasSavedStrengths && (
                  <div className="space-y-1">
                    <div className="flex items-center gap-1.5 text-xs font-medium text-muted-foreground">
                      核心优势
                      {d.lockedSections.includes('skillAssets') && <LockKeyhole size={12} className="text-primary" />}
                    </div>
                    <p className="privacy-mask whitespace-pre-wrap break-words text-sm leading-6 text-foreground/90">
                      {d.profile.skillAssets.strengths}
                    </p>
                  </div>
                )}
                {hasSavedGaps && (
                  <div className="space-y-1">
                    <div className="text-xs font-medium text-muted-foreground">待补能力</div>
                    <p className="privacy-mask whitespace-pre-wrap break-words text-sm leading-6 text-muted-foreground">
                      {d.profile.skillAssets.gaps}
                    </p>
                  </div>
                )}
              </div>
            )}

            {skillsToShow.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5">
                {skillsToShow.map(skill => (
                  <span key={skill} className="privacy-mask rounded-full bg-muted/75 px-2.5 py-0.5 text-xs text-foreground/80">
                    {skill}
                  </span>
                ))}
              </div>
            )}

            {hasSavedRoadmap && (
              <div className="grid gap-3 rounded-xl bg-muted/40 px-4 py-3 text-xs leading-5 sm:grid-cols-2">
                {d.profile.actionRoadmap.nearTerm?.trim() && (
                  <div>
                    <span className="font-medium text-muted-foreground">近期计划</span>
                    <p className="privacy-mask mt-0.5 whitespace-pre-wrap break-words text-foreground/90">{d.profile.actionRoadmap.nearTerm}</p>
                  </div>
                )}
                {d.profile.actionRoadmap.longTerm?.trim() && (
                  <div>
                    <span className="font-medium text-muted-foreground">长远目标</span>
                    <p className="privacy-mask mt-0.5 whitespace-pre-wrap break-words text-foreground/90">{d.profile.actionRoadmap.longTerm}</p>
                  </div>
                )}
              </div>
            )}
          </div>
        ) : activeMaster ? (
          <div className="space-y-3">
            {previewMetaBits.length > 0 && (
              <p className="privacy-mask text-sm font-medium text-foreground">
                {previewMetaBits.join(' · ')}
              </p>
            )}
            <p className="privacy-mask whitespace-pre-wrap break-words text-sm leading-6 text-foreground/90">
              {activeMaster.summaryText || `已读取简历「${activeMaster.title}」。点击右上角「AI 提炼」或「确认并保存」，可把你的定位与核心优势整理进职业档案。`}
            </p>
            {skillsToShow.length > 0 && (
              <div className="flex flex-wrap items-center gap-1.5">
                {skillsToShow.map(skill => (
                  <span key={skill} className="privacy-mask rounded-full bg-muted/75 px-2.5 py-0.5 text-xs text-foreground/80">
                    {skill}
                  </span>
                ))}
              </div>
            )}
            <div className="flex flex-wrap items-center justify-between gap-2 pt-1 text-xs text-muted-foreground">
              <span>
                已直接读取自简历「<span className="privacy-mask">{activeMaster.title}</span>」，开箱即用；仅在需要补充定位或纠偏时再微调
              </span>
              <Link href="/resumes" prefetch={false} className="inline-flex items-center gap-1 text-primary hover:underline">
                查看我的简历 <ArrowUpRight size={13} />
              </Link>
            </div>
          </div>
        ) : (
          <div className="flex flex-col gap-4 py-1 sm:flex-row sm:items-center sm:justify-between">
            <div className="space-y-1">
              <p className="text-sm font-medium text-foreground">上传一份简历，择栖会自动为你整理职业画像</p>
              <p className="text-xs leading-5 text-muted-foreground">
                无需手动建表；不上传简历也可以先写一句话定位，之后随时补充。
              </p>
            </div>
            <div className="flex shrink-0 flex-wrap items-center gap-2">
              <Button size="sm" asChild>
                <Link href="/resumes" prefetch={false}><FileText size={14} />前往上传简历</Link>
              </Button>
              <Button size="sm" variant="ghost" className={secondary} onClick={() => openManualEditor(false)}>
                <PencilLine size={14} />手动填写
              </Button>
            </div>
          </div>
        )}
      </div>

      {/* 只读实时同步「求职意向」中的岗位方向与薪资，彻底消除双份录入 */}
      <footer className="flex flex-wrap items-center justify-between gap-3 border-t border-border/70 bg-muted/30 px-6 py-3">
        <div className="flex min-w-0 flex-wrap items-center gap-2">
          <span className="shrink-0 text-xs font-medium text-muted-foreground">当前求职方向</span>
          {data.tracks.length > 0 ? (
            data.tracks.slice(0, 4).map(track => {
              const salary = formatSalaryRange(track.salaryMinK, track.salaryMaxK)
              const natureText = (track.jobNatures || [])
                .map(n => natures[n as keyof typeof natures])
                .filter(Boolean)
                .join('/')
              return (
                <span
                  key={track.id}
                  className="inline-flex max-w-full flex-wrap items-center gap-1.5 rounded-lg border border-border/80 bg-card/90 px-2.5 py-1 text-xs"
                >
                  <span className="privacy-mask font-medium text-foreground">{track.name}</span>
                  {track.enabled === false && <span className="rounded bg-muted px-1.5 py-0.5 text-[10px] text-muted-foreground">已暂停</span>}
                  {track.city && <span className="privacy-mask text-muted-foreground">· {track.city}</span>}
                  {salary && <span className="privacy-mask-strong tabular-nums text-muted-foreground">· {salary}</span>}
                  {natureText && <span className="text-muted-foreground">· {natureText}</span>}
                </span>
              )
            })
          ) : (
            <span className="text-xs text-muted-foreground">尚未配置求职方向</span>
          )}
          {data.tracks.length > 4 && (
            <span className="text-xs text-muted-foreground">等 {data.tracks.length} 个方向</span>
          )}
        </div>
        <Link
          href="/preferences"
          prefetch={false}
          className="inline-flex shrink-0 items-center gap-1 text-xs font-medium text-primary hover:underline"
        >
          前往求职意向 <ArrowUpRight size={13} />
        </Link>
      </footer>

      {editing && (
        <ProfileEditor
          {...props}
          initialDraft={draftInit}
          aiBanner={aiBanner}
          close={() => {
            props.clearError()
            setEditing(false)
            setDraftInit(undefined)
            setAiBanner(null)
          }}
        />
      )}
    </section>
  )
}
