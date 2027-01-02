'use client'

import { CareerSource } from '@/app/components/CareerSource'

import { useState, useEffect } from 'react'
import Link from 'next/link'
import {
  BiSave,
  BiUndo,
  BiCheckCircle,
  BiErrorCircle,
  BiCodeAlt,
  BiCog,
  BiBrain,
  BiSlider,
  BiShieldQuarter,
  BiPalette,
  BiBookOpen,
  BiInfoCircle,
} from 'react-icons/bi'
import { Button } from '@/components/ui/button'
import { Card, CardContent, CardHeader, CardTitle } from '@/components/ui/card'
import { Label } from '@/components/ui/label'
import { Select } from '@/components/ui/select'
import { Switch } from '@/components/ui/switch'
import { Textarea } from '@/components/ui/textarea'
import { InfoTip } from '@/components/ui/tooltip'
import { FloatingTabBar, FloatingTopBar, floatingTabButtonClass } from '@/app/components/FloatingTopBar'
import { AiAdvisorPromptSettingsCard } from '@/app/boss/analysis/AiAdvisorPromptSettings'
import AiModelPoolPanel from './components/AiModelPoolPanel'
import AgentSettingsCard from './components/AgentSettingsCard'
import AiAdvisorPolicyCard from './components/AiAdvisorPolicyCard'
import CollectionSafetyPanel from './components/CollectionSafetyPanel'
import McpServerCard from './components/McpServerCard'
import SkillCatalogPanel from './components/SkillCatalogPanel'
import AppearancePrivacyPanel from './components/AppearancePrivacyPanel'
import AboutPanel from './components/AboutPanel'
import { API_BASE } from '@/lib/api'

type EnvTab = 'ai' | 'ai-policy' | 'collection' | 'rules' | 'appearance' | 'about'

function changedValues(saved: Record<string, string> | null, draft: Record<string, string>) {
  return Object.fromEntries(Object.entries(draft).filter(([key, value]) => saved && saved[key] !== value))
}

async function readConfig(path: string) {
  const response = await fetch(API_BASE + path, { cache: 'no-store' })
  if (!response.ok) throw new Error('加载配置失败')
  return response.json()
}

async function saveConfig(path: string, changes: Record<string, string>) {
  const response = await fetch(API_BASE + path, {
    method: 'POST',
    headers: { 'Content-Type': 'application/json' },
    body: JSON.stringify(changes),
  })
  const result = await response.json().catch(() => ({}))
  if (!response.ok || !result.success) throw new Error(result.message || '保存配置失败')
}

