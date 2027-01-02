'use client'

import { useEffect } from 'react'
import { createPortal } from 'react-dom'
import { usePathname } from 'next/navigation'
import { ArrowUpRight, Plus, Sparkles, X } from 'lucide-react'
import { AdvisorChatCore } from './AdvisorChatCore'
import { useAdvisorSession } from './AdvisorSessionProvider'

/**
 * 全站右侧择栖参谋抽屉：
 * - 不挂常驻悬浮耳签，仅通过业务页原生「问参谋」入口或全局 Alt + K 呼出；
 * - 与 /assistant 完整页共享同一会话状态，点击「在完整页继续」无缝接续对话、草稿与附件。
 */
export function AdvisorGlobalDrawer() {
  const pathname = usePathname()
  const {
    advisorEnabled,
    drawerOpen,
    closeDrawer,
    continueInFullPage,
    startNewChat,
    activeScopeKey,
    messages,
    streaming,
  } = useAdvisorSession()

  useEffect(() => {
    if (!drawerOpen) return
    const onKeyDown = (e: KeyboardEvent) => {
      if (e.key === 'Escape') {
        if (e.defaultPrevented) return
        e.preventDefault()
        closeDrawer()
      }
    }
    window.addEventListener('keydown', onKeyDown)
    return () => window.removeEventListener('keydown', onKeyDown)
  }, [drawerOpen, closeDrawer])

  if (typeof document === 'undefined' || !drawerOpen || !advisorEnabled || pathname === '/assistant') {
    return null
  }

  return createPortal(
    <div
      className="fixed inset-0 z-[9980] flex justify-end bg-black/30 backdrop-blur-[1px]"
      role="dialog"
      aria-modal="true"
      aria-label="择栖参谋快捷抽屉"
      onMouseDown={e => {
        if (e.target === e.currentTarget) closeDrawer()
      }}
    >
      <div className="relative flex h-full w-full max-w-[500px] flex-col border-l border-border bg-card shadow-2xl animate-in slide-in-from-right duration-200">
        <header className="flex shrink-0 items-center justify-between gap-2 border-b border-border/80 bg-muted/25 px-4 py-3">
          <div className="flex items-center gap-2 min-w-0">
            <span className="flex h-7 w-7 shrink-0 items-center justify-center rounded-lg bg-primary/12 text-primary">
              <Sparkles size={14} />
            </span>
            <span className="text-sm font-semibold text-foreground truncate">择栖参谋</span>
            <kbd className="hidden sm:inline-flex items-center rounded border border-border/80 bg-card px-1.5 py-0.2 text-[10px] font-medium text-muted-foreground">
              Alt+K
            </kbd>
          </div>
          <div className="flex items-center gap-1.5">
            {(messages.length > 0 || streaming) && (
              <button
                type="button"
                onClick={() => startNewChat(Boolean(activeScopeKey))}
                className="inline-flex h-7 items-center gap-1 rounded-lg border border-border bg-card px-2 text-xs text-muted-foreground hover:border-primary/40 hover:text-foreground transition-colors cursor-pointer"
              >
                <Plus size={12} />
                <span>新话题</span>
              </button>
            )}
            <button
              type="button"
              onClick={() => continueInFullPage()}
              className="inline-flex h-7 items-center gap-1 rounded-lg border border-border bg-card px-2 text-xs text-muted-foreground hover:border-primary/40 hover:text-primary transition-colors cursor-pointer"
            >
              <span>在完整页继续</span>
              <ArrowUpRight size={12} />
            </button>
            <button
              type="button"
              aria-label="关闭参谋抽屉"
              onClick={closeDrawer}
              className="inline-flex h-7 w-7 items-center justify-center rounded-lg text-muted-foreground hover:bg-muted hover:text-foreground cursor-pointer"
            >
              <X size={15} />
            </button>
          </div>
        </header>

        <AdvisorChatCore mode="embedded" allowClearContext />
      </div>
    </div>,
    document.body
  )
}
