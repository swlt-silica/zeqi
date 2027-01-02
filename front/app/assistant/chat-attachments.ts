import { API_BASE } from '@/lib/api'
import { AUTH_CSRF_HEADER, AUTH_CSRF_VALUE } from '@/lib/auth'

export const MAX_CHAT_IMAGES = 3
export const MAX_CHAT_DOCS = 2
export const MAX_IMAGE_FILE_BYTES = 10 * 1024 * 1024
export const MAX_DOC_FILE_BYTES = 10 * 1024 * 1024
export const ACCEPTED_CHAT_FILE_TYPES =
  '.png,.jpg,.jpeg,.webp,.pdf,.docx,.txt,.md,image/png,image/jpeg,image/webp'

const IMAGE_MIME_SET = new Set(['image/png', 'image/jpeg', 'image/jpg', 'image/webp'])
const IMAGE_EXT_SET = new Set(['png', 'jpg', 'jpeg', 'webp'])
const DOC_EXT_SET = new Set(['pdf', 'docx', 'txt', 'md'])
const MAX_IMAGE_EDGE = 1600

export type PendingImageAttachment = {
  id: string
  kind: 'IMAGE'
  name: string
  mimeType: string
  dataUrl: string
  sizeBytes: number
}

export type PendingDocAttachment = {
  id: string
  kind: 'DOCUMENT'
  name: string
  fileExt: string
  charCount: number
  text: string
  warnings: string[]
}

export type PendingAttachment = PendingImageAttachment | PendingDocAttachment

function extOf(name: string): string {
  const idx = name.lastIndexOf('.')
  return idx >= 0 ? name.slice(idx + 1).toLowerCase() : ''
}

export function classifyChatFile(file: File): 'IMAGE' | 'DOCUMENT' | 'LEGACY_DOC' | 'UNSUPPORTED' {
  const ext = extOf(file.name || '')
  const mime = (file.type || '').toLowerCase()
  if (IMAGE_MIME_SET.has(mime) || IMAGE_EXT_SET.has(ext)) return 'IMAGE'
  if (ext === 'doc' || mime === 'application/msword') return 'LEGACY_DOC'
  if (
    DOC_EXT_SET.has(ext)
    || mime === 'application/pdf'
    || mime === 'application/vnd.openxmlformats-officedocument.wordprocessingml.document'
    || mime.startsWith('text/')
  ) {
    return 'DOCUMENT'
  }
  return 'UNSUPPORTED'
}

function readAsDataUrl(blob: Blob): Promise<string> {
  return new Promise((resolve, reject) => {
    const reader = new FileReader()
    reader.onload = () => resolve(typeof reader.result === 'string' ? reader.result : '')
    reader.onerror = () => reject(new Error('图片读取失败，请重新选择或粘贴'))
    reader.readAsDataURL(blob)
  })
}

function normalizeImageName(rawName: string, mimeType: string): string {
  const trimmed = (rawName || '').trim()
  if (trimmed && trimmed !== 'image.png' && trimmed !== 'blob') return trimmed
  const now = new Date()
  const stamp = `${String(now.getHours()).padStart(2, '0')}${String(now.getMinutes()).padStart(2, '0')}${String(now.getSeconds()).padStart(2, '0')}`
  const ext = mimeType === 'image/jpeg' ? 'jpg' : mimeType === 'image/webp' ? 'webp' : 'png'
  return `截图-${stamp}.${ext}`
}

