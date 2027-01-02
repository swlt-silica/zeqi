export type InterviewRoundType = "GENERAL" | "ROUND_1" | "ROUND_2" | "ROUND_3_BOSS" | "HR"

export type InterviewRoundMeta = {
  key: InterviewRoundType
  label: string
  shortLabel: string
  audience: string
  summary: string
  highlights: string[]
  reverseQuestionTitle: string
  salaryCardTitle: string
}

export const INTERVIEW_ROUND_ORDER: InterviewRoundType[] = [
  "GENERAL",
  "ROUND_1",
  "ROUND_2",
  "ROUND_3_BOSS",
  "HR",
]

export const INTERVIEW_ROUND_OPTIONS: InterviewRoundMeta[] = [
  {
    key: "GENERAL",
    label: "通用总览",
    shortLabel: "通用总览",
    audience: "全流程综合备考",
    summary: "适合初筛约面前做全局演练，一次覆盖核心能力、STAR 腹稿、短板攻防与谈薪底线。",
    highlights: [
      "30~60 秒定制开场自我介绍",
      "5~6 道高频必考题与高分破题",
      "2~3 套真实经历 STAR 腹稿",
      "短板追问攻防 & 反问与谈薪",
    ],
    reverseQuestionTitle: "5. 反向考察面试官清单",
    salaryCardTitle: "6. 谈薪与底线话术脚本",
  },
  {
    key: "ROUND_1",
    label: "一面 · 专业 / 技术面",
    shortLabel: "一面·专业/技术",
    audience: "直属骨干 · 业务或技术面试官",
    summary: "重点验证过往经历是否本人实操、专业基本功是否扎实，以及上手解决具体问题的思路。",
    highlights: [
      "直奔主题的实操型开场白",
      "按岗位属性深挖专业/业务细节题",
      "经得起连环追问的 STAR 过程腹稿",
      "实操短板化解 & 岗位工作流反问",
    ],
    reverseQuestionTitle: "5. 反问一线面试官（工作流与难点）",
    salaryCardTitle: "6. 一面薪资试探礼貌应对",
  },
  {
    key: "ROUND_2",
    label: "二面 · 主管 / 总监面",
    shortLabel: "二面·主管/总监",
    audience: "直属主管 · 部门总监",
    summary: "已认可基本功，重点看能否独立扛事、跨部门协作推进、复杂取舍以及与团队目标的匹配度。",
    highlights: [
      "突出业务价值与统筹能力的开场白",
      "复杂取舍、复盘与跨团队协作追问",
      "侧重目标约束与权衡的 STAR 腹稿",
      "反问团队架构、KPI 与 6~12 个月期待",
    ],
    reverseQuestionTitle: "5. 反问主管 / 总监（团队与考核）",
    salaryCardTitle: "6. 主管面薪资预期对齐话术",
  },
  {
    key: "ROUND_3_BOSS",
    label: "三面 / 终面 · 老板面",
    shortLabel: "三面·老板面",
    audience: "创始人 · VP · 业务一号位",
    summary: "重信任感、真实求职动机、商业常识、抗压自驱与文化契合度，重格局和结果、少堆琐碎细节。",
    highlights: [
      "沉稳精炼的高管视角开场白",
      "求职动机、行业判断与扛结果追问",
      "聚焦主人翁意识的 2 套核心 STAR",
      "反问公司战略投入与头号痛点",
    ],
    reverseQuestionTitle: "5. 反问老板 / 高管（战略与文化）",
    salaryCardTitle: "6. 终面当场谈薪与口径确认",
  },
  {
    key: "HR",
    label: "HR 面",
    shortLabel: "HR 面",
    audience: "HR · HRBP · 招聘负责人",
    summary: "重点核验履历真实性、离职原因、稳定性、文化融入、到岗时间与薪资落袋细节。",
    highlights: [
      "无专业黑话、顺理成章的职业主线开场",
      "离职原因、空窗期与多机会进度应对",
      "HR 一听就懂的协作与抗压 STAR",
      "分步谈薪报价 + 福利试用期核实清单",
    ],
    reverseQuestionTitle: "5. 反问 HR（薪资结构 / 试用期 / 福利）",
    salaryCardTitle: "6. HR 谈薪报价、反压价与底线脚本",
  },
]

const ROUND_META_MAP: Record<InterviewRoundType, InterviewRoundMeta> = INTERVIEW_ROUND_OPTIONS.reduce(
  (acc, item) => {
    acc[item.key] = item
    return acc
  },
  {} as Record<InterviewRoundType, InterviewRoundMeta>
)

