import { BookUser } from 'lucide-react'

export function CareerSource({text}:{text?:string|null}) {
  return text ? <span className="privacy-mask inline-flex max-w-full items-center gap-1 rounded-md bg-muted/70 px-2 py-1 text-xs font-normal tabular-nums text-muted-foreground">
    <BookUser className="shrink-0" size={14} aria-hidden/>{text}
  </span> : null
}
