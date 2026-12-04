import { MAX_DOCUMENT_BYTES } from '../api/documents'

const EXTENSIONS = ['pdf', 'png', 'jpg', 'jpeg', 'gif', 'webp']
const MIME_TYPES = ['application/pdf', 'image/png', 'image/jpeg', 'image/gif', 'image/webp']

export const MAX_TITLE_LENGTH = 200

export function formatSize(bytes: number): string {
  if (bytes < 1024) return `${bytes} B`
  if (bytes < 1024 * 1024) return `${(bytes / 1024).toFixed(0)} KB`
  return `${(bytes / (1024 * 1024)).toFixed(1)} MB`
}

/** Short type label for a row chip. */
export function typeLabel(mimeType: string): string {
  return mimeType === 'application/pdf' ? 'PDF' : (mimeType.split('/')[1] ?? 'FILE').toUpperCase().replace('JPEG', 'JPG')
}

/** A title suggestion from a filename: the name without its extension. Only used locally. */
export function titleFromFilename(filename: string): string {
  const dot = filename.lastIndexOf('.')
  const base = dot > 0 ? filename.slice(0, dot) : filename
  return base.trim().slice(0, MAX_TITLE_LENGTH)
}

/**
 * Early feedback only: the server sniffs the real content and is the authority. Returns an
 * error message, or null when the file looks acceptable.
 */
export function checkDocumentFile(file: File): string | null {
  if (file.size > MAX_DOCUMENT_BYTES) return 'That file is too large. The limit is 50 MB.'
  if (file.size === 0) return 'That file is empty.'
  const ext = file.name.includes('.') ? file.name.split('.').pop()!.toLowerCase() : ''
  if (!EXTENSIONS.includes(ext) && !MIME_TYPES.includes(file.type)) {
    return 'That file type is not supported. Use a PDF, PNG, JPEG, GIF or WebP file.'
  }
  return null
}
