import assert from 'node:assert/strict'
import { stat } from 'node:fs/promises'
import { createRequire } from 'node:module'
import path from 'node:path'
import { after, before, describe, test } from 'node:test'
import { fileURLToPath } from 'node:url'

const chromiumPath = process.env.ZEQI_TEST_CHROMIUM
// 也可直接验证本次静态导出，不必覆盖后端已嵌入的构建。
const staticRoot = process.env.ZEQI_TEST_STATIC_ROOT
  ? path.resolve(process.env.ZEQI_TEST_STATIC_ROOT)
  : fileURLToPath(new URL('../../src/main/resources/dist', import.meta.url))
const origin = 'http://zeqi.test'

// Requires a copied frontend build and the existing Gradle Patchright driver.
describe('Workbench regressions in the embedded frontend', {
  skip: !chromiumPath && 'Set ZEQI_TEST_CHROMIUM to a local Chromium executable',
}, () => {
  let browser

  before(async () => {
    await stat(path.join(staticRoot, 'index.html'))
    const require = createRequire(import.meta.url)
    const { chromium } = require('../../build/patchright-driver/package')
    browser = await chromium.launch({ executablePath: chromiumPath, headless: true })
  })

  after(async () => {
    await browser?.close()
  })

  const defaultAuthStatus = {
    runMode: 'DESKTOP',
    lockEnabled: false,
    lockRequired: false,
    authDisabledByEnv: false,
    passwordConfigured: false,
    setupRequired: false,
    authenticated: true,
    canDisableInUi: false,
    minPasswordLength: 8,
    maxPasswordLength: 64,
    sessionTtlDays: 7,
    activeSessionCount: 0,
    lockFileName: 'auth-lock.json',
    resetFileName: 'reset-password.txt',
    configCorrupted: false,
    setupTokenRequired: false,
    setupTokenFileName: 'setup-token.txt',
  }

  async function openContext(t, api, authStatus = defaultAuthStatus) {
    const context = await browser.newContext()
    t.after(() => context.close())
    await context.route('**/*', async (route) => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname.startsWith('/api/')) {
        if (url.pathname.endsWith('/stream') && !url.pathname.startsWith('/api/agent/')) return route.fulfill({ status: 204 })
        if (url.pathname === '/api/config/disclaimer') {
          return route.fulfill({ json: { success: true, data: { accepted: true } } })
        }
        if (url.pathname === '/api/auth/status') {
          return route.fulfill({ json: { success: true, data: authStatus } })
        }
        const custom = await api?.(url.pathname, request)
        if (custom?.__raw) return route.fulfill(custom.response)
        return route.fulfill({ json: custom ?? { success: true, items: [], tasks: [] } })
      }

      const name = url.pathname === '/' ? '/index.html'
        : path.extname(url.pathname) ? url.pathname : `${url.pathname}.html`
      const filename = path.resolve(staticRoot, `.${name}`)
      if (!filename.startsWith(staticRoot + path.sep)) return route.abort()
      const file = await stat(filename).catch(() => null)
      return file?.isFile() ? route.fulfill({ path: filename }) : route.fulfill({ status: 404 })
    })
    return context
  }

  async function openPage(t, routePath, api, authStatus = defaultAuthStatus) {
    const context = await openContext(t, api, authStatus)
    const page = await context.newPage()
    page.setDefaultTimeout(10_000)
    await page.goto(origin + routePath)
    return page
  }

  function resumeApi(aiConfigured) {
    const local = {
      id: 1, title: '本地测试母版', active: true, resumeKind: 'MASTER',
      fileExt: 'md', fileSize: 1024, maskedCount: 0, structuredMarkdownLength: 12,
    }
    const online = { id: 2, title: '平台测试简历', resumeKind: 'MASTER', fileExt: 'md', platformSyncSource: 'boss' }
    return (endpoint) => {
      if (endpoint === '/api/resumes') {
        return { success: true, resumes: [local, online], activeResumeId: 1, aiConfigured }
      }
      if (endpoint === '/api/resumes/1') {
        return { success: true, resume: local, sanitizedText: '用于回归测试的简历正文' }
      }
      return { success: false }
    }
  }

  async function openCanvas(t, status, handleRequest) {
    const resumes = resumeApi(false)
    const page = await openPage(t, '/resumes', async (endpoint) => {
      const override = await handleRequest?.(endpoint)
      if (override) return override
      if (endpoint === '/api/remote-browser/status') {
        return {
          success: true, runMode: 'SERVER', enabled: true, available: true, browserRunning: true,
          streamingActive: true, activeConnections: 1, viewerUrl: '/test-viewer', ...status,
        }
      }
      return resumes(endpoint)
    }, { ...defaultAuthStatus, runMode: 'SERVER' })
    await page.getByRole('button', { name: '打开远程浏览器扫码画布' }).first().waitFor()
    await page.route('**/test-viewer*', (route) => route.fulfill({ contentType: 'text/html', body: '<!doctype html>' }))
    await requestCanvas(page, '画布 A')
    return page
  }

  async function requestCanvas(page, title) {
    await page.evaluate((title) => {
      const detail = { title, reason: '可在下方远程画布中完成平台扫码登录或验证操作。' }
      window.dispatchEvent(new CustomEvent('zeqi:open-remote-browser', { detail }))
    }, title)
    await page.getByRole('dialog', { name: title }).waitFor()
  }

  test('远程画布在窄屏下可关闭，停流后展开自动重连且旧停流响应不关新窗', async (t) => {
    const status = { streamingActive: true }
    let unblockStop
    const stopGate = new Promise((resolve) => { unblockStop = resolve })
    const page = await openCanvas(t, status, (endpoint) => {
      if (endpoint === '/api/remote-browser/stop-stream') return stopGate
    })
    await page.setViewportSize({ width: 360, height: 800 })
    const dialog = page.getByRole('dialog', { name: '画布 A' })
    const close = dialog.getByRole('button', { name: '关闭远程画布', exact: true })
    assert.equal(await close.evaluate((el) => {
      const rect = el.getBoundingClientRect()
      return el.contains(document.elementFromPoint(rect.x + rect.width / 2, rect.y + rect.height / 2))
    }), true)

    // 热连接收起再展开保留连接，闲置停流后展开自动重连
    const frame = page.locator('iframe[title="择栖远程浏览器画布"]')
    const initialSrc = await frame.getAttribute('src')
    await page.getByRole('button', { name: '收起远程画布到右下角' }).click()
    await Promise.all([
      page.waitForResponse('**/api/remote-browser/status'),
      page.getByRole('button', { name: '展开画布' }).click(),
    ])
    assert.equal(await frame.getAttribute('src'), initialSrc)

    await page.getByRole('button', { name: '收起远程画布到右下角' }).click()
    status.streamingActive = false
    await page.getByRole('button', { name: '展开画布' }).click()
    await page.waitForFunction((prev) => {
      const iframe = document.querySelector('iframe[title="择栖远程浏览器画布"]')
      return iframe && iframe.getAttribute('src') !== prev
    }, initialSrc, { timeout: 4000 })

    // 旧画布停止投屏响应迟到时，不得关闭已新开的画布 B
    await Promise.all([
      page.waitForRequest('**/api/remote-browser/stop-stream'),
      page.getByRole('button', { name: '停止投屏' }).click(),
    ])
    await close.click()
    await requestCanvas(page, '画布 B')
    const stopResp = page.waitForResponse('**/api/remote-browser/stop-stream')
    unblockStop({ success: true })
    await (await stopResp).finished()
    assert.equal(await page.getByRole('dialog', { name: '画布 B' }).isVisible(), true)
  })

  function careerWorkspace() {
    const profile = {
      stageSummary: '门店运营', skillAssets: { strengths: '沟通', gaps: '' },
      targetDirections: [{ name: 'HR', priority: 'PRIMARY', preferredJobNatures: ['SOCIAL'] }],
      marketAnchor: [{ unit: 'MONTHLY_K', min: 8, max: 12 }], actionRoadmap: { nearTerm: '', longTerm: '' },
    }
    const current = { profile, version: 2, changeSummary: '更新方向', linkedTrackIds: [], lockedSections: [], updatedAt: '2026-12-22T10:00:00' }
    return {
      revision: 2, current, observedAt: '2026-12-22T11:00:00',
      tracks: [{ id: 2, name: 'hr', enabled: true, isDefault: true, city: '南宁', salaryMinK: 8, salaryMaxK: 12, jobNatures: ['SOCIAL'] }],
      masters: [{ id: 11, title: '电商主管', updatedAt: '2026-12-22T09:00:00', active: true, summaryText: '专注社区门店与私域运营', skills: ['社群运营', '排班带教'], roles: ['电商主管'], yearsOfExperience: 5, degree: '本科', homeCity: '南宁' }],
      aiConfigured: true,
      history: [{ ...current, version: 1, changeSummary: '旧版摘要' }],
      snapshots: [{ id: 'point', summary: '保存的快照', itemCount: 1, createdAt: '2026-12-21T12:00:00' }],
      entries: [{
        id: 'store', title: '店长经历', category: 'CAREER_FACT', content: '排班', status: 'ACTIVE',
        trackId: 99, locked: false, needsRecheck: true, updatedAt: current.updatedAt, ttlTier: 'PERMANENT',
        factMeta: { factOrigin: 'USER_MANUAL', reuseScope: 'TRACK_ONLY', experienceAnchor: '门店' },
      }],
    }
  }

  async function openManageMenuItem(main, page, itemName) {
    await main.getByRole('button', { name: '管理', exact: true }).click()
    await page.locator('.zeqi-menu-popover button', { hasText: itemName }).click()
  }

  async function openResumeMoreTool(page, itemName) {
    await page.getByRole('button', { name: '更多操作', exact: true }).click()
    await page.getByRole('menuitem', { name: itemName }).click()
  }

  test('M4 择栖参谋 0-Key 工作台、流式对话业务卡片与提案确认撤回', async t => {
    const brief = {
      greeting: '上午好',
      headline: '今天有 2 件事值得你关注',
      aiConfigured: false,
      agentEnabled: true,
      hasMasterResume: true,
      trackCount: 1,
      recentJobCount: 8,
      pendingMemoryCount: 0,
      todayAgentTokens: 1200,
      dailyTokenBudget: 200000,
      highlights: [{
        title: '今日新增 8 个符合求职方向的岗位',
        detail: '其中 2 个评分靠前，建议先看高分岗位再决定是否定制简历。',
        actionLabel: '帮我挑出最值得投的 3 个',
        actionType: 'CHAT_PROMPT',
        promptText: '帮我挑出最值得投的岗位',
      }],
      recentProgress: [{
        kind: 'TAILOR_PENDING',
        company: '青禾零售',
        title: '电商运营主管',
        summary: '已完成深度研判，可直接进入简历定制。',
        actionLabel: '继续优化简历',
        actionType: 'CHAT_PROMPT',
        promptText: '帮我针对青禾零售定制简历',
        platform: 'boss',
        jobId: 101,
      }],
      recentSessions: [],
    }
    const proposalCalls = []
    const streamPayloads = []
    let proposalStatus = 'PENDING'
    const sseBody = [
      'event: tool\ndata: ' + JSON.stringify({ toolName: 'list_recommended_jobs', label: '筛选高分岗位', ok: true, elapsedMs: 12 }) + '\n\n',
      'event: delta\ndata: ' + JSON.stringify({ text: '已结合你的履历筛出青禾零售，并生成定制草稿与经历记录建议。' }) + '\n\n',
      'event: card\ndata: ' + JSON.stringify({
        type: 'JOB_RECOMMENDATIONS',
        payload: { items: [{ jobId: 101, platform: 'boss', platformLabel: 'Boss', title: '电商运营主管', company: '青禾零售', salary: '12-18K', location: '南宁', grade: '推荐', totalScore: 86, riskFlags: [] }] },
      }) + '\n\n',
      'event: card\ndata: ' + JSON.stringify({
        type: 'TAILOR_CANDIDATE',
        payload: { savedResumeId: 42, savedResumeUpdatedAt: '2027-01-01T15:00:00', sourceResumeId: 1, targetPlatform: 'boss', targetJobId: 101, targetJobTitle: '电商运营主管', targetCompanyName: '青禾零售', changeSummary: '突出 8 人团队排班与大促复盘', changes: [{ rationale: '工作经历', after: '补充 8 人门店大促排班细节' }], followUpQuestions: [{ id: 'q1', question: '大促期间 GMV 增长了多少？' }] },
      }) + '\n\n',
      'event: card\ndata: ' + JSON.stringify({
        type: 'MEMORY_PROPOSAL',
        payload: {
          proposalId: 'prop-1',
          proposalType: 'SAVE_CAREER_FACT',
          status: 'PENDING',
          content: '统筹 8 人门店大促排班与复盘',
          payload: { experienceAnchor: '青禾零售 · 运营主管', reuseScope: 'ALL_RELATED' },
        },
      }) + '\n\n',
      'event: done\ndata: ' + JSON.stringify({
        runId: 'run-1', sessionId: 'sess-1', messageId: 'msg-1', mode: 'NATIVE_TOOLS',
        reply: '已结合你的履历筛出青禾零售，并生成定制草稿与经历记录建议。',
        traces: [{ toolName: 'list_recommended_jobs', label: '筛选高分岗位', ok: true, elapsedMs: 12 }],
        cards: [
          { type: 'JOB_RECOMMENDATIONS', payload: { items: [{ jobId: 101, platform: 'boss', platformLabel: 'Boss', title: '电商运营主管', company: '青禾零售', salary: '12-18K', location: '南宁', grade: '推荐', totalScore: 86, riskFlags: [] }] } },
          { type: 'TAILOR_CANDIDATE', payload: { savedResumeId: 42, savedResumeUpdatedAt: '2027-01-01T15:00:00', sourceResumeId: 1, targetPlatform: 'boss', targetJobId: 101, targetJobTitle: '电商运营主管', targetCompanyName: '青禾零售', changeSummary: '突出 8 人团队排班与大促复盘', changes: [{ rationale: '工作经历', after: '补充 8 人门店大促排班细节' }], followUpQuestions: [{ id: 'q1', question: '大促期间 GMV 增长了多少？' }] } },
          { type: 'MEMORY_PROPOSAL', payload: { proposalId: 'prop-1', proposalType: 'SAVE_CAREER_FACT', status: 'PENDING', content: '统筹 8 人门店大促排班与复盘', payload: { experienceAnchor: '青禾零售 · 运营主管', reuseScope: 'ALL_RELATED' } } },
        ],
        proposals: [{ id: 'prop-1', sessionId: 'sess-1', proposalType: 'SAVE_CAREER_FACT', status: 'PENDING', summary: '统筹 8 人门店大促排班与复盘', payload: { experienceAnchor: '青禾零售 · 运营主管', reuseScope: 'ALL_RELATED' } }],
        tokensUsed: 980,
      }) + '\n\n',
    ].join('')
    const page = await openPage(t, '/assistant', (path, req) => {
      if (path === '/api/agent/workbench') return brief
      if (path === '/api/career') return careerWorkspace()
      if (path === '/api/agent/chat/stream') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        streamPayloads.push(req.postDataJSON())
        return { __raw: true, response: { status: 200, headers: { 'content-type': 'text/event-stream; charset=utf-8' }, body: sseBody } }
      }
      if (path === '/api/agent/proposals/prop-1/confirm') {
        proposalCalls.push(['confirm', req.headers()['x-zeqi-request']])
        proposalStatus = 'APPLIED'
        return { id: 'prop-1', sessionId: 'sess-1', proposalType: 'SAVE_CAREER_FACT', status: proposalStatus, summary: '统筹 8 人门店大促排班与复盘', payload: { experienceAnchor: '青禾零售 · 运营主管', reuseScope: 'ALL_RELATED' } }
      }
      if (path === '/api/agent/proposals/prop-1/undo') {
        proposalCalls.push(['undo', req.headers()['x-zeqi-request']])
        proposalStatus = 'UNDONE'
        return { id: 'prop-1', sessionId: 'sess-1', proposalType: 'SAVE_CAREER_FACT', status: proposalStatus, summary: '统筹 8 人门店大促排班与复盘', payload: { experienceAnchor: '青禾零售 · 运营主管', reuseScope: 'ALL_RELATED' } }
      }
    })
    const main = page.getByRole('main')
    await main.getByText(/今日新增 8 个符合求职方向的岗位/).waitFor()
    await main.getByText(/当前为本机免费模式/).waitFor()
    // 动态滚动情报带支持切换查看近期求职进展，并切回焦点条触发流式对话
    await main.getByRole('tab', { name: '切换到第 2 条动态' }).click()
    await main.getByText(/青禾零售 · 电商运营主管/).waitFor()
    await main.getByRole('tab', { name: '切换到第 1 条动态' }).click()
    // 点击快捷焦点按钮触发流式对话并渲染三类内联卡片
    await main.getByRole('button', { name: /帮我挑出最值得投的 3 个/ }).click()
    await main.getByText('筛选出的本地候选岗位').waitFor()
    await main.getByText(/定制简历草稿已备好/).waitFor()
    await main.getByText('补充 8 人门店大促排班细节').waitFor()
    await main.getByText('统筹 8 人门店大促排班与复盘').waitFor()
    // 点击「针对此岗改简历」绝不在可见文本暴露 platform=/jobId=，而是走结构化上下文
    await main.getByRole('button', { name: '针对此岗改简历' }).first().click()
    assert.doesNotMatch(streamPayloads[1].message, /platform=|jobId=/)
    assert.equal(streamPayloads[1].platform, 'boss')
    assert.equal(streamPayloads[1].jobId, 101)
    // B8: 点击追问按钮自动绑定 workspaceId / expectedUpdatedAt / questionId 并随回答发送
    await main.getByRole('button', { name: /大促期间 GMV 增长了多少/ }).first().click()
    await main.getByLabel('向择栖参谋提问').fill('GMV 同比增长了 35%')
    await main.getByRole('button', { name: '发送' }).click()
    assert.equal(streamPayloads[2].workspaceId, 42)
    assert.equal(streamPayloads[2].expectedUpdatedAt, '2027-01-01T15:00:00')
    assert.equal(streamPayloads[2].questionId, 'q1')
    // 确认记住并支持一键撤销
    await main.getByRole('button', { name: '确认记住' }).first().click()
    await main.getByText('已记住', { exact: true }).first().waitFor()
    await main.getByRole('button', { name: '撤销', exact: true }).first().click()
    await main.getByText('已撤销', { exact: true }).first().waitFor()
    assert.deepEqual(proposalCalls, [['confirm', '1'], ['undo', '1']])
    // 隐私模式遮蔽对话与卡片内容（含定制摘要、改动点与经历追问）
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    assert.equal(await main.getByText('统筹 8 人门店大促排班与复盘').first().evaluate(el => el.classList.contains('privacy-mask')), true)
    assert.equal(await main.getByText('突出 8 人团队排班与大促复盘').first().evaluate(el => el.classList.contains('privacy-mask')), true)
    assert.equal(await main.getByText(/大促期间 GMV 增长了多少/).first().evaluate(el => el.classList.contains('privacy-mask')), true)
  })

  test('M3.5 职业档案只读展示求职意向、管理菜单打开历史恢复默认取消与隐私遮蔽', async t => {
    const data = careerWorkspace()
    const page = await openPage(t, '/assistant', path => {
      if (path === '/api/career') return data
      if (path === '/api/career/dossier') return { __raw: true, response: { status: 400, json: { message: '请核对填写内容' } } }
    })
    const main = page.getByRole('main')
    await main.getByRole('tab', { name: /我的资料/ }).click()
    const drawer = main.getByRole('region', { name: '我的资料' })
    await drawer.getByRole('link', { name: /前往求职意向/ }).waitFor()
    await drawer.getByText('8–12K').waitFor()
    await openManageMenuItem(drawer, page, '历史版本')
    await drawer.locator('summary').click()
    await drawer.getByRole('button', { name: '恢复此版' }).click()
    await page.getByRole('button', { name: '取消', exact: true }).and(page.locator(':focus')).waitFor()
    await page.keyboard.press('Enter')
    await page.getByRole('dialog').waitFor({ state: 'hidden' })
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    assert.equal(await drawer.getByText('旧版摘要').evaluate(el => el.classList.contains('privacy-mask')), true)
    assert.equal(await drawer.getByText(/8–12K/).evaluate(el => el.classList.contains('privacy-mask-strong')), true)
    await drawer.getByRole('button', { name: '编辑', exact: true }).click()
    const dialog = page.getByRole('dialog')
    await dialog.getByRole('button', { name: '保存画像' }).click()
    await dialog.getByText('请核对填写内容').waitFor()
    await dialog.getByRole('button', { name: '取消' }).click()
    assert.equal(await drawer.getByText('请核对填写内容').count(), 0)
  })

  test('M3.5 零手填预览、AI 提炼草稿确认、批量忽略历史线索与快照覆盖提示', async t => {
    const data = careerWorkspace()
    data.current = null
    data.entries.push({
      id: 'legacy-1', title: '简历中的经历', category: 'CAREER_FACT', content: '电子商务主管 · 电商部',
      status: 'PROPOSED', trackId: null, locked: false, needsRecheck: false,
      updatedAt: data.observedAt, ttlTier: 'PERMANENT',
      factMeta: { factOrigin: 'RESUME_EXTRACTED', reuseScope: 'ALL_RELATED', experienceAnchor: '' },
    })
    const calls = []
    const page = await openPage(t, '/assistant', (path, req) => {
      if (path === '/api/career') return data
      if (req.method() === 'GET' || !path.startsWith('/api/career/')) return
      calls.push(path)
      if (path === '/api/career/dossier/ai-draft') {
        return { stageSummary: '5年电商与门店运营经验', strengths: '社群分层与排班带教', gaps: '待补数据复盘', sourceMasterId: 11, sourceMasterTitle: '电商主管', modelUsed: 'mock-gpt' }
      }
      if (path === '/api/career/memory/pending/dismiss-all') {
        data.entries = data.entries.filter(e => e.status !== 'PROPOSED')
        data.revision++
        return { dismissed: 1 }
      }
      if (path === '/api/career/memory/store') {
        return { __raw: true, response: { status: 400, json: { message: '请核对经历' } } }
      }
      data.revision++
      return { ok: true }
    })
    const main = page.getByRole('main')
    await main.getByRole('tab', { name: /我的资料/ }).click()
    const drawer = main.getByRole('region', { name: '我的资料' })
    const button = name => drawer.getByRole('button', { name })
    // 未建档时直接零手填预览母版内容
    await drawer.getByText('专注社区门店与私域运营').waitFor()
    await drawer.getByText('社群运营').waitFor()
    // 历史待确认线索支持一键全部忽略，清空后横幅消失
    await drawer.getByText('电子商务主管 · 电商部').waitFor()
    assert.equal(await drawer.getByText('简历中的经历').count(), 0)
    await button('全部忽略').click()
    await page.getByRole('dialog').getByRole('button', { name: '确认', exact: true }).click()
    await drawer.getByText('待核对的历史线索').waitFor({ state: 'hidden' })
    // AI 提炼仅打开预览草稿，取消不写库
    await button('AI 提炼').click()
    const aiDialog = page.getByRole('dialog', { name: '核对 AI 提炼的职业画像' })
    assert.equal(await aiDialog.getByLabel('职业阶段与定位').inputValue(), '5年电商与门店运营经验')
    await aiDialog.getByRole('button', { name: '取消' }).click()
    // 补充经历移除方向后强制重选，快照恢复提示覆盖范围
    await button('编辑记录').click()
    const editor = page.getByRole('dialog')
    const track = editor.getByRole('combobox', { name: '指定求职方向' })
    assert.equal(await track.inputValue(), '')
    assert.equal(await editor.getByRole('button', { name: '确认保存' }).isDisabled(), true)
    await track.selectOption('2')
    await editor.getByRole('button', { name: '确认保存' }).click()
    await editor.getByText('请核对经历').waitFor()
    await editor.getByRole('button', { name: '取消' }).click()
    assert.equal(await drawer.getByText('请核对经历').count(), 0)
    await button('锁定记录').click()
    await openManageMenuItem(drawer, page, '时光机快照')
    await button('恢复').click()
    await page.getByText(/快照之后还有改动/).waitFor()
    await page.getByRole('button', { name: '取消', exact: true }).and(page.locator(':focus')).waitFor()
    await page.keyboard.press('Enter')
    await page.getByRole('dialog').waitFor({ state: 'hidden' })
    assert.deepEqual(calls, ['/api/career/memory/pending/dismiss-all', '/api/career/dossier/ai-draft', '/api/career/memory/store', '/api/career/memory/store/lock'])
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    assert.equal(await drawer.getByText('保存的快照').evaluate(el => el.classList.contains('privacy-mask')), true)
  })

  test('M3 本机体检可按来源筛选，搜索不把内容放进网址，隐私模式遮蔽并禁用文件操作', async t => {
    const view=careerWorkspace()
    view.health={pending:0,expired:1,review:0,recheck:1,duplicates:0,conversions:[
      {revision:'12@2026-12-22T09:00:00',title:'商业运营岗位定稿',contacted:3,replies:1,interviews:1,offers:0},
    ]}
    view.entries.push({id:'note',category:'PREFERENCE_EXPLICIT',title:'通勤计划',content:'单程四十分钟',status:'ACTIVE',
      ttlTier:'EPHEMERAL',sourceType:'USER_MANUAL',expiresAt:'2026-01-01T00:00',updatedAt:view.observedAt})
    const lookups=[]
    const page=await openPage(t,'/assistant?tab=memory',(path,req)=>{
      if(path==='/api/career') return view
      if(path==='/api/career/memory/search') {
        lookups.push([req.method(),req.headers()['x-zeqi-request'],new URL(req.url()).search,req.postDataJSON().query])
        return {ids:['store']}
      }
    })
    const drawer=page.getByRole('region',{name:'我的资料'})
    const button=name=>drawer.getByRole('button',{name})
    await openManageMenuItem(drawer, page, '记忆体检')
    await drawer.getByText('不同简历版本的求职反馈').waitFor()
    await drawer.getByRole('table').getByText(/商业运营岗位定稿/).waitFor()
    assert.doesNotMatch(await drawer.getByRole('table').innerText(),/简历 12/)
    await button('已到期').click()
    await drawer.getByText('通勤计划').waitFor()
    await drawer.getByRole('searchbox').fill('门店排班')
    await drawer.getByText('搜索结果 · 1 条').waitFor()
    assert.equal(await drawer.getByText('通勤计划').count(),0)
    assert.deepEqual(lookups,[['POST','1','','门店排班']])
    // 与全局快捷键约定一致，输入法编辑期间不抢键。
    await drawer.getByRole('searchbox').press('Tab')
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    await drawer.getByRole('button', { name: '管理', exact: true }).click()
    assert.ok(await page.locator('.zeqi-menu-popover button', { hasText: '导入资料' }).isDisabled())
    assert.ok(await page.locator('.zeqi-menu-popover button', { hasText: '导出资料' }).isDisabled())
    await page.keyboard.press('Escape')
    assert.ok(await drawer.getByRole('searchbox').evaluate(e=>e.classList.contains('privacy-mask-strong')))
    assert.ok(await drawer.getByRole('table').evaluate(e=>!!e.closest('.privacy-mask-strong')))
  })

  test('M3 替换须明确勾选，冲突留在弹窗，导出携带修订号和本地校验头',async t=>{
    const view=careerWorkspace()
    const calls=[]
    const page=await openPage(t,'/assistant?tab=memory',(path,req)=>{
      if (path==='/api/career') return view
      if (path.startsWith('/api/career/transfer/')) {
        calls.push([path,new URL(req.url()).searchParams.get('revision'),req.headers()['x-zeqi-request'],req.method()])
        if (path.endsWith('export')) return {__raw:true,response:{status:200,headers:{'content-disposition':'attachment; filename="zeqi-career.md"'},body:'# 测试资料'}}
        assert.equal(new URL(req.url()).searchParams.get('mode'),'REPLACE')
        assert.equal(req.postData(),'{"formatVersion":1}')
        return {__raw:true,response:{status:409,json:{message:'资料已变化，请核对后重试'}}}
      }
    })
    const drawer=page.getByRole('region',{name:'我的资料'})
    await openManageMenuItem(drawer, page, '导入资料')
    const dialog=page.getByRole('dialog')
    await dialog.locator('input[type=file]').setInputFiles({name:'sample.json',mimeType:'application/json',buffer:Buffer.from('{"formatVersion":1}')})
    await dialog.getByRole('radio',{name:/替换/}).check()
    const submit=dialog.getByRole('button',{name:'确认导入'})
    assert.ok(await submit.isDisabled())
    await dialog.getByRole('checkbox').check()
    await submit.click()
    await dialog.getByText(/资料已变化/).waitFor()
    await dialog.locator('input[type=file]').setInputFiles({name:'other.json',mimeType:'application/json',buffer:Buffer.from('{}')})
    await dialog.getByRole('alert').waitFor({state:'hidden'})
    assert.ok(await submit.isDisabled())
    await dialog.getByRole('button',{name:'取消'}).click()
    await openManageMenuItem(drawer, page, '导出资料')
    await dialog.getByRole('combobox').selectOption('md')
    const download=page.waitForEvent('download')
    await dialog.getByRole('button',{name:'下载资料'}).click()
    assert.equal((await download).suggestedFilename(),'zeqi-career.md')
    assert.deepEqual(calls,[['/api/career/transfer/import','2','1','POST'],['/api/career/transfer/export','2','1','POST']])
  })

  test('M3 修复搜索后沿用查询词，资料版本号不变也会重新检索',async t=>{
    const view=careerWorkspace()
    view.health={pending:0,expired:0,review:0,recheck:0,duplicates:0,conversions:[]}
    const queries=[]
    const page=await openPage(t,'/assistant?tab=memory',(path,req)=>{
      if(path==='/api/career') return view
      if(path==='/api/career/memory/search') {
        queries.push(req.postDataJSON().query)
        return {ids:queries.length>1 ? ['store'] : []}
      }
      if(path==='/api/career/memory/rebuild') {
        assert.equal(new URL(req.url()).searchParams.get('revision'),'2')
        view.observedAt='2026-12-22T11:01:00'
        return {}
      }
    })
    const drawer=page.getByRole('region',{name:'我的资料'})
    await openManageMenuItem(drawer, page, '记忆体检')
    await drawer.getByRole('searchbox').fill('排班')
    await drawer.getByText('搜索结果 · 0 条').waitFor()
    await drawer.getByRole('button',{name:'修复搜索'}).click()
    await page.getByRole('dialog').getByRole('button',{name:'确认',exact:true}).click()
    await drawer.getByText('搜索结果 · 1 条').waitFor()
    await drawer.getByText('店长经历').waitFor()
    assert.deepEqual(queries,['排班','排班'])
  })

  test('M3 桌面导出冲突可在弹窗刷新，取消或失败保留窗口，成功才关闭',async t=>{
    const view=careerWorkspace()
    const revisions=[]
    const content='{"formatVersion":1,"entries":[]}'
    const page=await openPage(t,'/assistant?tab=memory',(path,req)=>{
      if (path==='/api/career') return view
      if (path==='/api/career/transfer/export') {
        revisions.push(new URL(req.url()).searchParams.get('revision'))
        if (revisions.length===1) {
          view.revision=3
          return {__raw:true,response:{status:409,json:{message:'请刷新版本后导出'}}}
        }
        return {__raw:true,response:{status:200,headers:{'content-disposition':'attachment; filename="zeqi-career.json"'},body:content}}
      }
    })
    const drawer=page.getByRole('region',{name:'我的资料'})
    await openManageMenuItem(drawer, page, '导出资料')
    // 在应用所在页面安装替身，通过 DOM 读取调用记录，避免测试驱动的隔离上下文影响结果。
    await page.addScriptTag({content:`
      const calls=[]
      window.__TAURI__={core:{invoke:async(cmd,input)=>{
        if(cmd!=='save_exported_file') return null
        calls.push(input)
        document.documentElement.dataset.saveCalls=JSON.stringify(calls)
        if (calls.length===1) return {saved:false}
        if (calls.length===2) throw new Error('保存位置不可写')
        return {saved:true,fileName:input.defaultName}
      }}}
    `})
    const dialog=page.getByRole('dialog',{name:'导出职业资料'})
    const submit=dialog.getByRole('button',{name:'下载资料'})
    await submit.click()
    await dialog.getByText('请刷新版本后导出').waitFor()
    await dialog.getByRole('button',{name:'刷新资料'}).click()
    await submit.click()
    await page.locator('html[data-save-calls]').waitFor({state:'attached'})
    await submit.waitFor()
    assert.equal(await dialog.isVisible(),true)
    await submit.click()
    await dialog.getByText('保存位置不可写').waitFor()
    await submit.click()
    await dialog.waitFor({state:'hidden'})
    assert.deepEqual(revisions,['2','3','3','3'])
    assert.deepEqual(JSON.parse(await page.locator('html').getAttribute('data-save-calls')),Array(3).fill({defaultName:'zeqi-career.json',content}))
  })

  test('M3 设置页隐私模式同时遮蔽试跑开场白和外发提示词',async t=>{
    const page=await openPage(t,'/env-config?tab=ai-policy',path=>{
      if(path==='/api/ai/config') return {success:true,data:{prompt:'测试模板'}}
      if(path==='/api/boss/config') return {success:true,config:{enableAi:1}}
      if(path==='/api/ai/routing/overview') return {success:true,anyConfigured:true}
      if(path==='/api/ai/greeting/preview') return {
        success:true,mode:'DRY_RUN_LLM',generatedGreeting:'有团队培训经验的问候语',renderedPrompt:'模拟外发内容和门店职责',
        sampleSource:'示例岗位',careerSource:'已参考 1 条经历',
      }
    })
    await page.getByRole('button',{name:'AI 试跑生成效果'}).click()
    const message=page.getByText('有团队培训经验的问候语',{exact:true})
    const prompt=page.getByText('模拟外发内容和门店职责',{exact:true})
    await message.waitFor()
    if (!await prompt.isVisible()) await page.getByRole('button',{name:/展开查看完整外发/}).click()
    await prompt.waitFor()
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    for(const field of [message,prompt]) {
      assert.match(await field.evaluate(el=>getComputedStyle(el).filter),/blur\(/)
    }
  })

  test('both 0-Key resume actions explicitly disable AI', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(false))
    await page.getByRole('tab', { name: /我的简历/ }).waitFor()
    await page.getByText('简历正文预览').waitFor()
    await openResumeMoreTool(page, '在线同步与体检')
    await page.getByRole('button', { name: '返回简历正文' }).waitFor()
    const [compare] = await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/resumes/compare-online')),
      page.getByRole('button', { name: '开始一致性体检（0-Key）', exact: true }).click(),
    ])
    assert.equal(compare.postDataJSON().useAi, false)

    await page.getByRole('tab', { name: 'HR 首屏「个人优势」' }).click()
    const [advantage] = await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/resumes/1/optimize-advantage')),
      page.getByRole('button', { name: '诊断并生成个人优势（0-Key）', exact: true }).click(),
    ])
    assert.equal(advantage.postDataJSON().useAi, false)
  })

  test('M2 手改保存后退出编辑，保留其他追问输入，职业资料冲突刷新后可重试', async t => {
    const draft = {
      sourceResumeId:1, baseMarkdown:'原稿', tailoredMarkdown:'门店带教', tailoredGreeting:'您好',
      careerRevision:7, changeSummary:'突出培训经验', followUpQuestions:[
        {id:'q1',question:'带教几人？',answer:'两名新人'},
        {id:'q2',question:'怎么开展培训？'},
        {id:'q3',question:'是否负责排班？'},
      ],
    }
    const resume = {id:42,title:'门店运营',resumeKind:'TAILORED',tailorMode:'GENERAL',targetPlatform:'custom',
      parentResumeId:1,hasAccepted:false,hasPendingCandidate:true,pendingCandidate:draft,updatedAt:'2026-12-23T10:12:00'}
    const facts = []
    let loads=0
    const page = await openPage(t,'/resumes?resumeId=42&edit=1',(path,req)=>{
      if (path==='/api/resumes') return {success:true,aiConfigured:true,resumes:[resume]}
      if (path==='/api/tracks') return {success:true,tracks:++loads===1 ? [] : [{id:8,name:'零售方向'}]}
      if (path==='/api/resumes/42') return {success:true,resume,draft:{structuredMarkdown:''}}
      if (path==='/api/resumes/42/versions/edit') {
        draft.tailoredMarkdown=req.postDataJSON().markdown
        resume.updatedAt='2026-12-23T10:13:00'
        return {success:true,detail:{resume}}
      }
      if (path==='/api/resumes/42/versions/fact') {
        facts.push(req.postDataJSON())
        draft.careerRevision++
        if (facts.length===1) return {__raw:true,response:{status:409,json:{message:'职业资料已更新，请核对后重试'}}}
        draft.followUpQuestions[0].savedFactId='saved'
        resume.updatedAt='2026-12-23T10:14:00'
        return {success:true,factId:'saved'}
      }
    })
    const main=page.getByRole('main')
    const editor=main.getByRole('textbox',{name:'简历正文'})
    await editor.waitFor()
    await main.getByRole('button',{name:'跳过',exact:true}).last().click()
    const answer=main.getByRole('textbox',{name:'你的回答'})
    await answer.fill('通过实操演示')
    await main.getByRole('checkbox',{name:'同时保存到我的职业经历'}).check()
    await main.getByRole('combobox',{name:'复用范围'}).selectOption('TRACK_ONLY')
    const save=main.getByRole('button',{name:'确认保存经历'})
    assert.equal(await save.isDisabled(),true)
    await editor.fill('由我带教两名新人')
    await main.getByRole('button',{name:'保存草稿'}).click()
    await main.getByRole('button',{name:'编辑正文'}).waitFor()
    assert.equal(await editor.count(),0)
    assert.equal(await answer.inputValue(),'通过实操演示')
    assert.equal(await main.getByText('是否负责排班？').count(),0)
    await save.click()
    await page.getByText('职业资料已更新，请核对后重试').waitFor()
    await save.click()
    await main.getByText('已保存至职业经历',{exact:true}).waitFor()
    assert.deepEqual(facts.map(x=>[x.careerRevision,x.trackId,x.expectedUpdatedAt]),[
      [7,8,'2026-12-23T10:13:00'],[8,8,'2026-12-23T10:13:00'],
    ])
    assert.equal(await answer.inputValue(),'通过实操演示')
    assert.ok(await main.getByText('突出培训经验').first().evaluate(el=>el.classList.contains('privacy-mask')))
  })

  test('M2 新建窗口就地显示校验与版本冲突，保留输入，关闭后清除旧错误', async t => {
    const master={id:1,title:'测试母版',resumeKind:'MASTER',active:true,fileExt:'md'}
    const resume={id:42,title:'零售优化',resumeKind:'TAILORED',targetPlatform:'custom',parentResumeId:1,
      tailorMode:'GENERAL',targetJobStatusBucket:'GENERAL',targetJobStatusLabel:'通用优化',hasAccepted:true}
    const page=await openPage(t,'/resumes?tab=tailored',(path)=>{
      if (path==='/api/resumes') return {success:true,aiConfigured:true,activeResumeId:1,resumes:[master,resume]}
      if (path==='/api/resumes/1/tailor') return {__raw:true,response:{status:409,json:{message:'其他页面已保存新版本'}}}
    })
    const button=(root,name)=>root.getByRole('button',{name,exact:true})
    await page.getByText('通用优化',{exact:true}).first().waitFor({state:'attached'})
    const open=button(page,'新建简历优化')
    const dialog=page.getByRole('dialog',{name:'生成 AI 简历优化方案'})
    await button(dialog,'粘贴外部 JD').click()
    const generate=async()=>{
      await button(dialog,'生成简历优化').click()
      await button(page,'确认生成').click()
    }
    await generate()
    await dialog.getByText(/请粘贴至少 15 字/).waitFor()
    const jd=dialog.locator('textarea').first()
    await jd.fill('负责商超门店的现场陈列和库存管理，定期盘点及补货。')
    await generate()
    await dialog.getByText('其他页面已保存新版本').waitFor()
    assert.match(await jd.inputValue(),/现场陈列/)
    await button(dialog,'关闭弹窗').click()
    await open.click()
    await dialog.waitFor()
    assert.equal(await dialog.getByRole('alert').count(),0)
  })

  test('M2 定稿正文有未保存修改时禁止更换、移除和生成图简', async t => {
    const resume={id:42,title:'零售定稿',resumeKind:'TAILORED',targetPlatform:'custom',tailorMode:'TRACK',
      parentResumeId:1,hasAccepted:true,hasImageResume:true,imageUrl:'/image.png',updatedAt:'2026-12-23T10:12:00'}
    const page=await openPage(t,'/resumes?resumeId=42&edit=1',(path,req)=>{
      if (path==='/api/resumes') return {success:true,resumes:[resume]}
      if (path==='/api/resumes/42') return {success:true,resume,draft:{structuredMarkdown:'一份定稿'}}
      if (path==='/api/resumes/42/content') {
        resume.updatedAt='2026-12-23T10:13:00'
        return {success:true,resume,draft:{structuredMarkdown:req.postDataJSON().structuredMarkdown}}
      }
    })
    const main=page.getByRole('main')
    await main.getByRole('textbox',{name:'简历正文'}).fill('保存前保留本地输入')
    for (const name of ['替换图片','移除','按定制正文一键生成']) {
      assert.equal(await main.getByRole('button',{name}).isDisabled(),true)
    }
    assert.equal(await main.getByText('外部网申指引').count(),0)
    await main.getByText('方向优化',{exact:true}).first().waitFor()
    await main.getByRole('button',{name:'保存定稿'}).click()
    await main.getByRole('button',{name:'编辑正文'}).waitFor()
    assert.equal(await main.getByRole('textbox',{name:'简历正文'}).count(),0)
    await main.getByText('保存前保留本地输入',{exact:true}).first().waitFor()
  })

  test('M2 保存时切回列表，刷新卡片且不抢回详情', async t => {
    let finish
    const waitForSave=new Promise(resolve=>{ finish=resolve })
    const resume={id:42,title:'旧标题',resumeKind:'TAILORED',tailorMode:'GENERAL',targetPlatform:'custom',
      parentResumeId:1,hasAccepted:false,hasPendingCandidate:true,updatedAt:'2026-12-23T10:12:00',
      pendingCandidate:{baseMarkdown:'原稿',tailoredMarkdown:'旧正文',sourceResumeId:1}}
    const page=await openPage(t,'/resumes?resumeId=42&edit=1',async path=>{
      if (path==='/api/resumes') return {success:true,resumes:[resume]}
      if (path==='/api/resumes/42') return {success:true,resume,draft:{structuredMarkdown:''}}
      if (path==='/api/resumes/42/versions/edit') {
        await waitForSave
        resume.title='刷新后标题'
        resume.updatedAt='2026-12-23T10:13:00'
        return {success:true,detail:{resume}}
      }
    })
    const main=page.getByRole('main')
    await main.getByRole('textbox',{name:'简历正文'}).fill('保留我的修改')
    const started=page.waitForRequest(req=>req.url().endsWith('/42/versions/edit'))
    await main.getByRole('button',{name:'保存草稿'}).click()
    await started
    await main.getByRole('button',{name:/全部定制稿/}).click()
    await main.getByText('旧标题',{exact:true}).waitFor()
    finish()
    await main.getByText('刷新后标题',{exact:true}).waitFor()
    assert.equal(await main.getByText('候选正文',{exact:true}).count(),0)
    assert.equal(await main.getByText('外部 JD',{exact:true}).filter({visible:true}).count(),0)
  })

  test('M2 候选稿不进入投递，采纳带版本，冲突时保留本地编辑', async t => {
    const draft = {
      sourceResumeId: 1, baseMarkdown: '# 简历\n- 协助排班', tailoredMarkdown: '# 简历\n- 协助门店排班',
      tailoredGreeting: '候选问候语', generationMode: 'LOCKED', changeSummary: '调整一段经历',
      careerRevision: 7, keywordAlignments: [], followUpQuestions: [
        { id: 'q1', question: '带教过几位同事？', reason: '确认带教范围', experienceAnchor: '门店' },
      ],
    }
    const resume = {
      id: 42, title: '运营候选稿', fileExt: 'md', resumeKind: 'TAILORED', targetPlatform: 'boss',
      targetJobId: 3, targetTrackId: 1, parentResumeId: 1, hasAccepted: true,
      updatedAt: '2026-12-23T10:12:00', pendingCandidate: draft, hasPendingCandidate: true,
    }
    const writes = []
    const page = await openPage(t,'/resumes?resumeId=42', (path, req) => {
      if (path==='/api/resumes') return {success:true,aiConfigured:true,resumes:[resume]}
      if (path==='/api/resumes/42') return {success:true,resume,summaryText:'旧开场白',draft:{structuredMarkdown:'旧定稿'}}
      if (path==='/api/resumes/42/versions/accept') {
        writes.push(req.postDataJSON())
        return {__raw:true,response:{status:409,json:{message:'请保留当前修改，刷新后再操作'}}}
      }
    })
    const main=page.getByRole('main')
    await main.getByText('协助门店排班',{exact:true}).first().waitFor()
    assert.equal(await main.getByRole('button',{name:'立即去 Boss 打招呼'}).count(),0)
    await main.getByRole('button',{name:'查看当前定稿'}).click()
    await main.getByText('旧定稿',{exact:true}).waitFor()
    await main.getByRole('button',{name:'查看候选稿'}).click()
    await main.getByRole('button',{name:'跳过',exact:true}).click()
    await main.getByRole('button',{name:'编辑正文'}).click()
    const editor=main.getByRole('textbox',{name:'简历正文'})
    await editor.fill('保留手改')
    await main.getByRole('button',{name:'采纳为本岗定稿'}).click()
    const dialog=page.getByRole('dialog',{name:'确认采纳新版？'})
    await dialog.getByText('完整逐行对比').waitFor()
    await dialog.getByRole('button',{name:'确认采纳新版'}).click()
    await page.getByText('请保留当前修改，刷新后再操作').waitFor({state:'attached'})
    await dialog.getByRole('alert').waitFor()
    assert.equal(await dialog.isVisible(),true)
    await dialog.getByRole('button',{name:'取消'}).click()
    assert.equal(await editor.inputValue(),'保留手改')
    assert.deepEqual(writes,[{markdown:'保留手改',greeting:'候选问候语',expectedUpdatedAt:resume.updatedAt}])
  })

  test('简历中心保留被拒绝的开场白，收到对应岗位的受理凭据后才关闭', async (t) => {
    const draft = '您好，想了解活动策划岗位。'
    const resume = {
      id: 78, title: '模拟优化稿', resumeKind: 'TAILORED', targetPlatform: 'boss',
      targetJobId: 42, targetJobTitle: '活动策划', targetTrackId: 3, summaryText: draft,
    }
    const selection = { resumeId: 78, trackId: 3, source: 'JOB_TAILORED', imageSha256: null }
    const requests = []
    let release
    const waiting = new Promise(resolve => { release = resolve })
    const page = await openPage(t, '/resumes?resumeId=78', async (endpoint, request) => {
      if (endpoint === '/api/resumes') return { success: true, resumes: [resume] }
      if (endpoint === '/api/resumes/78') return { success: true, resume, sanitizedText: '活动策划经历' }
      if (endpoint === '/api/boss/config/resume-preview') return { ...selection, selection, hasImage: false }
      if (endpoint !== '/api/scoring/boss/batch-deliver/enqueue') return { success: false }
      const payload = request.postDataJSON()
      requests.push(payload)
      if (requests.length === 1) {
        await waiting
        return { __raw: true, response: { status: 409, json: { success: false, message: '岗位已变化，请核对' } } }
      }
      return { success: true, receipt: {
        requestId: payload.requestId, jobId: 42, platform: 'boss', itemId: 'item-42', runId: 'run-42',
      } }
    })
    await page.getByRole('button', { name: '编辑正文' }).waitFor()
    await page.getByRole('button', { name: '立即去 Boss 打招呼' }).click()
    const modal = page.getByRole('dialog', { name: '发送打招呼前确认' })
    const confirm = modal.getByRole('button', { name: '确认并发送打招呼' })
    await confirm.click()
    try {
      await modal.getByText('正在确认是否加入队列，请稍候').waitFor()
      assert.equal(await modal.getByRole('button', { name: /正在确认是否加入/ }).isDisabled(), true)
    } finally { release() }
    await modal.getByText('岗位已变化，请核对').waitFor()
    assert.equal(await modal.locator('textarea').inputValue(), draft)
    await confirm.click()
    await modal.waitFor({ state: 'detached' })
    await page.getByText(/已加入 Boss 打招呼队列/).waitFor()
    assert.equal(requests.length, 2)
    assert.deepEqual(requests[1].items[0].expectedResume, selection)
    assert.equal(requests[1].items[0].customGreeting, draft)
    assert.equal(requests[1].items[0].trackId, 3)
    assert.equal(requests[1].items[0].jobId, 42)
  })

  test('holding Enter only opens the AI confirmation', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(true))
    await openResumeMoreTool(page, '在线同步与体检')
    await page.getByRole('button', { name: '开始一致性体检（AI 增强）', exact: true }).focus()
    await page.keyboard.down('Enter')
    const dialog = page.getByRole('dialog', { name: '确认发起 AI 简历一致性体检？' })
    await dialog.waitFor()
    assert.equal(await dialog.getByRole('button', { name: '取消', exact: true })
      .evaluate((button) => document.activeElement === button), true)
    await page.keyboard.down('Enter')
    await page.keyboard.up('Enter')
    assert.equal(await dialog.isVisible(), true)

    const [request] = await Promise.all([
      page.waitForRequest((incoming) => incoming.url().endsWith('/api/resumes/compare-online')),
      dialog.getByRole('button', { name: '确认体检', exact: true }).click(),
    ])
    assert.equal(request.postDataJSON().useAi, true)
  })

  test('更新日志仅在存在匹配条目时标记当前版本', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(false), { ...defaultAuthStatus, runMode: 'SERVER' })
    const trigger = page.getByRole('button', { name: /版本更新日志/ }).first()
    const running = (await trigger.getAttribute('aria-label')).match(/（当前 ([^）]+)）/)?.[1]
    assert.ok(running)
    await trigger.click()
    const entries = page.locator('section button[aria-expanded]').filter({ hasText: /^v\d+\./ })
    await entries.first().waitFor()
    const versions = await entries.evaluateAll((buttons) => buttons.map((b) => b.querySelector('span').textContent))
    const tagged = await entries.filter({ hasText: '当前版本' }).allTextContents()
    assert.equal(tagged.length, versions.includes(running) ? 1 : 0)
    if (tagged.length) assert.ok(tagged[0].startsWith(running + '当前版本'))

    await page.getByRole('button', { name: '展开全部历史' }).click()
    const label = tagged.length ? '仅展开当前版本' : '仅展开最新记录'
    await page.getByRole('button', { name: label }).click()
    const expanded = await entries.evaluateAll((buttons) => buttons
      .filter((b) => b.getAttribute('aria-expanded') === 'true')
      .map((b) => b.querySelector('span').textContent))
    assert.deepEqual(expanded, [tagged.length ? running : versions[0]])
  })

  function collectionApi({ platform = 'boss', removed = false, beforeWeightSave, beforeBindingsResponse } = {}) {
    const tracks = ['数据方向', '运营方向', '研究方向'].map((name, index) => ({
      id: index + 1, name, enabled: true, isDefault: index === 0, colorTag: 'celadon',
      priority: 100, quotaWeight: 1, platforms: index < 2 ? [platform] : [], searchKeywords: [name],
      matchedJobCount: 0, sGradeCount: 0, aGradeCount: 0,
    }))
    let bound = tracks.slice(0, 2)
    const expectations = removed ? [{
      id: 1, platform, expectId: 'removed-test', expectLabel: '数据方向',
      enabled: false, removedOnPlatform: true, trackId: 1,
    }] : []
    return async (endpoint, request) => {
      if (endpoint === `/api/${platform}/config`) return { success: true, config: { enableKeywordSearch: 1 }, options: {} }
      if (endpoint === `/api/tracks/platform/${platform}`) return { success: true, tracks, boundTracks: bound }
      if (endpoint === `/api/platforms/${platform}/expectations`) {
        return { success: true, supported: true, expectations }
      }
      if (endpoint === `/api/tracks/platform/${platform}/bindings`) {
        const { trackIds } = request.postDataJSON()
        bound = tracks.filter((track) => trackIds.includes(track.id))
        const snapshot = structuredClone({ success: true, tracks, boundTracks: bound })
        await beforeBindingsResponse?.()
        return snapshot
      }
      if (endpoint === '/api/tracks/1' && request.method() === 'PUT') {
        await beforeWeightSave?.()
        tracks[0].quotaWeight = request.postDataJSON().quotaWeight
        return { success: true, track: tracks[0] }
      }
    }
  }

  const openQuota = (page) => page.getByRole('button', { name: '分配比重', exact: true }).click()
  const weight = (page, pressed) => page.getByRole('button', { name: '设置 数据方向 的采集比重为 3 倍', pressed })

  async function saveWeight(page) {
    const [response] = await Promise.all([
      page.waitForResponse((result) => result.url().endsWith('/api/tracks/1') && result.request().method() === 'PUT'),
      weight(page, false).click(),
    ])
    assert.equal((await response.json()).track.quotaWeight, 3)
  }

  test('the BOSS quota selection survives leaving and reopening configuration', async (t) => {
    const page = await openPage(t, '/boss?tab=config', collectionApi())
    await openQuota(page)
    await saveWeight(page)
    await page.getByRole('tab', { name: '岗位列表', exact: true }).click()
    await page.getByRole('tab', { name: '平台配置', exact: true }).click()
    await openQuota(page)
    await weight(page, true).waitFor()
  })

  test('a removed platform expectation keeps editable keyword collection controls', async (t) => {
    const page = await openPage(t, '/boss?tab=config', collectionApi({ removed: true }))
    await page.getByText(/已在Boss直聘删除/).waitFor()
    await page.getByRole('switch', { name: '启用或停用 数据方向 采集', checked: true }).waitFor()
    await openQuota(page)
    await saveWeight(page)
    await weight(page, true).waitFor()
  })

  test('a late bindings response cannot roll back a confirmed quota weight', async (t) => {
    let finishWeight
    let finishBindings
    let reportBindingsRead
    const weightCanFinish = new Promise((resolve) => { finishWeight = resolve })
    const bindingsCanFinish = new Promise((resolve) => { finishBindings = resolve })
    const bindingsRead = new Promise((resolve) => { reportBindingsRead = resolve })
    t.after(() => { finishWeight(); finishBindings() })

    const page = await openPage(t, '/liepin?tab=config', collectionApi({
      platform: 'liepin',
      beforeWeightSave: () => weightCanFinish,
      beforeBindingsResponse: () => {
        reportBindingsRead()
        return bindingsCanFinish
      },
    }))
    await openQuota(page)
    await Promise.all([
      page.waitForRequest((request) => request.url().endsWith('/api/tracks/1')),
      weight(page, false).click(),
    ])
    await page.getByRole('tab', { name: '岗位列表', exact: true }).click()
    await page.getByRole('tab', { name: '平台配置', exact: true }).click()
    await page.getByRole('button', { name: /1 个未启用方向/ }).click()
    await page.getByRole('switch', { name: '启用或停用 研究方向 采集', checked: false }).click()
    await bindingsRead

    const weightSaved = page.waitForResponse((response) => response.url().endsWith('/api/tracks/1'))
    finishWeight()
    await weightSaved
    await openQuota(page)
    await weight(page, true).waitFor()
    finishBindings()
    await page.getByRole('switch', { name: '启用或停用 研究方向 采集', checked: true }).waitFor()
    await weight(page, true).waitFor()
  })

  test('auth lock hides all tabs immediately during pending logout/500 and discards stale status responses', async (t) => {
    let releaseLogout
    let logoutFail = true
    let delayNextStatus = false
    let releaseDelayedStatus
    let delayedStatusStarted
    const delayedStatusInFlight = new Promise((resolve) => { delayedStatusStarted = resolve })
    const lockedDesktopAuth = {
      ...defaultAuthStatus,
      lockEnabled: true,
      passwordConfigured: true,
      authenticated: true,
      canDisableInUi: true,
      activeSessionCount: 1,
    }
    const context = await browser.newContext()
    t.after(() => context.close())
    await context.route('**/*', async (route) => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname.startsWith('/api/')) {
        if (url.pathname.endsWith('/stream') && !url.pathname.startsWith('/api/agent/')) return route.fulfill({ status: 204 })
        if (url.pathname === '/api/config/disclaimer') {
          return route.fulfill({ json: { success: true, data: { accepted: true } } })
        }
        if (url.pathname === '/api/auth/status') {
          if (delayNextStatus) {
            delayNextStatus = false
            delayedStatusStarted()
            await new Promise((resolve) => { releaseDelayedStatus = resolve })
          }
          return route.fulfill({ json: { success: true, data: lockedDesktopAuth } })
        }
        if (url.pathname === '/api/auth/logout') {
          await new Promise((resolve) => { releaseLogout = resolve })
          if (logoutFail) {
            return route.fulfill({ status: 500, json: { success: false, message: '模拟服务端 500' } })
          }
          return route.fulfill({ json: { success: true, message: '已锁定工作台' } })
        }
        if (url.pathname === '/api/resumes') {
          return route.fulfill({ json: { success: true, resumes: [], activeResumeId: null, aiConfigured: false } })
        }
        // 外观与隐私页也加载备份概览，返回与实际接口一致的顶层列表。
        if (url.pathname === '/api/backup/overview') {
          return route.fulfill({ json: { success: true, recentRollbackBackups: [] } })
        }
        return route.fulfill({ json: { success: true, data: {} } })
      }
      const name = url.pathname === '/' ? '/index.html'
        : path.extname(url.pathname) ? url.pathname : `${url.pathname}.html`
      const filename = path.resolve(staticRoot, `.${name}`)
      if (!filename.startsWith(staticRoot + path.sep)) return route.abort()
      const file = await stat(filename).catch(() => null)
      return file?.isFile() ? route.fulfill({ path: filename }) : route.fulfill({ status: 404 })
    })

    const page1 = await context.newPage()
    const page2 = await context.newPage()
    page1.setDefaultTimeout(10_000)
    page2.setDefaultTimeout(10_000)
    await page1.goto(origin + '/env-config?tab=appearance')
    await page2.goto(origin + '/resumes')

    // 桌面单设备下不应显示「下线全部设备」，且侧栏顶部提示文案已校准
    await page1.getByRole('button', { name: '立即锁屏', exact: true }).waitFor()
    assert.equal(await page1.getByRole('button', { name: '下线全部设备', exact: true }).count(), 0)
    await page1.getByText('点侧栏顶部锁图标一键锁屏').waitFor()

    // 1. 点击「立即锁屏」后，服务端尚未返回前，page1 与 page2 都必须立刻遮挡工作台
    await page1.getByRole('button', { name: '立即锁屏', exact: true }).click()
    await page1.getByText('正在安全注销当前会话并锁定工作台…').waitFor()
    await page2.getByText('正在安全注销当前会话并锁定工作台…').waitFor()
    assert.equal(await page1.getByRole('button', { name: '立即锁屏', exact: true }).count(), 0)

    // 2. 服务端返回 HTTP 500：page1 与 page2 均停留在失败遮挡提示，不得误切到“解锁择栖工作台”或暴露工作台
    releaseLogout()
    await page1.getByText('服务端注销尚未完成 · 工作台已临时遮挡').waitFor()
    await page2.getByText('服务端注销尚未完成 · 工作台已临时遮挡').waitFor()
    assert.equal(await page1.getByRole('heading', { name: '解锁择栖工作台' }).count(), 0)

    // 3. 启动第三个标签页模拟慢速 /api/auth/status（返回旧的 authenticated: true），在它返回前 page1 完成锁屏
    delayNextStatus = true
    const page3 = await context.newPage()
    page3.setDefaultTimeout(10_000)
    const page3Nav = page3.goto(origin + '/resumes')
    await delayedStatusInFlight

    logoutFail = false
    await page1.getByRole('button', { name: '重试注销并锁屏', exact: true }).click()
    await page1.getByText('正在安全注销当前会话并锁定工作台…').waitFor()
    releaseLogout()
    await page1.getByRole('heading', { name: '解锁择栖工作台' }).waitFor()
    await page2.getByRole('heading', { name: '解锁择栖工作台' }).waitFor()
    await page3.getByRole('heading', { name: '解锁择栖工作台' }).waitFor()

    // 放行 page3 之前发出的陈旧状态响应：必须被丢弃，绝不能把 page3 重新解锁进工作台
    releaseDelayedStatus()
    await page3Nav
    await page3.waitForTimeout(300)
    await page3.getByRole('heading', { name: '解锁择栖工作台' }).waitFor()
  })

  test('server reset 401 AUTH_SETUP_REQUIRED shows setup token input immediately and settings refreshes multi-device count on focus', async (t) => {
    // 1. NAS 服务端已解锁页面遇到重启重置后返回 401 AUTH_SETUP_REQUIRED，必须立刻出现初始化口令输入框
    let serverAuthStatus = {
      ...defaultAuthStatus,
      runMode: 'SERVER',
      lockEnabled: true,
      lockRequired: true,
      passwordConfigured: true,
      authenticated: true,
      canDisableInUi: false,
      activeSessionCount: 1,
    }
    const serverContext = await browser.newContext()
    t.after(() => serverContext.close())
    await serverContext.route('**/*', async (route) => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname.startsWith('/api/')) {
        if (url.pathname.endsWith('/stream') && !url.pathname.startsWith('/api/agent/')) return route.fulfill({ status: 204 })
        if (url.pathname === '/api/config/disclaimer') {
          return route.fulfill({ json: { success: true, data: { accepted: true } } })
        }
        if (url.pathname === '/api/auth/status') {
          return route.fulfill({ json: { success: true, data: serverAuthStatus } })
        }
        if (url.pathname === '/api/resumes/compare-online') {
          serverAuthStatus = {
            ...serverAuthStatus,
            passwordConfigured: false,
            setupRequired: true,
            setupTokenRequired: true,
            authenticated: false,
            activeSessionCount: 0,
          }
          return route.fulfill({
            status: 401,
            json: {
              success: false,
              code: 'AUTH_SETUP_REQUIRED',
              locked: true,
              setupRequired: true,
              setupTokenRequired: true,
            },
          })
        }
        if (url.pathname === '/api/resumes') {
          return route.fulfill({
            json: {
              success: true,
              resumes: [
                { id: 1, title: '测试母版', active: true, resumeKind: 'MASTER', fileExt: 'md', fileSize: 100, maskedCount: 0, structuredMarkdownLength: 10 },
                { id: 2, title: '平台测试简历', resumeKind: 'MASTER', fileExt: 'md', platformSyncSource: 'boss' },
              ],
              activeResumeId: 1,
              aiConfigured: false,
            },
          })
        }
        if (url.pathname === '/api/resumes/1') {
          return route.fulfill({
            json: {
              success: true,
              resume: { id: 1, title: '测试母版', active: true, resumeKind: 'MASTER', fileExt: 'md', fileSize: 100, maskedCount: 0, structuredMarkdownLength: 10 },
              sanitizedText: '用于回归测试的简历正文',
            },
          })
        }
        return route.fulfill({ json: { success: true, items: [], tasks: [] } })
      }
      const name = url.pathname === '/' ? '/index.html'
        : path.extname(url.pathname) ? url.pathname : `${url.pathname}.html`
      const filename = path.resolve(staticRoot, `.${name}`)
      if (!filename.startsWith(staticRoot + path.sep)) return route.abort()
      const file = await stat(filename).catch(() => null)
      return file?.isFile() ? route.fulfill({ path: filename }) : route.fulfill({ status: 404 })
    })
    const serverPage = await serverContext.newPage()
    serverPage.setDefaultTimeout(10_000)
    await serverPage.goto(origin + '/resumes')
    await openResumeMoreTool(serverPage, '在线同步与体检')
    await serverPage.getByRole('button', { name: '开始一致性体检（0-Key）', exact: true }).click()
    await serverPage.getByRole('heading', { name: '设置访问密码' }).waitFor()
    await serverPage.getByLabel('服务端初始化口令（一次性）').waitFor()

    // 2. 桌面端设置页窗口重新聚焦后自动刷新活跃会话数，其他浏览器登录后能立即看到「下线全部设备」
    let desktopSessions = 1
    const deskContext = await browser.newContext()
    t.after(() => deskContext.close())
    await deskContext.route('**/*', async (route) => {
      const request = route.request()
      const url = new URL(request.url())
      if (url.origin !== origin) return route.abort()
      if (url.pathname.startsWith('/api/')) {
        if (url.pathname.endsWith('/stream') && !url.pathname.startsWith('/api/agent/')) return route.fulfill({ status: 204 })
        if (url.pathname === '/api/config/disclaimer') {
          return route.fulfill({ json: { success: true, data: { accepted: true } } })
        }
        if (url.pathname === '/api/auth/status') {
          return route.fulfill({
            json: {
              success: true,
              data: {
                ...defaultAuthStatus,
                lockEnabled: true,
                passwordConfigured: true,
                authenticated: true,
                canDisableInUi: true,
                activeSessionCount: desktopSessions,
              },
            },
          })
        }
        // 外观与隐私页也加载备份概览，返回与实际接口一致的顶层列表。
        if (url.pathname === '/api/backup/overview') {
          return route.fulfill({ json: { success: true, recentRollbackBackups: [] } })
        }
        return route.fulfill({ json: { success: true, data: {} } })
      }
      const name = url.pathname === '/' ? '/index.html'
        : path.extname(url.pathname) ? url.pathname : `${url.pathname}.html`
      const filename = path.resolve(staticRoot, `.${name}`)
      if (!filename.startsWith(staticRoot + path.sep)) return route.abort()
      const file = await stat(filename).catch(() => null)
      return file?.isFile() ? route.fulfill({ path: filename }) : route.fulfill({ status: 404 })
    })
    const deskPage = await deskContext.newPage()
    deskPage.setDefaultTimeout(10_000)
    await deskPage.goto(origin + '/env-config?tab=appearance')
    await deskPage.getByRole('button', { name: '立即锁屏', exact: true }).waitFor()
    assert.equal(await deskPage.getByRole('button', { name: '下线全部设备', exact: true }).count(), 0)

    desktopSessions = 2
    await deskPage.evaluate(() => window.dispatchEvent(new Event('focus')))
    await deskPage.getByRole('button', { name: '下线全部设备', exact: true }).waitFor()
  })

  test('auth lock screen disables password reveal under Alt+P privacy mode and shows recovery guide on corrupted config', async (t) => {
    const lockedStatus = {
      ...defaultAuthStatus,
      lockEnabled: true,
      passwordConfigured: true,
      authenticated: false,
      canDisableInUi: true,
    }
    const page = await openPage(t, '/', undefined, lockedStatus)
    await page.getByRole('heading', { name: '解锁择栖工作台' }).waitFor()

    // 点击明文展开后，按 Alt+P 开启隐私模式应立刻强制切回 password 并禁用展开按钮
    await page.getByLabel('访问密码', { exact: true }).fill('MySecret88')
    const revealBtn = page.getByRole('button', { name: '显示密码', exact: true })
    await revealBtn.click()
    assert.equal(await page.getByLabel('访问密码', { exact: true }).getAttribute('type'), 'text')
    await page.locator('h1').click()
    await page.keyboard.press('Alt+p')
    assert.equal(await page.getByLabel('访问密码', { exact: true }).getAttribute('type'), 'password')
    assert.equal(await page.getByRole('button', { name: '隐私模式已开启，禁止显示密码' }).isDisabled(), true)

    // 配置损坏状态必须 Fail-Closed 展示恢复指引且不加载工作台
    const corruptedPage = await openPage(t, '/resumes', undefined, {
      ...defaultAuthStatus,
      lockEnabled: true,
      configCorrupted: true,
      authenticated: false,
    })
    await corruptedPage.getByRole('heading', { name: '访问密码配置文件损坏 · 已保持锁定保护' }).waitFor()
    await corruptedPage.getByText('删除损坏文件').waitFor()
  })

  test('UX 打磨回归：参谋总开关实时显隐侧栏、原地Tab切换我的资料与简历原地优化弹窗', async (t) => {
    const settingsPayloads = []
    const brief = {
      greeting: '下午好',
      headline: '今天有 1 件事值得你留意',
      aiConfigured: true,
      agentEnabled: true,
      activeModelName: 'DeepSeek-V3',
      masterCount: 1,
      tailoredCount: 0,
      trackCount: 1,
      activeMemoryCount: 1,
      recentJobsCount: 4,
      highScoreJobsCount: 2,
      pendingProposalsCount: 0,
      todayAgentTokens: 0,
      dailyTokenBudget: 200000,
      highlights: [],
      recentProgress: [],
      recentSessions: [],
    }

    // 1. 「设置 → AI 策略」总开关：关闭即从左侧导航隐藏「择栖参谋」，再开启即时恢复，并支持保存每日 Token 上限
    const settingsPage = await openPage(t, '/env-config?tab=ai-policy', (path, req) => {
      if (path === '/api/agent/workbench') return brief
      if (path === '/api/agent/settings' && req.method() === 'PUT') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        const body = req.postDataJSON()
        settingsPayloads.push(body)
        if (typeof body.agentEnabled === 'boolean') brief.agentEnabled = body.agentEnabled
        if (typeof body.dailyTokenBudget === 'number') brief.dailyTokenBudget = body.dailyTokenBudget
        return { agentEnabled: brief.agentEnabled, dailyTokenBudget: brief.dailyTokenBudget }
      }
      if (path === '/api/ai/config') return { success: true, data: { introduce: '', prompt: '' } }
      if (path === '/api/boss/config') return { success: true, config: { enableAi: 0 } }
      if (path === '/api/ai/routing/overview') return { success: true, anyConfigured: true }
      if (path === '/api/scoring/analysis/policy') return { success: true, configured: true, policy: { autoEnabled: false, dailyLimit: 10, concurrency: 2 } }
    })
    const sw = settingsPage.getByRole('switch', { name: '参谋 AI 对话开关' })
    const sidebarLink = settingsPage.locator('.zeqi-sidebar a', { hasText: '择栖参谋' })
    const profileFallbackLink = settingsPage.locator('.zeqi-sidebar a', { hasText: '职业资料' })
    await sw.waitFor()
    await sidebarLink.waitFor({ state: 'visible' })
    assert.equal(await sw.getAttribute('aria-checked'), 'true')
    await sw.click()
    await sidebarLink.waitFor({ state: 'detached' })
    await profileFallbackLink.waitFor({ state: 'visible' })
    assert.equal(await profileFallbackLink.getAttribute('href'), '/assistant?view=profile')
    await sw.click()
    await sidebarLink.waitFor({ state: 'visible' })
    assert.equal(await profileFallbackLink.count(), 0)
    await settingsPage.getByRole('button', { name: '10 万', exact: true }).click()
    await settingsPage.getByText(/每日预算上限已设为 100,000/).waitFor()
    assert.equal(settingsPayloads.length, 3)
    assert.equal(settingsPayloads[0].agentEnabled, false)
    assert.equal(settingsPayloads[1].agentEnabled, true)
    assert.equal(settingsPayloads[2].dailyTokenBudget, 100000)

    // 2. 参谋页：置顶面试高优行动、统一 FloatingTabBar 原地切换「我的资料」、Portal 模型切换、关联简历不因点技能胶囊丢失、传图/文档附件与 Markdown 富文本正常
    brief.recentProgress = [{
      kind: 'INTERVIEW',
      platform: 'boss',
      jobId: 88,
      company: '青禾零售',
      title: '门店运营主管',
      summary: '已安排明天下午 15:00 面试，建议提前过一遍真实经历追问。',
      actionLabel: '帮我准备面试',
      actionType: 'CHAT_PROMPT',
      promptText: '请结合我的简历和已确认经历帮我准备青禾零售面试',
    }]
    const chatPayloads = []
    const modelSwitchPayloads = []
    const ctxPage = await openPage(t, '/assistant', (path, req) => {
      if (path === '/api/agent/workbench') return brief
      if (path === '/api/tracks') return { success: true, tracks: [{ id: 7, name: '门店运营方向' }] }
      if (path === '/api/agent/models') {
        return {
          followPrimary: true,
          activeProviderId: 'p-1',
          activeProviderName: '主力网关',
          activeModel: brief.activeModelName,
          activeSupportsVision: brief.activeModelName === 'gpt-4o',
          providers: [
            { id: 'p-1', name: '主力网关', primary: true, defaultModel: 'DeepSeek-V3', models: ['DeepSeek-V3', 'gpt-4o'], supportsVision: true, visionModels: ['gpt-4o'] },
          ],
        }
      }
      if (path === '/api/agent/model' && req.method() === 'PUT') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        const body = req.postDataJSON()
        modelSwitchPayloads.push(body)
        brief.activeModelName = body.model || 'DeepSeek-V3'
        return {
          followPrimary: Boolean(body.followPrimary),
          activeProviderId: body.providerId || 'p-1',
          activeProviderName: '主力网关',
          activeModel: brief.activeModelName,
          activeSupportsVision: brief.activeModelName === 'gpt-4o',
          providers: [
            { id: 'p-1', name: '主力网关', primary: true, defaultModel: 'DeepSeek-V3', models: ['DeepSeek-V3', 'gpt-4o'], supportsVision: true, visionModels: ['gpt-4o'] },
          ],
        }
      }
      if (path === '/api/career') return careerWorkspace()
      if (path === '/api/resumes') return { success: true, resumes: [{ id: 1, title: '电商运营主管', active: true, resumeKind: 'MASTER' }] }
      if (path === '/api/resumes/tailor-jobs') return { success: true, jobs: [{ platform: 'boss', jobId: 88, jobName: '电商主管', companyName: '青禾零售', salary: '14-18K', grade: 'S' }] }
      if (path === '/api/agent/attachments/extract' && req.method() === 'POST') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        return { fileName: '外部运营JD.pdf', fileExt: 'pdf', charCount: 320, text: '负责天猫旗舰店年度增长与活动排班。', warnings: [] }
      }
      if (path === '/api/agent/chat/stream') {
        chatPayloads.push(req.postDataJSON())
        return { __raw: true, response: { status: 200, headers: { 'content-type': 'text/event-stream; charset=utf-8' }, body: 'event: done\ndata: {"runId":"r2","sessionId":"s2","messageId":"m2","reply":"### 结论\\n**青禾零售**值得优先投递。","modelUsed":"DeepSeek-V3","traces":[{"toolName":"list_recommended_jobs","label":"检索本地岗位库","authLevel":"L1_AUTO_READ","ok":true,"elapsedMs":18}],"cards":[]}\n\n' } }
      }
    })
    assert.equal(await ctxPage.getByRole('link', { name: '参谋设置' }).count(), 0)
    // 欢迎页第一眼固定亮出即将面试提醒（不藏进轮播）
    await ctxPage.getByLabel('当前最优先行动').getByText(/即将面试/).waitFor()
    await ctxPage.getByLabel('当前最优先行动').getByText(/青禾零售 · 门店运营主管/).waitFor()
    // 先关联简历 #1，再点击快捷技能胶囊「帮我挑岗位」：请求必须完整保留用户显式选中的 resumeId=1
    await ctxPage.getByRole('button', { name: '关联本地岗位或简历' }).click()
    await ctxPage.getByRole('button', { name: '我的简历' }).click()
    await ctxPage.getByRole('button', { name: /电商运营主管/ }).click()
    await ctxPage.getByText('已关联：简历 · 电商运营主管').waitFor()
    await ctxPage.getByRole('button', { name: '帮我挑岗位' }).click()
    await ctxPage.locator('strong', { hasText: '青禾零售' }).waitFor()
    assert.equal(chatPayloads[0].resumeId, 1)
    assert.equal(chatPayloads[0].sceneHint, 'RECOMMEND_JOBS')
    // 原地切模型：点模型胶囊通过 Portal 弹层选择 gpt-4o，无需跳转设置页
    await ctxPage.getByRole('button', { name: /切换参谋模型/ }).click()
    await ctxPage.getByRole('dialog', { name: '选择择栖参谋模型' }).getByRole('button', { name: /gpt-4o/ }).click()
    await ctxPage.getByRole('button', { name: /切换参谋模型（当前：gpt-4o）/ }).waitFor()
    assert.equal(modelSwitchPayloads.length, 1)
    assert.equal(modelSwitchPayloads[0].providerId, 'p-1')
    assert.equal(modelSwitchPayloads[0].model, 'gpt-4o')
    await ctxPage.getByRole('tab', { name: /我的资料/ }).click()
    assert.equal(await ctxPage.getByRole('tab', { name: /我的资料/ }).getAttribute('aria-selected'), 'true')
    await ctxPage.getByRole('region', { name: '我的资料' }).waitFor()
    await ctxPage.getByRole('tab', { name: '参谋对话' }).click()
    await ctxPage.getByRole('button', { name: '关联本地岗位或简历' }).click()
    await ctxPage.getByText('电商主管').click()
    await ctxPage.getByText('已关联：青禾零售 · 电商主管').waitFor()
    // 选传 1 张 PNG 截图 + 1 份 PDF 文档：预览缩略图、隐私提醒与脱敏字数芯片均正常出现，空文本亦可直接发送
    const tinyPngBytes = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8b0AAAAASUVORK5CYII=', 'base64')
    await ctxPage.locator('input[type="file"][aria-label="选择截图或文档附件"]').setInputFiles([
      { name: 'HR沟通截图.png', mimeType: 'image/png', buffer: tinyPngBytes },
      { name: '外部运营JD.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4 fake') },
    ])
    await ctxPage.getByText('HR沟通截图.png').waitFor()
    await ctxPage.getByText(/320 字 · 已脱敏/).waitFor()
    await ctxPage.getByText(/截图仅用于本次对话/).waitFor()
    await ctxPage.getByRole('button', { name: '发送' }).click()
    await ctxPage.getByText(/已核对 1 项本地资料/).first().waitFor()
    assert.equal(chatPayloads.length, 2)
    assert.equal(chatPayloads[1].attachments.length, 2)
    assert.equal(chatPayloads[1].attachments[0].kind, 'IMAGE')
    assert.equal(chatPayloads[1].attachments[1].kind, 'DOCUMENT')
    assert.equal(chatPayloads[1].attachments[1].name, '外部运营JD.pdf')

    // 3. 简历中心：0 份定制稿时点「针对岗位优化」原地弹窗，关闭后仍停留在「我的简历」且预览态无重复导出/预览按钮
    const resumePage = await openPage(t, '/resumes', resumeApi(true))
    await resumePage.getByText('简历正文预览').waitFor()
    assert.equal(await resumePage.getByRole('button', { name: '导出 / 打印 A4 PDF' }).count(), 0)
    assert.equal(await resumePage.getByRole('button', { name: '分屏', exact: true }).count(), 0)
    await resumePage.getByRole('button', { name: '针对岗位优化' }).click()
    const tailorDialog = resumePage.getByRole('dialog', { name: '生成 AI 简历优化方案' })
    await tailorDialog.waitFor()
    assert.equal(await resumePage.getByRole('tab', { name: /我的简历/ }).getAttribute('aria-selected'), 'true')
    await tailorDialog.getByRole('button', { name: '关闭弹窗' }).click()
    await tailorDialog.waitFor({ state: 'hidden' })
    assert.equal(await resumePage.getByRole('tab', { name: /我的简历/ }).getAttribute('aria-selected'), 'true')
  })

  test('M4-C 全站联动与一手情报闭环回归：Alt+K 全局抽屉、同容器保状态切岗防串、情报提案确认/重评/撤销与总开关门禁', async (t) => {
    const baseBrief = (agentEnabled) => ({
      greeting: '晚上好',
      headline: '今天有 2 个高匹配岗位',
      aiConfigured: true,
      agentEnabled,
      activeModelName: 'gpt-4o',
      masterCount: 1,
      tailoredCount: 0,
      trackCount: 1,
      activeMemoryCount: 1,
      recentJobsCount: 2,
      highScoreJobsCount: 2,
      pendingProposalsCount: 0,
      todayAgentTokens: 0,
      dailyTokenBudget: 200000,
      highlights: [],
      recentProgress: [],
      recentSessions: [],
    })

    // 1. 简历中心：开启参谋时仅在标题旁出现轻量「问参谋」，Alt+K 呼出/Esc 关闭全局抽屉；关闭总开关后隐藏触点且禁用 Alt+K
    const resumeOnPage = await openPage(t, '/resumes', (endpoint) => {
      if (endpoint === '/api/agent/workbench') return baseBrief(true)
      if (endpoint === '/api/agent/sessions/by-context') return { found: false }
      return resumeApi(true)(endpoint)
    })
    await resumeOnPage.getByText('简历正文预览').waitFor()
    await resumeOnPage.getByRole('button', { name: '问参谋', exact: true }).waitFor()
    await resumeOnPage.locator('h1').click()
    await resumeOnPage.keyboard.press('Alt+k')
    const globalDrawer = resumeOnPage.getByRole('dialog', { name: '择栖参谋快捷抽屉' })
    await globalDrawer.waitFor()
    await resumeOnPage.keyboard.press('Escape')
    await globalDrawer.waitFor({ state: 'detached' })

    const resumeOffPage = await openPage(t, '/resumes', (endpoint) => {
      if (endpoint === '/api/agent/workbench') return baseBrief(false)
      return resumeApi(true)(endpoint)
    })
    await resumeOffPage.getByText('简历正文预览').waitFor()
    assert.equal(await resumeOffPage.getByRole('button', { name: '问参谋', exact: true }).count(), 0)
    await resumeOffPage.locator('h1').click()
    await resumeOffPage.keyboard.press('Alt+k')
    await resumeOffPage.waitForTimeout(200)
    assert.equal(await resumeOffPage.getByRole('dialog', { name: '择栖参谋快捷抽屉' }).count(), 0)

    // 2. Boss 岗位详情抽屉：同容器切到参谋保留未保存笔记、情报提案确认（不自动重评）→ 手动重评 → 撤销、切到下一岗自动隔离上下文、在完整页继续接续草稿
    const byContextScopes = []
    const chatRequests = []
    const proposalActions = []
    let intelFetchCount101 = 0
    const job101 = {
      id: 101,
      jobKey: 'jk_101',
      jobName: '电商运营主管',
      companyName: '青禾商业',
      salary: '14-18K',
      location: '杭州 · 余杭区',
      experience: '3-5年',
      degree: '本科',
      jobDescription: '负责天猫旗舰店运营排班与大促增长。',
      preScreen: { evalStage: 'PRE_SCREEN', totalScore: 86, grade: 'A', scoredCount: 8, totalDimensionCount: 10, dimensions: {} },
    }
    const job102 = {
      id: 102,
      jobKey: 'jk_102',
      jobName: '直播运营主管',
      companyName: '星海科技',
      salary: '16-22K',
      location: '杭州 · 滨江区',
      experience: '3-5年',
      degree: '本科',
      jobDescription: '负责抖店自播团队排班与转化优化。',
      preScreen: { evalStage: 'PRE_SCREEN', totalScore: 82, grade: 'A', scoredCount: 8, totalDimensionCount: 10, dimensions: {} },
    }
    const intelProposalPayload = {
      proposalId: 'p-intel-1',
      status: 'PENDING',
      payload: {
        platform: 'boss',
        jobId: 101,
        companyName: '青禾商业',
        jobTitle: '电商运营主管',
        sourceOriginLabel: 'HR 沟通截图 · 待本人确认',
        items: [
          { id: 'i1', label: '工作制度', fieldKey: 'workSchedule', value: '大小周', certainty: 'CONFIRMED', selected: true },
          { id: 'i2', label: '年终奖金', fieldKey: 'otherTerms', value: '通常约 2 个月，非明确保证', certainty: 'TYPICAL', selected: true },
        ],
      },
    }

    const bossCtx = await openContext(t, (endpoint, req) => {
      const url = new URL(req.url())
      if (endpoint === '/api/agent/workbench') return baseBrief(true)
      if (endpoint === '/api/tracks') return { success: true, tracks: [{ id: 1, name: '运营方向' }] }
      if (endpoint === '/api/agent/models') {
        return {
          followPrimary: true,
          activeProviderId: 'p-1',
          activeProviderName: '主力网关',
          activeModel: 'gpt-4o',
          activeSupportsVision: true,
          providers: [{ id: 'p-1', name: '主力网关', primary: true, defaultModel: 'gpt-4o', models: ['gpt-4o'], supportsVision: true, visionModels: ['gpt-4o'] }],
        }
      }
      if (endpoint === '/api/scoring/boss/recommendations') {
        return { success: true, total: 2, page: 1, size: 20, items: [job101, job102] }
      }
      if (endpoint === '/api/scoring/boss/recommendations/101') return { success: true, item: job101 }
      if (endpoint === '/api/scoring/boss/recommendations/102') return { success: true, item: job102 }
      if (endpoint === '/api/scoring/boss/jobs/101/intel') {
        intelFetchCount101 += 1
        return {
          success: true,
          bundle: {
            platform: 'boss',
            jobId: 101,
            jobKey: 'jk_101',
            companyName: '青禾商业',
            jobName: '电商运营主管',
            logs: intelFetchCount101 > 1 ? [{ id: 777, platform: 'boss', jobKey: 'jk_101', sourceType: 'HR_CHAT', sourceTypeLabel: 'HR 沟通', title: 'HR 沟通 · 参谋整理', content: '- 工作制度：大小周', qaAnswers: [] }] : [],
            guidedQuestions: [],
            history: [],
            hasUnappliedIntel: false,
            aiConfigured: true,
          },
        }
      }
      if (endpoint === '/api/scoring/boss/jobs/102/intel') {
        return {
          success: true,
          bundle: {
            platform: 'boss',
            jobId: 102,
            jobKey: 'jk_102',
            companyName: '星海科技',
            jobName: '直播运营主管',
            logs: [],
            guidedQuestions: [],
            history: [],
            hasUnappliedIntel: false,
            aiConfigured: true,
          },
        }
      }
      if (endpoint === '/api/agent/sessions/by-context') {
        byContextScopes.push(url.searchParams.get('scopeKey'))
        return { found: false }
      }
      if (endpoint === '/api/agent/sessions/sess-history-b') {
        return {
          session: {
            id: 'sess-history-b',
            title: '历史岗位B会话',
            messageCount: 1,
            createdAt: '2027-01-01T10:00:00',
            updatedAt: '2027-01-01T10:00:00',
            context: { scopeKey: 'job:boss:202', platform: 'boss', jobId: 202, workspaceId: 88, draftStage: 'CANDIDATE', companyName: '明月电商', label: '明月电商 · 店铺主管' },
          },
          messages: [{ id: 'm-b1', sessionId: 'sess-history-b', role: 'assistant', content: '这是历史岗位 B 的历史回复', traces: [], cards: [], createdAt: '2027-01-01T10:00:00' }],
          proposals: [],
        }
      }
      if (endpoint === '/api/agent/attachments/extract' && req.method() === 'POST') {
        return new Promise((resolve) => setTimeout(() => resolve({
          fileName: '慢解析旧Offer.pdf', fileExt: 'pdf', charCount: 280, text: '旧会话 Offer 薪资条款。', warnings: [],
        }), 260))
      }
      if (endpoint === '/api/agent/chat/stream' && req.method() === 'POST') {
        const body = req.postDataJSON()
        chatRequests.push(body)
        const isJob202 = body.jobId === 202
        const donePayload = isJob202
          ? {
              runId: 'run-b202',
              sessionId: 'sess-job-202',
              messageId: 'msg-b202-' + chatRequests.length,
              reply: '已切换到明月电商岗位 202 进行定制与追问。',
              modelUsed: 'gpt-4o',
              traces: [],
              cards: [],
            }
          : {
              runId: 'run-c2',
              sessionId: 'sess-job-101',
              messageId: 'msg-c2',
              reply: '已从 HR 沟通内容中提炼 2 条关键条款，请你核对后再记入岗位档案。',
              modelUsed: 'gpt-4o',
              traces: [],
              cards: [
                { type: 'JOB_INTEL_PROPOSAL', payload: intelProposalPayload },
                { type: 'JOB_RECOMMENDATIONS', payload: { items: [{ jobId: 202, platform: 'boss', platformLabel: 'Boss', title: '店铺主管', company: '明月电商', salary: '15-20K', location: '杭州', grade: 'A', totalScore: 84, riskFlags: [] }] } },
              ],
            }
        return {
          __raw: true,
          response: {
            status: 200,
            headers: { 'content-type': 'text/event-stream; charset=utf-8' },
            body: `event: done\ndata: ${JSON.stringify(donePayload)}\n\n`,
          },
        }
      }
      if (endpoint === '/api/agent/proposals/p-intel-1/confirm' && req.method() === 'POST') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        proposalActions.push({ action: 'confirm', body: req.postDataJSON() })
        return { id: 'p-intel-1', proposalType: 'SAVE_JOB_INTEL', status: 'APPLIED', payload: intelProposalPayload.payload }
      }
      if (endpoint === '/api/agent/proposals/p-intel-1/reeval' && req.method() === 'POST') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        proposalActions.push({ action: 'reeval' })
        return { queued: true, message: '已将该岗位加入重新评估队列。' }
      }
      if (endpoint === '/api/agent/proposals/p-intel-1/undo' && req.method() === 'POST') {
        assert.equal(req.headers()['x-zeqi-request'], '1')
        proposalActions.push({ action: 'undo' })
        return { id: 'p-intel-1', proposalType: 'SAVE_JOB_INTEL', status: 'UNDONE', payload: intelProposalPayload.payload }
      }
    })
    await bossCtx.addInitScript(() => {
      window.localStorage.setItem('zeqi:tour:commercial-workbench:v1', '1')
    })
    const bossPage = await bossCtx.newPage()
    bossPage.setDefaultTimeout(10_000)
    await bossPage.goto(origin + '/boss?tab=jobs')

    await bossPage.getByText('电商运营主管').first().click()
    const detailDrawer = bossPage.getByRole('dialog', { name: '岗位详情核对抽屉' })
    await detailDrawer.waitFor()
    // 切到「情报与谈薪」并输入一段未保存笔记，验证切入参谋后再返回 100% 不丢失
    await detailDrawer.getByRole('button', { name: '情报与谈薪' }).click()
    const intelTextarea = detailDrawer.getByPlaceholder(/粘贴平台 \/ 微信聊天记录/)
    await intelTextarea.waitFor()
    await intelTextarea.fill('未保存的面试追问草稿-8899')

    // 在岗位详情抽屉内按 Alt+K 必须原位切换参谋视图，绝不叠开第二抽屉；按一次 Esc 仅返回详情不关整个抽屉
    await detailDrawer.getByText('电商运营主管').first().click()
    await bossPage.keyboard.press('Alt+k')
    assert.equal(await bossPage.getByRole('dialog', { name: '择栖参谋快捷抽屉' }).count(), 0)
    const advisorView = detailDrawer.getByLabel('岗位详情参谋视图')
    await advisorView.waitFor()
    await advisorView.getByText('青禾商业 · 电商运营主管').waitFor()
    assert.equal(byContextScopes[0], 'job:boss:101')

    // 抽屉内点击模型切换弹窗必须位于抽屉之上可见可点击，且按 Esc 仅关弹窗不关参谋视图
    await advisorView.getByRole('button', { name: /切换参谋模型/ }).click()
    const modelPop = bossPage.getByRole('dialog', { name: '选择择栖参谋模型' })
    await modelPop.waitFor()
    assert.equal(await modelPop.evaluate((el) => {
      const r = el.getBoundingClientRect()
      const hit = document.elementFromPoint(r.left + r.width / 2, r.top + 20)
      return Boolean(hit && el.contains(hit))
    }), true)
    await bossPage.keyboard.press('Escape')
    await modelPop.waitFor({ state: 'detached' })
    assert.equal(await advisorView.isVisible(), true)

    // 发起一条咨询并触发一手情报提案卡 → 确认记入（绝不自动重评）→ 手动点重评 → 撤销
    await advisorView.getByLabel('向择栖参谋提问').fill('HR 说大小周、年终一般 2 个月，帮我核对并记一下')
    await advisorView.getByRole('button', { name: '发送', exact: true }).click()
    await advisorView.getByText('发现 2 条值得记录的岗位信息').waitFor()
    await advisorView.getByText('大小周', { exact: true }).waitFor()
    await advisorView.getByText('通常情况', { exact: true }).waitFor()
    assert.equal(chatRequests[0].platform, 'boss')
    assert.equal(chatRequests[0].jobId, 101)
    assert.equal(chatRequests[0].scopeKey, 'job:boss:101')

    const fetchesBeforeConfirm = intelFetchCount101
    await advisorView.getByRole('button', { name: '确认记入岗位档案' }).click()
    await advisorView.getByText('已入岗位档案').waitFor()
    // 确认后仅发生了 confirm，绝不自动调用 reeval，且自动触发详情页情报列表刷新
    assert.deepEqual(proposalActions.map(a => a.action), ['confirm'])
    await advisorView.getByRole('button', { name: '重新评估这个岗位' }).click()
    await advisorView.getByText('已将该岗位加入重新评估队列。').waitFor()
    await advisorView.getByRole('button', { name: '撤销' }).click()
    await advisorView.getByText('已撤销').waitFor()
    assert.deepEqual(proposalActions.map(a => a.action), ['confirm', 'reeval', 'undo'])

    // 在岗位 101 先写未发草稿并附带一张截图，随后点推荐卡岗位 202 的「针对此岗改简历」：
    // 必须隔离清空 101 的草稿与截图，切到 202 新会话，且下一句追问绝不携带 101 的截图、也不回弹回 101
    const job101Shot = Buffer.from('iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAQAAAC1HAwCAAAAC0lEQVR42mP8/x8AAwMCAO+a8b0AAAAASUVORK5CYII=', 'base64')
    await advisorView.getByLabel('向择栖参谋提问').fill('青禾商业未发薪资草稿')
    await advisorView.locator('input[type="file"][aria-label="选择截图或文档附件"]').setInputFiles([
      { name: '青禾旧截图.png', mimeType: 'image/png', buffer: job101Shot },
    ])
    await advisorView.getByText('青禾旧截图.png').waitFor()
    await advisorView.getByRole('button', { name: '针对此岗改简历' }).click()
    await advisorView.getByText('已切换到明月电商岗位 202 进行定制与追问。').waitFor()
    assert.equal(await advisorView.getByLabel('向择栖参谋提问').inputValue(), '')
    assert.equal(await advisorView.getByText('青禾旧截图.png').count(), 0)
    assert.equal(chatRequests[1].sessionId, null)
    assert.equal(chatRequests[1].jobId, 202)
    assert.equal(chatRequests[1].scopeKey, 'job:boss:202')
    assert.equal(chatRequests[1].attachments, null)
    await advisorView.getByLabel('向择栖参谋提问').fill('把第 2 段再精简一点')
    await advisorView.getByRole('button', { name: '发送', exact: true }).click()
    await advisorView.getByText('把第 2 段再精简一点').waitFor()
    assert.equal(chatRequests[2].sessionId, 'sess-job-202')
    assert.equal(chatRequests[2].jobId, 202)
    assert.equal(chatRequests[2].scopeKey, 'job:boss:202')
    assert.equal(chatRequests[2].attachments, null)

    // 返回岗位详情：此前未保存的笔记必须完好保留，且情报面板已因提案变更刷新过
    await advisorView.getByRole('button', { name: '返回岗位详情' }).click()
    await advisorView.waitFor({ state: 'detached' })
    assert.equal(await detailDrawer.getByPlaceholder(/粘贴平台 \/ 微信聊天记录/).inputValue(), '未保存的面试追问草稿-8899')
    assert.ok(intelFetchCount101 > fetchesBeforeConfirm)

    // 切到下一条岗位（星海科技 · 直播运营主管）再点「问参谋」：必须隔离上下文，清掉青禾商业的历史消息
    await detailDrawer.getByRole('button', { name: '下一条' }).click()
    await detailDrawer.getByText('直播运营主管').first().waitFor()
    await detailDrawer.getByRole('button', { name: '问参谋', exact: true }).click()
    await advisorView.getByText('星海科技 · 直播运营主管').waitFor()
    assert.equal(await advisorView.getByText('发现 2 条值得记录的岗位信息').count(), 0)
    assert.equal(byContextScopes[1], 'job:boss:102')

    // 输入未发草稿后点「在完整页继续」：自动跳到 /assistant 且完整保留草稿与关联上下文
    await advisorView.getByLabel('向择栖参谋提问').fill('这家直播团队加班节奏如何？')
    await advisorView.getByRole('button', { name: '在完整页继续' }).click()
    await bossPage.waitForURL('**/assistant')
    assert.equal(await bossPage.getByLabel('向择栖参谋提问').inputValue(), '这家直播团队加班节奏如何？')
    await bossPage.getByText('已关联：星海科技 · 直播运营主管').waitFor()

    // 带 ?sessionId= 进入历史岗位 B：必须清空 A 残留草稿并切换关联到 B（含恢复 workspaceId/draftStage）；
    // 在旧文档解析期间点「新对话」：异步解析迟到结果必须被丢弃，绝不把旧文档带进新对话
    await bossPage.goto(origin + '/assistant?sessionId=sess-history-b')
    await bossPage.getByText('这是历史岗位 B 的历史回复').waitFor()
    assert.equal(await bossPage.getByLabel('向择栖参谋提问').inputValue(), '')
    await bossPage.getByText('已关联：明月电商 · 店铺主管').waitFor()
    await bossPage.getByLabel('向择栖参谋提问').fill('未发完的半截草稿')
    const extractDone = bossPage.waitForResponse('**/api/agent/attachments/extract')
    await bossPage.locator('input[type="file"][aria-label="选择截图或文档附件"]').setInputFiles([
      { name: '慢解析旧Offer.pdf', mimeType: 'application/pdf', buffer: Buffer.from('%PDF-1.4 slow') },
    ])
    await bossPage.getByText('正在本地解析并脱敏文档…').waitFor()
    await bossPage.getByRole('button', { name: '新对话' }).click()
    await bossPage.getByText('今天想先解决哪件事？').waitFor()
    await (await extractDone).finished()
    await bossPage.waitForTimeout(150)
    assert.equal(await bossPage.getByLabel('向择栖参谋提问').inputValue(), '')
    assert.equal(await bossPage.getByText('慢解析旧Offer.pdf').count(), 0)
    assert.equal(await bossPage.getByText('这是历史岗位 B 的历史回复').count(), 0)
  })

  test('v1.3.0 上手引导回归：总览参谋单行提示可永久关闭、受开关门禁与 5 步向导收尾指引', async t => {
    const buildOverviewPayload = (activeTotalCount) => ({
      success: true,
      generatedAt: '2027-01-02T00:00:00',
      activeTrackId: null,
      tracks: [],
      profileSummary: {
        configured: activeTotalCount > 0,
        homeCity: '杭州',
        targetRoles: ['电商运营主管'],
        expectedSalaryMinK: 12,
        expectedSalaryMaxK: 16,
        coreSkills: ['私域运营'],
        bonusSkills: [],
        preferredDistricts: ['西湖区'],
        dimensionStars: {},
      },
      alerts: [],
      funnelKpi: {
        activeTotalCount,
        globalActiveTotalCount: activeTotalCount,
        totalUniqueJobs: activeTotalCount,
        recent7dNewCount: activeTotalCount,
        pendingHighGradeCount: activeTotalCount,
        pendingHighGradeActiveHrCount: activeTotalCount,
        pendingTotalCount: activeTotalCount,
        todayDeliveredCount: 0,
        dailyGreetLimit: 20,
        totalDeliveredCount: 0,
        scoringEnabledPlatformCount: 1,
        totalPlatformCount: 1,
        loggedInPlatformCount: 1,
        geoExactCount: 0,
        geoTotalCount: 0,
        amapConfigured: false,
      },
      priorityItems: [],
      platforms: [{
        code: 'boss',
        name: 'Boss直聘',
        href: '/boss',
        scoringEnabled: true,
        isLoggedIn: true,
        savedSession: true,
        isRunning: false,
        monitorEnabled: false,
        autoGreet: false,
        pausedByRisk: false,
        totalJobs: activeTotalCount,
        activeJobs: activeTotalCount,
        pendingHighGrade: activeTotalCount,
        todayDelivered: 0,
        dailyGreetLimit: 20,
        supportsQuickScan: true,
        supportsLoginTrigger: true,
      }],
      marketPulse: {
        salaryValidCount: 0,
        topGapSkills: [],
        topDistricts: [],
      },
      recentRuns: [],
    })

    const createApi = (activeTotalCount, agentEnabled) => (pathname) => {
      if (pathname === '/api/overview/summary') return buildOverviewPayload(activeTotalCount)
      if (pathname === '/api/agent/workbench') {
        return {
          greeting: '上午好',
          headline: '今天有 1 件事值得你关注',
          aiConfigured: false,
          agentEnabled,
          hasMasterResume: false,
          trackCount: 0,
          recentJobCount: activeTotalCount,
          pendingMemoryCount: 0,
          todayAgentTokens: 0,
          dailyTokenBudget: 200000,
          highlights: [],
          recentProgress: [],
          recentSessions: [],
        }
      }
      if (pathname === '/api/ai/routing/overview') {
        return { success: true, anyConfigured: false, providers: [] }
      }
      if (pathname === '/api/resumes') {
        return { success: true, resumes: [], activeResumeId: null, resumeSyncSupportedPlatforms: ['boss'] }
      }
      if (pathname === '/api/tracks') {
        return { success: true, tracks: [], scoringPresets: [] }
      }
      if (pathname === '/api/scoring/profile') {
        return { success: true, profile: { homeCity: '杭州', preferredDistricts: [], hardFloorSalaryK: 0, hardVetoRules: {} } }
      }
      if (pathname === '/api/scoring/offers/comm/auto-sync/config') {
        return { success: true, config: { periodicEnabled: false, intervalMinutes: 30, onLoginEnabled: false } }
      }
      if (pathname === '/api/boss/config/blacklist') return []
      if (pathname === '/api/resumes/onboarding-tasks') {
        return { success: true, snapshot: { resumeSyncs: {}, latestResumeSync: null, smartFill: null } }
      }
      return { success: true, items: [], tasks: [] }
    }

    // 1. 已有岗位老用户 + 参谋开启：展示 1 行可永久关闭的方案 B 提示；点关闭后刷新永不复现
    const page = await openPage(t, '/', createApi(3, true))
    const notice = page.getByRole('region', { name: '择栖参谋新功能提示' })
    await notice.waitFor()
    await notice.getByText('Alt+K').waitFor()
    await notice.getByRole('link', { name: '去试试 →' }).waitFor()
    await notice.getByRole('button', { name: '关闭择栖参谋新功能提示' }).click()
    await notice.waitFor({ state: 'detached' })
    await page.reload()
    await page.getByRole('heading', { name: /择栖总览/ }).waitFor()
    await page.waitForTimeout(150)
    assert.equal(await page.getByRole('region', { name: '择栖参谋新功能提示' }).count(), 0)

    // 2. 点击「上手向导」弹框：Step 1 不出现晦涩 0-Key，改为本机免费模式；Step 5 展示 3 条速览 + 去择栖参谋入口
    await page.getByRole('button', { name: '上手向导' }).click()
    const wizard = page.getByRole('dialog', { name: '择栖快速上手向导' })
    await wizard.waitFor()
    await wizard.getByRole('button', { name: /暂不配置，先用本机免费模式/ }).waitFor()
    assert.equal(await wizard.getByText('0-Key').count(), 0)
    await wizard.getByRole('button', { name: /立即开扫/ }).click()
    await wizard.getByText('接下来怎么用最省事（3 件事）').waitFor()
    await wizard.getByRole('link', { name: '去择栖参谋' }).waitFor()

    // 3. 参谋总开关关闭时：不打扰、不显示老用户提示，且 Step 5 不显示去择栖参谋按钮与参谋快捷键引导
    const disabledPage = await openPage(t, '/', createApi(3, false))
    await disabledPage.getByRole('heading', { name: /择栖总览/ }).waitFor()
    await disabledPage.waitForTimeout(150)
    assert.equal(await disabledPage.getByRole('region', { name: '择栖参谋新功能提示' }).count(), 0)
    await disabledPage.getByRole('button', { name: '上手向导' }).click()
    const disabledWizard = disabledPage.getByRole('dialog', { name: '择栖快速上手向导' })
    await disabledWizard.waitFor()
    await disabledWizard.getByRole('button', { name: /立即开扫/ }).click()
    assert.equal(await disabledWizard.getByRole('link', { name: '去择栖参谋' }).count(), 0)
    assert.equal(await disabledWizard.getByText('接下来怎么用最省事（3 件事）').count(), 0)
    await disabledWizard.getByText(/当前已关闭择栖参谋.*Alt\+P/).waitFor()

    // 4. 0 岗冷启动新用户：进入 5 步专注首屏，不叠出老用户单行横幅
    const coldPage = await openPage(t, '/', createApi(0, true))
    await coldPage.getByRole('heading', { name: '欢迎来到择栖' }).waitFor()
    assert.equal(await coldPage.getByRole('region', { name: '择栖参谋新功能提示' }).count(), 0)
  })
})
