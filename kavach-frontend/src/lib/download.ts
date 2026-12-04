const EXTENSIONS: Record<string, string> = {
  'application/pdf': 'pdf',
  'image/png': 'png',
  'image/jpeg': 'jpg',
  'image/gif': 'gif',
  'image/webp': 'webp',
}

/** A conservative file name from a document title: no path or header characters. */
export function downloadName(title: string, mimeType: string): string {
  let base = title.replace(/[^A-Za-z0-9 ._-]/g, '_').trim().replace(/^[. ]+/, '').slice(0, 80).trim()
  if (base === '' || /^_+$/.test(base)) base = 'document'
  return `${base}.${EXTENSIONS[mimeType] ?? 'bin'}`
}

/** How long the object URL stays alive after the click (see saveBlob). */
export const REVOKE_DELAY_MS = 10_000

/**
 * Hands decrypted bytes to the browser as a file download. Browsers start the download
 * asynchronously after the click (Firefox in particular), so revoking the object URL in the
 * same tick can make the download fail. It is revoked shortly after instead; the bytes are
 * only reachable through that unguessable blob: URL in this tab until then.
 */
export function saveBlob(blob: Blob, filename: string): void {
  const url = URL.createObjectURL(blob)
  try {
    const a = document.createElement('a')
    a.href = url
    a.download = filename
    a.rel = 'noopener'
    a.style.display = 'none'
    document.body.appendChild(a)
    a.click()
    a.remove()
  } finally {
    setTimeout(() => URL.revokeObjectURL(url), REVOKE_DELAY_MS)
  }
}
