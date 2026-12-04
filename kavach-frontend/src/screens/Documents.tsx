import { useState } from 'react'
import { Link, useLocation, useNavigate } from 'react-router-dom'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { Download, Eye, FileText, Search, ShieldOff, Upload } from 'lucide-react'
import { documentErrorMessage, listDocuments, restoreDocument } from '../api/documents'
import type { DocumentSummary } from '../api/types'
import { DocumentAccessDialog } from '../components/DocumentAccessDialog'
import { Button } from '../components/ui/Button'
import { Chip } from '../components/ui/Chip'
import { IconButton } from '../components/ui/IconButton'
import { formatRelative } from '../lib/date'
import { formatSize, typeLabel } from '../lib/documents'
import { itemLinkState } from '../lib/itemRoutes'

interface DocumentRowProps {
  doc: DocumentSummary
  restoring: boolean
  onRestore: (id: number) => void
}

function DocumentRow({ doc, restoring, onRestore }: DocumentRowProps) {
  const location = useLocation()
  const canOpen = !doc.unreadable && !doc.fileMissing

  return (
    <li className="flex flex-wrap items-center gap-x-3.5 gap-y-2.5 border-b border-border px-4 py-2.5 transition-colors hover:bg-row-hover">
      <span
        aria-hidden="true"
        className="flex h-[34px] w-[34px] shrink-0 items-center justify-center rounded-panel bg-tile text-tile-fg"
      >
        <FileText size={16} />
      </span>

      <div className="flex min-w-0 flex-[1_1_180px] flex-col">
        <Link
          to={`/edit-document/${doc.id}`}
          state={itemLinkState(location)}
          className="min-w-0 truncate rounded-sm text-base font-medium text-text hover:underline focus-visible:outline-hidden focus-visible:ring-2 focus-visible:ring-ring"
        >
          {doc.title}
        </Link>
        <span className="truncate text-xs text-muted">
          {typeLabel(doc.mimeType)} - {formatSize(doc.sizeBytes)}
        </span>
      </div>

      <div className="flex flex-[0_1_auto] flex-wrap gap-1.5">
        {doc.unreadable && <Chip tone="fair">Cannot be decrypted</Chip>}
        {doc.fileMissing && <Chip tone="weak">File missing</Chip>}
      </div>

      <time dateTime={doc.updatedAt} className="w-16 text-right text-xs text-muted">
        {formatRelative(doc.updatedAt)}
      </time>

      <div className="flex gap-1.5">
        {doc.fileMissing && !doc.unreadable && (
          <Button
            size="sm"
            variant="ghost"
            aria-label={`Restore ${doc.title} from backup`}
            loading={restoring}
            className="h-[30px] border-accent-line px-2.5 text-xs font-semibold text-accent-text"
            onClick={() => onRestore(doc.id)}
          >
            Restore
          </Button>
        )}
        {canOpen && (
          <>
            <DocumentAccessDialog doc={doc} mode="view">
              <Button
                size="sm"
                variant="ghost"
                aria-label={`Open ${doc.title} with authenticator code`}
                className="h-[30px] gap-1.5 border-accent-line px-2.5 text-xs font-semibold text-accent-text"
              >
                <Eye size={14} aria-hidden="true" />
                Open
              </Button>
            </DocumentAccessDialog>
            <DocumentAccessDialog doc={doc} mode="download">
              <IconButton label={`Download ${doc.title}`} className="border-border bg-raised">
                <Download size={14} aria-hidden="true" />
              </IconButton>
            </DocumentAccessDialog>
          </>
        )}
      </div>
    </li>
  )
}

export function Documents() {
  const [search, setSearch] = useState('')
  const [restoreError, setRestoreError] = useState<string | null>(null)
  const qc = useQueryClient()
  const location = useLocation()
  const navigate = useNavigate()

  const { data: documents = [], isLoading } = useQuery({ queryKey: ['documents'], queryFn: listDocuments })

  const restoreMutation = useMutation({
    mutationFn: restoreDocument,
    onMutate: () => setRestoreError(null),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['documents'] }),
    onError: async (err) => setRestoreError(await documentErrorMessage(err)),
  })

  const q = search.trim().toLowerCase()
  const shown = documents
    .filter((d) => d.title.toLowerCase().includes(q))
    .sort((a, b) => new Date(b.updatedAt).getTime() - new Date(a.updatedAt).getTime())

  if (isLoading) return <p className="text-sm text-soft">Loading...</p>

  return (
    <div className="flex grow flex-col gap-3.5">
      <div className="rule-gold flex flex-wrap items-center gap-2.5">
        <div className="flex-[1_1_220px]">
          <h1 className="text-xl font-semibold tracking-tight text-text">Documents</h1>
          <p className="text-xs text-muted">Encrypted PDFs and images. Each open or download needs an authenticator code.</p>
        </div>
        <div className="flex h-8 min-w-0 flex-[0_1_280px] items-center gap-2 rounded-control border border-border bg-input px-2.5 focus-within:ring-2 focus-within:ring-ring">
          <label htmlFor="document-search" className="sr-only">
            Search documents
          </label>
          <Search className="h-3.5 w-3.5 shrink-0 text-muted" aria-hidden="true" />
          <input
            id="document-search"
            type="search"
            value={search}
            onChange={(e) => setSearch(e.target.value)}
            placeholder="Search title"
            className="min-w-0 grow border-none bg-transparent font-mono text-xs text-text outline-hidden placeholder:text-muted"
          />
        </div>
        <Button size="sm" variant="secondary" onClick={() => navigate('/add-document', { state: itemLinkState(location) })}>
          <Upload size={14} aria-hidden="true" />
          Upload
        </Button>
      </div>

      {restoreError && (
        <p role="alert" className="rounded-control border border-warn-border bg-warn-bg px-3 py-2 text-sm text-warn-text">
          {restoreError}
        </p>
      )}

      <div className="flex grow flex-col overflow-hidden rounded-panel border border-border bg-panel shadow-surface">
        {documents.length === 0 ? (
          <div className="flex grow flex-col items-center justify-center gap-1 px-3 py-16 text-center">
            <ShieldOff className="mb-2 h-7 w-7 text-muted" aria-hidden="true" />
            <p className="text-base font-semibold text-text">No documents yet</p>
            <p className="text-sm text-muted">Upload a PDF or an image to keep it encrypted in your vault.</p>
          </div>
        ) : shown.length === 0 ? (
          <p className="grow px-3 py-7 text-center text-muted">No documents match &quot;{search.trim()}&quot;.</p>
        ) : (
          <ul className="grow">
            {shown.map((doc) => (
              <DocumentRow
                key={doc.id}
                doc={doc}
                restoring={restoreMutation.isPending && restoreMutation.variables === doc.id}
                onRestore={(id) => restoreMutation.mutate(id)}
              />
            ))}
          </ul>
        )}
      </div>
    </div>
  )
}
