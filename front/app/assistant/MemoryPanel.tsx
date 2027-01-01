'use client'

import { useState } from 'react'
import Link from 'next/link'
import { Archive, Check, ChevronDown, FileSearch, History, LockKeyhole, LockKeyholeOpen, NotebookPen,
  PencilLine, Plus, RotateCcw, Trash2, X } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import { type Actions, type Entry, type Scope, Editor, SubmitRow, card, categories, date,
  iconAction, input, caption, scopeLabels, secondary, sources } from './career'

const tabs = ['职业经历素材','待确认','长期记忆','时光机快照']
const terms = {PERMANENT:'长期保留',STAGE:'阶段性 · 30 天后复核',EPHEMERAL:'短期 · 14 天后到期'}
const badge = 'rounded-md bg-muted px-2 py-1 text-xs text-muted-foreground'
const factKind = 'CAREER_FACT'

function EntryEditor({ data, busy, error, save, item, fact, close }: Actions & {
  item?: Entry; fact: boolean; close: () => void
}) {
  const {privacyMode} = usePrivacy()
  const meta = item?.factMeta
  const [title,setTitle] = useState(item?.title || '')
  const [content,setContent] = useState(item?.content || '')
  const [category,setCategory] = useState<Entry['category']>(item?.category || (fact ? factKind : 'PREFERENCE_EXPLICIT'))
  const [ttlTier,setTier] = useState(item?.ttlTier || 'STAGE')
  const [scope,setScope] = useState<Scope>(meta?.reuseScope || 'ALL_RELATED')
  const [track,setTrack] = useState(item?.trackId || 0)
  const selectedTrack = data.tracks.some(t => t.id === track) ? track : 0
  const missingTrack = fact && scope === 'TRACK_ONLY' && !selectedTrack
  const [source,setSource] = useState(meta?.sourceResumeId || 0)
  const [anchor,setAnchor] = useState(meta?.experienceAnchor || '')
  const [snippet,setSnippet] = useState(meta?.originalSnippet || '')
  const pending = item?.status === 'PROPOSED'
  return <Editor title={(item?'编辑':'新增')+(fact?'职业经历素材':'长期记忆')} close={close} error={error} busy={busy}>
    <form className="space-y-4" onSubmit={async e => {
      e.preventDefault()
      if (missingTrack) return
      const body = {title,content,category,ttlTier:fact?'PERMANENT':ttlTier,reuseScope:fact?scope:null,
        trackId:scope==='TRACK_ONLY'?selectedTrack:null,sourceResumeId:source||null,experienceAnchor:anchor,originalSnippet:snippet}
      if(await save({path:item?'/memory/'+item.id:'/memory',method:item?'PUT':'POST',body,
        success:pending?'线索已更新，核对后请确认保存':'已保存到本机'})) close()
    }}>
      {item?.needsRecheck && <p className="rounded-lg bg-muted px-3 py-2 text-sm">母版曾变更，已暂停复用。请对照最新原文更新事实和依据，或删除这条记录。</p>}
      {!fact && <div className="grid grid-cols-2 gap-3">
        <label className={caption}>类别
          <select className={input} disabled={!!item} value={category} onChange={e => setCategory(e.target.value as Entry['category'])}>
            {Object.entries(categories).filter(([k])=>k!==factKind).map(([k,v])=><option key={k} value={k}>{v}</option>)}
          </select>
        </label>
        <label className={caption}>保留方式
          <select className={input} value={ttlTier} onChange={e=>setTier(e.target.value as Entry['ttlTier'])}>
            {Object.entries(terms).map(([k,v])=><option key={k} value={k}>{v}</option>)}
          </select>
        </label>
      </div>}
      <label className={caption}>标题<input required maxLength={40} className={input} value={title} onChange={e=>setTitle(e.target.value)}
        placeholder={fact?'例如 门店新人带教':'例如 通勤偏好'}/></label>
      <label className={caption}>{fact?'真实经历':'记忆内容'}
        <textarea required className={input} rows={4} maxLength={400} value={content} onChange={e=>setContent(e.target.value)}
          placeholder={fact?'写下你实际承担的职责、过程和成果。':'记录求职偏好、顾虑或复盘心得。'}/>
      </label>
      {fact && <>
        <label className={caption}>复用范围
          <select className={input} value={scope} onChange={e=>setScope(e.target.value as Scope)}>
            {Object.entries(scopeLabels).map(([k,v])=><option key={k} value={k}>{v}</option>)}
          </select>
        </label>
        {scope==='TRACK_ONLY' && <label className={caption}>指定求职方向
          <select required disabled={privacyMode} className={input} value={selectedTrack||''} onChange={e=>setTrack(Number(e.target.value))}>
            <option value="">请选择</option>
            {data.tracks.map(t=><option key={t.id} value={t.id}>{t.name}</option>)}
          </select>
          {missingTrack && <span className="text-xs text-muted-foreground">
            {data.tracks.length ? '请选择有效的求职方向，或更改复用范围。' : '请先在求职意向中创建岗位，或更改复用范围。'}
          </span>}
        </label>}
        <label className={caption}>来源母版（可选）
          <select className={input} value={source||''} disabled={privacyMode} onChange={e=>{setSource(Number(e.target.value));setSnippet('');setAnchor('')}}>
            <option value="" disabled={meta?.factOrigin==='RESUME_EXTRACTED'}>独立记录，不关联母版</option>
            {source>0 && !data.masters.some(m=>m.id===source) && <option value={source}>原母版已移除</option>}
            {data.masters.map(m=><option key={m.id} value={m.id}>{m.title}</option>)}
          </select>
        </label>
        <label className={caption}>所属公司或项目（可选）<input maxLength={160} className={input} value={anchor}
          placeholder={source?'填写母版中出现的名称':'便于区分经历'} onChange={e=>setAnchor(e.target.value)}/></label>
        {!!source && <label className={caption}>原文依据
          <textarea className={input} rows={2} value={snippet} maxLength={400} onChange={e=>setSnippet(e.target.value)}
            required={meta?.factOrigin==='RESUME_EXTRACTED'||!anchor.trim()} placeholder="粘贴相关原句，便于母版修改后核对。"/>
        </label>}
        <p className="text-xs leading-5 text-muted-foreground">{pending?'保存编辑后仍需确认，确认前不会用于其他岗位。':'只记录真实做过的事。仅个人记录的内容不用于简历。'}</p>
      </>}
      <SubmitRow close={close} busy={busy} disabled={missingTrack} label={pending?'更新线索':fact?'确认保存':'保存'}/>
    </form>
  </Editor>
}

