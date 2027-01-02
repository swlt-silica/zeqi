'use client'

import { useEffect } from 'react'
import { createPortal } from 'react-dom'
import { History, MessageSquare, Plus, Trash2, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { type SessionSummary } from './advisor-types'
import { date, iconAction } from './career'

export function AdvisorHistoryDrawer({
  open, onClose, sessions, activeSessionId,
  onSelectSession, onNewChat, onDeleteSession,
}: {
  open: boolean
  onClose: () => void
  sessions: SessionSummary[]
  activeSessionId: string | null
  onSelectSession: (id: string) => void
  onNewChat: () => void
  onDeleteSession: (id: string) => Promise<void>
}) {
  useEffect(() => {
    if (!open) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape' && !e.defaultPrevented) onClose()
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [open, onClose])

  if (!open || typeof document === 'undefined') return null

  return createPortal(
    <div className="fixed inset-0 z-[60] flex justify-end bg-foreground/25 backdrop-blur-[1px]" onClick={e => { if (e.target === e.currentTarget) onClose() }}>
      <aside aria-label="历史对话" className="flex h-full w-[min(92vw,380px)] flex-col border-l border-border bg-card shadow-2xl">
        <header className="flex items-center justify-between border-b border-border px-5 py-4">
          <div className="flex items-center gap-2 text-sm font-semibold text-foreground">
            <History size={16} className="text-primary" />
            历史对话
          </div>
          <div className="flex items-center gap-1.5">
            <Button size="sm" variant="ghost" className="h-7 px-2.5 text-xs text-primary" onClick={() => { onNewChat(); onClose() }}>
              <Plus size={13} />新对话
            </Button>
            <button type="button" className={iconAction} aria-label="关闭历史对话" onClick={onClose}>
              <X size={16} />
            </button>
          </div>
        </header>

        <div className="flex-1 overflow-y-auto p-3">
          {sessions.length > 0 ? (
            <div className="space-y-1">
              {sessions.map(s => (
                <div
                  key={s.id}
                  className={
                    'group flex items-center justify-between gap-2 rounded-xl px-3 py-2.5 transition-colors ' +
                    (activeSessionId === s.id ? 'bg-primary/10 text-primary' : 'hover:bg-muted/70 text-foreground')
                  }
                >
                  <button
                    type="button"
                    className="min-w-0 flex-1 text-left"
                    onClick={() => { onSelectSession(s.id); onClose() }}
                  >
                    <div className="privacy-mask truncate text-sm font-medium">{s.title}</div>
                    <div className="mt-0.5 text-[11px] tabular-nums text-muted-foreground">
                      {date(s.updatedAt)} · {s.messageCount} 条消息
                    </div>
                  </button>
                  <button
                    type="button"
                    aria-label="删除对话"
                    className={iconAction + ' h-7 w-7 opacity-60 hover:text-rose-600 hover:opacity-100'}
                    onClick={() => void onDeleteSession(s.id)}
                  >
                    <Trash2 size={13} />
                  </button>
                </div>
              ))}
            </div>
          ) : (
            <div className="flex flex-col items-center justify-center gap-2 py-16 text-center text-xs text-muted-foreground">
              <MessageSquare size={22} className="opacity-40" />
              <span>暂无历史对话记录</span>
            </div>
          )}
        </div>
      </aside>
    </div>,
    document.body
  )
}
