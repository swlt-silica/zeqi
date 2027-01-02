'use client'

import { useEffect, useId, useRef, useState } from 'react'
import {
  Activity, Archive, ArrowDownToLine, ArrowUpFromLine, Clock, Ellipsis,
  History, RefreshCw, RotateCcw, Trash2, X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { API_BASE } from '@/lib/api'
import { exportTextFile } from '@/lib/file-export'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import {
  type Actions, type Dossier, type HealthCheck, type ManagePanel,
  Editor, SubmitRow, card, date, iconAction, input, secondary,
} from './career'

const base = API_BASE + '/api/career'
const headers = { [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }
export const healthCheckLabels: Record<HealthCheck, string> = {
  pending: '待确认', expired: '已到期', review: '建议复核', recheck: '依据已变化',
}

/** 原生 Popover 管理菜单：收敛低频维护工具，遵循键盘焦点与轻量自动关闭规范 */
export function ManageMenu({
  data, busy, activePanel, onSelectPanel, onOpenTransfer,
}: {
  data: Actions['data']
  busy: boolean
  activePanel: ManagePanel
  onSelectPanel: (panel: ManagePanel) => void
  onOpenTransfer: (kind: 'import' | 'export') => void
}) {
  const { privacyMode } = usePrivacy()
  const triggerId = useId()
  const menuId = useId()
  const triggerRef = useRef<HTMLButtonElement>(null)
  const popoverRef = useRef<HTMLDivElement>(null)
  const groupRef = useRef<HTMLDivElement>(null)
  const [open, setOpen] = useState(false)
  const [supportsInvoker, setSupportsInvoker] = useState(true)
  const enterOnOpen = useRef(false)
  const pointerPressed = useRef(false)

  const healthAlertCount = data.health
    ? (data.health.expired + data.health.review + data.health.recheck)
    : 0

  useEffect(() => {
    setSupportsInvoker('commandForElement' in HTMLButtonElement.prototype)
  }, [])

  useEffect(() => {
    const pop = popoverRef.current
    const group = groupRef.current
    if (!pop || !group) return

    const hasFocusGroup = 'focusGroup' in HTMLElement.prototype
    if (!hasFocusGroup) {
      group.setAttribute('role', 'menu')
      group.querySelectorAll('button').forEach(btn => btn.setAttribute('role', 'menuitem'))
    }

    const supportsAnchor = typeof CSS !== 'undefined' && CSS.supports?.('position-area', 'block-end')

    const onToggle = (ev: Event) => {
      const nextOpen = (ev as ToggleEvent).newState === 'open'
      setOpen(nextOpen)
      if (nextOpen) {
        if (!supportsAnchor && triggerRef.current) {
          const rect = triggerRef.current.getBoundingClientRect()
          const width = pop.offsetWidth || 208
          const left = Math.max(12, Math.min(rect.right - width, window.innerWidth - width - 12))
          const top = Math.min(rect.bottom + 6, window.innerHeight - (pop.offsetHeight || 220) - 12)
          pop.style.left = `${left}px`
          pop.style.top = `${Math.max(12, top)}px`
        }
        if (enterOnOpen.current) {
          enterOnOpen.current = false
          const first = group.querySelector<HTMLButtonElement>('button:not(:disabled)')
          first?.focus({ preventScroll: true })
        }
      }
    }
    pop.addEventListener('toggle', onToggle)
    return () => pop.removeEventListener('toggle', onToggle)
  }, [])

  function closeMenu(restoreFocus = false) {
    const pop = popoverRef.current
    if (pop && pop.matches(':popover-open')) {
      try { pop.hidePopover() } catch {}
    }
    if (restoreFocus) triggerRef.current?.focus({ preventScroll: true })
  }

  function handleMenuKeyDown(e: React.KeyboardEvent<HTMLDivElement>) {
    if (e.key === 'Escape') {
      e.preventDefault()
      closeMenu(true)
      return
    }
    if (e.key === 'Tab') {
      closeMenu(false)
      return
    }
    if (!['ArrowDown', 'ArrowUp', 'Home', 'End'].includes(e.key)) return
    const items = [...(groupRef.current?.querySelectorAll<HTMLButtonElement>('button:not(:disabled)') || [])]
    if (!items.length) return
    const idx = items.indexOf(document.activeElement as HTMLButtonElement)
    const next = e.key === 'Home' ? 0
      : e.key === 'End' ? items.length - 1
      : ((idx < 0 ? 0 : idx) + (e.key === 'ArrowUp' ? -1 : 1) + items.length) % items.length
    e.preventDefault()
    items[next]?.focus({ preventScroll: true })
  }

  function runAction(fn: () => void) {
    closeMenu(false)
    fn()
  }

  const invokerProps = supportsInvoker
    ? ({ commandfor: menuId, command: 'toggle-popover' } as Record<string, string>)
    : ({ popoverTarget: menuId } as Record<string, string>)

  const itemCls = 'flex w-full items-center justify-between gap-3 rounded-lg px-3 py-2 text-left text-sm text-foreground transition-colors hover:bg-muted focus-visible:bg-muted focus-visible:outline-none disabled:cursor-not-allowed disabled:opacity-45'

  return (
    <div className="relative">
      <Button
        ref={triggerRef}
        id={triggerId}
        type="button"
        size="sm"
        variant="ghost"
        aria-haspopup="menu"
        aria-expanded={open}
        aria-controls={menuId}
        {...invokerProps}
        className={secondary + ' relative gap-1.5'}
        onPointerDown={() => { pointerPressed.current = true }}
        onClick={() => {
          const wasPointer = pointerPressed.current
          pointerPressed.current = false
          if (!wasPointer && !open) enterOnOpen.current = true
        }}
        onKeyDown={e => {
          if (e.key === 'ArrowDown') {
            e.preventDefault()
            enterOnOpen.current = true
            if (!open) triggerRef.current?.click()
            else groupRef.current?.querySelector<HTMLButtonElement>('button:not(:disabled)')?.focus({ preventScroll: true })
          }
        }}
      >
        <Ellipsis size={15} />
        管理
        {healthAlertCount > 0 && (
          <span className="h-1.5 w-1.5 rounded-full bg-amber-500" aria-hidden="true" />
        )}
      </Button>

      <div
        ref={popoverRef}
        id={menuId}
        popover="auto"
        className="zeqi-menu-popover w-52 rounded-xl border border-border bg-popover p-1.5 text-popover-foreground shadow-lg"
      >
        <div
          ref={groupRef}
          aria-labelledby={triggerId}
          onKeyDown={handleMenuKeyDown}
          {...({ focusgroup: 'menu nomemory' } as Record<string, string>)}
          className="flex flex-col gap-0.5"
        >
          <button type="button" className={itemCls} onClick={() => runAction(() => onSelectPanel(activePanel === 'health' ? null : 'health'))}>
            <span className="flex items-center gap-2"><Activity size={14} className="text-primary" />记忆体检</span>
            {healthAlertCount > 0 && <span className="rounded-full bg-amber-500/15 px-1.5 text-[11px] font-medium tabular-nums text-amber-700 dark:text-amber-300">{healthAlertCount}</span>}
          </button>
          <button type="button" className={itemCls} onClick={() => runAction(() => onSelectPanel(activePanel === 'snapshots' ? null : 'snapshots'))}>
            <span className="flex items-center gap-2"><Clock size={14} className="text-primary" />时光机快照</span>
            <span className="text-xs tabular-nums text-muted-foreground">{data.snapshots.length}</span>
          </button>
          {data.history.length > 0 && (
            <button type="button" className={itemCls} onClick={() => runAction(() => onSelectPanel(activePanel === 'history' ? null : 'history'))}>
              <span className="flex items-center gap-2"><History size={14} className="text-primary" />历史版本</span>
              <span className="text-xs tabular-nums text-muted-foreground">{data.history.length}</span>
            </button>
          )}
          <hr aria-hidden="true" className="my-1 border-border/70" />
          <button type="button" className={itemCls} disabled={busy || privacyMode} onClick={() => runAction(() => onOpenTransfer('import'))}>
            <span className="flex items-center gap-2"><ArrowUpFromLine size={14} className="text-muted-foreground" />导入资料</span>
          </button>
          <button type="button" className={itemCls} disabled={busy || privacyMode} onClick={() => runAction(() => onOpenTransfer('export'))}>
            <span className="flex items-center gap-2"><ArrowDownToLine size={14} className="text-muted-foreground" />导出资料</span>
          </button>
        </div>
      </div>
    </div>
  )
}

export function ManagementDrawer({
  panel, close, activeFilter, onToggleFilter, ...props
}: Actions & {
  panel: ManagePanel
  close: () => void
  activeFilter: HealthCheck | null
  onToggleFilter: (key: HealthCheck) => void
}) {
  const { data, busy, save, ask } = props
  if (!panel) return null

  function restoreSnapshot(id: string, createdAt: string) {
    const changed = (data.current && data.current.updatedAt > createdAt)
      || data.entries.some(entry => !entry.locked && entry.updatedAt > createdAt)
    const warning = changed ? '快照之后还有改动，恢复会覆盖这些未锁定的内容。' : ''
    ask(
      '恢复这份快照？',
      warning + '恢复前会自动备份。锁定的记忆会保留，档案中已锁定的板块若与快照不同，需先解锁才能恢复。已删除或忽略的记录不会恢复，简历和求职岗位不受影响。',
      { path: '/snapshots/' + id + '/restore', success: '已恢复，恢复前的资料已自动备份' },
      'warning'
    )
  }

  function renderHistoryBody(item: Dossier) {
    return (
      <div className="mt-3 space-y-2.5 text-xs leading-5">
        {item.profile.stageSummary && (
          <div>
            <span className="font-medium text-muted-foreground">职业定位</span>
            <p className="privacy-mask mt-0.5 whitespace-pre-wrap break-words text-foreground">{item.profile.stageSummary}</p>
          </div>
        )}
        {(item.profile.skillAssets?.strengths || item.profile.skillAssets?.gaps) && (
          <div className="grid gap-2.5 sm:grid-cols-2">
            {item.profile.skillAssets.strengths && (
              <div>
                <span className="font-medium text-muted-foreground">核心优势</span>
                <p className="privacy-mask mt-0.5 whitespace-pre-wrap break-words text-foreground">{item.profile.skillAssets.strengths}</p>
              </div>
            )}
            {item.profile.skillAssets.gaps && (
              <div>
                <span className="font-medium text-muted-foreground">待补能力</span>
                <p className="privacy-mask mt-0.5 whitespace-pre-wrap break-words text-muted-foreground">{item.profile.skillAssets.gaps}</p>
              </div>
            )}
          </div>
        )}
      </div>
    )
  }

  const title = panel === 'health' ? '记忆体检与求职反馈' : panel === 'snapshots' ? '时光机快照' : '职业画像历史版本'

  return (
    <section className={card + ' overflow-hidden border-primary/20'}>
      <header className="flex flex-wrap items-center justify-between gap-2 border-b border-border/70 bg-muted/30 px-5 py-3">
        <h2 className="text-sm font-semibold text-foreground">{title}</h2>
        <div className="flex items-center gap-2">
          {panel === 'health' && (
            <Button
              variant="ghost"
              size="sm"
              className="h-7 text-xs"
              disabled={busy}
              onClick={() => ask(
                '重建本机搜索？',
                '如果已确认的记录搜索不到，可重新整理搜索数据。不会修改职业资料。',
                { path: '/memory/rebuild', success: '已重建本机搜索' }
              )}
            >
              <RefreshCw size={13} />修复搜索
            </Button>
          )}
          {panel === 'snapshots' && (
            <Button
              size="sm"
              className="h-7 text-xs"
              disabled={busy}
              onClick={() => void save({ path: '/snapshots', success: '已保存快照到本机' })}
            >
              <Archive size={13} />保存快照
            </Button>
          )}
          <button type="button" className={iconAction + ' h-7 w-7'} aria-label="收起管理面板" onClick={close}>
            <X size={15} />
          </button>
        </div>
      </header>

      <div className="p-5">
        {panel === 'health' && data.health && (
          <div className="space-y-4">
            <div className="grid grid-cols-2 gap-2.5 sm:grid-cols-4">
              {(Object.keys(healthCheckLabels) as HealthCheck[]).map(key => (
                <button
                  key={key}
                  type="button"
                  aria-pressed={activeFilter === key}
                  onClick={() => onToggleFilter(key)}
                  className={
                    'rounded-xl border px-3.5 py-2.5 text-left text-xs transition-colors ' +
                    (activeFilter === key
                      ? 'border-primary/40 bg-primary/10 text-primary'
                      : 'border-border/60 bg-muted/40 text-muted-foreground hover:bg-muted')
                  }
                >
                  {healthCheckLabels[key]}
                  <span className="privacy-mask mt-1 block text-lg font-semibold tabular-nums text-foreground">
                    {data.health![key]}
                  </span>
                </button>
              ))}
            </div>
            <p className="privacy-mask text-xs leading-5 text-muted-foreground tabular-nums">
              {data.health.duplicates > 0 && `有 ${data.health.duplicates} 组相同内容，可能属于不同经历。`}
              到期或依据已变化的记录会暂停复用。点击上方指标即可在下方列表中筛选核对。
            </p>
            {data.health.conversions.length > 0 && (
              <div className="privacy-mask-strong overflow-x-auto border-t border-border/70 pt-3.5">
                <h3 className="mb-2 text-xs font-semibold text-foreground">不同简历版本的求职反馈</h3>
                <table className="w-full min-w-[370px] text-right text-xs tabular-nums">
                  <thead className="text-muted-foreground">
                    <tr>
                      <th className="py-1.5 text-left font-medium">简历版本</th>
                      <th className="font-medium">沟通</th>
                      <th className="font-medium">回复</th>
                      <th className="font-medium">面试</th>
                      <th className="font-medium">录用</th>
                    </tr>
                  </thead>
                  <tbody>
                    {data.health.conversions.map(v => (
                      <tr key={v.revision} className="border-t border-border/60">
                        <td className="max-w-64 break-words py-2 text-left text-foreground">
                          {v.title || data.masters.find(m => String(m.id) === v.revision.split('@')[0])?.title || '已移除的简历'} · {date(v.revision.split('@')[1])}
                        </td>
                        <td>{v.contacted}</td>
                        <td>{v.replies}</td>
                        <td>{v.interviews}</td>
                        <td>{v.offers}</td>
                      </tr>
                    ))}
                  </tbody>
                </table>
                <p className="mt-2 text-[11px] text-muted-foreground">
                  仅统计有明确简历版本的沟通。各阶段按实际记录的岗位去重，未记录的阶段不推算。
                </p>
              </div>
            )}
          </div>
        )}

        {panel === 'snapshots' && (
          <div className="space-y-3">
            <p className="text-xs text-muted-foreground">
              仅恢复职业画像与记忆，不影响母版简历和求职意向。手动快照永久保留，自动快照保留最近 20 份。
            </p>
            {data.snapshots.length > 0 ? (
              <div className="divide-y divide-border/70 rounded-xl border border-border/70">
                {data.snapshots.map(s => (
                  <div key={s.id} className="flex flex-wrap items-center justify-between gap-3 px-4 py-3">
                    <div className="min-w-0">
                      <h3 className="privacy-mask text-sm font-medium text-foreground">{s.summary}</h3>
                      <p className="mt-0.5 text-xs tabular-nums text-muted-foreground">
                        {date(s.createdAt)} · {s.itemCount} 条记录
                      </p>
                    </div>
                    <div className="flex shrink-0 items-center gap-1.5">
                      <Button
                        size="sm"
                        variant="ghost"
                        disabled={busy}
                        className="h-7 px-2.5 text-xs text-primary"
                        onClick={() => restoreSnapshot(s.id, s.createdAt)}
                      >
                        <RotateCcw size={13} />恢复
                      </Button>
                      <button
                        type="button"
                        disabled={busy}
                        className={iconAction + ' h-7 w-7 hover:text-rose-700 dark:hover:text-rose-400'}
                        aria-label="删除快照"
                        onClick={() => ask(
                          '删除这份快照？',
                          '删除后不能再从此快照恢复，不影响当前档案。',
                          { path: '/snapshots/' + s.id, method: 'DELETE', success: '已删除快照' },
                          'danger'
                        )}
                      >
                        <Trash2 size={14} />
                      </button>
                    </div>
                  </div>
                ))}
              </div>
            ) : (
              <p className="py-4 text-center text-xs text-muted-foreground">暂无快照，可点击右上角「保存快照」留存备份。</p>
            )}
          </div>
        )}

        {panel === 'history' && (
          <div className="space-y-2">
            {data.history.length > 0 ? (
              <div className="divide-y divide-border/70 rounded-xl border border-border/70">
                {data.history.map(item => (
                  <details key={item.version} className="px-4 py-3">
                    <summary className="cursor-pointer select-none text-sm tabular-nums">
                      版本 {item.version}　<span className="privacy-mask">{item.changeSummary}</span>　
                      <span className="text-xs text-muted-foreground">{date(item.updatedAt)}</span>
                    </summary>
                    {renderHistoryBody(item)}
                    <Button
                      disabled={busy}
                      className="mt-3 h-7 text-xs"
                      size="sm"
                      variant="secondary"
                      onClick={() => ask(
                        '恢复此版画像？',
                        '此版本之后的画像改动将被替换，当前版本仍可在历史中找回。若锁定板块内容不同，请先解锁。已创建的求职岗位不受影响。',
                        { path: '/dossier/restore/' + item.version, success: '已恢复历史画像' },
                        'warning'
                      )}
                    >
                      恢复此版
                    </Button>
                  </details>
                ))}
              </div>
            ) : (
              <p className="py-4 text-center text-xs text-muted-foreground">暂无历史版本。</p>
            )}
          </div>
        )}
      </div>
    </section>
  )
}

export function TransferDialog({
  data, save, error, busy, close, importing, reload, clearError,
}: Actions & { close: () => void; importing: boolean }) {
  const [file, setFile] = useState<File>()
  const [format, setFormat] = useState('json')
  const [replace, setReplace] = useState(false)
  const [approved, setApproved] = useState(false)
  const [working, setWorking] = useState(false)
  const [warning, setWarning] = useState('')
  const [conflict, setConflict] = useState(false)
  const { privacyMode } = usePrivacy()

  function resetFeedback() {
    clearError()
    setWarning('')
    setConflict(false)
    setApproved(false)
  }

  async function refresh() {
    setWorking(true)
    resetFeedback()
    try { await reload() } finally { setWorking(false) }
  }

  async function submit() {
    if (busy || working || privacyMode) return
    setWarning('')
    setConflict(false)
    if (importing) {
      if (!file || (replace && !approved)) return
      const kind = file.name.split('.').pop()?.toLowerCase()
      if (!kind || !['md', 'json'].includes(kind) || !file.size || file.size > 1024 * 1024) {
        setWarning('请选择不超过 1 MB 的非空 Markdown 或 JSON 文件。')
        return
      }
      const ok = await save({ path: '/transfer/import?format=' + kind + '&mode=' + (replace ? 'REPLACE' : 'MERGE'), body: file })
      if (ok) close()
      return
    }
    setWorking(true)
    try {
      const res = await fetch(base + '/transfer/export?format=' + format + '&revision=' + data.revision, { method: 'POST', headers })
      if (!res.ok) {
        const info = await res.json().catch(() => ({}))
        setConflict(res.status === 409)
        setWarning(info.message || '导出失败，请刷新资料后重试。')
        return
      }
      if (!res.headers.get('content-disposition')?.includes('attachment')) {
        setWarning('未收到资料文件，请检查解锁状态。')
        return
      }
      const exported = await exportTextFile('zeqi-career.' + format, await res.text(), {
        mimeType: format === 'md' ? 'text/markdown;charset=utf-8' : 'application/json;charset=utf-8',
        fallbackExt: format,
      })
      if (!exported.ok) {
        setWarning(exported.error || '保存失败，请重新选择保存位置。')
        return
      }
      if (!exported.cancelled) close()
    } catch {
      setWarning('未能连接本机服务，请稍后重试。')
    } finally { setWorking(false) }
  }

  return (
    <Editor title={importing ? '导入职业资料' : '导出职业资料'} busy={busy || working} close={close} error={warning || error}>
      <form className="space-y-5 text-sm" onSubmit={event => { event.preventDefault(); void submit() }}>
        {(conflict || error) && (
          <Button type="button" variant="outline" size="sm" disabled={busy || working} onClick={() => void refresh()}>
            <RefreshCw size={14} />刷新资料
          </Button>
        )}
        {importing ? (
          <>
            <p className="leading-6 text-muted-foreground">
              选择择栖导出的文件。导入前将自动保存快照。新记录进入待核对线索区，确认后才会被复用。找不到对应方向的经历只作个人记录。
            </p>
            <label className="flex flex-col gap-2">
              资料文件
              <input
                type="file"
                accept=".md,.json"
                disabled={busy || working || privacyMode}
                className={input + ' privacy-mask-strong file:mr-3 file:rounded-md file:border-0 file:bg-muted file:px-3 file:py-1 file:text-foreground'}
                onChange={event => { setFile(event.target.files?.[0]); resetFeedback() }}
              />
              <span className="text-xs tabular-nums text-muted-foreground">Markdown 或 JSON，最多 500 条、1 MB</span>
            </label>
            <fieldset disabled={busy || working} className="space-y-3">
              <legend className="mb-2 font-medium">如何处理现有资料</legend>
              <label className="flex items-center gap-2">
                <input type="radio" checked={!replace} onChange={() => { setReplace(false); resetFeedback() }} />
                合并，保留本机资料并补充新记录
              </label>
              <label className="flex items-center gap-2">
                <input type="radio" checked={replace} onChange={() => { setReplace(true); resetFeedback() }} />
                替换，保留锁定内容和已忽略记录的标记
              </label>
              {replace && (
                <label className="flex items-start gap-2 rounded-lg bg-muted p-3 leading-5">
                  <input className="mt-1" type="checkbox" checked={approved} onChange={e => setApproved(e.target.checked)} />
                  我已了解，未锁定的记忆和待确认记录将被替换，文件内的档案将更新本机未锁定的板块。
                </label>
              )}
            </fieldset>
          </>
        ) : (
          <>
            <p className="leading-6 text-muted-foreground">
              文件包含职业画像和当前有效的已确认记录，包括仅限个人的素材。不会导出简历原件、行为足迹或时光机快照。文件未经加密，请妥善保管。
            </p>
            <label className="flex flex-col gap-2">
              文件格式
              <select className={input} disabled={working} value={format} onChange={event => { setFormat(event.target.value); setWarning('') }}>
                <option value="json">JSON · 跨设备恢复</option>
                <option value="md">Markdown · 阅读与恢复</option>
              </select>
            </label>
          </>
        )}
        {privacyMode && <p className="text-xs text-muted-foreground">隐私模式下已暂停文件操作。</p>}
        <SubmitRow
          close={close}
          busy={busy || working}
          disabled={privacyMode || (importing && (!file || (replace && !approved)))}
          label={importing ? '确认导入' : '下载资料'}
        />
      </form>
    </Editor>
  )
}
