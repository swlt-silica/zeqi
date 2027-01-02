'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { CheckCircle2, RefreshCw } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { ConfirmDialog } from '@/components/ui/confirm-dialog'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import { DossierPanel } from './DossierPanel'
import { MemoryPanel } from './MemoryPanel'
import { ManageMenu, ManagementDrawer, TransferDialog, healthCheckLabels } from './MemoryTools'
import {
  type Actions, type Change, type HealthCheck, type ManagePanel, type PromptTone, type Workspace,
} from './career'

const base = API_BASE + '/api/career'
const csrfHeaders = { [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }
type Prompt = { title: string; message: string; change: Change; tone: PromptTone }

/**
 * 择栖参谋「我的资料」原地 Tab 工作区（不再使用右侧弹窗抽屉）：
 * 完整承载职业画像、补充经历、求职偏好与低频管理工具，装在不透明圆角画布框内零背景透底。
 */
export function ProfileWorkspace({
  onDataMutated,
}: {
  onDataMutated?: () => void
}) {
  const [data, setData] = useState<Workspace | null>(null)
  const [busy, setBusy] = useState(false)
  const [panel, setPanel] = useState<ManagePanel>(null)
  const [transfer, setTransfer] = useState<'import' | 'export' | null>(null)
  const [activeFilter, setActiveFilter] = useState<HealthCheck | null>(null)
  const [searchQuery, setSearchQuery] = useState('')
  const [searchOpen, setSearchOpen] = useState(false)
  const [searchResult, setSearchResult] = useState<{
    query: string; revision: number; observedAt: string; ids: string[]; error?: boolean
  }>()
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
    const req = new AbortController()
    void load(req.signal)
    return () => req.abort()
  }, [load])

  useEffect(() => {
    if (!notice) return
    const handle = window.setTimeout(() => setNotice(''), 3500)
    return () => window.clearTimeout(handle)
  }, [notice])

  const term = searchQuery.trim()
  const revision = data?.revision ?? -1
  const observedAt = data?.observedAt ?? ''

  useEffect(() => {
    if (!term || !data) return
    const abort = new AbortController()
    const timer = setTimeout(async () => {
      try {
        const res = await fetch(base + '/memory/search', {
          method: 'POST',
          signal: abort.signal,
          headers: { ...csrfHeaders, 'Content-Type': 'application/json' },
          body: JSON.stringify({ query: term }),
        })
        if (!res.ok) throw new Error()
        const { ids } = await res.json()
        if (!abort.signal.aborted) setSearchResult({ query: term, revision, observedAt, ids })
      } catch {
        if (!abort.signal.aborted) setSearchResult({ query: term, revision, observedAt, ids: [], error: true })
      }
    }, 200)
    return () => { clearTimeout(timer); abort.abort() }
  }, [data, revision, observedAt, term])

  async function save({ path, method = 'POST', body, success }: Change) {
    if (!data || writing.current) return false
    writing.current = true
    seq.current++
    setBusy(true); setError(''); setNotice('')
    try {
      const binary = body instanceof File
      const res = await fetch(base + path + (path.includes('?') ? '&' : '?') + 'revision=' + data.revision, {
        method,
        headers: { 'Content-Type': binary ? 'application/octet-stream' : 'application/json', ...csrfHeaders },
        body: binary ? body : body === undefined ? undefined : JSON.stringify(body),
      })
      const result = await res.json().catch(() => ({}))
      if (!res.ok) {
        setError(
          res.status === 409 ? result.message || '资料已更新，请刷新后再操作。'
          : res.status === 400 ? result.message || '请核对填写内容。'
          : '操作失败，请检查本机服务和解锁状态。'
        )
        return false
      }
      await load()
      onDataMutated?.()
      setNotice(
        typeof result?.imported === 'number'
          ? '已导入 ' + result.imported + ' 条待核对记录，跳过 ' + result.skipped + ' 条。'
            + (result.personalOnly ? '其中 ' + result.personalOnly + ' 条未匹配到方向，已设为仅个人记录。' : '')
            + '可在时光机中恢复导入前的资料。'
        : typeof result?.dismissed === 'number'
          ? '已忽略全部 ' + result.dismissed + ' 条历史线索'
        : success || '已保存'
      )
      return true
    } catch {
      setError('连接中断，请刷新核对本机资料。')
      return false
    } finally {
      setBusy(false); writing.current = false
    }
  }

  const latestSearch = searchResult?.query === term && searchResult.revision === revision && searchResult.observedAt === observedAt
    ? searchResult : undefined

  const filteredEntries = data
    ? (term
        ? data.entries.filter(e => latestSearch?.ids?.includes(e.id))
        : activeFilter
          ? data.entries.filter(e => {
              if (activeFilter === 'pending') return e.status === 'PROPOSED'
              if (activeFilter === 'recheck') return e.needsRecheck
              if (activeFilter === 'expired') return !!e.expiresAt && e.expiresAt <= data.observedAt
              return !!e.reviewAfterAt && e.reviewAfterAt <= data.observedAt
            })
          : null)
    : null

  const filterLabel = term
    ? (!latestSearch ? '查找中…' : latestSearch.error ? '查找失败，请重试' : `搜索结果 · ${filteredEntries?.length ?? 0} 条`)
    : activeFilter
      ? `${healthCheckLabels[activeFilter]} · ${filteredEntries?.length ?? 0} 条`
      : ''

  const actions: Actions | null = data && {
    data, busy, error,
    clearError: () => setError(''),
    reload: load,
    save,
    ask: (title, message, change, tone = 'info') => setPrompt({ title, message, change, tone }),
  }

  return (
    <section
      aria-label="我的资料"
      className="min-h-0 flex-1 overflow-y-auto pr-0.5 pb-6"
    >
      <div className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-3 px-1">
          <p className="text-xs text-muted-foreground">
            参谋对你的了解、补充经历与个人求职偏好（全部存留本机，外发前自动脱敏）
          </p>
          {data && (
            <ManageMenu
              data={data}
              busy={busy}
              activePanel={panel}
              onSelectPanel={next => {
                setPanel(next)
                if (next === 'health') setSearchOpen(true)
              }}
              onOpenTransfer={kind => { setError(''); setTransfer(kind) }}
            />
          )}
        </div>

        {error && (
          <div role="alert" className="flex items-center justify-between gap-2 rounded-xl border border-destructive/20 bg-card px-4 py-2.5 text-sm text-rose-700 dark:text-rose-400 shadow-xs">
            <span>{error}</span>
            <Button variant="ghost" size="sm" disabled={busy} onClick={() => void load()}>
              <RefreshCw size={14} />刷新资料
            </Button>
          </div>
        )}

        {notice && !error && (
          <div role="status" className="flex items-center gap-2 rounded-xl border border-primary/20 bg-card px-4 py-2.5 text-sm text-primary shadow-xs">
            <CheckCircle2 size={16} />
            <span className="privacy-mask tabular-nums">{notice}</span>
          </div>
        )}

        {actions ? (
          <>
            <ManagementDrawer
              {...actions}
              panel={panel}
              close={() => setPanel(null)}
              activeFilter={activeFilter}
              onToggleFilter={key => {
                setSearchQuery('')
                setActiveFilter(prev => prev === key ? null : key)
              }}
            />
            <DossierPanel {...actions} />
            <MemoryPanel
              {...actions}
              filteredEntries={filteredEntries}
              filterLabel={filterLabel}
              searchQuery={searchQuery}
              searchOpen={searchOpen}
              setSearchQuery={q => { setSearchQuery(q); setActiveFilter(null) }}
              setSearchOpen={setSearchOpen}
              clearFilter={() => { setSearchQuery(''); setActiveFilter(null) }}
              activeFilter={activeFilter}
            />
          </>
        ) : (
          !error && <p className="py-20 text-center text-sm text-muted-foreground">正在读取本机职业资料…</p>
        )}
      </div>

      {actions && transfer && (
        <TransferDialog
          {...actions}
          importing={transfer === 'import'}
          close={() => { setError(''); setTransfer(null) }}
        />
      )}

      <ConfirmDialog
        open={!!prompt}
        title={prompt?.title || ''}
        description={prompt?.message}
        tone={prompt?.tone ?? 'info'}
        loading={busy}
        confirmLabel="确认"
        onClose={() => setPrompt(null)}
        onConfirm={async () => { if (prompt) await save(prompt.change); setPrompt(null) }}
      />
    </section>
  )
}
