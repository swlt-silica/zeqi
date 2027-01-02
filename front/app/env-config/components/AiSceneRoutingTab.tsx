'use client'

import { useEffect, useState } from 'react'
import {
  AlertTriangle,
  Brain,
  CheckCircle2,
  FileText,
  Globe,
  Image as ImageIcon,
  Loader2,
  Save,
  Scale,
  ShieldAlert,
  Sparkles,
  Zap,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Input } from '@/components/ui/input'
import { Select } from '@/components/ui/select'
import { API_BASE } from '@/lib/api'
import type { FallbackMode, ProviderSummary, SceneRouteItem } from './ai-routing-types'

interface AiSceneRoutingTabProps {
  providers: ProviderSummary[]
  routes: SceneRouteItem[]
  onSaved: (nextRoutes: SceneRouteItem[]) => void
}

type DraftRoute = {
  sceneKey: string
  displayName: string
  description: string
  providerId: string
  modelOverride: string
  reasoningEffortOverride: string
  fallbackMode: FallbackMode
  fallbackProviderId: string
  fallbackModelOverride: string
}

function sceneIcon(sceneKey: string) {
  switch (sceneKey) {
    case 'DEEP_ANALYSIS':
      return <Brain className="h-4 w-4 text-violet-600 dark:text-violet-400" />
    case 'WEB_SEARCH':
      return <Globe className="h-4 w-4 text-sky-600 dark:text-sky-400" />
    case 'RESUME_OPTIMIZE':
      return <FileText className="h-4 w-4 text-teal-600 dark:text-teal-400" />
    case 'QUICK_ASSIST':
      return <Zap className="h-4 w-4 text-amber-600 dark:text-amber-400" />
    case 'OFFER_DECISION':
      return <Scale className="h-4 w-4 text-emerald-600 dark:text-emerald-400" />
    case 'VISION_EXTRACT':
      return <ImageIcon className="h-4 w-4 text-indigo-600 dark:text-indigo-400" />
    case 'AGENT_CHAT':
      return <Sparkles className="h-4 w-4 text-primary" />
    default:
      return <Brain className="h-4 w-4 text-primary" />
  }
}

function toDrafts(routes: SceneRouteItem[]): DraftRoute[] {
  return routes.map((r) => ({
    sceneKey: r.sceneKey,
    displayName: r.displayName,
    description: r.description,
    providerId: r.providerId || '',
    modelOverride: r.modelOverride || '',
    reasoningEffortOverride: r.reasoningEffortOverride || '',
    fallbackMode: (r.fallbackMode || 'OFF') as FallbackMode,
    fallbackProviderId: r.fallbackProviderId || '',
    fallbackModelOverride: r.fallbackModelOverride || '',
  }))
}

