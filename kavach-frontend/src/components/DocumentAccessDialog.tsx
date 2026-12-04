import { useRef, useState, type ReactNode } from 'react'
import { ShieldCheck } from 'lucide-react'
import type { DocumentSummary } from '../api/types'
import { Button } from './ui/Button'
import { Input } from './ui/Input'
import { Dialog, DialogClose, DialogContent, DialogDescription, DialogTitle, DialogTrigger } from './ui/Dialog'
import { DocumentViewer } from './DocumentViewer'
import { cn } from './ui/cn'
import { useDocumentAccess, type DocumentAccessMode } from '../hooks/useDocumentAccess'
import { downloadName, saveBlob } from '../lib/download'

interface DocumentAccessDialogProps {
  doc: DocumentSummary
  mode: DocumentAccessMode
  children: ReactNode
}

/**
 * Open or Download for one document. Every use asks for an authenticator code, and a code
 * works only once, so the two actions never share one: after viewing, Download needs the
 * next code. Closing (or locking the vault, which unmounts everything) drops the decrypted
 * bytes; there is deliberately no timeout while the user is reading.
 */
export function DocumentAccessDialog({ doc, mode, children }: DocumentAccessDialogProps) {
  const [open, setOpen] = useState(false)
  const { state, blob, error, open: begin, submitCode, reset } = useDocumentAccess(doc.id, mode)
  const codeRef = useRef<HTMLInputElement>(null)
  const isView = mode === 'view'
  const showViewer = isView && state === 'ready' && blob !== null

  const handleOpenChange = (next: boolean) => {
    setOpen(next)
    if (next) begin()
    else reset()
  }

  const handleSubmit = async () => {
    const result = await submitCode(codeRef.current?.value ?? '')
    if (result && !isView) {
      saveBlob(result, downloadName(doc.title, doc.mimeType))
      handleOpenChange(false)
    }
  }

  return (
    <Dialog open={open} onOpenChange={handleOpenChange}>
      <DialogTrigger asChild>{children}</DialogTrigger>
      <DialogContent
        className={cn('max-w-sm', showViewer && 'flex h-[90vh] max-w-5xl flex-col')}
      >
        <div className="mb-4 flex items-center gap-3 pr-8">
          <div className="flex h-10 w-10 shrink-0 items-center justify-center rounded-full bg-accent/10">
            <ShieldCheck className="h-5 w-5 text-accent-text" aria-hidden="true" />
          </div>
          <div className="min-w-0">
            <DialogTitle className="text-base font-semibold text-text">
              {isView ? 'Open document' : 'Download document'}
            </DialogTitle>
            <DialogDescription className="truncate text-sm text-soft">{doc.title}</DialogDescription>
          </div>
        </div>

        {!showViewer && (
          <>
            <p className="mb-1 text-sm text-soft">Enter the 6-digit code from your authenticator app.</p>
            <p className="mb-4 text-xs text-muted">
              {isView
                ? 'Each code works only once.'
                : 'Each code works only once. If you just opened a document, use the next code from your authenticator.'}
            </p>
            <form
              className="space-y-3"
              onSubmit={(e) => {
                e.preventDefault()
                void handleSubmit()
              }}
            >
              <Input
                ref={codeRef}
                label="Authenticator code"
                id={`document-code-${mode}-${doc.id}`}
                type="text"
                inputMode="numeric"
                maxLength={6}
                pattern="[0-9]{6}"
                autoComplete="one-time-code"
                autoFocus
                error={error ?? undefined}
              />
              <div className="flex justify-end gap-2">
                <DialogClose asChild>
                  <Button variant="secondary" type="button">
                    Cancel
                  </Button>
                </DialogClose>
                <Button type="submit" loading={state === 'loading'}>
                  {isView ? 'Open' : 'Download'}
                </Button>
              </div>
            </form>
          </>
        )}

        {showViewer && blob && (
          <>
            <div className="min-h-0 grow">
              <DocumentViewer blob={blob} mimeType={doc.mimeType} title={doc.title} />
            </div>
            <div className="mt-3 flex justify-end">
              <DialogClose asChild>
                <Button variant="secondary" type="button">
                  Close
                </Button>
              </DialogClose>
            </div>
          </>
        )}
      </DialogContent>
    </Dialog>
  )
}