export default function EnvConfig() {
  const [activeTab, setActiveTab] = useState<EnvTab>('ai')
  const [focusAmapInCollection, setFocusAmapInCollection] = useState(false)
  const selectTab = (tab: EnvTab) => {
    setActiveTab(tab)
    if (tab !== 'collection') {
      setFocusAmapInCollection(false)
    }
  }
  const [aiPoolConfigured, setAiPoolConfigured] = useState(false)

  // 原「AI配置」页内容：自动打招呼 AI 开关（boss_config.enable_ai）+ 技能介绍 + 提示词模板（ai 表）
  const [aiGreetingConfig, setAiGreetingConfig] = useState({
    introduce: '',
    prompt: '',
  })
  const [savedGreeting, setSavedGreeting] = useState<Record<string, string> | null>(null)
  const [bossConfigLoaded, setBossConfigLoaded] = useState(false)
  const [enableAutoAiGreeting, setEnableAutoAiGreeting] = useState<number>(0)
  const [togglingEnableAi, setTogglingEnableAi] = useState(false)
  const [skillCatalogCount, setSkillCatalogCount] = useState<number | null>(null)
  const [skillInitialDiscover, setSkillInitialDiscover] = useState(false)
  const [skillInitialPlatform, setSkillInitialPlatform] = useState<string>('all')
  const [skillInitialTrackId, setSkillInitialTrackId] = useState<number | null>(null)

  const [loading, setLoading] = useState(true)
  const [saving, setSaving] = useState(false)
  const [greetingFeedback, setGreetingFeedback] = useState<{ success: boolean; message: string } | null>(null)

  // 自动打招呼模板试跑预览状态
  const [sampleJobs, setSampleJobs] = useState<Array<{ id: number; companyName?: string; jobName?: string; salary?: string }>>([])
  const [selectedSampleJobId, setSelectedSampleJobId] = useState<string>('')
  const [previewingGreeting, setPreviewingGreeting] = useState(false)
  const [dryRunningGreeting, setDryRunningGreeting] = useState(false)
  const [greetingTestResult, setGreetingTestResult] = useState<{
    success: boolean
    mode?: string
    message: string
    sampleSource?: string
    placeholderCount?: number
    templateWarning?: string | null
    maskedCount?: number
    careerSource?: string
    renderedPrompt?: string
    generatedGreeting?: string
    wouldSkipJob?: boolean
    modelUsed?: string
    elapsedMs?: number
    reasoningEffortApplied?: string | null
  } | null>(null)
  const [showRenderedPrompt, setShowRenderedPrompt] = useState(false)

  // 读取 URL ?tab= 参数（兼容从地图页 ?tab=services / ?tab=map 与旧链接跳转）
  useEffect(() => {
    if (typeof window === 'undefined') return
    const params = new URLSearchParams(window.location.search)
    const t = params.get('tab')
    if (t === 'services' || t === 'notify' || t === 'map') {
      setActiveTab('collection')
      setFocusAmapInCollection(true)
    } else if (t === 'ai-policy' || t === 'policy' || t === 'prompts') {
      setActiveTab('ai-policy')
    } else if (t === 'collection' || t === 'safety' || t === 'browser') {
      setActiveTab('collection')
    } else if (t === 'blacklist') {
      window.location.replace('/preferences?tab=redlines')
      return
    } else if (t === 'skills' || t === 'catalog' || t === 'skill-catalog' || t === 'rules') {
      setActiveTab('rules')
      if (params.get('discover') === '1' || params.get('discover') === 'true') {
        setSkillInitialDiscover(true)
      }
      const pf = params.get('platform')
      if (pf) setSkillInitialPlatform(pf)
      const tid = Number(params.get('trackId') || '')
      if (Number.isFinite(tid) && tid > 0) setSkillInitialTrackId(tid)
    } else if (t === 'appearance' || t === 'privacy' || t === 'system') {
      setActiveTab('appearance')
    } else if (t === 'about') {
      setActiveTab('about')
    } else if (t === 'ai') {
      setActiveTab('ai')
    }
  }, [])

  // 并行加载自动打招呼 AI 模板 + enableAi 开关 + 模型池配置态
  const fetchAllConfigs = async () => {
    setLoading(true)
    try {
      const [greeting, boss, routing] = await Promise.allSettled([
        savedGreeting ? null : readConfig('/api/ai/config'),
        bossConfigLoaded ? null : readConfig('/api/boss/config'),
        readConfig('/api/ai/routing/overview'),
      ])

      if (greeting.status === 'fulfilled' && greeting.value?.success && greeting.value.data) {
        const loaded = {
          introduce: greeting.value.data.introduce || '',
          prompt: greeting.value.data.prompt || '',
        }
        setAiGreetingConfig(loaded)
        setSavedGreeting(loaded)
      }

      if (boss.status === 'fulfilled' && boss.value?.config) {
        const raw = boss.value.config.enableAi
        const val = String(raw ?? '').trim().toLowerCase()
        setEnableAutoAiGreeting(val === '1' || val === 'true' || val === 'on' || Number(raw) === 1 ? 1 : 0)
        setBossConfigLoaded(true)
      }

      if (routing.status === 'fulfilled' && routing.value?.success) {
        setAiPoolConfigured(Boolean(routing.value.anyConfigured))
      }
    } finally {
      setLoading(false)
    }
  }

  useEffect(() => {
    void fetchAllConfigs()
    fetch(`${API_BASE}/api/scoring/boss/recommendations?page=1&size=15&sortBy=score`)
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (Array.isArray(data?.items) && data.items.length > 0) {
          const list = data.items.map((it: { id: number; companyName?: string; jobName?: string; salary?: string }) => ({
            id: it.id,
            companyName: it.companyName,
            jobName: it.jobName,
            salary: it.salary,
          }))
          setSampleJobs(list)
          setSelectedSampleJobId(String(list[0].id))
        }
      })
      .catch(() => {})
    fetch(`${API_BASE}/api/skill-catalog`, { cache: 'no-store' })
      .then((res) => (res.ok ? res.json() : null))
      .then((data) => {
        if (data?.summary?.enabledCount != null) {
          setSkillCatalogCount(Number(data.summary.enabledCount))
        }
      })
      .catch(() => {})
  }, [])

  const greetingChanges = changedValues(savedGreeting, aiGreetingConfig)
  const hasChanges = Object.keys(greetingChanges).length > 0

  const handlePreviewGreeting = async (invokeLlm: boolean) => {
    if (invokeLlm && !aiPoolConfigured) return
    try {
      if (invokeLlm) {
        setDryRunningGreeting(true)
      } else {
        setPreviewingGreeting(true)
      }
      const res = await fetch(`${API_BASE}/api/ai/greeting/preview`, {
        method: 'POST',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({
          prompt: aiGreetingConfig.prompt,
          jobId: selectedSampleJobId ? Number(selectedSampleJobId) : null,
          usePlatformDefault: true,
          invokeLlm,
        }),
      })
      const data = await res.json().catch(() => ({}))
      setGreetingTestResult({
        success: Boolean(data.success),
        mode: data.mode,
        message: data.message || (data.success ? '预览生成成功' : '预览失败'),
        sampleSource: data.sampleSource,
        placeholderCount: data.placeholderCount,
        templateWarning: data.templateWarning ?? null,
        maskedCount: data.maskedCount,
        careerSource: data.careerSource,
        renderedPrompt: data.renderedPrompt,
        generatedGreeting: data.generatedGreeting,
        wouldSkipJob: Boolean(data.wouldSkipJob),
        modelUsed: data.modelUsed,
        elapsedMs: data.elapsedMs,
        reasoningEffortApplied: data.reasoningEffortApplied ?? null,
      })
      if (!invokeLlm) {
        setShowRenderedPrompt(true)
      }
    } catch {
      setGreetingTestResult({
        success: false,
        message: '请求试跑接口失败，请检查后端服务是否正常运行',
      })
    } finally {
      setPreviewingGreeting(false)
      setDryRunningGreeting(false)
    }
  }

  const handleSave = async () => {
    if (loading || saving || !hasChanges) return
    try {
      setSaving(true)
      setGreetingFeedback(null)
      await saveConfig('/api/ai/config', greetingChanges)
      setSavedGreeting(aiGreetingConfig)
      setGreetingFeedback({
        success: true,
        message: greetingChanges.introduce !== undefined
          ? '已保存自动打招呼模板，并已同步更新「求职意向」中的个人背景摘要'
          : '已保存自动打招呼提示词模板，下次自动/快捷打招呼立即生效',
      })
    } catch (err) {
      setGreetingFeedback({
        success: false,
        message: err instanceof Error ? err.message : '保存请求失败，请检查后端服务连接',
      })
    } finally {
      setSaving(false)
    }
  }

  const handleResetGreeting = () => {
    if (!savedGreeting || saving) return
    setAiGreetingConfig({
      introduce: savedGreeting.introduce || '',
      prompt: savedGreeting.prompt || '',
    })
    setGreetingFeedback(null)
  }

  const toggleEnableAutoAiGreeting = async () => {
    if (togglingEnableAi) return
    const next = enableAutoAiGreeting ? 0 : 1
    setEnableAutoAiGreeting(next)
    setTogglingEnableAi(true)
    setGreetingFeedback(null)
    try {
      const response = await fetch(`${API_BASE}/api/boss/config`, {
        method: 'PUT',
        headers: { 'Content-Type': 'application/json' },
        body: JSON.stringify({ enableAi: next }),
      })
      if (!response.ok) {
        throw new Error(`HTTP ${response.status}`)
      }
    } catch (e) {
      console.error('更新 enableAi 失败:', e)
      setEnableAutoAiGreeting((prev) => (prev ? 0 : 1))
      setGreetingFeedback({
        success: false,
        message: '切换自动打招呼 AI 开关失败，请检查后端服务连接',
      })
    } finally {
      setTogglingEnableAi(false)
    }
  }

  return (
    <div className="space-y-4">
      <FloatingTopBar
        left={
          <>
            <div className="flex h-9 w-9 items-center justify-center rounded-xl bg-primary/12 dark:bg-primary/20 text-primary shadow-xs shrink-0">
              <BiCog className="text-xl" />
            </div>
            <div className="flex items-center gap-1.5 min-w-0">
              <h1 className="text-[17px] font-bold tracking-tight text-slate-900 dark:text-slate-100 leading-tight whitespace-nowrap">
                设置
              </h1>
              <InfoTip
                maxWidth={380}
                label="保存与安全脱敏说明"
                content="设置页各分区均为卡片内就地保存或即改即存：模型配置、自定义路由与外部 AI 助手 (MCP) 即改即存；自动打招呼模板与深度研判高级提示词在各自卡片底部点击保存；高德地图 Key 与采集浏览器配置在「采集与安全」卡片内保存。所有密钥仅存本机 SQLite 且全站前端零明文 API Key 回传。"
              />
            </div>
          </>
        }
        center={
          <FloatingTabBar ariaLabel="设置分区导航">
            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'ai'}
              onClick={() => selectTab('ai')}
              className={floatingTabButtonClass(activeTab === 'ai', 'teal', true)}
            >
              <BiCodeAlt className="text-[15px] shrink-0" />
              <span>模型与服务</span>
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'ai-policy'}
              onClick={() => selectTab('ai-policy')}
              className={floatingTabButtonClass(activeTab === 'ai-policy', 'violet', true)}
            >
              <BiSlider className="text-[15px] shrink-0" />
              <span>AI 策略</span>
              {hasChanges && (
                <span
                  title="自动打招呼模板有未保存改动"
                  aria-label="自动打招呼模板有未保存改动"
                  className="h-1.5 w-1.5 rounded-full bg-amber-500 shrink-0"
                />
              )}
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'collection'}
              onClick={() => selectTab('collection')}
              className={floatingTabButtonClass(activeTab === 'collection', 'teal', true)}
            >
              <BiShieldQuarter className="text-[15px] shrink-0" />
              <span>采集与安全</span>
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'rules'}
              onClick={() => selectTab('rules')}
              className={floatingTabButtonClass(activeTab === 'rules', 'teal', true)}
            >
              <BiBookOpen className="text-[15px] shrink-0" />
              <span>技能词库</span>
              {skillCatalogCount != null && (
                <span className="rounded-full bg-teal-500/12 text-teal-700 dark:text-teal-300 px-1.5 py-0.2 text-[10px] font-semibold tabular-nums">
                  {skillCatalogCount}
                </span>
              )}
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'appearance'}
              onClick={() => selectTab('appearance')}
              className={floatingTabButtonClass(activeTab === 'appearance', 'teal', true)}
            >
              <BiPalette className="text-[15px] shrink-0" />
              <span>外观与隐私</span>
            </button>

            <button
              type="button"
              role="tab"
              aria-selected={activeTab === 'about'}
              onClick={() => selectTab('about')}
              className={floatingTabButtonClass(activeTab === 'about', 'teal', true)}
            >
              <BiInfoCircle className="text-[15px] shrink-0" />
              <span>关于</span>
            </button>
          </FloatingTabBar>
        }
        right={<span className="hidden lg:block h-9 w-[84px]" aria-hidden="true" />}
      />

      {!loading && (!savedGreeting || !bossConfigLoaded) && activeTab === 'ai-policy' && (
        <div role="alert" className="flex items-center justify-between gap-3 rounded-lg border border-amber-500/30 bg-amber-500/10 p-3 text-sm">
          <span>
            读取失败：{[!savedGreeting && '招呼语模板', !bossConfigLoaded && 'Boss 开关']
              .filter(Boolean).join('、')}。
          </span>
          <Button type="button" variant="outline" size="sm" disabled={saving} onClick={() => void fetchAllConfigs()}>重试读取</Button>
        </div>
      )}

      {/* ==================== Tab 1：模型与服务（纯 AI 专区，全部即改即存） ==================== */}
      {activeTab === 'ai' && (
        <div className="space-y-5">
          {/* 1. 大模型配置 + AI 模型自定义路由与用量统计 */}
          <AiModelPoolPanel onPoolConfiguredChange={setAiPoolConfigured} />

          {/* 2. 连接外部 AI 助手 (MCP) */}
          <McpServerCard />
        </div>
      )}

      {/* ==================== Tab 2：AI 策略与提示词 ==================== */}
      {activeTab === 'ai-policy' && (
        <div className="space-y-5">
          {/* 0. 择栖参谋开关与每日 Token 预算（统一收口至 AI 策略，不与对话页重复） */}
          <AgentSettingsCard />

          {/* 1. AI 深度分析策略（全平台共享，即改即存） */}
          <AiAdvisorPolicyCard onOpenCollectionTab={() => setActiveTab('collection')} />

          {/* 2. 自动打招呼 AI 话术模板与试跑 */}
          <fieldset disabled={loading || saving || !savedGreeting} className="min-w-0">
            <Card className="animate-in fade-in slide-in-from-bottom-6 duration-300">
              <CardHeader>
                <div className="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
                  <CardTitle className="flex flex-wrap items-center gap-2">
                    <BiBrain className="text-violet-600 dark:text-violet-400 shrink-0" />
                    <span>自动打招呼 AI 话术模板</span>
                    <span className="rounded-full bg-muted px-2 py-0.5 text-xs font-normal text-muted-foreground">
                      自动/批量投递生效
                    </span>
                    <InfoTip
                      maxWidth={340}
                      content="控制 Boss 自动投递或列表直接点「打招呼」时是否实时调 AI 生成招呼语（岗位 AI 深度报告里的定制开场白始终可用，不受此开关影响）。"
                    />
                  </CardTitle>
                  <div className="flex shrink-0 items-center gap-2.5">
                    <span
                      className={`text-xs font-medium ${
                        enableAutoAiGreeting ? 'text-primary' : 'text-muted-foreground'
                      }`}
                    >
                      {enableAutoAiGreeting ? '自动 AI 打招呼已开启' : '未开启自动 AI 打招呼'}
                    </span>
                    <Switch
                      checked={Boolean(enableAutoAiGreeting)}
                      disabled={togglingEnableAi || !bossConfigLoaded}
                      onCheckedChange={() => void toggleEnableAutoAiGreeting()}
                      aria-label="自动打招呼 AI 开关"
                    />
                  </div>
                </div>
              </CardHeader>
              <CardContent className="space-y-5">
                <div className="flex flex-wrap items-center justify-between gap-2 rounded-xl border border-teal-500/25 bg-teal-500/[0.05] px-3.5 py-2.5 text-xs text-foreground/90 leading-5">
                  <span>
                    <strong className="font-semibold text-foreground">这里配置的是「AI 提示词指令模板」</strong>
                    （交给大模型按岗位 JD 动态改写，不是原样发送的固定开场白）。若只想固定发送同一段话术，请关闭右上角开关，并前往维护固定默认底稿：
                  </span>
                  <Link
                    href="/boss?tab=config&focus=sayHi"
                    className="shrink-0 font-semibold text-teal-700 dark:text-teal-300 hover:underline underline-offset-2"
                  >
                    Boss 平台配置 · 默认打招呼语 →
                  </Link>
                </div>
                <div className="space-y-2">
                  <div className="flex flex-wrap items-center justify-between gap-2">
                    <Label htmlFor="introduce">备用背景介绍</Label>
                    <Link href="/preferences" className="text-xs text-primary hover:underline">
                      与「求职意向」简历自动双向同步，去编辑完整画像 →
                    </Link>
                  </div>
                  <Textarea
                    id="introduce"
                    value={aiGreetingConfig.introduce}
                    onChange={(e) => {
                      setAiGreetingConfig({ ...aiGreetingConfig, introduce: e.target.value })
                      if (greetingFeedback) setGreetingFeedback(null)
                    }}
                    placeholder="请输入您的核心技能、代表经历与求职优势（外发给 AI 前会自动剥离手机号/邮箱/身份证）..."
                    className="min-h-[120px] resize-y text-sm privacy-mask-strong"
                  />
                  <p className="text-[11px] text-muted-foreground">试跑与自动打招呼优先读取选用简历的摘要。保存后，这段介绍会在缺少摘要时使用。</p>
                </div>

                <div className="space-y-1.5">
                  <div className="flex h-5 items-center gap-1.5">
                    <Label htmlFor="prompt">自动打招呼提示词模板</Label>
                    <InfoTip
                      maxWidth={320}
                      content={
                        <div className="space-y-1">
                          <div className="font-semibold text-white">支持 5 个 %s 动态占位符（按顺序替换）：</div>
                          <div>1. 脱敏个人介绍 · 2. 搜索关键词 · 3. 岗位名称</div>
                          <div>4. 岗位 JD · 5. 默认招呼语</div>
                          <div className="text-slate-300">若 AI 独立回复 false 则仅跳过当前岗位。</div>
                        </div>
                      }
                    />
                  </div>
                  <Textarea
                    id="prompt"
                    value={aiGreetingConfig.prompt}
                    onChange={(e) => {
                      setAiGreetingConfig({ ...aiGreetingConfig, prompt: e.target.value })
                      if (greetingFeedback) setGreetingFeedback(null)
                    }}
                    placeholder="支持使用 5 个 %s 占位符动态插入内容..."
                    className="min-h-[130px] resize-y text-sm"
                  />
                </div>

                {/* 打招呼模板预览与真实岗位试跑区（绝不向 HR 真实发送） */}
                <div className="rounded-xl border border-violet-500/25 bg-violet-500/[0.04] p-3.5 space-y-3">
                  <div className="flex flex-col gap-2.5 lg:flex-row lg:items-center lg:justify-between">
                    <div className="flex items-center gap-1.5 text-xs font-semibold text-foreground">
                      <span>打招呼模板校验与试跑</span>
                      <span className="rounded-full bg-violet-500/12 px-2 py-0.5 text-[10.5px] font-medium text-violet-700 dark:text-violet-300">
                        仅本地预览 · 不发 HR
                      </span>
                      <InfoTip
                        maxWidth={320}
                        content="自动调用「快捷辅助与摘要」场景当前配置的 AI 模型模拟真实投递拼装，确认满意后再开启自动打招呼。"
                      />
                    </div>
                    <div className="flex flex-wrap items-center gap-2 min-w-0 max-w-full">
                      <Select
                        aria-label="选择用于试跑的岗位样本"
                        value={selectedSampleJobId}
                        onChange={(e) => setSelectedSampleJobId(e.target.value)}
                        className="w-full sm:w-56 text-xs"
                      >
                        <option value="">内置通用示例岗位（资深产品/运营）</option>
                        {sampleJobs.map((j) => (
                          <option key={j.id} value={String(j.id)}>
                            {(j.companyName || '未知公司') + ' · ' + (j.jobName || '岗位') + (j.salary ? ` (${j.salary})` : '')}
                          </option>
                        ))}
                      </Select>
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        disabled={previewingGreeting || dryRunningGreeting}
                        onClick={() => handlePreviewGreeting(false)}
                        className="min-w-[116px] justify-center text-xs"
                      >
                        {previewingGreeting ? '拼装中...' : '预览拼装提示词'}
                      </Button>
                      <Button
                        type="button"
                        size="sm"
                        disabled={previewingGreeting || dryRunningGreeting || !aiPoolConfigured}
                        onClick={() => handlePreviewGreeting(true)}
                        className="min-w-[126px] justify-center text-xs bg-primary hover:bg-primary/90 text-primary-foreground"
                      >
                        {dryRunningGreeting ? 'AI 生成中...' : 'AI 试跑生成效果'}
                      </Button>
                    </div>
                  </div>

                  {greetingTestResult && (
                    <div className="space-y-2.5 pt-2 border-t border-violet-500/20">
                      <div
                        className={`rounded-lg border px-3 py-2 text-xs flex flex-wrap items-center justify-between gap-2 ${
                          !greetingTestResult.success
                            ? 'border-rose-500/35 bg-rose-500/10 text-rose-700 dark:text-rose-300'
                            : greetingTestResult.wouldSkipJob || greetingTestResult.templateWarning
                            ? 'border-amber-500/35 bg-amber-500/10 text-amber-800 dark:text-amber-200'
                            : 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300'
                        }`}
                      >
                        <span>{greetingTestResult.message}</span>
                        {greetingTestResult.sampleSource && (
                          <span className="privacy-mask text-[11px] opacity-80">{greetingTestResult.sampleSource}</span>
                        )}
                      </div>

                      <CareerSource text={greetingTestResult.careerSource}/>
                      {greetingTestResult.mode === 'DRY_RUN_LLM' && greetingTestResult.generatedGreeting && (
                        <div
                          className={`rounded-xl border p-3.5 space-y-2 ${
                            greetingTestResult.wouldSkipJob
                              ? 'border-amber-500/35 bg-amber-500/[0.06]'
                              : 'border-teal-500/35 bg-white dark:bg-blacksection'
                          }`}
                        >
                          <div className="flex flex-wrap items-center justify-between gap-2 text-[11px] text-muted-foreground">
                            <span className="font-semibold text-foreground">
                              {greetingTestResult.wouldSkipJob
                                ? 'AI 决策结果：自动跳过该岗位（返回 false）'
                                : 'AI 实际将发给 HR 的开场白预览'}
                            </span>
                            <span className="tabular-nums">
                              {greetingTestResult.generatedGreeting.length} 字
                              {greetingTestResult.modelUsed ? ` · ${greetingTestResult.modelUsed}` : ''}
                              {greetingTestResult.elapsedMs ? ` · ${greetingTestResult.elapsedMs}ms` : ''}
                              {greetingTestResult.reasoningEffortApplied ? ` · 强度 ${greetingTestResult.reasoningEffortApplied}` : ''}
                            </span>
                          </div>
                          <div className="privacy-mask-strong whitespace-pre-wrap break-words text-sm leading-6 text-foreground">
                            {greetingTestResult.generatedGreeting}
                          </div>
                        </div>
                      )}

                      {greetingTestResult.renderedPrompt && (
                        <div className="space-y-1.5">
                          <button
                            type="button"
                            onClick={() => setShowRenderedPrompt((v) => !v)}
                            className="text-xs font-medium text-violet-700 dark:text-violet-300 hover:underline"
                          >
                            {showRenderedPrompt
                              ? `收起完整外发脱敏提示词（已自动脱敏 ${greetingTestResult.maskedCount ?? 0} 处敏感信息）`
                              : `展开查看完整外发脱敏提示词（已自动脱敏 ${greetingTestResult.maskedCount ?? 0} 处敏感信息）`}
                          </button>
                          {showRenderedPrompt && (
                            <pre className="privacy-mask-strong max-h-56 overflow-y-auto whitespace-pre-wrap break-words rounded-lg border border-slate-200 dark:border-white/15 bg-white dark:bg-blacksection p-3 text-xs leading-5 text-foreground/85 font-sans">
                              {greetingTestResult.renderedPrompt}
                            </pre>
                          )}
                        </div>
                      )}
                    </div>
                  )}
                </div>

                {greetingFeedback && (
                  <div
                    role="status"
                    className={`rounded-xl border px-3 py-2 text-xs flex items-center gap-2 ${
                      greetingFeedback.success
                        ? 'border-emerald-500/30 bg-emerald-500/10 text-emerald-800 dark:text-emerald-300'
                        : 'border-rose-500/30 bg-rose-500/10 text-rose-700 dark:text-rose-300'
                    }`}
                  >
                    {greetingFeedback.success ? (
                      <BiCheckCircle className="text-sm shrink-0" />
                    ) : (
                      <BiErrorCircle className="text-sm shrink-0" />
                    )}
                    <span>{greetingFeedback.message}</span>
                  </div>
                )}

                <div className="flex flex-wrap items-center justify-between gap-2.5 pt-3 border-t border-border/60">
                  <div className="flex items-center gap-2 text-xs text-muted-foreground">
                    {hasChanges ? (
                      <>
                        <span aria-hidden="true" className="h-1.5 w-1.5 rounded-full bg-amber-500 shrink-0" />
                        <span className="text-amber-700 dark:text-amber-300 font-medium">
                          模板有未保存改动，可先点上方试跑看草稿效果，满意后再保存
                        </span>
                      </>
                    ) : (
                      <span>支持先修改草稿并试跑验证，确认满意后再点右侧按钮保存</span>
                    )}
                  </div>
                  <div className="flex items-center gap-2 shrink-0">
                    {hasChanges && (
                      <Button
                        type="button"
                        variant="outline"
                        size="sm"
                        disabled={saving}
                        onClick={handleResetGreeting}
                        className="h-8 px-3 text-xs"
                      >
                        <BiUndo className="mr-1 text-sm" />
                        还原修改
                      </Button>
                    )}
                    <Button
                      type="button"
                      size="sm"
                      disabled={loading || saving || !hasChanges}
                      onClick={() => void handleSave()}
                      className="h-8 px-4 text-xs bg-primary hover:bg-primary/90 text-primary-foreground shrink-0"
                    >
                      <BiSave className="mr-1.5 text-sm" />
                      {saving ? '保存中...' : '保存话术模板'}
                    </Button>
                  </div>
                </div>
              </CardContent>
            </Card>
          </fieldset>

          {/* 3. AI 参谋高级设置（置底折叠：研判标尺 + Stage 1/2 自定义提示词） */}
          <AiAdvisorPromptSettingsCard />
        </div>
      )}

      {/* ==================== Tab 3：采集与安全 ==================== */}
      {activeTab === 'collection' && <CollectionSafetyPanel initialFocusAmap={focusAmapInCollection} />}

      {/* ==================== Tab 4：行业技能词库（即改即存） ==================== */}
      {activeTab === 'rules' && (
        <div className="space-y-4">
          <SkillCatalogPanel
            onCountChange={setSkillCatalogCount}
            initialDiscoverOpen={skillInitialDiscover}
            initialPlatform={skillInitialPlatform}
            initialTrackId={skillInitialTrackId}
          />
        </div>
      )}

      {/* ==================== Tab 5：外观与隐私 ==================== */}
      {activeTab === 'appearance' && <AppearancePrivacyPanel />}

      {/* ==================== Tab 6：关于择栖 ==================== */}
      {activeTab === 'about' && <AboutPanel />}
    </div>
  )
}