async function compressImageIfNeeded(rawDataUrl: string, mimeType: string, rawSize: number): Promise<{ dataUrl: string; mimeType: string }> {
  if (typeof window === 'undefined' || typeof Image === 'undefined') {
    return { dataUrl: rawDataUrl, mimeType }
  }
  return new Promise(resolve => {
    const img = new Image()
    img.onload = () => {
      const { naturalWidth: w, naturalHeight: h } = img
      const needsResize = w > MAX_IMAGE_EDGE || h > MAX_IMAGE_EDGE
      const needsCompress = rawSize > 1.5 * 1024 * 1024
      if (!needsResize && !needsCompress) {
        resolve({ dataUrl: rawDataUrl, mimeType })
        return
      }
      try {
        const scale = needsResize ? Math.min(MAX_IMAGE_EDGE / w, MAX_IMAGE_EDGE / h) : 1
        const cw = Math.max(1, Math.round(w * scale))
        const ch = Math.max(1, Math.round(h * scale))
        const canvas = document.createElement('canvas')
        canvas.width = cw
        canvas.height = ch
        const ctx = canvas.getContext('2d')
        if (!ctx) {
          resolve({ dataUrl: rawDataUrl, mimeType })
          return
        }
        ctx.fillStyle = '#ffffff'
        ctx.fillRect(0, 0, cw, ch)
        ctx.drawImage(img, 0, 0, cw, ch)
        const targetMime = 'image/jpeg'
        const out = canvas.toDataURL(targetMime, 0.86)
        if (out.startsWith('data:image/')) {
          resolve({ dataUrl: out, mimeType: targetMime })
          return
        }
      } catch {
        // 回退使用原图 DataURL
      }
      resolve({ dataUrl: rawDataUrl, mimeType })
    }
    img.onerror = () => resolve({ dataUrl: rawDataUrl, mimeType })
    img.src = rawDataUrl
  })
}

export async function prepareImageAttachment(file: File): Promise<PendingImageAttachment> {
  if (file.size <= 0) throw new Error('图片内容为空，请重新粘贴或选择')
  if (file.size > MAX_IMAGE_FILE_BYTES) throw new Error('单张截图不能超过 10MB')

  const rawDataUrl = await readAsDataUrl(file)
  if (!/^data:image\/(png|jpeg|jpg|webp);base64,/i.test(rawDataUrl)) {
    throw new Error('仅支持 PNG、JPG、WebP 格式的图片')
  }
  const initialMime = file.type && IMAGE_MIME_SET.has(file.type.toLowerCase())
    ? (file.type.toLowerCase() === 'image/jpg' ? 'image/jpeg' : file.type.toLowerCase())
    : 'image/png'
  const { dataUrl, mimeType } = await compressImageIfNeeded(rawDataUrl, initialMime, file.size)
  if (dataUrl.length > 5_500_000) {
    throw new Error('截图体积过大，请适当裁剪后再发给参谋')
  }
  return {
    id: `img-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
    kind: 'IMAGE',
    name: normalizeImageName(file.name, mimeType),
    mimeType,
    dataUrl,
    sizeBytes: file.size,
  }
}

export async function extractDocumentAttachment(file: File): Promise<PendingDocAttachment> {
  if (file.size <= 0) throw new Error('文档内容为空，请换一份文件重试')
  if (file.size > MAX_DOC_FILE_BYTES) throw new Error('单份文档大小不能超过 10MB')

  const form = new FormData()
  form.append('file', file, file.name || '文档.txt')
  const res = await fetch(`${API_BASE}/api/agent/attachments/extract`, {
    method: 'POST',
    headers: { [AUTH_CSRF_HEADER]: AUTH_CSRF_VALUE },
    body: form,
  })
  const payload = await res.json().catch(() => ({}))
  if (!res.ok) {
    throw new Error(typeof payload.message === 'string' && payload.message ? payload.message : '文档读取失败，请确认文件未损坏')
  }
  return {
    id: `doc-${Date.now()}-${Math.random().toString(36).slice(2, 7)}`,
    kind: 'DOCUMENT',
    name: String(payload.fileName || file.name || '文档'),
    fileExt: String(payload.fileExt || extOf(file.name) || 'txt'),
    charCount: Number(payload.charCount || 0),
    text: String(payload.text || ''),
    warnings: Array.isArray(payload.warnings) ? payload.warnings.map(String) : [],
  }
}