const ASCII_HR_EXPLICIT = /(?<![a-z0-9])(?:hr\s*终面|hr\s*面|hrbp\s*面)(?![a-z0-9])/i
const ASCII_HR_FALLBACK = /(?<![a-z0-9])(?:hrbp|hr)(?![a-z0-9])/i
const ASCII_BOSS_ROUND = /(?<![a-z0-9])(?:ceo\s*面|vp\s*面)(?![a-z0-9])/i
const ASCII_BOSS_TITLE = /(?<![a-z0-9])(?:ceo|vp)(?![a-z0-9])/i
const ASCII_LEADER_ROUND = /(?<![a-z0-9])leader\s*面(?![a-z0-9])/i
const ASCII_LEADER_TITLE = /(?<![a-z0-9])leader(?![a-z0-9])/i

export function inferInterviewRoundType(raw?: string | null): InterviewRoundType | null {
  if (!raw || !raw.trim()) return null
  const text = raw.trim().toLowerCase()
  // Tier 1：明确场次短语（不受岗位名称中“运营主管/技术总监/HRBP”干扰）
  if (
    ASCII_HR_EXPLICIT.test(text) ||
    text.includes("人事面") ||
    text.includes("谈薪") ||
    text.includes("薪资面")
  ) {
    return "HR"
  }
  if (
    text.includes("三面") ||
    text.includes("3面") ||
    text.includes("终面") ||
    text.includes("老板面") ||
    text.includes("高管面") ||
    ASCII_BOSS_ROUND.test(text)
  ) {
    return "ROUND_3_BOSS"
  }
  if (
    text.includes("二面") ||
    text.includes("2面") ||
    text.includes("复试") ||
    text.includes("总监面") ||
    text.includes("主管面") ||
    text.includes("经理面") ||
    text.includes("部门面") ||
    ASCII_LEADER_ROUND.test(text)
  ) {
    return "ROUND_2"
  }
  if (
    text.includes("一面") ||
    text.includes("1面") ||
    text.includes("初试") ||
    text.includes("初面") ||
    text.includes("技术面") ||
    text.includes("业务面") ||
    text.includes("专业面")
  ) {
    return "ROUND_1"
  }
  // Tier 2：仅在无明确场次词时兜底角色简写
  if (
    text.includes("老板") ||
    text.includes("高管") ||
    text.includes("合伙人") ||
    text.includes("创始人") ||
    text.includes("总裁") ||
    ASCII_BOSS_TITLE.test(text)
  ) {
    return "ROUND_3_BOSS"
  }
  if (
    text.includes("总监") ||
    text.includes("主管") ||
    text.includes("部门负责人") ||
    ASCII_LEADER_TITLE.test(text)
  ) {
    return "ROUND_2"
  }
  if (ASCII_HR_FALLBACK.test(text) || text.includes("人事")) {
    return "HR"
  }
  return null
}

export function parseExplicitInterviewRoundParam(raw?: string | null): InterviewRoundType | null {
  if (!raw || !raw.trim()) return null
  const up = raw.trim().toUpperCase()
  switch (up) {
    case "GENERAL":
    case "ALL":
    case "OVERVIEW":
    case "DEFAULT":
      return "GENERAL"
    case "ROUND_1":
    case "R1":
    case "FIRST":
    case "TECH":
    case "TECHNICAL":
    case "BUSINESS":
    case "INTERVIEW_ROUND_1":
      return "ROUND_1"
    case "ROUND_2":
    case "R2":
    case "SECOND":
    case "MANAGER":
    case "DIRECTOR":
    case "INTERVIEW_ROUND_2":
      return "ROUND_2"
    case "ROUND_3_BOSS":
    case "ROUND_3":
    case "R3":
    case "THIRD":
    case "BOSS":
    case "FINAL":
    case "EXECUTIVE":
    case "INTERVIEW_ROUND_3":
      return "ROUND_3_BOSS"
    case "HR":
    case "HRBP":
    case "HR_ROUND":
    case "INTERVIEW_HR":
      return "HR"
    default:
      return inferInterviewRoundType(raw)
  }
}

export function normalizeInterviewRoundType(raw?: string | null): InterviewRoundType {
  return parseExplicitInterviewRoundParam(raw) ?? "GENERAL"
}

export function getInterviewRoundMeta(roundType?: string | null): InterviewRoundMeta {
  return ROUND_META_MAP[normalizeInterviewRoundType(roundType)]
}

