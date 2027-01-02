'use client'

import Link from 'next/link'
import { useEffect, useLayoutEffect, useMemo, useRef, useState } from 'react'
import { createPortal } from 'react-dom'
import {
  ArrowUpRight, Check, ChevronDown, Eye, Loader2, RefreshCw, Search, Sparkles,
} from 'lucide-react'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'

type ModelProviderItem = {
  id: string
  name: string
  primary?: boolean
  defaultModel?: string
  models: string[]
  supportsVision?: boolean
  visionModels?: string[]
}

type ModelPickerState = {
  followPrimary: boolean
  activeProviderId: string
  activeProviderName: string
  activeModel: string
  activeSupportsVision?: boolean
  providers: ModelProviderItem[]
}

type PopoverPos = {
  left: number
  top?: number
  bottom?: number
  width: number
}

const csrfHeaders = { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }

/**
 * 控制台底栏原地模型切换器：
 * 通过 Portal + 智能翻转定位防止在 1280×800 欢迎页被父容器裁切；
 * 点开直接列出已启用渠道与模型，支持现场拉取模型列表、搜索过滤、自定义模型名与一键跟随主力模型，
 * 全程不离开当前对话、不丢失草稿与已贴截图。
 */
export function AdvisorModelPicker({
  activeModelName,
  disabled = false,
  onModelChanged,
  onVisionSupportChange,
}: {
  activeModelName?: string
  disabled?: boolean
  onModelChanged?: (nextModel: string) => void
  onVisionSupportChange?: (supportsVision: boolean | null) => void
}) {
  const [open, setOpen] = useState(false)
  const [loading, setLoading] = useState(false)
  const [savingKey, setSavingKey] = useState('')
  const [refreshingPid, setRefreshingPid] = useState('')
  const [query, setQuery] = useState('')
  const [error, setError] = useState('')
  const [state, setState] = useState<ModelPickerState | null>(null)
  const [pos, setPos] = useState<PopoverPos | null>(null)
  const triggerRef = useRef<HTMLButtonElement>(null)
  const dialogRef = useRef<HTMLDivElement>(null)

  const updatePosition = () => {
    const el = triggerRef.current
    if (!el) return
    const rect = el.getBoundingClientRect()
    const width = Math.min(window.innerWidth - 16, 340)
    const left = Math.max(8, Math.min(rect.left, window.innerWidth - width - 8))
    const spaceAbove = rect.top - 12
    const spaceBelow = window.innerHeight - rect.bottom - 12
    const preferUp = spaceAbove >= 420 || spaceAbove >= spaceBelow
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
      if (triggerRef.current?.contains(target) || dialogRef.current?.contains(target)) return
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

  async function loadModels() {
    setLoading(true)
    setError('')
    try {
      const res = await fetch(`${API_BASE}/api/agent/models`, { cache: 'no-store' })
      if (!res.ok) throw new Error('读取模型列表失败')
      const data = (await res.json()) as ModelPickerState
      const nextState: ModelPickerState = {
        followPrimary: Boolean(data.followPrimary),
        activeProviderId: data.activeProviderId || '',
        activeProviderName: data.activeProviderName || '',
        activeModel: data.activeModel || activeModelName || '',
        activeSupportsVision: typeof data.activeSupportsVision === 'boolean' ? data.activeSupportsVision : undefined,
        providers: Array.isArray(data.providers) ? data.providers : [],
      }
      setState(nextState)
      if (typeof nextState.activeSupportsVision === 'boolean') {
        onVisionSupportChange?.(nextState.activeSupportsVision)
      }
    } catch (e) {
      setError((e as Error)?.message || '读取模型列表失败')
    } finally {
      setLoading(false)
    }
  }

  async function handleSelect(payload: { followPrimary?: boolean; providerId?: string; model?: string }, key: string) {
    if (savingKey) return
    setSavingKey(key)
    setError('')
    try {
      const res = await fetch(`${API_BASE}/api/agent/model`, {
        method: 'PUT',
        headers: csrfHeaders,
        body: JSON.stringify(payload),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok) throw new Error(data.message || '切换模型失败')
      const nextState: ModelPickerState = {
        followPrimary: Boolean(data.followPrimary),
        activeProviderId: data.activeProviderId || '',
        activeProviderName: data.activeProviderName || '',
        activeModel: data.activeModel || '',
        activeSupportsVision: typeof data.activeSupportsVision === 'boolean' ? data.activeSupportsVision : undefined,
        providers: Array.isArray(data.providers) ? data.providers : (state?.providers || []),
      }
      setState(nextState)
      if (nextState.activeModel) onModelChanged?.(nextState.activeModel)
      if (typeof nextState.activeSupportsVision === 'boolean') {
        onVisionSupportChange?.(nextState.activeSupportsVision)
      }
      setOpen(false)
      setQuery('')
    } catch (e) {
      setError((e as Error)?.message || '切换模型失败，请稍后重试')
    } finally {
      setSavingKey('')
    }
  }

  async function refreshProviderModels(providerId: string) {
    if (refreshingPid) return
    setRefreshingPid(providerId)
    setError('')
    try {
      const res = await fetch(`${API_BASE}/api/ai/routing/providers/models`, {
        method: 'POST',
        headers: csrfHeaders,
        body: JSON.stringify({ id: providerId, apiKeyAction: 'KEEP' }),
      })
      const data = await res.json().catch(() => ({}))
      if (!res.ok || data.success === false) {
        throw new Error(data.message || '拉取该渠道模型列表失败')
      }
      await loadModels()
    } catch (e) {
      setError((e as Error)?.message || '拉取模型列表失败')
    } finally {
      setRefreshingPid('')
    }
  }

  const totalModelCount = useMemo(
    () => (state?.providers || []).reduce((sum, p) => sum + p.models.length, 0),
    [state]
  )

  const filteredProviders = useMemo(() => {
    const q = query.trim().toLowerCase()
    const list = state?.providers || []
    if (!q) return list
    return list
      .map(p => {
        const providerMatch = p.name.toLowerCase().includes(q)
        const matchedModels = providerMatch
          ? p.models
          : p.models.filter(m => m.toLowerCase().includes(q))
        return { ...p, models: matchedModels }
      })
      .filter(p => p.models.length > 0)
  }, [state, query])

  const trimmedQuery = query.trim()
  const exactMatchExists = useMemo(() => {
    if (!trimmedQuery) return true
    const lower = trimmedQuery.toLowerCase()
    return (state?.providers || []).some(p => p.models.some(m => m.toLowerCase() === lower))
  }, [state, trimmedQuery])

  const targetProviderForCustom = useMemo(() => {
    if (!state?.providers.length) return null
    return state.providers.find(p => p.id === state.activeProviderId)
      || state.providers.find(p => p.primary)
      || state.providers[0]
  }, [state])

  const displayLabel = state?.activeModel || activeModelName || 'AI 模型已就绪'

  return (
    <div className="relative">
      <button
        ref={triggerRef}
        type="button"
        disabled={disabled}
        aria-haspopup="dialog"
        aria-expanded={open}
        aria-label={`切换参谋模型（当前：${displayLabel}）`}
        title="点击原地切换参谋所用模型"
        onClick={() => {
          const next = !open
          setOpen(next)
          if (next) void loadModels()
        }}
        className="inline-flex h-8 max-w-[230px] items-center gap-1.5 rounded-full border border-border/80 bg-card px-3 text-[11.5px] font-medium text-foreground/85 transition-colors hover:border-primary/40 hover:bg-primary/[0.05] hover:text-primary disabled:opacity-45 cursor-pointer"
      >
        <span className="h-1.5 w-1.5 shrink-0 rounded-full bg-emerald-500" />
        <span className="truncate">{displayLabel}</span>
        <ChevronDown
          size={12}
          className={`shrink-0 text-muted-foreground transition-transform duration-150 ${open ? 'rotate-180 text-primary' : ''}`}
        />
      </button>

      {open && pos && typeof document !== 'undefined' && createPortal(
        <div
          ref={dialogRef}
          role="dialog"
          aria-label="选择择栖参谋模型"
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
          <div className="flex items-center justify-between gap-2 border-b border-border/75 bg-muted/30 px-3.5 py-2.5">
            <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
              <Sparkles size={13} className="text-primary" />
              <span>切换参谋模型</span>
            </div>
            <span className="text-[10.5px] text-muted-foreground">仅影响择栖参谋</span>
          </div>

          <div className="border-b border-border/60 px-3 py-2">
            <div className="relative">
              <Search size={13} className="pointer-events-none absolute left-2.5 top-2 text-muted-foreground" />
              <input
                type="search"
                value={query}
                onChange={e => setQuery(e.target.value)}
                onKeyDown={e => {
                  if (e.key === 'Enter' && trimmedQuery && !exactMatchExists && targetProviderForCustom) {
                    e.preventDefault()
                    void handleSelect({ providerId: targetProviderForCustom.id, model: trimmedQuery }, `custom:${trimmedQuery}`)
                  }
                }}
                placeholder={totalModelCount > 4 ? '搜索或输入任意模型名回车切换…' : '筛选或输入自定义模型名回车切换…'}
                className="w-full rounded-lg border border-border/70 bg-background/60 py-1.5 pl-8 pr-2.5 text-xs text-foreground outline-none focus:border-primary/50"
              />
            </div>
          </div>

          {error && (
            <div role="alert" className="border-b border-amber-500/25 bg-amber-500/[0.06] px-3.5 py-2 text-[11.5px] text-amber-800 dark:text-amber-300">
              {error}
            </div>
          )}

          <div className="max-h-[280px] overflow-y-auto p-1.5">
            {loading && !state ? (
              <div className="flex items-center justify-center gap-2 py-8 text-xs text-muted-foreground">
                <Loader2 size={14} className="animate-spin" />正在读取已配置模型…
              </div>
            ) : !state?.providers.length ? (
              <div className="px-3 py-6 text-center text-xs text-muted-foreground">
                暂未在模型池中启用渠道，请先前往下方「管理模型与接入配置」添加。
              </div>
            ) : (
              <div className="space-y-1.5">
                {!trimmedQuery && (
                  <button
                    type="button"
                    disabled={Boolean(savingKey)}
                    onClick={() => void handleSelect({ followPrimary: true }, 'follow-primary')}
                    className={`flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-2 text-left text-xs transition-colors cursor-pointer ${
                      state.followPrimary
                        ? 'bg-primary/10 text-primary font-medium'
                        : 'text-foreground/85 hover:bg-muted/70'
                    }`}
                  >
                    <div className="min-w-0">
                      <div className="truncate">跟随默认主力模型</div>
                      <div className="text-[10.5px] text-muted-foreground">
                        随「模型与服务」主力配置自动同步
                      </div>
                    </div>
                    {savingKey === 'follow-primary' ? (
                      <Loader2 size={13} className="shrink-0 animate-spin" />
                    ) : state.followPrimary ? (
                      <Check size={14} className="shrink-0 text-primary" />
                    ) : null}
                  </button>
                )}

                {filteredProviders.map(provider => (
                  <div key={provider.id} className="space-y-0.5 pt-1">
                    <div className="flex items-center justify-between gap-2 px-2.5 py-1">
                      <div className="flex min-w-0 items-center gap-1.5 text-[11px] font-medium text-muted-foreground">
                        <span className="privacy-mask truncate">{provider.name}</span>
                        {provider.primary && (
                          <span className="shrink-0 rounded bg-muted px-1.5 py-0.2 text-[10px]">主力</span>
                        )}
                        {provider.supportsVision && !(provider.visionModels && provider.visionModels.length > 0 && provider.visionModels.length < provider.models.length) && (
                          <span className="inline-flex shrink-0 items-center gap-0.5 rounded bg-primary/10 px-1.5 py-0.2 text-[10px] text-primary">
                            <Eye size={9.5} />识图
                          </span>
                        )}
                      </div>
                      <button
                        type="button"
                        disabled={Boolean(refreshingPid)}
                        title="从该渠道拉取最新可用模型列表"
                        onClick={() => void refreshProviderModels(provider.id)}
                        className="inline-flex shrink-0 items-center gap-1 rounded-md px-1.5 py-0.5 text-[10.5px] text-muted-foreground transition-colors hover:bg-muted hover:text-foreground disabled:opacity-45 cursor-pointer"
                      >
                        <RefreshCw size={10.5} className={refreshingPid === provider.id ? 'animate-spin' : ''} />
                        <span>拉取列表</span>
                      </button>
                    </div>

                    {provider.models.map(model => {
                      const key = `${provider.id}::${model}`
                      const isCurrent = !state.followPrimary
                        && state.activeProviderId === provider.id
                        && state.activeModel === model
                      const isDefaultOfProvider = model === provider.defaultModel
                      const showPerModelVision = Boolean(
                        provider.visionModels && provider.visionModels.includes(model)
                        && provider.visionModels.length < provider.models.length
                      )
                      return (
                        <button
                          key={key}
                          type="button"
                          disabled={Boolean(savingKey)}
                          onClick={() => void handleSelect({ providerId: provider.id, model }, key)}
                          className={`flex w-full items-center justify-between gap-2 rounded-xl px-2.5 py-1.5 text-left text-xs transition-colors cursor-pointer ${
                            isCurrent
                              ? 'bg-primary/10 text-primary font-medium'
                              : 'text-foreground hover:bg-muted/70'
                          }`}
                        >
                          <span className="min-w-0 flex-1 truncate">{model}</span>
                          <div className="flex shrink-0 items-center gap-1.5">
                            {showPerModelVision && (
                              <span className="inline-flex items-center gap-0.5 rounded bg-primary/10 px-1.5 py-0.2 text-[10px] text-primary">
                                <Eye size={9.5} />识图
                              </span>
                            )}
                            {isDefaultOfProvider && (
                              <span className="rounded bg-muted/90 px-1.5 py-0.2 text-[10px] text-muted-foreground">默认</span>
                            )}
                            {savingKey === key ? (
                              <Loader2 size={12.5} className="animate-spin text-primary" />
                            ) : isCurrent ? (
                              <Check size={13.5} className="text-primary" />
                            ) : null}
                          </div>
                        </button>
                      )
                    })}
                  </div>
                ))}

                {trimmedQuery && !exactMatchExists && targetProviderForCustom && (
                  <button
                    type="button"
                    disabled={Boolean(savingKey)}
                    onClick={() => void handleSelect({ providerId: targetProviderForCustom.id, model: trimmedQuery }, `custom:${trimmedQuery}`)}
                    className="flex w-full items-center justify-between gap-2 rounded-xl border border-dashed border-primary/35 bg-primary/[0.04] px-2.5 py-2 text-left text-xs text-primary transition-colors hover:bg-primary/10 cursor-pointer"
                  >
                    <span className="truncate">
                      在「<span className="privacy-mask">{targetProviderForCustom.name}</span>」使用自定义模型：<strong>{trimmedQuery}</strong>
                    </span>
                    {savingKey === `custom:${trimmedQuery}` && <Loader2 size={12.5} className="shrink-0 animate-spin" />}
                  </button>
                )}
              </div>
            )}
          </div>

          <div className="flex items-center justify-between border-t border-border/70 bg-muted/20 px-3.5 py-2 text-[11px]">
            <Link
              href="/env-config?tab=ai"
              prefetch={false}
              className="inline-flex items-center gap-1 font-medium text-primary hover:underline"
            >
              管理模型与接入配置 <ArrowUpRight size={11.5} />
            </Link>
            <Link
              href="/env-config?tab=ai-policy"
              prefetch={false}
              className="text-muted-foreground hover:text-foreground hover:underline"
            >
              预算设置
            </Link>
          </div>
        </div>,
        document.body
      )}
    </div>
  )
}
