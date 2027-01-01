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
        if (url.pathname.endsWith('/stream')) return route.fulfill({ status: 204 })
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
      revision: 2, current, observedAt: '2026-12-22T11:00:00', tracks: [{ id: 2, name: 'hr' }], masters: [],
      history: [{ ...current, version: 1, changeSummary: '旧版摘要' }],
      snapshots: [{ id: 'point', summary: '保存的快照', itemCount: 1, createdAt: '2026-12-21T12:00:00' }],
      entries: [{
        id: 'store', title: '店长经历', category: 'CAREER_FACT', content: '排班', status: 'ACTIVE',
        trackId: 99, locked: false, needsRecheck: true, updatedAt: current.updatedAt, ttlTier: 'PERMANENT',
        factMeta: { factOrigin: 'USER_MANUAL', reuseScope: 'TRACK_ONLY', experienceAnchor: '门店' },
      }],
    }
  }

  test('M1 职业档案恢复默认取消、历史摘要和薪资隐私，以及编辑失败后取消', async t => {
    const data = careerWorkspace()
    const page = await openPage(t, '/assistant', path => {
      if (path === '/api/career') return data
      if (path === '/api/career/dossier') return { __raw: true, response: { status: 400, json: { message: '请核对薪资范围' } } }
    })
    const main = page.getByRole('main')
    await main.getByRole('link', { name: '查看求职岗位' }).waitFor()
    assert.equal(await main.getByRole('button', { name: '创建求职岗位' }).count(), 0)
    await main.getByRole('button', { name: '历史版本' }).click()
    await main.locator('summary').click()
    await main.getByRole('button', { name: '恢复此版' }).click()
    await page.getByRole('button', { name: '取消', exact: true }).and(page.locator(':focus')).waitFor()
    await page.keyboard.press('Enter')
    await page.getByRole('dialog').waitFor({ state: 'hidden' })
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    assert.equal(await main.getByText('旧版摘要').evaluate(el => el.classList.contains('privacy-mask')), true)
    await main.getByRole('button', { name: '编辑档案' }).click()
    const dialog = page.getByRole('dialog')
    assert.equal(await dialog.locator('input[type=number].privacy-mask-strong').count(), 4)
    await dialog.getByRole('button', { name: '保存档案' }).click()
    await dialog.getByText('请核对薪资范围').waitFor()
    await dialog.getByRole('button', { name: '取消' }).click()
    assert.equal(await main.getByText('请核对薪资范围').count(), 0)
  })

  test('M1 职业素材刷新跟随母版、移除方向后重选、恢复快照提示覆盖范围', async t => {
    const data = careerWorkspace()
    const calls = []
    const page = await openPage(t, '/assistant?tab=memory', (path, req) => {
      if (path === '/api/career') return data
      if (req.method() === 'GET' || !path.startsWith('/api/career/')) return
      calls.push(path)
      if (path === '/api/career/memory/store') {
        return { __raw: true, response: { status: 400, json: { message: '请核对经历' } } }
      }
      data.masters = [{ id: data.masters.length ? 12 : 11, title: '当前母版' }]
      data.revision++
      return { added: 0 }
    })
    const main = page.getByRole('main')
    const button = name => main.getByRole('button', { name })
    await button('编辑记录').click()
    const editor = page.getByRole('dialog')
    const track = editor.getByRole('combobox', { name: '指定求职方向' })
    assert.equal(await track.inputValue(), '')
    assert.equal(await editor.getByRole('button', { name: '确认保存' }).isDisabled(), true)
    await track.selectOption('2')
    await editor.getByRole('button', { name: '确认保存' }).click()
    await editor.getByText('请核对经历').waitFor()
    await editor.getByRole('button', { name: '取消' }).click()
    assert.equal(await main.getByText('请核对经历').count(), 0)
    await button('锁定记录').click()
    await button('本地整理').click()
    await page.getByRole('combobox', {name:'待整理的母版'}).locator('option[value="12"]').waitFor({state:'attached'})
    await button('本地整理').click()
    await button('时光机快照').click()
    await button('恢复').click()
    await page.getByText(/快照之后还有改动/).waitFor()
    await page.getByRole('button', {name:'取消', exact:true}).and(page.locator(':focus')).waitFor()
    await page.keyboard.press('Enter')
    await page.getByRole('dialog').waitFor({state:'hidden'})
    assert.deepEqual(calls, ['/api/career/memory/store','/api/career/memory/store/lock','/api/career/extract/11','/api/career/extract/12'])
    await page.keyboard.press('Alt+p')
    await page.locator('html.privacy-mode').waitFor()
    assert.equal(await main.getByText('保存的快照').evaluate(el => el.classList.contains('privacy-mask')), true)
  })

  test('both 0-Key resume actions explicitly disable AI', async (t) => {
    const page = await openPage(t, '/resumes', resumeApi(false))
    await page.getByRole('tab', { name: '在线体检与首屏优化' }).click()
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
    await main.getByRole('button',{name:/全部优化稿/}).click()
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
    await page.getByRole('tab', { name: '在线体检与首屏优化' }).click()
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
        if (url.pathname.endsWith('/stream')) return route.fulfill({ status: 204 })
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
        if (url.pathname.endsWith('/stream')) return route.fulfill({ status: 204 })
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
    await serverPage.getByRole('tab', { name: '在线体检与首屏优化' }).click()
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
        if (url.pathname.endsWith('/stream')) return route.fulfill({ status: 204 })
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
})
