/**
 * 红线与黑名单命中提示的展示辅助：
 * - 在隐私模式（Alt + P）下自动遮蔽公司/招聘者黑名单命中词（避免暴露现东家或具体人名）与个人底薪红线数值；
 * - 辅助岗位详情抽屉识别跳转到「求职意向 → 避坑与红线」时展示最贴切的按钮文案。
 */
export function isBlacklistVetoReason(reason: string): boolean {
  const s = (reason || '').trim()
  return (
    s.includes('命中公司黑名单') ||
    s.includes('命中职位黑名单') ||
    s.includes('命中岗位正文黑名单') ||
    s.includes('命中招聘者黑名单') ||
    s.includes('黑名单')
  )
}

export function maskVetoReasonForPrivacy(reason: string, privacyMode: boolean): string {
  if (!privacyMode || !reason) return reason

  const redlinePrefixMatch = reason.match(/^红线[：:]/)
  const prefix = redlinePrefixMatch ? redlinePrefixMatch[0] : ''
  const body = prefix ? reason.slice(prefix.length) : reason

  if (body.startsWith('命中公司黑名单（') || body.startsWith('命中公司黑名单(')) {
    return `${prefix}命中公司黑名单（已隐私遮蔽）`
  }
  if (body.startsWith('命中招聘者黑名单（') || body.startsWith('命中招聘者黑名单(')) {
    return `${prefix}命中招聘者黑名单（已隐私遮蔽）`
  }

  return reason.replace(/低于底薪红线[（(].*[）)]$/u, '低于底薪红线（已隐私遮蔽）')
}

export function formatVetoReasonsForDisplay(reasons: string[] | undefined | null, privacyMode: boolean): string[] {
  if (!Array.isArray(reasons) || reasons.length === 0) return []
  return reasons.map((r) => maskVetoReasonForPrivacy(r, privacyMode))
}

/**
 * 判断单条推荐理由是否属于风险 / 等级封顶 / 红线提示（列表与气泡截断时必须优先保留，避免被正向标签挤掉）。
 */
export function isRiskOrCapRecommendReason(reason: string): boolean {
  const s = (reason || '').trim()
  if (!s) return false
  return /^风险[：:]/.test(s) || /^红线[：:]/.test(s) || s.includes('封顶')
}

/**
 * 稳定提权风险/封顶理由：将其排在正向标签之前，同时保持各自原有的相对顺序。
 */
export function prioritizeRiskReasons(reasons: readonly string[] | undefined | null): string[] {
  if (!Array.isArray(reasons) || reasons.length === 0) return []
  const risks: string[] = []
  const others: string[] = []
  for (const r of reasons) {
    if (isRiskOrCapRecommendReason(r)) {
      risks.push(r)
    } else {
      others.push(r)
    }
  }
  return risks.length > 0 ? [...risks, ...others] : [...others]
}

export function classifyVetoShortcutTargets(reasons: string[] | undefined | null): {
  showBlacklistLink: boolean
  showRedlineLink: boolean
} {
  if (!Array.isArray(reasons) || reasons.length === 0) {
    return { showBlacklistLink: true, showRedlineLink: true }
  }
  const hasBlacklist = reasons.some(isBlacklistVetoReason)
  const hasOtherRedline = reasons.some((r) => !isBlacklistVetoReason(r))
  return {
    showBlacklistLink: hasBlacklist,
    showRedlineLink: hasOtherRedline,
  }
}
