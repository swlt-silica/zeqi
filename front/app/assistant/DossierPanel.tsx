'use client'

import Link from 'next/link'
import { useState, type ReactNode } from 'react'
import { ArrowRight, ArrowUpRight, BookOpen, BriefcaseBusiness, ChartNoAxesColumn, Coins, Compass,
  FileText, History, LockKeyhole, LockKeyholeOpen, PencilLine, Plus, Route, Trash2 } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { type Actions, type Direction, type Dossier, type Profile, type Salary, type Section, Editor, SubmitRow,
  caption, card, date, iconAction, input, natures, priorities, secondary } from './career'

const empty: Profile = {
  stageSummary: '', skillAssets: { strengths: '', gaps: '' }, targetDirections: [],
  marketAnchor: [], actionRoadmap: { nearTerm: '', longTerm: '' },
}
const salaryUnits = { MONTHLY_K: '月薪（千元 / 月）', DAILY_CNY: '实习日薪（元 / 天）' }
const sections = {
  stageSummary: ['职业阶段与定位', Compass],
  skillAssets: ['优势与待补能力', ChartNoAxesColumn],
  targetDirections: ['目标方向', BriefcaseBusiness],
  marketAnchor: ['薪资预期', Coins],
  actionRoadmap: ['行动计划', Route],
} as const
const keys = Object.keys(sections) as Section[]
const textStyle = 'privacy-mask whitespace-pre-wrap break-words text-sm leading-6'
const muted = 'text-xs leading-5 text-muted-foreground'

function SectionContent({ section, d, derive, busy, existing }: {
  section: Section; d: Dossier; derive?: (index: number) => void; busy?: boolean; existing?: string[]
}) {
  const p = d.profile
  const missing = <span className={muted}>尚未填写</span>
  if (section === 'stageSummary') return <p className={textStyle}>{p.stageSummary || missing}</p>
  if (section === 'targetDirections') return p.targetDirections.length ? <div className="space-y-3">
    {p.targetDirections.map((g,i) => <div key={g.name} className="flex flex-wrap items-center justify-between gap-2">
      <div className={'min-w-0 ' + textStyle}>
        <span className="mr-2 rounded-md bg-primary/10 px-2 py-1 text-xs font-medium text-primary">{priorities[g.priority]}</span>
        <strong className="font-medium">{g.name}</strong>
        <div className="mt-1 text-xs text-muted-foreground">{g.preferredJobNatures.map(n => natures[n]).join(' / ') || '求职性质不限'}</div>
      </div>
      {derive && (existing?.some(name => name.toLowerCase() === g.name.toLowerCase()) ? <Link className="inline-flex items-center gap-1 text-xs text-primary" href="/preferences">查看求职岗位<ArrowUpRight size={14}/></Link>
        : <Button size="sm" variant="ghost" className="text-primary" disabled={busy} onClick={() => derive(i)}>创建求职岗位<ArrowUpRight/></Button>)}
    </div>)}
  </div> : missing
  if (section === 'marketAnchor') return p.marketAnchor.length ? <div className="space-y-3">
    {p.marketAnchor.map(a => <div key={a.unit} className="privacy-mask-strong flex flex-wrap items-center justify-between gap-2">
      <span className={muted}>{salaryUnits[a.unit]}</span>
      <span className="text-base font-semibold tabular-nums">{a.min && a.max ? a.min + ' – ' + a.max : a.min ? a.min + ' 起' : '最高 ' + a.max}</span>
    </div>)}
  </div> : missing
  const parts = section === 'skillAssets' ? [['核心优势',p.skillAssets.strengths],['待补能力',p.skillAssets.gaps]]
    : [['近期计划',p.actionRoadmap.nearTerm],['长远目标',p.actionRoadmap.longTerm]]
  return <dl className="space-y-2">{parts.map(([k,v]) => <div key={k} className="grid grid-cols-[4rem_minmax(0,1fr)] items-baseline gap-3">
    <dt className={muted}>{k}</dt><dd className={textStyle}>{v || missing}</dd>
  </div>)}</dl>
}