function EntryCard({ item, edit, data, busy, save, ask }: Actions & { item: Entry; edit: () => void }) {
  const [expanded,setExpanded] = useState(false)
  const meta = item.factMeta
  const pending = item.status==='PROPOSED'
  const master = data.masters.find(m => m.id===meta?.sourceResumeId)
  const path = '/memory/'+item.id
  const trackName = data.tracks.find(t=>t.id===item.trackId)?.name
  const expired = !!item.expiresAt && item.expiresAt < data.observedAt
  const review = !!item.reviewAfterAt && item.reviewAfterAt < data.observedAt
  return <article className={card+' flex min-w-0 flex-col gap-3 p-5'}>
    <header className="flex items-start justify-between gap-2">
      <h3 className="privacy-mask min-w-0 truncate pt-1 text-sm font-semibold">{item.title}</h3>
      <div className="flex shrink-0 items-center">
        {!pending && <button aria-label={item.locked?'解锁记录':'锁定记录'} className={iconAction} disabled={busy}
          onClick={()=>void save({path:path+'/lock',success:item.locked?'已解锁':'已锁定'})}>
          {item.locked?<LockKeyhole size={15} className="text-primary"/>:<LockKeyholeOpen size={15}/>}
        </button>}
        <button aria-label="编辑记录" className={iconAction} disabled={busy||item.locked} onClick={edit}><PencilLine size={15}/></button>
        <button aria-label={pending?'忽略线索':'删除记录'} disabled={busy||item.locked} className={iconAction+' hover:text-rose-700 dark:hover:text-rose-400'}
          onClick={()=>ask(pending?'忽略这条线索？':'删除这条记录？','后续不会再次自动收录相同的内容，恢复旧快照也不会重新启用这条记录。',{path,method:'DELETE',success:pending?'已忽略':'已删除'},'danger')}>
          {pending?<X size={16}/>:<Trash2 size={15}/>}
        </button>
      </div>
    </header>
    <p className={'privacy-mask whitespace-pre-wrap break-words text-sm leading-6 '+(expanded?'':'line-clamp-3')}>{item.content}</p>
    <div className="mt-auto flex flex-wrap items-center gap-1.5">
      <span className={badge}>{sources[meta?.factOrigin||item.sourceType]||'本机记录'}</span>
      {meta ? <span className={badge+' privacy-mask max-w-full break-words'}>{meta.reuseScope==='TRACK_ONLY' ? trackName?'仅限 '+trackName:'原方向已移除' : scopeLabels[meta.reuseScope]}</span>
        : <><span className={badge}>{categories[item.category]}</span><span className={badge}>{expired?'已到期':review?'建议复核':terms[item.ttlTier]}</span></>}
      {item.needsRecheck && <span className="rounded-md bg-destructive/10 px-2 py-1 text-xs font-medium text-rose-700 dark:bg-rose-500/15 dark:text-rose-300">依据已变更 · 暂停复用</span>}
    </div>
    {expanded && <div className="privacy-mask space-y-2 break-words rounded-lg bg-muted/60 p-3 text-xs leading-5 text-muted-foreground">
      <div className="tabular-nums">更新于 {date(item.updatedAt)}</div>
      {meta?.sourceResumeId && <div>来源母版　{master?.title || '已移除'}　{date(meta.sourceResumeUpdatedAt || '')}</div>}
      {meta?.experienceAnchor && <div>所属经历　{meta.experienceAnchor}</div>}
      {meta?.originalSnippet && <div>原文依据　{meta.originalSnippet}</div>}
      {item.expiresAt && <div className="tabular-nums">到期时间　{date(item.expiresAt)}</div>}
    </div>}
    <footer className="flex items-center justify-between gap-2">
      <button className="inline-flex items-center gap-1 text-xs text-muted-foreground hover:text-primary" onClick={()=>setExpanded(!expanded)} aria-expanded={expanded}>
        {expanded?'收起详情':'查看详情'}<ChevronDown size={14} className={expanded?'rotate-180':''}/>
      </button>
      {pending && <Button size="sm" disabled={busy||item.needsRecheck} onClick={()=>void save({path:path+'/confirm',success:'已确认，可在职业经历素材中查看'})}><Check/>确认保存</Button>}
    </footer>
  </article>
}

