'use client'

import Link from 'next/link'
import { useState } from 'react'
import {
  ArrowUpRight, Check, ChevronDown, LockKeyhole, LockKeyholeOpen,
  PencilLine, Plus, Search, Sparkles, Trash2, X,
} from 'lucide-react'
import { Button } from '@/components/ui/button'
import { usePrivacy } from '@/app/components/PrivacyProvider'
import {
  type Actions, type Entry, type HealthCheck, type Scope,
  Editor, SubmitRow, caption, card, categories, date, iconAction, input, scopeLabels, secondary, sources,
} from './career'

const terms = { PERMANENT: '长期保留', STAGE: '30 天复核', EPHEMERAL: '14 天到期' }
const badge = 'rounded-md bg-muted/80 px-2 py-0.5 text-[11px] text-muted-foreground'
const factKind = 'CAREER_FACT'
const GENERIC_TITLES = new Set(['简历中的经历', '补充经历'])

function EntryEditor({ data, busy, error, save, item, fact, close }: Actions & {
  item?: Entry; fact: boolean; close: () => void
}) {
  const { privacyMode } = usePrivacy()
  const meta = item?.factMeta
  const [title, setTitle] = useState(item?.title || '')
  const [content, setContent] = useState(item?.content || '')
  const [category, setCategory] = useState<Entry['category']>(item?.category || (fact ? factKind : 'PREFERENCE_EXPLICIT'))
  const [ttlTier, setTier] = useState(item?.ttlTier || 'STAGE')
  const [scope, setScope] = useState<Scope>(meta?.reuseScope || 'ALL_RELATED')
  const [track, setTrack] = useState(item?.trackId || 0)
  const selectedTrack = data.tracks.some(t => t.id === track) ? track : 0
  const missingTrack = fact && scope === 'TRACK_ONLY' && !selectedTrack
  const [source, setSource] = useState(meta?.sourceResumeId || 0)
  const [anchor, setAnchor] = useState(meta?.experienceAnchor || '')
  const [snippet, setSnippet] = useState(meta?.originalSnippet || '')
  const pending = item?.status === 'PROPOSED'

  return (
    <Editor title={(item ? '编辑' : '添加') + (fact ? '补充经历' : '求职经验与偏好')} close={close} error={error} busy={busy}>
      <form
        className="space-y-4"
        onSubmit={async e => {
          e.preventDefault()
          if (missingTrack) return
          const body = {
            title, content, category,
            ttlTier: fact ? 'PERMANENT' : ttlTier,
            reuseScope: fact ? scope : null,
            trackId: scope === 'TRACK_ONLY' ? selectedTrack : null,
            sourceResumeId: source || null,
            experienceAnchor: anchor,
            originalSnippet: snippet,
          }
          if (await save({
            path: item ? '/memory/' + item.id : '/memory',
            method: item ? 'PUT' : 'POST',
            body,
            success: pending ? '线索已更新，核对后请确认保存' : '已保存到本机',
          })) close()
        }}
      >
        {item?.needsRecheck && (
          <p className="rounded-lg bg-muted px-3 py-2 text-xs leading-5 text-foreground">
            来源母版曾变更，该条经历已暂停复用。请对照最新原文更新内容与依据，或直接删除。
          </p>
        )}
        {!fact && (
          <div className="grid grid-cols-2 gap-3">
            <label className={caption}>
              <span className="text-xs font-medium text-muted-foreground">类别</span>
              <select className={input} disabled={!!item} value={category} onChange={e => setCategory(e.target.value as Entry['category'])}>
                {Object.entries(categories).filter(([k]) => k !== factKind).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
              </select>
            </label>
            <label className={caption}>
              <span className="text-xs font-medium text-muted-foreground">保留方式</span>
              <select className={input} value={ttlTier} onChange={e => setTier(e.target.value as Entry['ttlTier'])}>
                <option value="PERMANENT">长期保留</option>
                <option value="STAGE">阶段性 · 30 天后复核</option>
                <option value="EPHEMERAL">短期 · 14 天后到期</option>
              </select>
            </label>
          </div>
        )}
        <label className={caption}>
          <span className="text-xs font-medium text-muted-foreground">简短标题</span>
          <input
            required
            maxLength={40}
            className={input}
            value={title}
            onChange={e => setTitle(e.target.value)}
            placeholder={fact ? '例如：双十一大促排班与复盘' : '例如：通勤与行业倾向'}
          />
        </label>
        <label className={caption}>
          <span className="text-xs font-medium text-muted-foreground">{fact ? '真实经历细节' : '记录内容'}</span>
          <textarea
            required
            className={input}
            rows={4}
            maxLength={400}
            value={content}
            onChange={e => setContent(e.target.value)}
            placeholder={fact ? '写下你实际承担的职责、过程和可核实成果。' : '记录通勤偏好、职业顾虑或面试复盘心得。'}
          />
        </label>
        {fact && (
          <>
            <label className={caption}>
              <span className="text-xs font-medium text-muted-foreground">复用范围</span>
              <select className={input} value={scope} onChange={e => setScope(e.target.value as Scope)}>
                {Object.entries(scopeLabels).map(([k, v]) => <option key={k} value={k}>{v}</option>)}
              </select>
            </label>
            {scope === 'TRACK_ONLY' && (
              <label className={caption}>
                <span className="text-xs font-medium text-muted-foreground">指定求职方向</span>
                <select required disabled={privacyMode} className={input} value={selectedTrack || ''} onChange={e => setTrack(Number(e.target.value))}>
                  <option value="">请选择</option>
                  {data.tracks.map(t => <option key={t.id} value={t.id}>{t.name}</option>)}
                </select>
                {missingTrack && (
                  <span className="text-xs text-muted-foreground">
                    {data.tracks.length ? '请选择有效的求职方向，或更改复用范围。' : '请先在求职意向中创建岗位，或更改复用范围。'}
                  </span>
                )}
              </label>
            )}
            <details open={!!source || !!anchor} className="rounded-xl border border-border/80 bg-muted/25 px-3.5 py-2.5">
              <summary className="cursor-pointer select-none text-xs font-medium text-muted-foreground hover:text-foreground">
                关联来源母版与原文依据（选填）
              </summary>
              <div className="mt-3 space-y-3">
                <label className={caption}>
                  <span className="text-xs font-medium text-muted-foreground">来源母版</span>
                  <select
                    className={input}
                    value={source || ''}
                    disabled={privacyMode}
                    onChange={e => { setSource(Number(e.target.value)); setSnippet(''); setAnchor('') }}
                  >
                    <option value="" disabled={meta?.factOrigin === 'RESUME_EXTRACTED'}>独立记录，不关联母版</option>
                    {source > 0 && !data.masters.some(m => m.id === source) && <option value={source}>原母版已移除</option>}
                    {data.masters.map(m => <option key={m.id} value={m.id}>{m.title}</option>)}
                  </select>
                </label>
                <label className={caption}>
                  <span className="text-xs font-medium text-muted-foreground">所属公司或项目</span>
                  <input
                    maxLength={160}
                    className={input}
                    value={anchor}
                    placeholder={source ? '填写母版中出现的经历标题' : '便于区分对应哪段经历'}
                    onChange={e => setAnchor(e.target.value)}
                  />
                </label>
                {!!source && (
                  <label className={caption}>
                    <span className="text-xs font-medium text-muted-foreground">原文依据</span>
                    <textarea
                      className={input}
                      rows={2}
                      value={snippet}
                      maxLength={400}
                      onChange={e => setSnippet(e.target.value)}
                      required={meta?.factOrigin === 'RESUME_EXTRACTED' || !anchor.trim()}
                      placeholder="粘贴母版对应原句，便于母版变更时自动提醒核对。"
                    />
                  </label>
                )}
              </div>
            </details>
            <p className="text-xs leading-5 text-muted-foreground">
              {pending ? '更新后仍需点击确认，确认前不会用于其他岗位。' : '只记录真实做过的事。「仅个人记录」不会参与简历或开场白生成。'}
            </p>
          </>
        )}
        <SubmitRow close={close} busy={busy} disabled={missingTrack} label={pending ? '更新线索' : fact ? '确认保存' : '保存'} />
      </form>
    </Editor>
  )
}

function showDistinctTitle(item: Entry) {
  const t = item.title?.trim() || ''
  if (!t || GENERIC_TITLES.has(t)) return false
  return t !== item.content?.trim()
}

function CompactEntryRow({ item, edit, data, busy, save, ask }: Actions & { item: Entry; edit: () => void }) {
  const [expanded, setExpanded] = useState(false)
  const meta = item.factMeta
  const pending = item.status === 'PROPOSED'
  const master = data.masters.find(m => m.id === meta?.sourceResumeId)
  const path = '/memory/' + item.id
  const trackName = data.tracks.find(t => t.id === item.trackId)?.name
  const expired = !!item.expiresAt && item.expiresAt <= data.observedAt
  const review = !expired && !!item.reviewAfterAt && item.reviewAfterAt <= data.observedAt
  const hasTitle = showDistinctTitle(item)

  return (
    <article className="px-5 py-3.5 transition-colors hover:bg-muted/20">
      <div className="flex items-start justify-between gap-3">
        <div className="min-w-0 flex-1 space-y-1.5">
          {hasTitle && (
            <h3 className="privacy-mask text-xs font-semibold text-foreground/85">{item.title}</h3>
          )}
          <p className={'privacy-mask whitespace-pre-wrap break-words text-sm leading-6 text-foreground ' + (expanded ? '' : 'line-clamp-2')}>
            {item.content}
          </p>
          <div className="flex flex-wrap items-center gap-1.5 pt-0.5">
            <span className={badge}>{sources[meta?.factOrigin || item.sourceType] || '本机记录'}</span>
            {meta ? (
              <span className={badge + ' privacy-mask max-w-full break-words'}>
                {meta.reuseScope === 'TRACK_ONLY' ? (trackName ? '仅限 ' + trackName : '原方向已移除') : scopeLabels[meta.reuseScope]}
              </span>
            ) : (
              <>
                <span className={badge}>{categories[item.category]}</span>
                <span className={expired ? 'rounded-md bg-amber-500/12 px-2 py-0.5 text-[11px] font-medium text-amber-700 dark:text-amber-300' : badge}>
                  {expired ? '已到期' : review ? '建议复核' : terms[item.ttlTier]}
                </span>
              </>
            )}
            {item.needsRecheck && (
              <span className="rounded-md bg-destructive/10 px-2 py-0.5 text-[11px] font-medium text-rose-700 dark:bg-rose-500/15 dark:text-rose-300">
                依据已变更 · 暂停复用
              </span>
            )}
            <button
              type="button"
              onClick={() => setExpanded(!expanded)}
              aria-expanded={expanded}
              className="ml-1 inline-flex items-center gap-0.5 text-[11px] text-muted-foreground transition-colors hover:text-primary"
            >
              {expanded ? '收起' : '详情'}
              <ChevronDown size={12} className={expanded ? 'rotate-180' : ''} />
            </button>
          </div>
        </div>

        <div className="flex shrink-0 items-center gap-0.5">
          {!pending && !meta && (expired || review) && (
            <Button
              size="sm"
              variant="ghost"
              disabled={busy || item.locked}
              className="mr-1 h-7 px-2 text-xs text-primary"
              onClick={() => ask(
                '这条记录仍然有效？',
                expired ? '确认后从今天起再保留 14 天。' : '确认后 30 天再提醒你复核。',
                { path: path + '/review', success: '已更新有效期' }
              )}
            >
              仍然有效
            </Button>
          )}
          {pending && (
            <Button
              size="sm"
              variant="secondary"
              disabled={busy || item.needsRecheck}
              className="mr-1 h-7 px-2.5 text-xs"
              onClick={() => void save({
                path: path + '/confirm',
                success: meta ? '已确认，加入补充经历' : '已确认，加入求职经验与偏好',
              })}
            >
              <Check size={13} />确认
            </Button>
          )}
          {!pending && (
            <button
              type="button"
              aria-label={item.locked ? '解锁记录' : '锁定记录'}
              className={iconAction}
              disabled={busy}
              onClick={() => void save({ path: path + '/lock', success: item.locked ? '已解锁' : '已锁定' })}
            >
              {item.locked ? <LockKeyhole size={14} className="text-primary" /> : <LockKeyholeOpen size={14} />}
            </button>
          )}
          <button
            type="button"
            aria-label="编辑记录"
            className={iconAction}
            disabled={busy || item.locked}
            onClick={edit}
          >
            <PencilLine size={14} />
          </button>
          <button
            type="button"
            aria-label={pending ? '忽略线索' : '删除记录'}
            disabled={busy || item.locked}
            className={iconAction + ' hover:text-rose-700 dark:hover:text-rose-400'}
            onClick={() => ask(
              pending ? '忽略这条线索？' : '删除这条记录？',
              '后续不会再次自动收录相同内容，恢复旧快照也不会重新启用这条记录。',
              { path, method: 'DELETE', success: pending ? '已忽略' : '已删除' },
              'danger'
            )}
          >
            {pending ? <X size={15} /> : <Trash2 size={14} />}
          </button>
        </div>
      </div>

      {expanded && (
        <div className="privacy-mask mt-3 space-y-1.5 break-words rounded-xl bg-muted/50 px-3.5 py-2.5 text-xs leading-5 text-muted-foreground">
          <div className="tabular-nums">更新于　{date(item.updatedAt)}</div>
          {meta?.sourceResumeId && (
            <div>来源母版　{master?.title || '已移除'}　<span className="tabular-nums">{date(meta.sourceResumeUpdatedAt)}</span></div>
          )}
          {meta?.experienceAnchor && <div>所属经历　{meta.experienceAnchor}</div>}
          {meta?.originalSnippet && <div>原文依据　{meta.originalSnippet}</div>}
          {item.expiresAt && <div className="tabular-nums">到期时间　{date(item.expiresAt)}</div>}
        </div>
      )}
    </article>
  )
}

export function MemoryPanel(props: Actions & {
  filteredEntries: Entry[] | null
  filterLabel: string
  searchQuery: string
  searchOpen: boolean
  setSearchQuery: (q: string) => void
  setSearchOpen: (open: boolean) => void
  clearFilter: () => void
  activeFilter: HealthCheck | null
}) {
  const {
    data, busy, ask, clearError,
    filteredEntries, filterLabel, searchQuery, searchOpen, setSearchQuery, setSearchOpen, clearFilter, activeFilter,
  } = props
  const { privacyMode } = usePrivacy()
  const [editing, setEditing] = useState<{ item?: Entry; fact: boolean } | null>(null)
  const [showAllPending, setShowAllPending] = useState(false)

  const pending = data.entries.filter(e => e.status === 'PROPOSED')
  const facts = data.entries.filter(e => e.category === factKind && e.status === 'ACTIVE')
  const notes = data.entries.filter(e => e.category !== factKind && e.status === 'ACTIVE')
  const totalActive = facts.length + notes.length
  const showSearchBar = searchOpen || totalActive >= 8 || !!searchQuery.trim() || !!activeFilter

  const visiblePending = showAllPending ? pending : pending.slice(0, 5)

  function openEditor(fact: boolean, item?: Entry) {
    clearError()
    setEditing({ fact, item })
  }

  return (
    <div className="space-y-6">
      {/* 条件渲染：历史待核对线索（清零后彻底隐藏，平时不打扰） */}
      {pending.length > 0 && !filteredEntries && (
        <section className={card + ' overflow-hidden border-primary/25'}>
          <header className="flex flex-wrap items-center justify-between gap-3 border-b border-border/70 bg-primary/[0.04] px-5 py-3.5">
            <div className="min-w-0 space-y-0.5">
              <div className="flex items-center gap-2">
                <h2 className="text-sm font-semibold text-foreground">待核对的历史线索</h2>
                <span className="rounded-full bg-primary/12 px-2 py-0.5 text-xs font-medium tabular-nums text-primary">
                  {pending.length}
                </span>
              </div>
              <p className="text-xs leading-5 text-muted-foreground">
                母版简历里已写明的经历系统会直接读取，无需重复确认；可直接一键忽略，或仅保留需要补充的条目。
              </p>
            </div>
            <Button
              size="sm"
              variant="ghost"
              className={secondary}
              disabled={busy}
              onClick={() => ask(
                `忽略全部 ${pending.length} 条待核对线索？`,
                '这些线索不会被写入档案，也不影响你的原始简历母版。后续如需沉淀新细节，可在简历定制追问或下方随时添加。',
                { path: '/memory/pending/dismiss-all', method: 'POST', success: '已清空待核对线索' },
                'warning'
              )}
            >
              全部忽略
            </Button>
          </header>
          <div className="divide-y divide-border/70">
            {visiblePending.map(item => (
              <CompactEntryRow
                key={item.id}
                {...props}
                item={item}
                edit={() => openEditor(item.category === factKind, item)}
              />
            ))}
          </div>
          {pending.length > 5 && (
            <div className="border-t border-border/70 px-5 py-2.5 text-center">
              <button
                type="button"
                onClick={() => setShowAllPending(!showAllPending)}
                className="text-xs font-medium text-primary hover:underline"
              >
                {showAllPending ? '收起列表' : `展开其余 ${pending.length - 5} 条线索`}
              </button>
            </div>
          )}
        </section>
      )}

      {/* 搜索 / 体检筛选条：平时仅在条目较多或主动点开时出现 */}
      {showSearchBar && (
        <div className="flex flex-wrap items-center gap-2 rounded-xl border border-border bg-card px-3 py-2 shadow-sm">
          <label className="relative min-w-44 flex-1">
            <Search className="pointer-events-none absolute left-2.5 top-2 text-muted-foreground" size={15} />
            <input
              type="search"
              aria-label="搜索已确认记录"
              disabled={privacyMode}
              className="privacy-mask-strong w-full bg-transparent py-1 pl-8 pr-2 text-sm text-foreground outline-none placeholder:text-muted-foreground disabled:opacity-50"
              placeholder="搜索补充经历与偏好记录…"
              maxLength={80}
              value={searchQuery}
              onChange={e => setSearchQuery(e.target.value)}
            />
          </label>
          {filterLabel && (
            <span role="status" className="privacy-mask rounded-md bg-primary/10 px-2.5 py-1 text-xs font-medium tabular-nums text-primary">
              {filterLabel}
            </span>
          )}
          {(searchQuery || activeFilter || (searchOpen && totalActive < 8)) && (
            <button
              type="button"
              className={iconAction + ' h-7 w-7'}
              aria-label="清除筛选"
              onClick={() => { clearFilter(); setSearchOpen(false) }}
            >
              <X size={15} />
            </button>
          )}
        </div>
      )}

      {/* 命中筛选或搜索结果时，直接展示紧凑匹配列表 */}
      {filteredEntries ? (
        <section className={card + ' overflow-hidden'}>
          {filteredEntries.length > 0 ? (
            <div className="divide-y divide-border/70">
              {filteredEntries.map(item => (
                <CompactEntryRow
                  key={item.id}
                  {...props}
                  item={item}
                  edit={() => openEditor(item.category === factKind, item)}
                />
              ))}
            </div>
          ) : (
            <div className="px-5 py-8 text-center text-sm text-muted-foreground">
              没有找到匹配的记录，可尝试调整关键词或清除筛选。
            </div>
          )}
        </section>
      ) : (
        <>
          {/* 分区 A：我的补充经历（标题与操作收进白卡头部，零背景撞色） */}
          <section className={card + ' overflow-hidden'}>
            <header className="flex flex-wrap items-center justify-between gap-3 border-b border-border/70 px-5 py-3.5">
              <div className="min-w-0 space-y-0.5">
                <div className="flex items-center gap-2">
                  <h2 className="text-sm font-semibold text-foreground">我的补充经历</h2>
                  <span className="rounded-full bg-muted px-2 py-0.5 text-xs tabular-nums text-muted-foreground">{facts.length}</span>
                </div>
                <p className="text-xs text-muted-foreground">
                  简历正文之外沉淀的真实细节，定制简历与面试攻略时按复用范围自动参考
                </p>
              </div>
              <div className="flex shrink-0 items-center gap-2">
                {totalActive > 0 && !showSearchBar && (
                  <Button
                    size="sm"
                    variant="ghost"
                    className={secondary + ' h-8 gap-1.5 px-2.5 text-xs'}
                    disabled={privacyMode}
                    onClick={() => setSearchOpen(true)}
                  >
                    <Search size={13} />搜索
                  </Button>
                )}
                <Button size="sm" variant="ghost" className={secondary + ' h-8 gap-1 text-xs'} disabled={busy} onClick={() => openEditor(true)}>
                  <Plus size={14} />添加经历
                </Button>
              </div>
            </header>

            {facts.length > 0 ? (
              <div className="divide-y divide-border/70">
                {facts.map(item => (
                  <CompactEntryRow key={item.id} {...props} item={item} edit={() => openEditor(true, item)} />
                ))}
              </div>
            ) : (
              <div className="flex flex-col gap-3 px-5 py-5 sm:flex-row sm:items-center sm:justify-between">
                <div className="flex items-start gap-2.5 text-sm leading-6 text-muted-foreground">
                  <Sparkles size={16} className="mt-1 shrink-0 text-primary" />
                  <span>
                    暂无补充经历。在简历中心定制岗位或与参谋沟通时，顺手点「记住」的新细节会自动沉淀到这里，也可以随时手动添加。
                  </span>
                </div>
                <Link
                  href="/resumes"
                  prefetch={false}
                  className="inline-flex shrink-0 items-center gap-1 text-xs font-medium text-primary hover:underline"
                >
                  前往简历中心 <ArrowUpRight size={13} />
                </Link>
              </div>
            )}
          </section>

          {/* 分区 B：求职经验与偏好（标题与操作收进白卡头部，零背景撞色） */}
          <section className={card + ' overflow-hidden'}>
            <header className="flex flex-wrap items-center justify-between gap-3 border-b border-border/70 px-5 py-3.5">
              <div className="min-w-0 space-y-0.5">
                <div className="flex items-center gap-2">
                  <h2 className="text-sm font-semibold text-foreground">求职经验与偏好</h2>
                  <span className="rounded-full bg-muted px-2 py-0.5 text-xs tabular-nums text-muted-foreground">{notes.length}</span>
                </div>
                <p className="text-xs text-muted-foreground">
                  记录通勤底线、行业倾向与面试复盘，辅助深度研判，绝不写入投递简历
                </p>
              </div>
              <Button size="sm" variant="ghost" className={secondary + ' h-8 shrink-0 gap-1 text-xs'} disabled={busy} onClick={() => openEditor(false)}>
                <Plus size={14} />添加记录
              </Button>
            </header>

            {notes.length > 0 ? (
              <div className="divide-y divide-border/70">
                {notes.map(item => (
                  <CompactEntryRow key={item.id} {...props} item={item} edit={() => openEditor(false, item)} />
                ))}
              </div>
            ) : (
              <div className="px-5 py-4 text-sm text-muted-foreground">
                记下通勤偏好、职业顾虑或面试复盘，让择栖在分析岗位时更懂你的取舍。
              </div>
            )}
          </section>
        </>
      )}

      {editing && (
        <EntryEditor
          {...props}
          item={editing.item}
          fact={editing.fact}
          close={() => { clearError(); setEditing(null) }}
        />
      )}
    </div>
  )
}
