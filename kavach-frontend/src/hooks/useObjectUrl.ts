import { useEffect, useState } from 'react'

/**
 * A blob: URL for decrypted bytes held in memory. It is revoked when the blob changes or the
 * component unmounts (viewer closed, vault locked), so the bytes never outlive the viewer.
 */
export function useObjectUrl(blob: Blob | null): string | null {
  const [url, setUrl] = useState<string | null>(null)

  useEffect(() => {
    if (!blob) {
      setUrl(null)
      return
    }
    const objectUrl = URL.createObjectURL(blob)
    setUrl(objectUrl)
    return () => {
      URL.revokeObjectURL(objectUrl)
    }
  }, [blob])

  return url
}
