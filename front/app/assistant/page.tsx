'use client'

import { useCallback, useEffect, useRef, useState } from 'react'
import { BookUser, History, Plus, Sparkles } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { InfoTip } from '@/components/ui/tooltip'
import {
  FLOATING_SECONDARY_BTN_CLASS,
  FloatingTabBar,
  FloatingTopBar,
  floatingTabButtonClass,
} from '@/app/components/FloatingTopBar'
import { AdvisorChatCore } from './AdvisorChatCore'
import { AdvisorHistoryDrawer } from './AdvisorHistoryDrawer'
import { useAdvisorSession } from './AdvisorSessionProvider'
import { ProfileWorkspace } from './ProfileDrawer'

export default function AdvisorPage() {
  const {
    brief,
    sessionId,
    messages,
    streaming,
    loadWorkbench,
    openSession,
    deleteSession,
    startNewChat,
    closeDrawer,
  } = useAdvisorSession()

  const [activeTab, setActiveTab] = useState<'chat' | 'profile'>('chat')
  const [historyOpen, setHistoryOpen] = useState(false)
  const [scrollAutoTrigger, setScrollAutoTrigger] = useState<string | null>(null)
  const consumedUrlSessionRef = useRef<string | null>(null)

  const clearUrlSessionParam = useCallback(() => {
    try {
      const url = new URL(window.location.href)
      if (url.searchParams.has('sessionId')) {
        url.searchParams.delete('sessionId')
        window.history.replaceState(null, '', url.pathname + url.search)
      }
    } catch {}
  }, [])

  const switchTab = useCallback((next: 'chat' | 'profile') => {
    setActiveTab(next)
    try {
      const url = new URL(window.location.href)
      if (next === 'profile') {
        url.searchParams.set('view', 'profile')
        url.searchParams.delete('tab')
      } else {
        url.searchParams.delete('view')
        url.searchParams.delete('tab')
      }
      window.history.replaceState(null, '', url.pathname + url.search)
    } catch {}
  }, [])

  useEffect(() => {
    closeDrawer()
    const syncFromLocation = () => {
      const params = new URLSearchParams(window.location.search)
      if (params.get('tab') === 'memory' || params.get('view') === 'profile') {
        setActiveTab('profile')
      }
      const sid = params.get('sessionId')
      if (sid && sid !== consumedUrlSessionRef.current) {
        consumedUrlSessionRef.current = sid
        void openSession(sid).then(ok => {
          if (ok) {
            setScrollAutoTrigger(sid)
            setActiveTab('chat')
          }
        })
      }
    }
    syncFromLocation()
    window.addEventListener('popstate', syncFromLocation)
    void loadWorkbench()
    return () => window.removeEventListener('popstate', syncFromLocation)
  }, [closeDrawer, loadWorkbench, openSession])

  const inConversation = messages.length > 0 || streaming

  return (
    <div className="flex min-h-0 flex-1 flex-col gap-3.5">
      <FloatingTopBar
        className="shrink-0"
        left={
          <>
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-primary/12 dark:bg-primary/20 text-primary shadow-xs shrink-0">
              <Sparkles className="h-[18px] w-[18px]" />
            </div>
            <div className="flex items-center gap-1.5 min-w-0">
              <h1 className="text-[17px] font-bold tracking-tight text-slate-900 dark:text-slate-100 leading-tight whitespace-nowrap">
                择栖参谋
              </h1>
              <InfoTip
                maxWidth={340}
                content="基于你的本机简历、补充经历与本地岗位库提供挑岗、改简历与面试准备；所有个人资料仅存本机，外发前自动脱敏。如需隐藏对话入口或调整每日预算阈值，可前往「设置 → AI 策略」。"
              />
            </div>
          </>
        }
        center={
          <FloatingTabBar ariaLabel="择栖参谋视图切换">
            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'chat'}
              onClick={() => switchTab('chat')}
              className={floatingTabButtonClass(activeTab === 'chat', 'primary')}
            >
              <Sparkles className="h-3.5 w-3.5 shrink-0" />
              <span>参谋对话</span>
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'profile'}
              onClick={() => switchTab('profile')}
              className={floatingTabButtonClass(activeTab === 'profile', 'primary')}
            >
              <BookUser className="h-3.5 w-3.5 shrink-0" />
              <span>我的资料</span>
              {(brief?.activeMemoryCount ?? 0) > 0 && (
                <span
                  className={`rounded-full px-1.5 py-0.2 text-[10.5px] font-bold tabular-nums ${
                    activeTab === 'profile'
                      ? 'bg-primary/15 text-primary'
                      : 'bg-slate-200/70 dark:bg-white/10 text-muted-foreground'
                  }`}
                >
                  {brief!.activeMemoryCount}
                </span>
              )}
            </button>
          </FloatingTabBar>
        }
        right={
          activeTab === 'chat' ? (
            <>
              {inConversation && (
                <Button
                  type="button"
                  size="sm"
                  variant="outline"
                  onClick={() => {
                    clearUrlSessionParam()
                    startNewChat(false)
                    setActiveTab('chat')
                  }}
                  className={`h-9 px-3 text-xs gap-1.5 ${FLOATING_SECONDARY_BTN_CLASS}`}
                >
                  <Plus className="h-3.5 w-3.5 text-primary" />
                  <span>新对话</span>
                </Button>
              )}
              <Button
                type="button"
                size="sm"
                variant="outline"
                aria-label="历史对话"
                onClick={() => setHistoryOpen(true)}
                className={`h-9 px-3 text-xs gap-1.5 ${FLOATING_SECONDARY_BTN_CLASS}`}
              >
                <History className="h-3.5 w-3.5 text-muted-foreground" />
                <span>历史对话</span>
                {(brief?.recentSessions?.length ?? 0) > 0 && (
                  <span className="text-[11px] tabular-nums text-muted-foreground">{brief!.recentSessions.length}</span>
                )}
              </Button>
            </>
          ) : (
            <span className="hidden xl:block h-9 w-[96px]" aria-hidden="true" />
          )
        }
      />

      {activeTab === 'chat' ? (
        <AdvisorChatCore
          mode="full"
          onOpenProfile={() => switchTab('profile')}
          scrollAutoTrigger={scrollAutoTrigger}
        />
      ) : (
        <ProfileWorkspace onDataMutated={() => void loadWorkbench()} />
      )}

      <AdvisorHistoryDrawer
        open={historyOpen}
        onClose={() => setHistoryOpen(false)}
        sessions={brief?.recentSessions || []}
        activeSessionId={sessionId}
        onSelectSession={id => {
          clearUrlSessionParam()
          void openSession(id).then(ok => {
            if (ok) {
              setScrollAutoTrigger(id + ':' + Date.now())
              setActiveTab('chat')
            }
          })
        }}
        onNewChat={() => {
          clearUrlSessionParam()
          startNewChat(false)
          setActiveTab('chat')
        }}
        onDeleteSession={deleteSession}
      />
    </div>
  )
}
