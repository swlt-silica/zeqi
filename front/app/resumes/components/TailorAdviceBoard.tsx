'use client'

import { useMemo, useState } from 'react'
import Link from 'next/link'
import {
  Check, Copy, Download, ExternalLink, FileEdit, Image as ImageIcon,
  Loader2, MessageSquareText, Pencil, Printer, RefreshCw, RotateCcw, Save, Send, Sparkles, Trash2, Upload, UserRound,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Textarea } from '@/components/ui/textarea'
import { InfoTip } from '@/components/ui/tooltip'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { API_BASE } from '@/lib/api'
import { openInControlledBrowser } from '@/lib/controlled-browser'
import {
  getPlatformDescriptor,
  getPlatformOnlineResumeUrl,
  normalizePlatformId,
} from '@/lib/platforms'
import { isImeSafeEnter } from '@/lib/utils'
import { useLocalStorageValue } from '@/lib/useLocalStorageValue'
import {
  LOCAL_PRINT_CONTACT_STORAGE_KEY,
  buildLocalExportMarkdown,
  hasLocalPrintContact,
  parseLocalPrintContact,
  printTailoredResumeMarkdown,
} from '@/app/boss/analysis/tailored-resume-print'
import { exportTextFile } from '@/lib/file-export'
import PrintContactModal from './PrintContactModal'
import ResumeMarkdownPreview from './ResumeMarkdownPreview'
import type { ResumeSummary, ResumeTailorWorkbenchResult } from '@/app/preferences/components/resume-types'
import { useAiActionConfirm } from '@/app/components/useAiActionConfirm'
import { useAdvisorSession } from '@/app/assistant/AdvisorSessionProvider'
import { ReviewChanges } from './TailorReview'
import FollowUp from './AdoptRewriteToMasterModal'

const PLATFORM_LABELS: Record<string, string> = {
  boss: 'Boss直聘',
  liepin: '猎聘',
  zhilian: '智联',
  '51job': '51job',
  job51: '51job',
  soe: '央国企招聘',
  wpin: '外聘网',
  gxrc: '广西人才网',
  custom: '外部 JD',
}

