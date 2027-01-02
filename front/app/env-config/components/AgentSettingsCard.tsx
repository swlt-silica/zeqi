'use client'

import { useEffect, useState } from 'react'
import Link from 'next/link'
import { ArrowUpRight, CheckCircle2, Loader2, Sparkles } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Input } from '@/components/ui/input'
import { Label } from '@/components/ui/label'
import { Switch } from '@/components/ui/switch'
import { InfoTip } from '@/components/ui/tooltip'
import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'
import { notifyAgentEnabledChanged } from '@/lib/agent-events'

const csrfHeaders = { 'Content-Type': 'application/json', [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE }
const BUDGET_PRESETS = [
  { label: '不限 (0)', value: 0 },
  { label: '10 万', value: 100_000 },
  { label: '20 万（默认）', value: 200_000 },
  { label: '50 万', value: 500_000 },
] as const

/**
 * 方案 B1：统一收口「择栖参谋」的 AI 对话总开关与每日 Token 预算至「设置 → AI 策略」，
 * 与深度研判策略、自动打招呼开关同屏管理，让参谋对话页保持纯粹清爽。
 */
export default function AgentSettingsCard() {
  const [loading, setLoading] = useState(true)
  const [aiConfigured, setAiConfigured] = useState(false)
  const [activeModelName, setActiveModelName] = useState('')
  const [agentEnabled, setAgentEnabled] = useState(false)
  const [dailyBudget, setDailyBudget] = useState(200_000)
  const [budgetDraft, setBudgetDraft] = useState('200000')
  const [todayTokens, setTodayTokens] = useState(0)
  const [savingSwitch, setSavingSwitch] = useState(false)
  const [savingBudget, setSavingBudget] = useState(false)
  const [feedback, setFeedback] = useState<{ ok: boolean; text: string } | null>(null)

  useEffect(() => {
    let cancelled = false
    const load = async () => {
      try {
        setLoading(true)
        const res = await fetch(`${API_BASE}/api/agent/workbench`, { cache: 'no-store' })
        if (!res.ok) throw new Error()
        const data = await res.json()
        if (cancelled) return
        setAiConfigured(Boolean(data.aiConfigured))
        setActiveModelName(typeof data.activeModelName === 'string' ? data.activeModelName : '')
        setAgentEnabled(Boolean(data.agentEnabled))
        const budget = Number(data.dailyTokenBudget ?? 200_000)
        setDailyBudget(Number.isFinite(budget) && budget >= 0 ? budget : 200_000)
        setBudgetDraft(String(Number.isFinite(budget) && budget >= 0 ? budget : 200_000))
        setTodayTokens(Number(data.todayAgentTokens ?? 0))
      } catch {
        if (!cancelled) setFeedback({ ok: false, text: '读取择栖参谋设置失败，请确认本机服务运行正常。' })
      } finally {
        if (!cancelled) setLoading(false)
      }
    }
    void load()
    return () => { cancelled = true }
  }, [])

  async function toggleAgentEnabled(next: boolean) {
    if (savingSwitch) return
    setSavingSwitch(true)
    setFeedback(null)
    try {
      const res = await fetch(`${API_BASE}/api/agent/settings`, {
        method: 'PUT',
        headers: csrfHeaders,
        body: JSON.stringify({ agentEnabled: next }),
      })
      if (!res.ok) throw new Error()
      const data = await res.json().catch(() => ({}))
      const resolved = Boolean(data.agentEnabled ?? next)
      setAgentEnabled(resolved)
      notifyAgentEnabledChanged(resolved)
      setFeedback({ ok: true, text: resolved ? '已开启择栖参谋，左侧导航栏已恢复「择栖参谋」入口' : '已关闭择栖参谋对话（左侧导航保留「职业资料」入口），且绝不外发模型请求' })
    } catch {
      setFeedback({ ok: false, text: '保存参谋对话开关失败，请稍后重试。' })
    } finally {
      setSavingSwitch(false)
    }
  }

  async function saveBudget(overrideValue?: number) {
    if (savingBudget) return
    setSavingBudget(true)
    setFeedback(null)
    try {
      const parsed = Math.max(0, Math.trunc(overrideValue ?? (Number(budgetDraft) || 0)))
      const res = await fetch(`${API_BASE}/api/agent/settings`, {
        method: 'PUT',
        headers: csrfHeaders,
        body: JSON.stringify({ dailyTokenBudget: parsed }),
      })
      if (!res.ok) throw new Error()
      const data = await res.json().catch(() => ({}))
      const resolved = Number(data.dailyTokenBudget ?? parsed)
      setDailyBudget(resolved)
      setBudgetDraft(String(resolved))
      setFeedback({
        ok: true,
        text: resolved === 0
          ? '已保存：择栖参谋每日预算上限已关闭（不限制）'
          : `已保存：择栖参谋每日预算上限已设为 ${resolved.toLocaleString()} Tokens（达线后停止后续调用）`,
      })
    } catch {
      setFeedback({ ok: false, text: '保存每日 Token 上限失败，请稍后重试。' })
    } finally {
      setSavingBudget(false)
    }
  }

  return (
    <Card className="animate-in fade-in slide-in-from-bottom-4 duration-300">
      <CardHeader className="pb-3">
        <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
          <CardTitle className="flex flex-wrap items-center gap-2 text-base">
            <Sparkles className="h-4 w-4 shrink-0 text-primary" />
            <span>择栖参谋 · 智能体总开关与每日预算</span>
            {aiConfigured && activeModelName && (
              <span className="rounded-full bg-muted px-2.5 py-0.5 text-xs font-normal text-muted-foreground">
                当前模型：{activeModelName}
              </span>
            )}
            <InfoTip
              maxWidth={340}
              content="控制是否在左侧导航栏启用「择栖参谋」AI 对话，并设置每日额度预算阈值。关闭后左侧导航改为展示「职业资料」且绝不外发模型请求，你的简历与职业资料仍完整保留在本机。"
            />
          </CardTitle>

          <div className="flex shrink-0 items-center gap-2.5">
            <span className={`text-xs font-medium ${agentEnabled ? 'text-primary' : 'text-muted-foreground'}`}>
              {agentEnabled ? '择栖参谋已开启' : '参谋对话已关闭（保留职业资料）'}
            </span>
            <Switch
              checked={agentEnabled}
              disabled={loading || savingSwitch}
              onCheckedChange={(checked) => void toggleAgentEnabled(checked)}
              aria-label="参谋 AI 对话开关"
            />
          </div>
        </div>
      </CardHeader>

      <CardContent className="space-y-4">
        <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-border/75 bg-muted/35 px-3.5 py-2.5 text-xs leading-5 text-muted-foreground">
          <span>
            关闭后将隐藏「择栖参谋」AI 对话入口（侧栏保留「职业资料」入口），且绝不外发模型请求；开启后仅在你主动发问时按需消耗额度。
          </span>
          <div className="flex shrink-0 items-center gap-3">
            {agentEnabled && (
              <Link
                href="/assistant"
                prefetch={false}
                className="inline-flex shrink-0 items-center gap-1 font-medium text-primary hover:underline"
              >
                前往择栖参谋 <ArrowUpRight className="h-3.5 w-3.5" />
              </Link>
            )}
            <Link
              href="/assistant?view=profile"
              prefetch={false}
              className="inline-flex shrink-0 items-center gap-1 font-medium text-muted-foreground hover:text-primary hover:underline"
            >
              管理我的资料 <ArrowUpRight className="h-3.5 w-3.5" />
            </Link>
          </div>
        </div>

        <div className="space-y-2.5">
          <div className="flex flex-wrap items-center justify-between gap-2">
            <Label htmlFor="agent-daily-token-budget" className="text-xs font-medium text-foreground">
              参谋每日预算阈值（Token 额度）
            </Label>
            <span className="text-xs tabular-nums text-muted-foreground">
              今日已用 <strong className="font-semibold text-foreground">{todayTokens.toLocaleString()}</strong>
              {dailyBudget > 0 ? ` / ${dailyBudget.toLocaleString()}` : '（当前不限制）'}
            </span>
          </div>

          <div className="flex flex-wrap items-center gap-2">
            <Input
              id="agent-daily-token-budget"
              type="number"
              min={0}
              step={10000}
              disabled={loading || savingBudget}
              aria-label="参谋每日 Token 上限"
              value={budgetDraft}
              onChange={(e) => setBudgetDraft(e.target.value)}
              className="h-9 w-44 text-xs tabular-nums"
            />
            <Button
              type="button"
              size="sm"
              variant="outline"
              disabled={loading || savingBudget}
              onClick={() => void saveBudget()}
              className="h-9 px-3.5 text-xs"
            >
              {savingBudget && <Loader2 className="mr-1.5 h-3.5 w-3.5 animate-spin" />}
              保存上限
            </Button>
            <div className="flex flex-wrap items-center gap-1.5">
              {BUDGET_PRESETS.map((preset) => (
                <button
                  key={preset.value}
                  type="button"
                  disabled={loading || savingBudget}
                  onClick={() => {
                    setBudgetDraft(String(preset.value))
                    void saveBudget(preset.value)
                  }}
                  className={`rounded-full border px-2.5 py-1 text-[11px] font-medium transition-colors cursor-pointer disabled:opacity-45 ${
                    dailyBudget === preset.value
                      ? 'border-primary/40 bg-primary/10 text-primary'
                      : 'border-border/80 bg-background/60 text-muted-foreground hover:border-primary/35 hover:text-foreground'
                  }`}
                >
                  {preset.label}
                </button>
              ))}
            </div>
          </div>

          <p className="text-[11px] text-muted-foreground">
            填 0 表示不限制，默认 200,000；接近或达到阈值后会自动停止后续调用（单次正在生成的回复可能略有浮动，含参谋触发的简历定制消耗）。
          </p>
        </div>

        {feedback && (
          <div
            role={feedback.ok ? 'status' : 'alert'}
            className={`flex items-center gap-1.5 rounded-lg px-3 py-2 text-xs ${
              feedback.ok
                ? 'bg-emerald-500/10 text-emerald-700 dark:text-emerald-300'
                : 'bg-rose-500/10 text-rose-700 dark:text-rose-400'
            }`}
          >
            {feedback.ok && <CheckCircle2 className="h-3.5 w-3.5 shrink-0" />}
            <span>{feedback.text}</span>
          </div>
        )}
      </CardContent>
    </Card>
  )
}