function ProfileEditor({ data, save, busy, error, close }: Actions & { close: () => void }) {
  const [p,set] = useState<Profile>(data.current?.profile || empty)
  const setGoal = (i: number, patch: Partial<Direction>) =>
    set({...p, targetDirections: p.targetDirections.map((g,index) => index === i ? {...g,...patch} : g)})
  const setPay = (a: Salary, key: 'min'|'max', value: string) =>
    set({...p, marketAnchor: [...p.marketAnchor.filter(x => x.unit !== a.unit), {...a,[key]: value ? Number(value) : null}]})
  function group(key: Section, content: ReactNode) {
    const locked = data.current?.lockedSections.includes(key)
    return <fieldset disabled={locked || busy} className="min-w-0 space-y-3">
      <legend className="mb-1 flex items-center gap-2 text-sm font-semibold text-primary">{sections[key][0]}{locked && <LockKeyhole size={14}/>}</legend>
      {content}
    </fieldset>
  }
  return <Editor title={data.current ? '编辑职业档案' : '建立职业档案'} close={close} busy={busy} error={error}>
    <form className="space-y-6" onSubmit={async e => {
      e.preventDefault()
      if (await save({path:'/dossier',method:'PUT',body:p,success:'职业档案已更新'})) close()
    }}>
      <p className={muted}>先写下最重要的一项，其余随时补充。已锁定的板块需先解锁才能编辑。</p>
      {group('stageSummary', <textarea aria-label="职业阶段与定位" rows={3} maxLength={800} value={p.stageSummary}
        className={input} placeholder="目前在做什么，下一份工作想尝试什么？" onChange={e => set({...p,stageSummary:e.target.value})}/>)}
      {group('skillAssets', <div className="grid gap-3 sm:grid-cols-2">
        <label className={caption}>核心优势<textarea className={input} rows={3} maxLength={1200} value={p.skillAssets.strengths}
          onChange={e => set({...p,skillAssets:{...p.skillAssets,strengths:e.target.value}})}/></label>
        <label className={caption}>待补能力<textarea className={input} rows={3} maxLength={1200} value={p.skillAssets.gaps}
          onChange={e => set({...p,skillAssets:{...p.skillAssets,gaps:e.target.value}})}/></label>
      </div>)}
      {group('targetDirections', <>
        {p.targetDirections.map((g,i) => <div key={i} className="space-y-3 rounded-xl bg-muted/60 p-3">
          <div className="flex items-center gap-2">
            <input className={input} aria-label="方向名称" placeholder="例如 会员运营" maxLength={36} required value={g.name} onChange={e => setGoal(i,{name:e.target.value})}/>
            <select aria-label="方向优先级" value={g.priority} className={input + ' max-w-24'} onChange={e => setGoal(i,{priority:e.target.value as Direction['priority']})}>
              {Object.entries(priorities).map(([k,v]) => <option key={k} value={k}>{v}</option>)}
            </select>
            <button type="button" aria-label="移除方向" className={iconAction} onClick={() => set({...p,targetDirections:p.targetDirections.filter((_,j) => j!==i)})}><Trash2 size={15}/></button>
          </div>
          <div className="privacy-mask flex flex-wrap items-center gap-4">
            {(Object.keys(natures) as (keyof typeof natures)[]).map(key => <label key={key} className="flex items-center gap-1.5 text-sm">
              <input type="checkbox" className="accent-primary" checked={g.preferredJobNatures.includes(key)}
                onChange={e => setGoal(i,{preferredJobNatures:e.target.checked ? [...g.preferredJobNatures,key] : g.preferredJobNatures.filter(n=>n!==key)})}/>
              {natures[key]}
            </label>)}
            <span className={muted}>不选即不限</span>
          </div>
        </div>)}
        <Button type="button" variant="ghost" className="text-primary" size="sm" onClick={() => set({...p,targetDirections:[...p.targetDirections,{name:'',preferredJobNatures:[],priority:'PRIMARY'}]})}><Plus/>添加方向</Button>
      </>)}
      {group('marketAnchor', <div className="grid gap-4 sm:grid-cols-2">
        {(Object.keys(salaryUnits) as Salary['unit'][]).map(unit => {
          const a = p.marketAnchor.find(x=>x.unit===unit) || {unit,min:null,max:null}
          return <div key={unit} className={caption}>{salaryUnits[unit]}
            <div className="flex items-center gap-2 tabular-nums">
              {(['min','max'] as const).map(k => <input key={k} type="number" min="1" step="1" aria-label={salaryUnits[unit]+(k==='min'?'下限':'上限')}
                className={input+' privacy-mask-strong'} placeholder={k==='min'?'下限':'上限'} value={a[k]??''} onChange={e=>setPay(a,k,e.target.value)}/>)}
            </div>
          </div>
        })}
      </div>)}
      {group('actionRoadmap', <div className="grid gap-3 sm:grid-cols-2">
        <label className={caption}>近期计划<textarea className={input} rows={3} maxLength={1200} value={p.actionRoadmap.nearTerm}
          onChange={e=>set({...p,actionRoadmap:{...p.actionRoadmap,nearTerm:e.target.value}})}/></label>
        <label className={caption}>长远目标<textarea className={input} rows={3} maxLength={1200} value={p.actionRoadmap.longTerm}
          onChange={e=>set({...p,actionRoadmap:{...p.actionRoadmap,longTerm:e.target.value}})}/></label>
      </div>)}
      <SubmitRow busy={busy} close={close} label="保存档案"/>
    </form>
  </Editor>
}

