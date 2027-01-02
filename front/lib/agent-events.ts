/** 择栖参谋总开关实时跨组件同步事件（设置页切换时左侧导航栏即时显隐） */
export const AGENT_ENABLED_CHANGED_EVENT = 'zeqi:agent-enabled-changed'

export function notifyAgentEnabledChanged(enabled: boolean): void {
  if (typeof window === 'undefined') return
  window.dispatchEvent(new CustomEvent<boolean>(AGENT_ENABLED_CHANGED_EVENT, { detail: enabled }))
}
