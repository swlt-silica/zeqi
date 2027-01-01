'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { BookUser, Layers, RefreshCw, CheckCircle2 } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import { DossierPanel } from './DossierPanel'
import { MemoryPanel } from './MemoryPanel'
import { type Workspace, type Change, type Actions, type PromptTone } from './career'

const base = API_BASE + '/api/career'
type Prompt = { title: string; message: string; change: Change; tone: PromptTone }

export default function CareerPage() {
  const [data, setData] = useState<Workspace | null>(null)
  const [busy, setBusy] = useState(false)
  const [memory, setMemory] = useState(false)
  const [pending, setPending] = useState(false)
  const [prompt, setPrompt] = useState<Prompt | null>(null)
  const [error, setError] = useState('')
  const [notice, setNotice] = useState('')
  const seq = useRef(0)
  const writing = useRef(false)
  const load = useCallback(async (signal?: AbortSignal) => {
    const n = ++seq.current
    try {
      const response = await fetch(base, { cache: 'no-store', signal })
      if (!response.ok) throw new Error()
      const view: Workspace = await response.json()
      if (n === seq.current) { setData(view); setError('') }
    } catch {
      if (!signal?.aborted && n === seq.current) setError('未能读取本机职业资料，请检查服务后刷新。')
    }
  }, [])
  useEffect(() => {
    setMemory(new URLSearchParams(window.location.search).get('tab') === 'memory')
    const request = new AbortController()
    void load(request.signal)
    return () => request.abort()
  }, [load])
  useEffect(() => {
    if (!notice) return
    const handle = window.setTimeout(() => setNotice(''), 3500)
    return () => window.clearTimeout(handle)
  }, [notice])

  async function save({ path, method = 'POST', body, success }: Change) {
    if (!data || writing.current) return false
    writing.current = true
    seq.current++
    setBusy(true); setError(''); setNotice('')
    try {
      const res = await fetch(base + path + '?revision=' + data.revision, {
        method, headers: { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE },
        body: body === undefined ? undefined : JSON.stringify(body),
      })
      const result = await res.json().catch(() => ({}))
      if (!res.ok) {
        setError(res.status === 409 ? result.message || '资料已更新，请刷新后再操作。'
          : res.status === 400 ? result.message || '请核对填写内容。' : '操作失败，请检查本机服务和解锁状态。')
        return false
      }
      await load()
      setNotice(typeof result?.added === 'number'
        ? result.added ? '已整理出 ' + result.added + ' 条待确认线索' : '没有找到新的可核对片段，可以直接手工记录。'
        : success || '已保存')
      return true
    } catch {
      setError('连接中断，请刷新核对本机资料。')
      return false
    } finally {
      setBusy(false); writing.current = false
    }
  }

  const count = data?.entries.filter(e => e.status === 'PROPOSED').length ?? 0
  const props: Actions | null = data && { data, busy, error, clearError: () => setError(''), save,
    ask: (title, message, change, tone = 'info') => setPrompt({title,message,change,tone}) }
  function go(toMemory: boolean, toPending = false) {
    setMemory(toMemory); setPending(toPending)
    window.history.replaceState(null, '', toMemory ? '/assistant?tab=memory' : '/assistant')
  }
  return <div className="mx-auto max-w-6xl space-y-6 pb-12">
    <header className="flex flex-wrap items-center justify-between gap-4">
      <div className="flex items-center gap-3">
        <span className="flex h-10 w-10 items-center justify-center rounded-xl border border-primary/15 bg-primary/10 text-primary"><BookUser size={21}/></span>
        <div>
          <h1 className="text-lg font-semibold tracking-tight">我的职业档案</h1>
          <p className="text-xs text-muted-foreground">在本机整理求职方向和真实经历</p>
        </div>
      </div>
      <nav aria-label="职业资料" className="flex rounded-xl border border-border bg-muted/70 p-1 text-sm">
        {['职业档案','记忆与素材'].map((name, i) =>
          <button key={name} onClick={() => go(Boolean(i))} aria-pressed={memory === Boolean(i)}
            className={'flex items-center gap-2 rounded-lg px-4 py-2 font-medium transition ' + (memory === Boolean(i) ? 'bg-card text-primary shadow-sm' : 'text-muted-foreground hover:text-foreground')}>
            {i === 0 ? <BookUser size={15}/> : <Layers size={15}/>}{name}
            {i === 1 && count > 0 && <span className="rounded-full bg-primary/10 px-1.5 text-xs tabular-nums text-primary">{count}</span>}
          </button>)}
      </nav>
    </header>
    {error && <div role="alert" className="flex items-center justify-between gap-2 rounded-xl border border-destructive/20 bg-card px-4 py-2 text-sm text-rose-700 dark:text-rose-400">{error}
      <Button variant="ghost" size="sm" disabled={busy} onClick={() => void load()}><RefreshCw/>刷新资料</Button>
    </div>}
    {notice && !error && <div role="status" className="flex items-center gap-2 rounded-xl border border-primary/20 bg-card px-4 py-2.5 text-sm text-primary"><CheckCircle2 size={16}/>{notice}</div>}
    {props ? (memory ? <MemoryPanel {...props} startPending={pending}/> : <DossierPanel {...props} openMemory={() => go(true, count > 0)}/>)
      : !error && <p className="py-24 text-center text-sm text-muted-foreground">正在读取职业资料…</p>}
    <ConfirmDialog open={!!prompt} title={prompt?.title || ''} description={prompt?.message}
      tone={prompt?.tone ?? 'info'} loading={busy} confirmLabel="确认" onClose={() => setPrompt(null)}
      onConfirm={async () => { if (prompt) await save(prompt.change); setPrompt(null) }}/>
  </div>
}