export default function AiSceneRoutingTab({ providers, routes, onSaved }: AiSceneRoutingTabProps) {
  const [drafts, setDrafts] = useState<DraftRoute[]>(() => toDrafts(routes))
  const [saving, setSaving] = useState(false)
  const [feedback, setFeedback] = useState<{ ok: boolean; text: string; warnings?: string[] } | null>(null)

  useEffect(() => {
    setDrafts(toDrafts(routes))
  }, [routes])

  const primaryProvider = providers.find((p) => p.primary) ?? providers[0] ?? null
  const fallbackPoolCount = providers.filter((p) => p.enabled && p.allowAsFallback).length

  const updateDraft = (idx: number, patch: Partial<DraftRoute>) => {
    setDrafts((prev) => prev.map((item, i) => (i === idx ? { ...item, ...patch } : item)))
    setFeedback(null)
  }

  const handleSave = async () => {
    setSaving(true)
    setFeedback(null)
    try {
      const res = await fetch(`${API_BASE}/api/ai/routing/routes`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          routes: drafts.map((d) => ({
            sceneKey: d.sceneKey,
            providerId: d.providerId || null,
            modelOverride: d.modelOverride.trim() || null,
            reasoningEffortOverride: d.reasoningEffortOverride || null,
            fallbackMode: d.fallbackMode,
            fallbackProviderId: d.fallbackMode === 'SPECIFIC' ? (d.fallbackProviderId || null) : null,
            fallbackModelOverride: d.fallbackMode === 'SPECIFIC' ? (d.fallbackModelOverride.trim() || null) : null,
          })),
        }),
      })
      const data = await res.json().catch(() => ({}))
      if (res.ok && data.success) {
        if (Array.isArray(data.routes)) {
          onSaved(data.routes as SceneRouteItem[])
        }
        setFeedback({
          ok: true,
          text: data.message || '分场景模型分工已保存',
          warnings: Array.isArray(data.warnings) ? data.warnings : [],
        })
      } else {
        setFeedback({ ok: false, text: data.message || '保存分场景分工失败' })
      }
    } catch {
      setFeedback({ ok: false, text: '无法连接后端服务，保存失败' })
    } finally {
      setSaving(false)
    }
  }

  return (
    <div className="space-y-3">
      <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-slate-200/80 dark:border-white/10 bg-slate-50/70 dark:bg-white/[0.03] px-3.5 py-2.5 text-xs text-muted-foreground">
        <span>
          各项功能默认共用你的主力模型；你也可以按用途自由搭配（例如用 DeepSeek 做深度研判，用通义千问做联网背调，同一账号下把截图识图切换为 <code className="font-mono text-foreground">qwen-vl-max</code>）。
        </span>
        <span className="shrink-0 font-medium text-foreground/80">
          已启用自动备用：{fallbackPoolCount} 个渠道
        </span>
      </div>

      <div className="space-y-2.5">
        {drafts.map((d, idx) => {
          const effectiveProvider = (d.providerId ? providers.find((p) => p.id === d.providerId) : primaryProvider) ?? null
          const cachedModels = effectiveProvider?.cachedModels ?? []
          const fbProvider = d.fallbackProviderId ? providers.find((p) => p.id === d.fallbackProviderId) : null
          const fbModels = fbProvider?.cachedModels ?? []

          return (
            <div
              key={d.sceneKey}
              className="rounded-xl border border-slate-200/90 dark:border-white/10 bg-white dark:bg-white/[0.02] p-3.5 space-y-2.5"
            >
              <div className="grid grid-cols-1 lg:grid-cols-12 gap-2.5 items-center">
                {/* 场景标题与图标 */}
                <div className="lg:col-span-4 flex items-start gap-2.5 min-w-0">
                  <div className="mt-0.5 flex h-8 w-8 shrink-0 items-center justify-center rounded-lg bg-slate-100/90 dark:bg-white/[0.06]">
                    {sceneIcon(d.sceneKey)}
                  </div>
                  <div className="min-w-0">
                    <div className="text-xs font-semibold text-foreground">{d.displayName}</div>
                    <p className="text-[11px] leading-relaxed text-muted-foreground">{d.description}</p>
                  </div>
                </div>

                {/* 目标渠道选择 */}
                <div className="lg:col-span-3 space-y-1">
                  <label className="text-[11px] text-muted-foreground">目标渠道</label>
                  <Select
                    aria-label={`${d.displayName} 目标渠道`}
                    value={d.providerId}
                    onChange={(e) => updateDraft(idx, { providerId: e.target.value, modelOverride: '' })}
                    className="h-8 text-xs"
                  >
                    <option value="">
                      跟随默认主力{primaryProvider ? `（${primaryProvider.name}）` : ''}
                    </option>
                    {providers.map((p) => (
                      <option key={p.id} value={p.id}>
                        {p.name}{p.enabled ? '' : '（已停用）'}
                      </option>
                    ))}
                  </Select>
                </div>

                {/* 同卡模型覆盖（可下拉选缓存模型或直接手输） */}
                <div className="lg:col-span-3 space-y-1">
                  <label className="text-[11px] text-muted-foreground">模型微调（留空用默认）</label>
                  <Input
                    list={`models-${d.sceneKey}`}
                    value={d.modelOverride}
                    onChange={(e) => updateDraft(idx, { modelOverride: e.target.value })}
                    placeholder={effectiveProvider ? `默认：${effectiveProvider.defaultModel}` : '默认模型'}
                    className="h-8 text-xs font-mono"
                  />
                  {cachedModels.length > 0 && (
                    <datalist id={`models-${d.sceneKey}`}>
                      {cachedModels.map((m) => (
                        <option key={m} value={m} />
                      ))}
                    </datalist>
                  )}
                </div>

                {/* 故障自动切备用 */}
                <div className="lg:col-span-2 space-y-1">
                  <label className="text-[11px] text-muted-foreground">遇故障自动切换备用</label>
                  <Select
                    aria-label={`${d.displayName} 遇故障自动切换备用`}
                    value={d.fallbackMode}
                    onChange={(e) => updateDraft(idx, {
                      fallbackMode: e.target.value as FallbackMode,
                      fallbackProviderId: e.target.value === 'SPECIFIC' ? d.fallbackProviderId : '',
                      fallbackModelOverride: e.target.value === 'SPECIFIC' ? d.fallbackModelOverride : '',
                    })}
                    className="h-8 text-xs"
                  >
                    <option value="OFF">不切换</option>
                    <option value="POOL_AUTO">自动切可用备用</option>
                    <option value="SPECIFIC">指定备用模型</option>
                  </Select>
                </div>
              </div>

              {/* 扩展行：思考强度覆盖 + 指定备用卡选择 */}
              <div className="flex flex-wrap items-center gap-2.5 pt-2 border-t border-slate-100 dark:border-white/[0.06] text-xs">
                <div className="flex items-center gap-1.5">
                  <span className="text-[11px] text-muted-foreground whitespace-nowrap">思考强度覆盖：</span>
                  <Select
                    aria-label={`${d.displayName} 思考强度覆盖`}
                    value={d.reasoningEffortOverride}
                    onChange={(e) => updateDraft(idx, { reasoningEffortOverride: e.target.value })}
                    className="h-7 w-36 text-[11px]"
                  >
                    <option value="">继承渠道默认</option>
                    <option value="auto">auto（模型默认）</option>
                    <option value="none">none（关闭思考）</option>
                    <option value="minimal">minimal（极简思考）</option>
                    <option value="low">low（快速/省额）</option>
                    <option value="medium">medium（均衡）</option>
                    <option value="high">high（深度推理）</option>
                    <option value="xhigh">xhigh（极高）</option>
                  </Select>
                </div>

                {d.fallbackMode === 'SPECIFIC' && (
                  <div className="flex flex-wrap items-center gap-2 flex-1 min-w-[240px]">
                    <span className="inline-flex items-center gap-1 text-[11px] text-amber-700 dark:text-amber-300 whitespace-nowrap">
                      <ShieldAlert className="h-3.5 w-3.5" />
                      备用渠道：
                    </span>
                    <Select
                      aria-label={`${d.displayName} 指定备用渠道`}
                      value={d.fallbackProviderId}
                      onChange={(e) => updateDraft(idx, { fallbackProviderId: e.target.value, fallbackModelOverride: '' })}
                      className="h-7 w-44 text-[11px]"
                    >
                      <option value="">请选择备用渠道</option>
                      {providers.map((p) => (
                        <option key={p.id} value={p.id}>
                          {p.name}{p.enabled ? '' : '（已停用）'}
                        </option>
                      ))}
                    </Select>
                    <Input
                      list={`fb-models-${d.sceneKey}`}
                      value={d.fallbackModelOverride}
                      onChange={(e) => updateDraft(idx, { fallbackModelOverride: e.target.value })}
                      placeholder={fbProvider ? `默认：${fbProvider.defaultModel}` : '可选覆盖备用模型'}
                      className="h-7 w-44 text-[11px] font-mono"
                    />
                    {fbModels.length > 0 && (
                      <datalist id={`fb-models-${d.sceneKey}`}>
                        {fbModels.map((m) => (
                          <option key={m} value={m} />
                        ))}
                      </datalist>
                    )}
                  </div>
                )}

                {d.fallbackMode === 'POOL_AUTO' && fallbackPoolCount === 0 && (
                  <span className="inline-flex items-center gap-1 text-[11px] text-amber-700 dark:text-amber-300">
                    <AlertTriangle className="h-3.5 w-3.5" />
                    当前池内尚无勾选「允许自动兜底」的备选卡，请在上方模型卡片中勾选
                  </span>
                )}
              </div>
            </div>
          )
        })}
      </div>

      {feedback && (
        <div
          className={`rounded-xl border px-3.5 py-2.5 text-xs space-y-1 ${
            feedback.ok
              ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-200'
              : 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-300'
          }`}
        >
          <div className="flex items-center gap-1.5 font-medium">
            {feedback.ok ? <CheckCircle2 className="h-3.5 w-3.5 shrink-0" /> : <AlertTriangle className="h-3.5 w-3.5 shrink-0" />}
            <span>{feedback.text}</span>
          </div>
          {feedback.warnings && feedback.warnings.length > 0 && (
            <ul className="list-disc pl-5 text-[11px] opacity-90 space-y-0.5">
              {feedback.warnings.map((w, i) => (
                <li key={i}>{w}</li>
              ))}
            </ul>
          )}
        </div>
      )}

      <div className="flex items-center justify-end pt-1">
        <Button
          type="button"
          size="sm"
          disabled={saving || providers.length === 0}
          onClick={() => void handleSave()}
          className="h-8 rounded-full px-4 text-xs"
        >
          {saving ? <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" /> : <Save className="mr-1.5 h-3.5 w-3.5" />}
          保存模型分配
        </Button>
      </div>
    </div>
  )
}