type PrepPackLike = {
  roundType?: string | null
  openingPitch?: string | null
  roundPacks?: Record<string, PrepPackLike> | null
}

function hasUsableOpening(pack?: PrepPackLike | null): boolean {
  return Boolean(pack && typeof pack.openingPitch === "string" && pack.openingPitch.trim().length > 0)
}

export function listSavedInterviewRounds<T extends PrepPackLike>(pack?: T | null): InterviewRoundType[] {
  if (!pack) return []
  const saved = new Set<InterviewRoundType>()
  if (pack.roundPacks) {
    for (const [k, v] of Object.entries(pack.roundPacks)) {
      if (hasUsableOpening(v)) {
        saved.add(normalizeInterviewRoundType(v?.roundType || k))
      }
    }
  }
  if (hasUsableOpening(pack)) {
    saved.add(normalizeInterviewRoundType(pack.roundType))
  }
  return INTERVIEW_ROUND_ORDER.filter((round) => saved.has(round))
}

export function resolveInterviewPrepForRound<T extends PrepPackLike>(
  pack: T | null | undefined,
  roundType: InterviewRoundType
): T | null {
  if (!pack) return null
  if (pack.roundPacks) {
    const direct = pack.roundPacks[roundType] as T | undefined
    if (hasUsableOpening(direct)) return direct as T
    for (const [k, v] of Object.entries(pack.roundPacks)) {
      if (normalizeInterviewRoundType(v?.roundType || k) === roundType && hasUsableOpening(v)) {
        return v as T
      }
    }
  }
  if (hasUsableOpening(pack) && normalizeInterviewRoundType(pack.roundType) === roundType) {
    return pack
  }
  return null
}

export function pickDefaultInterviewRound<T extends PrepPackLike>(opts: {
  focusRound?: string | null
  trackerRound?: string | null
  pack?: T | null
}): InterviewRoundType {
  const explicit = parseExplicitInterviewRoundParam(opts.focusRound)
  if (explicit) return explicit
  const inferred = parseExplicitInterviewRoundParam(opts.trackerRound)
  if (inferred) return inferred
  if (opts.pack) {
    if (hasUsableOpening(opts.pack)) {
      return normalizeInterviewRoundType(opts.pack.roundType)
    }
    const saved = listSavedInterviewRounds(opts.pack)
    if (saved.length > 0) return saved[0]
  }
  return "GENERAL"
}

export type InterviewCustomFocusChip = {
  label: string
  snippet: string
}

export const INTERVIEW_CUSTOM_FOCUS_MAX_LEN = 500

export const INTERVIEW_CUSTOM_FOCUS_CHIPS: InterviewCustomFocusChip[] = [
  {
    label: "压力面演练",
    snippet: "考官偏压力面，可能连续追问细节并质疑短板，请强化稳住节奏的攻防话术。",
  },
  {
    label: "英文自我介绍",
    snippet: "本轮需要英文开场自我介绍，请在开场白提供自然流利的英文口播稿及中文要点。",
  },
  {
    label: "偏重案例拆解",
    snippet: "本轮偏重现场业务/方案案例拆解，请重点准备拆题框架与优先级取舍思路。",
  },
]

export function appendCustomFocusSnippet(
  current: string,
  snippet: string,
  maxLen: number = INTERVIEW_CUSTOM_FOCUS_MAX_LEN
): string {
  const cleanSnippet = snippet.trim()
  if (!cleanSnippet) return current
  const cleanCurrent = current.trim()
  if (!cleanCurrent) return cleanSnippet.slice(0, maxLen)
  if (cleanCurrent.includes(cleanSnippet)) return current
  const combined = `${cleanCurrent}\n${cleanSnippet}`
  return combined.length <= maxLen ? combined : combined.slice(0, maxLen)
}

export function buildInterviewPrepDeepLink(opts: {
  basePath: string
  jobId: number
  trackId?: number | null
  interviewRound?: string | null
}): string {
  const params = new URLSearchParams()
  params.set("tab", "advisor")
  params.set("jobId", String(opts.jobId))
  params.set("stage", "stage2")
  const inferred = parseExplicitInterviewRoundParam(opts.interviewRound)
  if (inferred) {
    params.set("round", inferred)
  }
  if (opts.trackId != null && opts.trackId > 0) {
    params.set("trackId", String(opts.trackId))
  }
  return `${opts.basePath}?${params.toString()}`
}
