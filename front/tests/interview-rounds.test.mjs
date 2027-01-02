import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import ts from 'typescript'

const source = readFileSync(new URL('../lib/interview-rounds.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 },
})
const mod = {}
runInNewContext(outputText, { exports: mod, URLSearchParams })

test('inferInterviewRoundType maps 1/2/3 rounds, tech/business, boss and HR accurately without false positives', () => {
  assert.equal(mod.inferInterviewRoundType('一面技术面'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('初试业务面'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('HR刚约了我明天一面技术面'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('一面 1hr'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('一面涉及 Chrome/Thread'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('准备一面，简历写了 MVP/VPC'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('一面业务面，想了解部门分工'), 'ROUND_1')
  assert.equal(
    mod.inferInterviewRoundType('请结合「青禾商业科技 · 增长运营主管」的岗位要求，按这场「一面 · 专业 / 技术面」面试官视角准备'),
    'ROUND_1'
  )
  assert.equal(mod.inferInterviewRoundType('「星辰科技 · 技术总监」一面技术面'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('「某司 · HRBP」一面业务面'), 'ROUND_1')
  assert.equal(mod.inferInterviewRoundType('二面部门总监'), 'ROUND_2')
  assert.equal(mod.inferInterviewRoundType('二面部门面'), 'ROUND_2')
  assert.equal(mod.inferInterviewRoundType('主管复试'), 'ROUND_2')
  assert.equal(mod.inferInterviewRoundType('主管'), 'ROUND_2')
  assert.equal(mod.inferInterviewRoundType('三面老板面'), 'ROUND_3_BOSS')
  assert.equal(mod.inferInterviewRoundType('老板'), 'ROUND_3_BOSS')
  assert.equal(mod.inferInterviewRoundType('终面 CEO'), 'ROUND_3_BOSS')
  assert.equal(mod.inferInterviewRoundType('终面CEO'), 'ROUND_3_BOSS')
  assert.equal(mod.inferInterviewRoundType('HR终面'), 'HR')
  assert.equal(mod.inferInterviewRoundType('HRBP'), 'HR')
  assert.equal(mod.inferInterviewRoundType('HRBP 谈薪面'), 'HR')
  assert.equal(mod.inferInterviewRoundType('随便聊聊'), null)
  assert.equal(mod.inferInterviewRoundType(''), null)
})

test('parseExplicitInterviewRoundParam supports explicit aliases consistently with normalizeInterviewRoundType', () => {
  assert.equal(mod.parseExplicitInterviewRoundParam('R1'), 'ROUND_1')
  assert.equal(mod.parseExplicitInterviewRoundParam('tech'), 'ROUND_1')
  assert.equal(mod.parseExplicitInterviewRoundParam('R2'), 'ROUND_2')
  assert.equal(mod.parseExplicitInterviewRoundParam('ROUND_3'), 'ROUND_3_BOSS')
  assert.equal(mod.parseExplicitInterviewRoundParam('boss'), 'ROUND_3_BOSS')
  assert.equal(mod.parseExplicitInterviewRoundParam('final'), 'ROUND_3_BOSS')
  assert.equal(mod.parseExplicitInterviewRoundParam('INTERVIEW_ROUND_3'), 'ROUND_3_BOSS')
  assert.equal(mod.parseExplicitInterviewRoundParam('hrbp'), 'HR')
  assert.equal(mod.parseExplicitInterviewRoundParam('unknown'), null)
})

test('resolveInterviewPrepForRound and listSavedInterviewRounds support legacy single pack and multi-round map', () => {
  const legacyPack = {
    openingPitch: '旧版通用开场',
  }
  assert.deepEqual(Array.from(mod.listSavedInterviewRounds(legacyPack)), ['GENERAL'])
  assert.equal(mod.resolveInterviewPrepForRound(legacyPack, 'GENERAL')?.openingPitch, '旧版通用开场')
  assert.equal(mod.resolveInterviewPrepForRound(legacyPack, 'ROUND_1'), null)

  const multiPack = {
    roundType: 'HR',
    openingPitch: 'HR 轮开场',
    roundPacks: {
      HR: { roundType: 'HR', openingPitch: 'HR 轮开场' },
      ROUND_1: { roundType: 'ROUND_1', openingPitch: '一面实操开场' },
      ROUND_3_BOSS: { roundType: 'ROUND_3_BOSS', openingPitch: '老板面开场' },
    },
  }
  assert.deepEqual(Array.from(mod.listSavedInterviewRounds(multiPack)), ['ROUND_1', 'ROUND_3_BOSS', 'HR'])
  assert.equal(mod.resolveInterviewPrepForRound(multiPack, 'ROUND_1')?.openingPitch, '一面实操开场')
  assert.equal(mod.resolveInterviewPrepForRound(multiPack, 'ROUND_2'), null)
  assert.equal(mod.resolveInterviewPrepForRound(multiPack, 'ROUND_3_BOSS')?.openingPitch, '老板面开场')
})

test('pickDefaultInterviewRound prioritizes explicit focus, then tracker round, then saved pack, then GENERAL', () => {
  const multiPack = {
    roundType: 'ROUND_1',
    openingPitch: '一面开场',
    roundPacks: { ROUND_1: { roundType: 'ROUND_1', openingPitch: '一面开场' } },
  }
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: 'ROUND_3_BOSS', trackerRound: '一面技术面', pack: multiPack }),
    'ROUND_3_BOSS'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: '二面总监', pack: multiPack }),
    'ROUND_2'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: 'R2', pack: multiPack }),
    'ROUND_2'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: 'ROUND_2', pack: multiPack }),
    'ROUND_2'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: 'final', pack: multiPack }),
    'ROUND_3_BOSS'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: '', pack: multiPack }),
    'ROUND_1'
  )
  assert.equal(
    mod.pickDefaultInterviewRound({ focusRound: null, trackerRound: null, pack: null }),
    'GENERAL'
  )
})

test('buildInterviewPrepDeepLink includes stage=stage2, inferred round and trackId when present', () => {
  assert.equal(
    mod.buildInterviewPrepDeepLink({
      basePath: '/boss',
      jobId: 123,
      trackId: 2,
      interviewRound: '二面主管面',
    }),
    '/boss?tab=advisor&jobId=123&stage=stage2&round=ROUND_2&trackId=2'
  )
  assert.equal(
    mod.buildInterviewPrepDeepLink({
      basePath: '/liepin',
      jobId: 88,
      trackId: null,
      interviewRound: null,
    }),
    '/liepin?tab=advisor&jobId=88&stage=stage2'
  )
})

test('appendCustomFocusSnippet appends idempotently and respects max length', () => {
  const chipA = mod.INTERVIEW_CUSTOM_FOCUS_CHIPS[0].snippet
  const chipB = mod.INTERVIEW_CUSTOM_FOCUS_CHIPS[1].snippet
  const first = mod.appendCustomFocusSnippet('', chipA)
  assert.equal(first, chipA)
  assert.equal(mod.appendCustomFocusSnippet(first, chipA), first)
  const second = mod.appendCustomFocusSnippet(first, chipB)
  assert.equal(second, `${chipA}\n${chipB}`)
  assert.equal(mod.appendCustomFocusSnippet('abc', 'defgh', 6), 'abc\nde')
})