export function MemoryPanel(props: Actions & { startPending: boolean }) {
  const { data,busy,save,ask,clearError } = props
  const {privacyMode} = usePrivacy()
  const [tab,setTab] = useState(props.startPending?1:0)
  const [editing,setEditing] = useState<Entry|null|undefined>(undefined)
  const [master,setMaster] = useState(data.masters[0]?.id || 0)
  const selectedMaster = data.masters.some(m => m.id === master) ? master : (data.masters[0]?.id || 0)
  const groups = [
    data.entries.filter(e=>e.category===factKind && e.status==='ACTIVE'),
    data.entries.filter(e=>e.status==='PROPOSED'),
    data.entries.filter(e=>e.category!==factKind && e.status==='ACTIVE'),
  ]
  const emptyCopy = ['把具体职责、项目成果或掌握的技能记在这里。','目前没有待确认的线索。','记下求职偏好、顾虑和复盘心得，和真实经历分开保存。','手动保存当前档案与记忆，方便日后恢复。']
  function open(item: Entry|null) { clearError(); setEditing(item) }
  function restoreSnapshot(id: string, createdAt: string) {
    const changed = (data.current && data.current.updatedAt > createdAt)
      || data.entries.some(entry => !entry.locked && entry.updatedAt > createdAt)
    const warning = changed ? '快照之后还有改动，恢复会覆盖这些未锁定的内容。' : ''
    ask('恢复这份快照？', warning + '恢复前会自动备份。锁定的记忆会保留，档案中已锁定的板块若与快照不同，需先解锁才能恢复。已删除或忽略的记录不会恢复，简历和求职岗位不受影响。',
      {path:'/snapshots/'+id+'/restore',success:'已恢复，恢复前的资料已自动备份'}, 'warning')
  }
  return <div className="space-y-5">
    <div className="flex flex-wrap items-center justify-between gap-3">
      <nav aria-label="素材分类" className="flex flex-wrap gap-1">
        {tabs.map((t,i)=><button key={t} aria-pressed={tab===i} onClick={()=>setTab(i)}
          className={'rounded-full px-3 py-2 text-sm transition '+(tab===i?'bg-primary/10 font-medium text-primary':'text-muted-foreground hover:bg-muted hover:text-foreground')}>
          {t}{' '}<span className="ml-1 text-xs tabular-nums">{i===3?data.snapshots.length:groups[i].length}</span>
        </button>)}
      </nav>
      {tab===3 ? <Button size="sm" disabled={busy} onClick={()=>void save({path:'/snapshots',success:'已保存在本机'})}><Archive/>保存快照</Button>
        : tab!==1 && <Button size="sm" disabled={busy} onClick={()=>open(null)}><Plus/>{tab===0?'新增素材':'新增记忆'}</Button>}
    </div>
    {tab<=1 && <div className="flex flex-wrap items-center justify-between gap-3 rounded-xl border border-border bg-card px-4 py-3">
      <div className="flex items-center gap-2 text-sm"><FileSearch className="text-primary" size={17}/>{tab===0?'从已有简历整理线索':'仅在确认后按指定范围复用'}</div>
      {data.masters.length ? <div className="flex min-w-0 flex-wrap items-center gap-2 sm:flex-nowrap">
        <select className={input+' !w-[min(210px,55vw)] !py-1.5'} disabled={privacyMode||busy} aria-label="待整理的母版" value={selectedMaster} onChange={e=>setMaster(Number(e.target.value))}>
          {data.masters.map(m=><option key={m.id} value={m.id}>{m.title}</option>)}
        </select>
        <Button size="sm" variant="ghost" className={secondary} disabled={busy||!selectedMaster} onClick={async()=>{
          if(await save({path:'/extract/'+selectedMaster}))setTab(1)
        }}>本地整理</Button>
      </div> : <Link className="text-sm text-primary hover:underline" href="/resumes">前往上传简历</Link>}
    </div>}
    {tab===3 && <p className="text-sm text-muted-foreground">仅恢复职业档案与记忆。手动快照保留至删除，自动快照保留最近 20 份。</p>}
    {tab===3 ? data.snapshots.length>0 && <section className={card+' divide-y divide-border px-5'}>
      {data.snapshots.map(s=><div key={s.id} className="flex flex-wrap items-center justify-between gap-3 py-4">
        <div className="flex items-center gap-3"><History className="text-primary" size={18}/><div>
          <h3 className="privacy-mask text-sm font-medium">{s.summary}</h3>
          <p className="mt-0.5 text-xs tabular-nums text-muted-foreground">{date(s.createdAt)} · {s.itemCount} 条记忆与素材</p>
        </div></div>
        <div className="flex gap-2">
          <Button size="sm" variant="ghost" disabled={busy} className="text-primary"
            onClick={()=>restoreSnapshot(s.id,s.createdAt)}><RotateCcw/>恢复</Button>
          <button disabled={busy} className={iconAction} aria-label="删除快照" onClick={()=>ask('删除这份快照？','删除后不能再从此快照恢复，不影响当前档案。',{path:'/snapshots/'+s.id,method:'DELETE',success:'已删除快照'},'danger')}><Trash2 size={15}/></button>
        </div>
      </div>)}
    </section> : <div className="grid gap-4 lg:grid-cols-2">
      {groups[tab].map(item=><EntryCard key={item.id} {...props} item={item} edit={()=>open(item)}/>)}
    </div>}
    {(tab===3?!data.snapshots.length:!groups[tab].length) && <div className={card+' flex min-h-[225px] flex-col items-center justify-center gap-3 p-8 text-center'}>
      <NotebookPen className="text-primary" size={28} strokeWidth={1.4}/>
      <p className="text-sm text-muted-foreground">{emptyCopy[tab]}</p>
      {tab===0 && groups[1].length>0 && <Button variant="link" onClick={()=>setTab(1)}>查看 {groups[1].length} 条待确认线索</Button>}
    </div>}
    {editing!==undefined && <EntryEditor {...props} item={editing||undefined} fact={editing?editing.category===factKind:tab===0} close={()=>{ clearError(); setEditing(undefined) }}/>}
  </div>
}
