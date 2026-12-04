import { useEffect, useState } from 'react'
import type { PDFDocumentProxy } from 'pdfjs-dist'
import { openPdf } from '../lib/pdfjs'

export interface PdfDocumentState {
  pdf: PDFDocumentProxy | null
  numPages: number
  loading: boolean
  error: boolean
}

/** Parses decrypted PDF bytes with pdf.js and destroys the document (and its copy of the bytes) on cleanup. */
export function usePdfDocument(blob: Blob | null): PdfDocumentState {
  const [state, setState] = useState<PdfDocumentState>({ pdf: null, numPages: 0, loading: false, error: false })

  useEffect(() => {
    if (!blob) {
      setState({ pdf: null, numPages: 0, loading: false, error: false })
      return
    }
    let cancelled = false
    let opened: PDFDocumentProxy | null = null
    setState({ pdf: null, numPages: 0, loading: true, error: false })

    blob
      .arrayBuffer()
      .then((bytes) => openPdf(bytes))
      .then((pdf) => {
        if (cancelled) {
          void pdf.loadingTask.destroy()
          return
        }
        opened = pdf
        setState({ pdf, numPages: pdf.numPages, loading: false, error: false })
      })
      .catch(() => {
        if (!cancelled) setState({ pdf: null, numPages: 0, loading: false, error: true })
      })

    return () => {
      cancelled = true
      if (opened) void opened.loadingTask.destroy()
    }
  }, [blob])

  return state
}