const KNOWN_BRAND_PLATFORMS = new Set(['boss', 'liepin', 'zhilian', '51job', 'job51', 'soe', 'wpin', 'gxrc'])
type Action = (action: string, params?: Record<string,unknown>, onError?: (message:string)=>void) => Promise<boolean>
export default function TailorAdviceBoard({
  resume,
  tailorReport: acceptedReport,
  summaryText,
  fallbackMarkdown,
  parentMaster,
  saving,
  regenerating,
  tracks, onVersion, onSaveEdited,
  aiConfigured = false,
  imageBusy,
  imageVersion,
  editingTitle,
  titleDraft,
  onStartEditTitle,
  onChangeTitleDraft,
  onSaveTitle,
  onCancelEditTitle,
  onRenderTailoredImage,
  onNotice,
  onDeleteResume,
  onJumpMaster,
  onTriggerImageUpload,
  onDeleteImage,
  onOpenZoomImage,
  onOpenBossGreeting,
  initialEditMode = false,
}: {
  resume: ResumeSummary
  tailorReport: ResumeTailorWorkbenchResult | null
  summaryText: string | null
  fallbackMarkdown: string
  parentMaster: ResumeSummary | null
  saving: boolean
  regenerating: boolean
  tracks: {id:number;name:string}[]
  onVersion: Action
  onSaveEdited: (markdown:string,greeting:string)=>Promise<boolean>
  aiConfigured?: boolean
  imageBusy: boolean
  imageVersion: number
  editingTitle: boolean
  titleDraft: string
  onStartEditTitle: () => void
  onChangeTitleDraft: (v: string) => void
  onSaveTitle: () => Promise<void>
  onCancelEditTitle: () => void
  onRenderTailoredImage?: (markdown: string) => Promise<void>
  onNotice?: (n: { type: 'success' | 'error' | 'warning' | 'info'; text: string }) => void
  onDeleteResume?: () => Promise<void>
  onJumpMaster: (masterId: number) => void
  onTriggerImageUpload: () => void
  onDeleteImage: () => Promise<void>
  onOpenZoomImage: () => void
  onOpenBossGreeting?: (resume: ResumeSummary, greetingText: string) => void
  initialEditMode?: boolean
}) {
  const candidate = resume.pendingCandidate
  const tailorReport = candidate ?? acceptedReport
  const isPending = !!candidate
  const active = resume.hasAccepted !== false
  const isCopy = resume.defaultForJob===false || !!resume.copyOfResumeId
  const savedGreeting = candidate?.tailoredGreeting ?? summaryText ?? acceptedReport?.tailoredGreeting ?? ''
  const savedTailoredMarkdown = candidate ? candidate.tailoredMarkdown : (fallbackMarkdown || acceptedReport?.tailoredMarkdown || '')
  // 没有本地修改时直接跟随详情。修改期间保留输入和编辑开始时的版本。
  const [local,setLocal] = useState<{markdown:string;greeting:string;version:ResumeSummary['updatedAt']} | null>(null)
  const tailoredDraft = local?.markdown ?? savedTailoredMarkdown
  const greetingDraft = local?.greeting ?? savedGreeting
  const updateInput = (markdown:string,greeting:string) => {
    setLocal(markdown===savedTailoredMarkdown && greeting===savedGreeting ? null :
      {markdown,greeting,version:local?.version ?? resume.updatedAt})
  }
  const changedElsewhere = !!local && local.version!==resume.updatedAt
  const [confirmError,setConfirmError] = useState('')
  const [editing,setEditing] = useState(initialEditMode)
  const [previewAccepted,setShowActive] = useState(false)
  const showActive = isPending && active && previewAccepted
  const [confirm,setConfirm] = useState<'discard'|'accept'|'rollback'|'copy'|'master'|null>(null)
  const [note,setNote] = useState('')
  const [fromMaster,setFromMaster] = useState(false)
  const {confirmAiAction,aiConfirmDialog} = useAiActionConfirm()
  const { advisorEnabled, openDrawer: openAdvisorDrawer } = useAdvisorSession()
  const [copiedKey, setCopiedKey] = useState<string | null>(null)
  const [confirmDeleteImageOpen, setConfirmDeleteImageOpen] = useState(false)
  const [confirmDeleteResumeOpen, setConfirmDeleteResumeOpen] = useState(false)
  const [deletingResume, setDeletingResume] = useState(false)
  const [printContactOpen, setPrintContactOpen] = useState(false)
  const [savedPrintContactRaw] = useLocalStorageValue(LOCAL_PRINT_CONTACT_STORAGE_KEY)
  const hasContactHeader = useMemo(
    () => hasLocalPrintContact(parseLocalPrintContact(savedPrintContactRaw)),
    [savedPrintContactRaw]
  )
  const handleCopy = async (key: string, text: string) => {
    if (!text.trim()) return
    try {
      await navigator.clipboard.writeText(text)
      setCopiedKey(key)
      setTimeout(() => setCopiedKey(null), 1600)
    } catch {
      // ignore
    }
  }

  const greetingDirty = greetingDraft !== savedGreeting
  const customImgUrl =
    resume.hasImageResume && resume.imageUrl ? `${API_BASE}${resume.imageUrl}?v=${imageVersion}` : null
  const normalizedPlat = (resume.targetPlatform || '').toLowerCase()
  const modeLabel = resume.tailorMode==='GENERAL' ? '通用优化' : resume.tailorMode==='TRACK' ? '方向优化' : ''
  const isBossTarget = !modeLabel && (!resume.targetPlatform || normalizedPlat === 'boss')
  const isKnownPlatform = KNOWN_BRAND_PLATFORMS.has(normalizedPlat)
  const platformDescriptor = isKnownPlatform ? getPlatformDescriptor(normalizePlatformId(normalizedPlat)) : null
  const platformDisplayName =
    PLATFORM_LABELS[normalizedPlat] || platformDescriptor?.displayName || resume.targetPlatform || '目标平台'
  const platformResumeUrl = isKnownPlatform ? getPlatformOnlineResumeUrl(normalizedPlat) : null

  const exportBaseName = useMemo(() => {
    const parts = [resume.targetCompanyName, resume.targetJobTitle].filter((v): v is string => Boolean(v && v.trim()))
    const raw = parts.length > 0 ? `定制简历_${parts.join('_')}` : resume.title || `定制简历_${resume.id}`
    return raw.replace(/[\\/:*?"<>|]/g, '_').slice(0, 64)
  }, [resume.targetCompanyName, resume.targetJobTitle, resume.title, resume.id])

  const handlePrintPdf = () => {
    const content = tailoredDraft.trim()
    if (!content) return
    const err = printTailoredResumeMarkdown(exportBaseName, content)
    if (err) {
      onNotice?.({ type: 'error', text: err })
    }
  }

  const handleDownloadMarkdown = async () => {
    const content = tailoredDraft.trim()
    if (!content) return
    const exportContent = buildLocalExportMarkdown(content)
    const res = await exportTextFile(`${exportBaseName}.md`, exportContent, {
      mimeType: 'text/markdown;charset=utf-8',
      fallbackExt: 'md',
    })
    if (!res.ok) {
      onNotice?.({ type: 'error', text: res.error })
      return
    }
    if (res.cancelled) return
    setCopiedKey('exported_md')
    window.setTimeout(() => setCopiedKey((prev) => (prev === 'exported_md' ? null : prev)), 2000)
    onNotice?.({
      type: 'success',
      text:
        res.method === 'desktop-dialog' && res.path
          ? `已保存定制简历 Markdown：${res.path}`
          : `已导出定制简历「${res.fileName}」，请前往系统「下载」目录查看${hasContactHeader ? '（已自动代入本机抬头资料）' : ''}。`,
    })
  }
  const dirty = local !== null
  const busy = saving || regenerating || imageBusy
  const canSend = !isPending && active && !isCopy && !dirty
  const [skipped,setSkipped] = useState<string[]>([])
  const questions = (tailorReport?.followUpQuestions ?? []).filter(q=>(isPending || q.answer) && !skipped.includes(q.id))
  const useTwoColumns = questions.some(q=>!q.answer)
  const title = {accept:'确认采纳新版？',discard:'放弃本次候选稿？',rollback:'撤回至上一版定稿？',copy:'另存一份副本？',master:'另存为新简历？'}
  const explanation = {
    accept: active?'将替换当前正文和开场白。可以撤回到本次采纳前的版本。':'核对任职时间、职责及数据后再采纳。采纳不会修改来源简历。',
    discard:active?'当前投递定稿会保留。':'尚无已采纳版本，放弃后将移除这份候选记录。',
    rollback:'将恢复上一版正文、开场白、优化依据和素材引用，配套图片需要重新核对。',
    copy:'副本独立保存，不会自动用于本岗投递。',
    master:'来源简历不会被修改。你可以在新简历页主动绑定求职方向，新增描述不会自动成为经历素材。',
  }
  const regenerate = (params:Record<string,unknown> = {}) => confirmAiAction({
    title: params.answer ? '将回答融入候选稿？' : '重新生成候选稿？',
    description:'将调用模型处理本机脱敏后的简历和相关素材。新候选稿会替换旧草稿，已采纳的定稿保持不变。',
    confirmLabel:params.answer ? '融入简历' : '生成候选稿',
    onConfirm:()=>void onVersion('generate',{fromMaster:params.answer?false:fromMaster,userFocusNote:note,...params}),
  })
  const finishEditing = () => {
    setLocal(null)
    setEditing(false)
    setShowActive(false)
  }
  const saveCurrent = async () => {
    if (changedElsewhere || busy) return
    const ok = isPending ? await onVersion('edit',{markdown:tailoredDraft,greeting:greetingDraft})
      : await onSaveEdited(tailoredDraft,greetingDraft)
    if(ok) finishEditing()
  }
  return (<div className="space-y-4">
    {changedElsewhere && <p role="alert" className="rounded-lg bg-amber-500/10 p-3 text-sm text-amber-900 dark:text-amber-200">
      简历已有新版本。已保留本次输入，请先复制手改内容，刷新后核对。
    </p>}
    <Card><CardContent className="space-y-3 p-4">
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="min-w-0 flex-1 space-y-1">
          {editingTitle ? <div className="flex gap-2">
            <Input className="privacy-mask-strong" value={titleDraft} onChange={e=>onChangeTitleDraft(e.target.value)}
              onKeyDown={e=>{if(isImeSafeEnter(e))void onSaveTitle();if(e.key==='Escape')onCancelEditTitle()}} maxLength={60}/>
            <Button size="sm" onClick={()=>void onSaveTitle()}>保存名称</Button><Button variant="ghost" size="sm" onClick={onCancelEditTitle}>取消</Button>
          </div> : <div className="flex items-center gap-1.5">
            <h2 className="privacy-mask-strong truncate text-lg font-semibold">{resume.title}</h2>
            {active && !isPending && <Button variant="ghost" size="icon" disabled={busy||dirty} aria-label="重命名" onClick={onStartEditTitle}><Pencil/></Button>}
          </div>}
          <div className="flex flex-wrap items-center gap-2 text-xs text-muted-foreground">
            <span className="rounded-md bg-primary/10 px-2 py-1 font-medium text-primary">{isPending?'AI 候选草稿':isCopy?'独立副本':resume.targetJobId?'当前有效投递定稿':'已采纳定稿'}</span>
            {parentMaster && <button className="privacy-mask max-w-[260px] truncate hover:text-primary" onClick={()=>onJumpMaster(parentMaster.id)}>来源简历 · {parentMaster.title}</button>}
            {resume.tailorStale && <span className="text-amber-800 dark:text-amber-300">依据已变更，请核对</span>}
          </div>
        </div>
        <div className="flex flex-wrap items-center gap-2">
          {!isPending && <Button size="sm" onClick={handlePrintPdf} disabled={!tailoredDraft.trim()}><Printer/>存 PDF</Button>}
          <Button variant="secondary" size="sm" disabled={busy||dirty||!aiConfigured} onClick={()=>regenerate()}><RefreshCw/>重新生成</Button>
          {onDeleteResume && <Button variant="ghost" size="icon" aria-label="删除优化稿" disabled={busy} onClick={()=>setConfirmDeleteResumeOpen(true)}><Trash2/></Button>}
        </div>
      </div>
      {isPending && <div className="flex flex-wrap items-center gap-2 rounded-xl bg-primary/5 px-3 py-2 text-sm">
        <span className="mr-auto text-xs text-muted-foreground">{active?'投递仍使用原定稿。':'采纳前不会用于投递。'}</span>
        {active && <Button size="sm" variant="ghost" onClick={()=>setShowActive(!showActive)}>{showActive?'查看候选稿':'查看当前定稿'}</Button>}
        <Button size="sm" variant="ghost" disabled={busy} onClick={()=>setConfirm('discard')}>放弃草稿</Button>
        <Button size="sm" disabled={busy||changedElsewhere||!tailoredDraft.trim()||showActive} onClick={()=>setConfirm('accept')}><Check/>{resume.targetJobId?'采纳为本岗定稿':'采纳为定稿'}</Button>
      </div>}
      {tailorReport && <ReviewChanges report={tailorReport} after={tailoredDraft}/>}
    </CardContent></Card>
    <div className={useTwoColumns?'grid items-start gap-4 xl:grid-cols-[minmax(0,1.6fr)_minmax(300px,1fr)]':'space-y-4'}>
      <Card className="min-w-0">
        <CardHeader className="flex flex-row flex-wrap items-center justify-between gap-2 space-y-0 p-4">
          <CardTitle className="text-sm flex items-center gap-1.5">
            <span>{showActive?'当前投递定稿':isPending?'候选正文':'简历正文'}</span>
            {advisorEnabled && resume.id && (
              <button
                type="button"
                onClick={() => {
                  const viewingCandidate = isPending && !showActive
                  const jobLabel = (resume.targetCompanyName || resume.targetJobTitle)
                    ? `${resume.targetCompanyName || ''} · ${resume.targetJobTitle || ''}`.replace(/^ · | · $/g, '')
                    : (resume.title || '岗位定制稿')
                  openAdvisorDrawer({
                    label: jobLabel,
                    subtitle: viewingCandidate ? '岗位定制候选稿' : '当前投递定稿',
                    resumeId: resume.parentResumeId || resume.id,
                    workspaceId: resume.id,
                    draftStage: viewingCandidate ? 'CANDIDATE' : 'ACCEPTED',
                    platform: resume.targetPlatform || undefined,
                    jobId: resume.targetJobId || undefined,
                    trackId: resume.targetTrackId || undefined,
                    companyName: resume.targetCompanyName || undefined,
                    scopeKey: resume.targetPlatform && resume.targetJobId
                      ? `job:${resume.targetPlatform}:${resume.targetJobId}`
                      : `resume:${resume.id}`,
                    quickPrompts: [
                      {
                        label: viewingCandidate ? '帮我审阅这份候选稿并指出可精炼的亮点' : '帮我检查这份定稿还有哪些亮点可精炼',
                        prompt: viewingCandidate
                          ? '请基于我的真实经历只读审阅当前关联的这份岗位定制候选稿，指出还能进一步精炼或补充证据的 2~3 处重点（绝不编造经历）。'
                          : '请基于我的真实经历只读审阅当前关联的这份岗位定制投递定稿，指出还能进一步精炼或补充证据的 2~3 处重点（绝不编造经历）。',
                      },
                      {
                        label: '围绕这份定制稿准备高频面试追问',
                        prompt: '请结合我当前关联的这份岗位定制稿与目标岗位要求，帮我预测面试官最可能深挖的 4 个追问及回答要点。',
                        sceneHint: 'INTERVIEW_PREP',
                      },
                    ],
                  })
                }}
                className="ml-1 inline-flex items-center gap-1 rounded-md px-1.5 py-0.5 text-xs font-medium text-primary/90 hover:bg-primary/10 hover:text-primary transition-colors cursor-pointer"
              >
                <Sparkles className="h-3 w-3" />
                <span>问参谋</span>
              </button>
            )}
          </CardTitle>
          <div className="flex flex-wrap items-center gap-1">
            {!showActive && <Button size="sm" variant="ghost" onClick={()=>setEditing(!editing)}><FileEdit/>{editing?'预览':'编辑正文'}</Button>}
            {dirty && !showActive && <Button size="sm" variant="secondary" disabled={busy||changedElsewhere||!tailoredDraft.trim()} onClick={()=>void saveCurrent()}><Save/>{isPending?'保存草稿':'保存定稿'}</Button>}
            <Button size="sm" variant="ghost" onClick={()=>void handleCopy('body',showActive?fallbackMarkdown:tailoredDraft)}><Copy/>{copiedKey==='body'?'已复制':'复制'}</Button>
            {!isPending && <Button size="sm" variant="ghost" onClick={()=>void handleDownloadMarkdown()}><Download/>导出 .md</Button>}
            <Button size="sm" variant="ghost" onClick={()=>setPrintContactOpen(true)}><UserRound/>本机抬头</Button>
          </div>
        </CardHeader>
        <CardContent className="space-y-4 px-5 pb-5">
          {editing && !showActive ? <Textarea readOnly={busy} aria-label="简历正文" className="privacy-mask-strong min-h-[420px] text-sm leading-7" value={tailoredDraft} onChange={e=>updateInput(e.target.value,greetingDraft)}/>
            : <div className="privacy-mask-strong mx-auto max-w-3xl break-words text-sm leading-7"><ResumeMarkdownPreview markdown={showActive?fallbackMarkdown:tailoredDraft}/></div>}
          <div className="flex flex-wrap items-center gap-2 border-t border-border pt-3 text-xs">
            <span className="mr-auto tabular-nums text-muted-foreground">{(showActive?fallbackMarkdown:tailoredDraft).length} 字</span>
            {!isPending && resume.canRollback && <Button variant="ghost" size="sm" disabled={dirty||busy} onClick={()=>setConfirm('rollback')}><RotateCcw/>撤销上次</Button>}
            {!isPending && <Button variant="ghost" size="sm" disabled={busy||dirty} onClick={()=>setConfirm('copy')}>另存副本</Button>}
            {!isPending && (resume.tailorMode==='GENERAL'||resume.tailorMode==='TRACK') && <Button variant="secondary" size="sm" disabled={dirty||busy} onClick={()=>setConfirm('master')}>另存为新简历</Button>}
          </div>
        </CardContent>
      </Card>
      {questions.length>0 && <aside className={useTwoColumns?'space-y-3':'grid gap-3 lg:grid-cols-2'}>
        {questions.map(q=><FollowUp key={q.id} question={q} tracks={tracks} disabled={busy||dirty||showActive}
          onSkip={()=>setSkipped(old=>[...old,q.id])}
          onAnswer={answer=>regenerate({questionId:q.id,answer})}
          onSave={(reuseScope,trackId)=>onVersion('fact',{questionId:q.id,reuseScope,trackId,careerRevision:tailorReport?.careerRevision})}/>)}
      </aside>}
    </div>
    {isPending && <Card><CardContent className="space-y-2 p-4">
      <label className="text-sm font-medium" htmlFor="candidate-greeting">候选开场白</label>
      <Textarea id="candidate-greeting" className="privacy-mask-strong" value={showActive?summaryText||'':greetingDraft} readOnly={showActive||busy} maxLength={500} onChange={e=>updateInput(tailoredDraft,e.target.value)}/>
      {greetingDirty && <Button size="sm" variant="secondary" disabled={busy||changedElsewhere||showActive} onClick={()=>void saveCurrent()}>保存草稿</Button>}
    </CardContent></Card>}
    <details className="rounded-xl border border-border bg-card p-4 text-sm">
      <summary className="cursor-pointer font-medium">补充要求再润色</summary>
      <div className="mt-3 flex flex-wrap items-center gap-3">
        <Input className="privacy-mask min-w-[210px] flex-1" aria-label="补充要求" placeholder="例如，突出门店带教经验" value={note} onChange={e=>setNote(e.target.value)}/>
        <label className="flex items-center gap-2 text-xs"><input type="checkbox" checked={fromMaster} onChange={e=>setFromMaster(e.target.checked)}/>重新从来源简历生成</label>
        <Button variant="secondary" size="sm" disabled={busy||dirty||!aiConfigured} onClick={()=>regenerate()}>生成新的候选稿</Button>
      </div>
    </details>
    {tailorReport && <details className="rounded-xl border border-border bg-card p-4 text-sm">
      <summary className="cursor-pointer font-medium">查看优化依据</summary>
      <div className="privacy-mask mt-4 space-y-4 break-words text-sm leading-6">
        <p>{tailorReport.targetPositioning}</p>
        <div className="grid gap-3 md:grid-cols-3">{(['MATCHED','EMPHASIZE','GAP'] as const).map((status,i)=><div key={status}>
          <h4 className="font-medium text-primary">{['已有证据','建议突出','仍有缺口'][i]}</h4>
          {tailorReport.keywordAlignments?.filter(k=>k.status===status).map((k,j)=><div key={j} className="mt-1">{k.keyword} · {k.actionHint}</div>)}
        </div>)}</div>
        {tailorReport.rewriteSuggestions?.map((r,i)=><div key={i} className="space-y-1 border-t border-border pt-3">
          <p className="text-xs text-muted-foreground">{r.section} {r.projectName} · {r.originalFocus}</p>
          <p>{r.suggestedRewrite}</p><p className="text-xs text-muted-foreground">{r.rationale}</p>
          <Button variant="ghost" size="sm" onClick={()=>void handleCopy('r'+i,r.suggestedRewrite)}><Copy/>{copiedKey==='r'+i?'已复制':'复制片段'}</Button>
        </div>)}
        {[...(tailorReport.priorityOrder||[]),...(tailorReport.trimSuggestions||[])].map((t,i)=><p key={i}>{t}</p>)}
      </div>
    </details>}
    {!isPending && <div className="grid items-start gap-4 lg:grid-cols-2">
          <div className="space-y-4">
            <Card className="border-border">
              <CardHeader className="pb-2 flex flex-row items-center justify-between gap-2">
                <CardTitle className="text-sm flex items-center gap-1.5">
                  <Send className="h-4 w-4 text-primary" />
                  <span>投递与导出</span>
                </CardTitle>
                <span className="rounded-full bg-primary/10 px-2 py-0.5 text-[10.5px] font-medium text-primary">
                  {canSend && isBossTarget && resume.targetJobId
                    ? 'Boss 免换附件直投'
                    : isKnownPlatform
                    ? `${platformDisplayName} 引导`
                    : modeLabel || '外部网申指引'}
                </span>
              </CardHeader>
              <CardContent className="space-y-2.5 text-xs">
                {canSend && isBossTarget && resume.targetJobId ? (
                  <>
                    <p className="text-[11.5px] text-muted-foreground leading-5">
                      Boss 岗位无需替换全局附件简历——直接发打招呼即可自动带出下方专属开场白
                      {resume.hasImageResume ? '与专属定稿图简' : '（配图后可一并发送图简）'}
                      ；等 HR 索要附件时再发送左侧导出的定制 A4 PDF。
                    </p>
                    <div className="flex flex-wrap items-center gap-2">
                      {onOpenBossGreeting && (
                        <Button
                          type="button"
                          size="sm"
                          onClick={() => onOpenBossGreeting(resume, greetingDraft)}
                          className="h-8 rounded-xl bg-primary hover:bg-primary/90 text-primary-foreground px-3.5 text-xs font-medium"
                        >
                          <Send className="mr-1.5 h-3.5 w-3.5" />
                          立即去 Boss 打招呼
                        </Button>
                      )}
                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        asChild
                        className="h-8 rounded-xl px-3 text-xs shadow-none"
                      >
                        <Link href={`/boss?jobId=${resume.targetJobId}`}>
                          查看 Boss 岗位
                        </Link>
                      </Button>
                      {resume.targetJobUrl && (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          onClick={() => void openInControlledBrowser(resume.targetJobUrl, 'boss')}
                          className="h-8 rounded-xl px-2.5 text-xs shadow-none"
                        >
                          <span>原页</span>
                          <ExternalLink className="ml-1 h-3 w-3" />
                        </Button>
                      )}
                    </div>
                  </>
                ) : !isBossTarget && (resume.targetJobUrl || resume.targetJobId || platformResumeUrl) ? (
                  <>
                    <p className="text-[11.5px] text-muted-foreground leading-5">
                      1. 点左侧「存 PDF」导出本岗定制简历（已自动还原抬头资料）；2. 在择栖专用窗口前往 {platformDisplayName} 原岗投递或替换附件简历，并用下方开场白沟通。
                    </p>
                    <div className="flex flex-wrap items-center gap-2">
                      {resume.targetJobUrl ? (
                        <Button
                          type="button"
                          size="sm"
                          onClick={() => void openInControlledBrowser(resume.targetJobUrl, normalizedPlat)}
                          className="h-8 rounded-xl bg-primary hover:bg-primary/90 text-primary-foreground px-3.5 text-xs font-medium"
                        >
                          <span>前往 {platformDisplayName} 原岗投递</span>
                          <ExternalLink className="ml-1.5 h-3.5 w-3.5" />
                        </Button>
                      ) : resume.targetJobId && platformDescriptor ? (
                        <Button
                          type="button"
                          size="sm"
                          asChild
                          className="h-8 rounded-xl bg-primary hover:bg-primary/90 text-primary-foreground px-3.5 text-xs font-medium"
                        >
                          <Link href={`${platformDescriptor.routePath}?jobId=${resume.targetJobId}`}>
                            前往 {platformDisplayName} 查看该岗位
                          </Link>
                        </Button>
                      ) : null}
                      {platformResumeUrl && (
                        <Button
                          type="button"
                          size="sm"
                          variant="outline"
                          onClick={() => void openInControlledBrowser(platformResumeUrl, normalizedPlat)}
                          className="h-8 rounded-xl px-3 text-xs shadow-none"
                        >
                          <span>打开 {platformDisplayName} 简历中心</span>
                          <ExternalLink className="ml-1 h-3 w-3" />
                        </Button>
                      )}
                    </div>
                  </>
                ) : (
                  <>
                    <p className="text-[11.5px] text-muted-foreground leading-5">
                      {modeLabel ? '可用「本机抬头」补齐联系方式后导出 PDF，也可以另存为新简历，继续按岗位定制。'
                        : '用「本机抬头」配置仅存本机的联系方式并导出 A4 PDF，再将 PDF 和开场白用于官网网申或邮件投递。'}
                    </p>
                    <div className="flex flex-wrap items-center gap-2">
                      <Button
                        type="button"
                        size="sm"
                        onClick={handlePrintPdf}
                        disabled={!tailoredDraft.trim()}
                        className="h-8 rounded-xl bg-primary hover:bg-primary/90 text-primary-foreground px-3.5 text-xs font-medium"
                      >
                        <Printer className="mr-1.5 h-3.5 w-3.5" />
                        导出定制 A4 PDF
                      </Button>
                      <Button
                        type="button"
                        size="sm"
                        variant="outline"
                        onClick={() => setPrintContactOpen(true)}
                        className="h-8 rounded-xl px-3 text-xs shadow-none"
                      >
                        <UserRound className="mr-1.5 h-3.5 w-3.5" />
                        {hasContactHeader ? '修改导出抬头' : '设置导出抬头'}
                      </Button>
                    </div>
                  </>
                )}
              </CardContent>
            </Card>

            {/* 2. 本岗专属沟通 / 打招呼开场白 */}
            <Card>
              <CardHeader className="pb-2.5 flex flex-row items-center justify-between gap-2">
                <CardTitle className="text-sm flex items-center gap-1.5">
                  <MessageSquareText className="h-4 w-4 text-primary" />
                  <span>{isBossTarget ? '本岗专属「打招呼开场白」' : '本岗专属「沟通与开场白」'}</span>
                  <InfoTip
                    maxWidth={320}
                    content={
                      isBossTarget
                        ? '回到 Boss 对应岗位点击「打招呼」时，确认弹窗会自动优先匹配并带出这段专属开场白。'
                        : '可一键复制用于联系招聘方、邮件求职信或面试开场；仅存本机并支持 Alt+P 隐私保护。'
                    }
                  />
                </CardTitle>
                <div className="flex items-center gap-1.5 shrink-0">
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={!greetingDraft.trim()}
                    onClick={() => void handleCopy('greeting', greetingDraft)}
                    className="h-8 rounded-xl px-2.5 text-xs shadow-none"
                  >
                    {copiedKey === 'greeting' ? (
                      <Check className="mr-1 h-3 w-3 text-emerald-600" />
                    ) : (
                      <Copy className="mr-1 h-3 w-3" />
                    )}
                    {copiedKey === 'greeting' ? '已复制' : '复制'}
                  </Button>
                  <Button
                    type="button"
                    size="sm"
                    variant={greetingDirty ? 'default' : 'outline'}
                    disabled={busy || changedElsewhere || !greetingDirty}
                    onClick={() => void saveCurrent()}
                    className={`h-8 rounded-xl px-2.5 text-xs shadow-none ${
                      greetingDirty
                        ? 'bg-primary hover:bg-primary/90 text-primary-foreground'
                        : 'text-muted-foreground'
                    }`}
                  >
                    {saving ? <Loader2 className="mr-1 h-3 w-3 animate-spin" /> : <Save className="mr-1 h-3 w-3" />}
                    {greetingDirty ? '保存' : '已保存'}
                  </Button>
                </div>
              </CardHeader>
              <CardContent className="space-y-1.5">
                <Textarea
                  value={greetingDraft}
                  readOnly={busy}
                  onChange={(e) => updateInput(tailoredDraft,e.target.value)}
                  rows={5}
                  maxLength={500}
                  placeholder={isBossTarget ? '针对该岗位的定制打招呼话术...' : '针对该岗位的沟通或自我介绍话术...'}
                  className="min-h-[120px] [field-sizing:content] max-h-[260px] text-xs leading-6 bg-muted/25 focus:bg-card privacy-mask-strong"
                />
                <div className="flex justify-between text-[11px] text-muted-foreground">
                  <span>
                    {isBossTarget
                      ? 'Boss 对该岗位打招呼时自动优先推荐'
                      : '仅存本机，可一键复制用于沟通'}
                  </span>
                  <span className="tabular-nums">{greetingDraft.length} / 500 字</span>
                </div>
              </CardContent>
            </Card>
          </div>

            {/* 3. 本岗专属定稿图片简历管理 */}
            <Card>
              <CardHeader className="pb-2.5 flex flex-row flex-wrap items-center justify-between gap-2">
                <CardTitle className="text-sm flex items-center gap-1.5">
                  <ImageIcon className="h-4 w-4 text-primary" />
                  <span>本岗专属定稿图片简历</span>
                </CardTitle>
                <span
                  className={`rounded-full px-2 py-0.5 text-[10.5px] font-medium ${
                    resume.hasImageResume
                      ? 'bg-emerald-500/12 text-emerald-700 dark:text-emerald-300'
                      : 'bg-muted text-muted-foreground'
                  }`}
                >
                  {resume.hasImageResume ? '已配置专属图' : '沿用来源简历'}
                </span>
              </CardHeader>
              <CardContent className="space-y-3">
                <div className="flex flex-wrap items-center gap-2">
                  {onRenderTailoredImage && tailoredDraft.trim() && (
                    <Button
                      type="button"
                      size="sm"
                      disabled={busy || dirty}
                      onClick={() => void onRenderTailoredImage(tailoredDraft.trim())}
                      className="h-8 rounded-xl bg-primary hover:bg-primary/90 text-primary-foreground text-xs px-3"
                    >
                      {imageBusy ? <Loader2 className="mr-1 h-3 w-3 animate-spin" /> : <Sparkles className="mr-1 h-3 w-3" />}
                      按定制正文一键生成
                    </Button>
                  )}
                  <Button
                    type="button"
                    size="sm"
                    variant="outline"
                    disabled={busy || dirty}
                    onClick={onTriggerImageUpload}
                    className="h-8 rounded-xl text-xs px-3 shadow-none"
                  >
                    {imageBusy ? <Loader2 className="mr-1 h-3 w-3 animate-spin" /> : <Upload className="mr-1 h-3 w-3" />}
                    {resume.hasImageResume ? '替换图片' : '手动上传'}
                  </Button>
                  {resume.hasImageResume && (
                    <Button
                      type="button"
                      size="sm"
                      variant="outline"
                      disabled={busy || dirty}
                      onClick={() => setConfirmDeleteImageOpen(true)}
                      className="h-8 rounded-xl text-xs px-2.5 text-rose-700 dark:text-rose-400 hover:text-rose-800 dark:hover:text-rose-300 shadow-none"
                    >
                      <Trash2 className="mr-1 h-3 w-3" />
                      移除
                    </Button>
                  )}
                </div>

                <div className="flex flex-wrap items-center justify-between gap-2 rounded-lg border border-border/70 bg-muted/25 px-2.5 py-1.5 text-[11px]">
                  <span className="text-muted-foreground">
                    {hasContactHeader
                      ? '一键生成时将自动代入你配置的本机抬头资料（仅渲染入图，不改脱敏正文）'
                      : '暂未配置本机抬头资料，生成的图片简历将保持脱敏占位'}
                  </span>
                  <button
                    type="button"
                    onClick={() => setPrintContactOpen(true)}
                    className="font-medium text-primary hover:underline shrink-0 cursor-pointer"
                  >
                    {hasContactHeader ? '修改抬头资料' : '去设置抬头资料'}
                  </button>
                </div>

                {resume.imagePredatesSuggestion && (
                  <p className="text-xs text-amber-800 dark:text-amber-300">
                    配套图片早于当前正文，请重新生成或上传定稿图。
                  </p>
                )}

                {customImgUrl ? (
                  <button
                    type="button"
                    onClick={onOpenZoomImage}
                    className="w-full flex justify-center rounded-xl border border-border/75 bg-muted/30 p-2.5 hover:border-primary/50 transition-colors cursor-zoom-in"
                  >
                    {/* eslint-disable-next-line @next/next/no-img-element */}
                    <img
                      src={customImgUrl}
                      alt="专属定稿图片简历"
                      className="max-h-72 w-auto object-contain privacy-mask-strong"
                    />
                  </button>
                ) : (
                  <div className="rounded-xl border border-dashed border-border bg-muted/20 px-4 py-6 text-center text-[11.5px] leading-5 text-muted-foreground">
                    可按左侧定制正文一键渲染，或上传你排版好的专属图片；不配置时 Boss 打招呼将自动沿用来源简历的图片简历。
                  </div>
                )}
              </CardContent>
            </Card>
    </div>}
      <PrintContactModal
        open={printContactOpen}
        onClose={() => setPrintContactOpen(false)}
        onSaved={(saved) => {
          const ok = hasLocalPrintContact(saved)
          onNotice?.({
            type: 'success',
            text: ok
              ? '已保存本机导出抬头资料（仅存本机，绝不外发 AI），导出 PDF / .md 与一键生成图片简历将自动补齐联系方式。'
              : '已清空本机导出抬头资料。',
          })
        }}
      />
    {confirm && <ConfirmDialog maxWidthClassName="max-w-2xl" open title={title[confirm]} tone={confirm==='discard'||confirm==='rollback'?'warning':'info'}
      description={explanation[confirm]} loading={busy} confirmLabel={confirm==='accept'?'确认采纳新版':'确认'}
      onClose={()=>{if (!busy) { setConfirm(null); setConfirmError('') }}} onConfirm={async()=>{
        if (busy || (confirm==='accept' && changedElsewhere)) return
        setConfirmError('')
        const params = confirm==='accept'?{markdown:tailoredDraft,greeting:greetingDraft}:
          confirm==='master'?{title:resume.title+' · 新版'}:{}
        const ok = await onVersion(confirm,params,setConfirmError)
        if (ok) {
          setConfirm(null)
          finishEditing()
        }
      }}>
      {confirmError && <p role="alert" className="break-words text-sm text-rose-700 dark:text-rose-400">{confirmError}</p>}
      {confirm==='accept' && candidate && <ReviewChanges report={candidate} after={tailoredDraft} expanded/>}
    </ConfirmDialog>}
    {aiConfirmDialog}
      <ConfirmDialog
        open={confirmDeleteImageOpen}
        onClose={() => setConfirmDeleteImageOpen(false)}
        onConfirm={async () => {
          await onDeleteImage()
          setConfirmDeleteImageOpen(false)
        }}
        tone="danger"
        title="移除专属定稿图片？"
        subtitle={resume.title || resume.targetJobTitle || undefined}
        privacyMaskSubtitle
        description="将恢复沿用来源简历的图片简历，不影响已生成的改写建议。"
        confirmLabel="确认移除"
        loading={imageBusy}
        loadingLabel="移除中..."
      />

      {onDeleteResume && (
        <ConfirmDialog
          open={confirmDeleteResumeOpen}
          onClose={() => setConfirmDeleteResumeOpen(false)}
          onConfirm={async () => {
            if (deletingResume) return
            setDeletingResume(true)
            try {
              await onDeleteResume()
              setConfirmDeleteResumeOpen(false)
            } finally {
              setDeletingResume(false)
            }
          }}
          tone="danger"
          title={`删除定制稿「${resume.title || resume.fileName}」？`}
          privacyMaskTitle
          description="永久移除该岗位的改写建议、专属开场白与定稿图，不影响来源简历。"
          confirmLabel="确认删除"
          loading={deletingResume}
          loadingLabel="删除中..."
        />
      )}
    </div>
  )
}
