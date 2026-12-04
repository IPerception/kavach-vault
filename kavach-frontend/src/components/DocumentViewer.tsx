import { useEffect, useRef, useState } from 'react'
import { ChevronLeft, ChevronRight, Minus, Plus } from 'lucide-react'
import type { RenderTask } from 'pdfjs-dist'
import { IconButton } from './ui/IconButton'
import { useObjectUrl } from '../hooks/useObjectUrl'
import { usePdfDocument } from '../hooks/usePdfDocument'

const MIN_ZOOM = 0.5
const MAX_ZOOM = 3
const ZOOM_STEP = 0.25

interface DocumentViewerProps {
  blob: Blob
  mimeType: string
  title: string
}

function ImageView({ blob, title }: { blob: Blob; title: string }) {
  const url = useObjectUrl(blob)
  if (!url) return null
  return <img src={url} alt={title} className="mx-auto h-auto max-h-full max-w-full object-contain" />
}

function PdfView({ blob, title }: { blob: Blob; title: string }) {
  const { pdf, numPages, loading, error } = usePdfDocument(blob)
  const [pageNumber, setPageNumber] = useState(1)
  const [zoom, setZoom] = useState(1)
  const canvasRef = useRef<HTMLCanvasElement>(null)

  useEffect(() => {
    const canvas = canvasRef.current
    if (!pdf || !canvas) return
    let cancelled = false
    let task: RenderTask | null = null

    pdf
      .getPage(pageNumber)
      .then((page) => {
        if (cancelled) return
        const scale = 1.25 * zoom
        const dpr = window.devicePixelRatio || 1
        const viewport = page.getViewport({ scale: scale * dpr })
        canvas.width = Math.floor(viewport.width)
        canvas.height = Math.floor(viewport.height)
        canvas.style.width = `${Math.floor(viewport.width / dpr)}px`
        canvas.style.height = `${Math.floor(viewport.height / dpr)}px`
        task = page.render({ canvas, viewport })
        return task.promise
      })
      .catch(() => {
        // A cancelled render rejects; anything else leaves the canvas blank.
      })

    return () => {
      cancelled = true
      task?.cancel()
    }
  }, [pdf, pageNumber, zoom])

  if (error) return <p role="alert" className="text-sm text-weak-text">This PDF could not be displayed.</p>
  if (loading || !pdf) return <p className="text-sm text-soft">Loading...</p>

  return (
    <div className="flex h-full flex-col gap-2">
      <div role="group" aria-label="PDF controls" className="flex flex-wrap items-center justify-center gap-2 text-sm text-soft">
        <IconButton label="Previous page" disabled={pageNumber <= 1} onClick={() => setPageNumber((p) => Math.max(1, p - 1))}>
          <ChevronLeft size={16} aria-hidden="true" />
        </IconButton>
        <span aria-live="polite" className="min-w-24 text-center font-mono text-xs">
          Page {pageNumber} of {numPages}
        </span>
        <IconButton label="Next page" disabled={pageNumber >= numPages} onClick={() => setPageNumber((p) => Math.min(numPages, p + 1))}>
          <ChevronRight size={16} aria-hidden="true" />
        </IconButton>
        <span aria-hidden="true" className="mx-1 h-4 w-px bg-border" />
        <IconButton label="Zoom out" disabled={zoom <= MIN_ZOOM} onClick={() => setZoom((z) => Math.max(MIN_ZOOM, z - ZOOM_STEP))}>
          <Minus size={16} aria-hidden="true" />
        </IconButton>
        <span className="min-w-12 text-center font-mono text-xs">{Math.round(zoom * 100)}%</span>
        <IconButton label="Zoom in" disabled={zoom >= MAX_ZOOM} onClick={() => setZoom((z) => Math.min(MAX_ZOOM, z + ZOOM_STEP))}>
          <Plus size={16} aria-hidden="true" />
        </IconButton>
      </div>
      <div className="min-h-0 grow overflow-auto rounded-control border border-border bg-input p-2">
        <canvas ref={canvasRef} role="img" aria-label={`${title}, page ${pageNumber} of ${numPages}`} className="mx-auto block bg-white" />
      </div>
    </div>
  )
}

/**
 * Shows decrypted document bytes held in memory: a PDF painted page by page on a canvas, or an
 * image through a blob: URL. Both are released when this unmounts.
 */
export function DocumentViewer({ blob, mimeType, title }: DocumentViewerProps) {
  if (mimeType === 'application/pdf') return <PdfView blob={blob} title={title} />
  if (mimeType.startsWith('image/')) return <ImageView blob={blob} title={title} />
  return <p className="text-sm text-soft">This file type cannot be previewed.</p>
}