export function DossierPanel(props: Actions & {openMemory: () => void}) {
  const {data, busy, save, ask, clearError, openMemory} = props
  const [editing,setEditing] = useState(false)
  const [history,setHistory] = useState(false)
  const d = data.current
  const pending = data.entries.filter(e => e.status === 'PROPOSED').length
  const edit = () => { clearError(); setEditing(true) }
  const past = data.history.length > 0 && <Button variant="ghost" size="sm" onClick={()=>setHistory(!history)}><History/>{history?'收起历史':'历史版本'}</Button>
  return <>
    {!d ? <section className={card + ' flex min-h-[380px] flex-col items-center justify-center gap-5 px-6 py-12 text-center'}>
      <div className="flex h-20 w-20 items-center justify-center rounded-3xl bg-primary/10 text-primary"><BookOpen size={38} strokeWidth={1.35}/></div>
      <div className="max-w-md space-y-2">
        <h2 className="text-xl font-semibold tracking-tight">{data.masters.length ? '从已有简历整理你的经历' : '从一份简历开始'}</h2>
        <p className="text-sm leading-6 text-muted-foreground">{pending ? '简历中有 ' + pending + ' 条线索等你核对。确认后，可以决定哪些求职方向能使用它们。'
          : '上传简历，在本机整理做过的事。也可以先记下求职方向和希望补强的能力，随时回来完善。'}</p>
      </div>
      <div className="flex flex-wrap justify-center gap-3">
        {data.masters.length ? <Button onClick={openMemory}>{pending?'查看待确认线索':'整理职业经历'}<ArrowRight/></Button>
          : <Button asChild><Link href="/resumes" prefetch={false}><FileText/>前往上传简历</Link></Button>}
        <Button variant="ghost" className={secondary} onClick={edit}><PencilLine/>手动建立档案</Button>
        {past}
      </div>
    </section> : <>
      <div className="flex flex-wrap items-center justify-between gap-3">
        <div className="flex flex-wrap items-center gap-3 text-xs text-muted-foreground">
          <span className="rounded-md bg-primary/10 px-2 py-1 font-medium tabular-nums text-primary">版本 {d.version}</span>
          <span className="tabular-nums">{date(d.updatedAt)} 更新</span>
          {pending>0 && <button onClick={openMemory} className="flex items-center gap-1 text-primary hover:underline">{pending} 条待确认线索<ArrowRight size={14}/></button>}
        </div>
        <div className="flex items-center gap-2">{past}<Button onClick={edit} disabled={busy} size="sm"><PencilLine/>编辑档案</Button></div>
      </div>
      <div className="grid grid-cols-1 gap-4 lg:grid-cols-2">
        {keys.map(k => {
          const [title,Icon] = sections[k]
          const locked = d.lockedSections.includes(k)
          return <section key={k} className={card+' min-w-0 p-5 '+(k==='stageSummary'?'lg:col-span-2':'')}>
            <div className="mb-3 flex items-center justify-between">
              <h2 className="flex items-center gap-2 text-sm font-semibold"><Icon size={17} className="text-primary"/>{title}</h2>
              <button aria-label={(locked?'解锁':'锁定')+title} className={iconAction} disabled={busy}
                onClick={()=>void save({path:'/dossier/lock/'+k,success:locked?'已解除锁定':'已锁定该板块'})}>
                {locked?<LockKeyhole size={15} className="text-primary"/>:<LockKeyholeOpen size={15}/>}
              </button>
            </div>
            <SectionContent d={d} section={k} busy={busy} existing={data.tracks.map(t=>t.name)} derive={i=>ask('创建求职岗位？','将在求职意向中创建一个暂停状态的岗位，带入所选求职性质。实习日薪单独保留在档案中，不会写入月薪。',{path:'/dossier/tracks/'+i,success:'已创建，可在求职意向中查看'})}/>
          </section>
        })}
      </div>
    </>}
    {history && <section className={card+' divide-y divide-border px-5'}>
      {data.history.map(item => <details key={item.version} className="py-4">
        <summary className="cursor-pointer text-sm tabular-nums">版本 {item.version}　<span className="privacy-mask">{item.changeSummary}</span>　<span className={muted}>{date(item.updatedAt)}</span></summary>
        <div className="mt-4 grid gap-4 lg:grid-cols-2">{keys.map(k=><div key={k}><h3 className="mb-2 text-sm font-medium">{sections[k][0]}</h3><SectionContent d={item} section={k}/></div>)}</div>
        <Button disabled={busy} className="mt-4" size="sm" variant="secondary" onClick={()=>ask('恢复此版档案？','此版本之后的档案改动将被替换，当前版本仍可在历史中找回。若锁定板块内容不同，请先解锁。已创建的求职岗位不受影响。',{path:'/dossier/restore/'+item.version,success:'已恢复档案'},'warning')}>恢复此版</Button>
      </details>)}
    </section>}
    {editing && <ProfileEditor {...props} close={()=>{ clearError(); setEditing(false) }}/>}
  </>
}
