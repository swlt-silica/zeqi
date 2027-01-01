'use client'

import { useState } from 'react'
import { Check, MessagesSquare } from 'lucide-react'
import { Button } from '@/components/ui/button'
import { Textarea } from '@/components/ui/textarea'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import type { TailorQuestion } from '@/app/preferences/components/resume-types'

// 原「沉淀到母版」交互已改为确认本人回答。这里不再解析或写入母版正文。
export default function FollowUp({question,tracks,disabled,onSkip,onAnswer,onSave}: {
  question:TailorQuestion; tracks:{id:number;name:string}[]; disabled:boolean
  onSkip:()=>void; onAnswer:(answer:string)=>void; onSave:(scope:string,track:number|null)=>Promise<boolean>
}) {
  const [answer,setAnswer] = useState('')
  const [share,setShare] = useState(false)
  const [scope,setScope] = useState('ALL_RELATED')
  const [track,setTrack] = useState(tracks[0]?.id || 0)
  const activeTrack = tracks.find(t=>t.id===track)?.id ?? tracks[0]?.id ?? 0
  const {privacyMode} = usePrivacy()
  const [saved,setSaved] = useState(Boolean(question.savedFactId))
  return <section className="min-w-0 space-y-3 rounded-xl border border-border bg-card p-4 text-sm">
    <div className="flex items-center gap-2 text-xs font-medium text-primary"><MessagesSquare size={16}/>{question.answer?'你的回答':'可选补充'}</div>
    <h3 className="privacy-mask-strong break-words font-medium leading-6">{question.question}</h3>
    {question.reason && <p className="privacy-mask text-xs leading-5 text-muted-foreground">{question.reason}</p>}
    {question.experienceAnchor && <p className="privacy-mask text-xs text-muted-foreground">所属经历 · {question.experienceAnchor}</p>}
    {question.answer ? <>
      <p className="privacy-mask-strong whitespace-pre-wrap break-words rounded-lg bg-muted/50 p-3 leading-6">{question.answer}</p>
      {saved || question.savedFactId ? <div className="flex items-center gap-2 text-xs text-primary"><Check size={15}/>已保存至职业经历</div> : <>
        <label className="flex items-center gap-2 text-xs"><input type="checkbox" className="accent-primary" checked={share} onChange={e=>setShare(e.target.checked)}/>同时保存到我的职业经历</label>
        {share && <div className="flex flex-wrap gap-2">
          <select className="rounded-md border border-input bg-card p-2 text-xs" aria-label="复用范围" value={scope} onChange={e=>setScope(e.target.value)}>
            <option value="ALL_RELATED">所有相关岗位</option><option value="TRACK_ONLY">仅指定方向</option><option value="PERSONAL_ONLY">仅个人记录</option>
          </select>
          {scope==='TRACK_ONLY' && <select aria-label="求职方向" disabled={privacyMode} className="privacy-mask max-w-full rounded-md border border-input bg-card p-2 text-xs" value={activeTrack} onChange={e=>setTrack(Number(e.target.value))}>
            {!tracks.length && <option value={0}>请先建立方向</option>}
            {tracks.map(t=><option key={t.id} value={t.id}>{t.name}</option>)}
          </select>}
          <Button size="sm" variant="secondary" disabled={disabled||(scope==='TRACK_ONLY'&&!activeTrack)}
            onClick={async()=>setSaved(await onSave(scope,scope==='TRACK_ONLY'?activeTrack:null))}>确认保存经历</Button>
        </div>}
      </>}
    </> : <>
      <Textarea aria-label="你的回答" value={answer} onChange={e=>setAnswer(e.target.value)} rows={3} maxLength={400}
        placeholder="只填写你实际做过的事，也可以跳过。" className="privacy-mask-strong text-sm"/>
      <div className="flex justify-end gap-2">
        <Button size="sm" variant="ghost" disabled={disabled} onClick={onSkip}>跳过</Button>
        <Button size="sm" variant="secondary" disabled={disabled||!answer.trim()} onClick={()=>onAnswer(answer.trim())}>融入简历</Button>
      </div>
    </>}
  </section>
}
