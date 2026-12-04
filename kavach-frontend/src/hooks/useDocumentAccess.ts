import { useCallback, useState } from 'react'
import { documentErrorMessage, fetchDocumentContent, fetchDocumentDownload } from '../api/documents'

export type DocumentAccessMode = 'view' | 'download'
type AccessState = 'idle' | 'awaiting-code' | 'loading' | 'ready'

/**
 * Code entry for opening or downloading one document. Mirrors useOtpFlow, but the result is
 * decrypted bytes: they are kept only in this state (a Blob in memory), and reset() drops
 * the reference so nothing holds them once the dialog closes.
 */
export function useDocumentAccess(id: number, mode: DocumentAccessMode) {
  const [state, setState] = useState<AccessState>('idle')
  const [blob, setBlob] = useState<Blob | null>(null)
  const [error, setError] = useState<string | null>(null)

  const open = useCallback(() => {
    setState('awaiting-code')
    setError(null)
    setBlob(null)
  }, [])

  const submitCode = useCallback(
    async (code: string): Promise<Blob | null> => {
      setState('loading')
      setError(null)
      try {
        const result = mode === 'view' ? await fetchDocumentContent(id, code) : await fetchDocumentDownload(id, code)
        setBlob(result)
        setState('ready')
        return result
      } catch (err: unknown) {
        setError(await documentErrorMessage(err))
        setState('awaiting-code')
        return null
      }
    },
    [id, mode],
  )

  const reset = useCallback(() => {
    setState('idle')
    setBlob(null)
    setError(null)
  }, [])

  return { state, blob, error, open, submitCode, reset }
}
