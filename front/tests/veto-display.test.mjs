import assert from 'node:assert/strict'
import { readFileSync } from 'node:fs'
import test from 'node:test'
import { runInNewContext } from 'node:vm'
import ts from 'typescript'

const source = readFileSync(new URL('../lib/veto-display.ts', import.meta.url), 'utf8')
const { outputText } = ts.transpileModule(source, {
  compilerOptions: { module: ts.ModuleKind.CommonJS, target: ts.ScriptTarget.ES2020 },
})
const mod = {}
runInNewContext(outputText, { exports: mod })

test('prioritizeRiskReasons keeps guardrail B cap visible ahead of positive reasons when sliced to 2', () => {
  const raw = [
    '技能命中 1/21',
    '福利：五险一金/年假/保障',
    '风险：岗位方向未命中且技能匹配偏低（封顶B级）',
  ]
  const prioritized = Array.from(mod.prioritizeRiskReasons(raw))
  assert.deepEqual(prioritized.slice(0, 2), [
    '风险：岗位方向未命中且技能匹配偏低（封顶B级）',
    '技能命中 1/21',
  ])
})

test('prioritizeRiskReasons keeps risk visible in 3-item tooltip when 4 reasons exist', () => {
  const raw = [
    '技能命中 1/21',
    '薪资达标(12-18K)',
    '福利：五险一金/年假/保障',
    '风险：岗位方向未命中且技能匹配偏低（封顶B级）',
  ]
  const tooltipReasons = mod.prioritizeRiskReasons(raw).slice(0, 3)
  assert.equal(tooltipReasons[0], '风险：岗位方向未命中且技能匹配偏低（封顶B级）')
  assert.equal(tooltipReasons.length, 3)
})

test('prioritizeRiskReasons preserves relative order when no risk reason is present', () => {
  const raw = ['技能命中 6/21', '成长线索：高并发/架构', '福利：五险一金/年假']
  assert.deepEqual(Array.from(mod.prioritizeRiskReasons(raw)), raw)
})

test('isRiskOrCapRecommendReason identifies risk, redline and grade-cap reasons without false positives', () => {
  assert.equal(mod.isRiskOrCapRecommendReason('风险：未命中专业核心技能（封顶B级）'), true)
  assert.equal(mod.isRiskOrCapRecommendReason('风险：岗位方向与专业技能未命中（封顶C级）'), true)
  assert.equal(mod.isRiskOrCapRecommendReason('红线：命中公司黑名单（某公司）'), true)
  assert.equal(mod.isRiskOrCapRecommendReason('技能命中 6/21'), false)
  assert.equal(mod.isRiskOrCapRecommendReason('福利：五险一金/年假'), false)
})
