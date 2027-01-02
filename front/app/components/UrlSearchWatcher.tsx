'use client'

import { Suspense, useEffect } from 'react'
import { useSearchParams } from 'next/navigation'

function UrlSearchWatcherInner({ onSearchChange }: { onSearchChange: (search: string) => void }) {
  const searchParams = useSearchParams()
  const serialized = searchParams.toString()

  useEffect(() => {
    onSearchChange(serialized)
  }, [serialized, onSearchChange])

  return null
}

/**
 * 兼容静态导出的轻量 URL 查询参数监听器：
 * 通过内置 Suspense 边界订阅 useSearchParams，支持同平台页内点击参谋抽屉链接时即时同步 tab / jobId / stage / round / trackId。
 */
export function UrlSearchWatcher({ onSearchChange }: { onSearchChange: (search: string) => void }) {
  return (
    <Suspense fallback={null}>
      <UrlSearchWatcherInner onSearchChange={onSearchChange} />
    </Suspense>
  )
}
