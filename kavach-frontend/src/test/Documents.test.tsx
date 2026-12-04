import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor, within } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { MemoryRouter } from 'react-router-dom'
import { Documents } from '../screens/Documents'
import { listDocuments, restoreDocument } from '../api/documents'
import type { DocumentSummary } from '../api/types'

vi.mock('../api/documents', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/documents')>()),
  listDocuments: vi.fn(),
  restoreDocument: vi.fn(),
}))
vi.mock('../lib/pdfjs', () => ({ openPdf: vi.fn() }))

function doc(id: number, over: Partial<DocumentSummary> = {}): DocumentSummary {
  return {
    id, title: `Doc ${id}`, mimeType: 'application/pdf', sizeBytes: 2048,
    createdAt: '2026-12-01T10:00:00', updatedAt: `2026-12-0${id}T10:00:00`, fileMissing: false, unreadable: false, ...over,
  }
}

function renderScreen() {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false } } })
  render(
    <QueryClientProvider client={client}>
      <MemoryRouter>
        <Documents />
      </MemoryRouter>
    </QueryClientProvider>,
  )
}

describe('Documents', () => {
  beforeEach(() => vi.clearAllMocks())

  it('shows an empty state', async () => {
    vi.mocked(listDocuments).mockResolvedValue([])
    renderScreen()
    expect(await screen.findByText('No documents yet')).toBeInTheDocument()
  })

  it('lists newest first and filters by title on the client', async () => {
    vi.mocked(listDocuments).mockResolvedValue([
      doc(1, { title: 'Old tax return' }),
      doc(3, { title: 'Passport scan', mimeType: 'image/jpeg' }),
      doc(2, { title: 'Lease' }),
    ])
    renderScreen()

    const items = await screen.findAllByRole('listitem')
    expect(items.map((li) => within(li).getByRole('link').textContent)).toEqual(['Passport scan', 'Lease', 'Old tax return'])
    expect(within(items[0]).getByText(/JPG - 2 KB/)).toBeInTheDocument()

    await userEvent.type(screen.getByRole('searchbox', { name: 'Search documents' }), 'pass')
    expect(screen.getAllByRole('listitem')).toHaveLength(1)
    expect(screen.getByText('Passport scan')).toBeInTheDocument()

    await userEvent.clear(screen.getByRole('searchbox'))
    await userEvent.type(screen.getByRole('searchbox'), 'zzz')
    expect(screen.getByText(/No documents match "zzz"/)).toBeInTheDocument()
    expect(listDocuments).toHaveBeenCalledTimes(1)
  })

  it('offers Open and Download on a normal row', async () => {
    vi.mocked(listDocuments).mockResolvedValue([doc(1)])
    renderScreen()
    expect(await screen.findByRole('button', { name: /Open Doc 1/ })).toBeInTheDocument()
    expect(screen.getByRole('button', { name: 'Download Doc 1' })).toBeInTheDocument()
  })

  it('flags a missing file, hides Open/Download and restores from backup', async () => {
    vi.mocked(listDocuments).mockResolvedValue([doc(1, { fileMissing: true })])
    vi.mocked(restoreDocument).mockResolvedValue({} as never)
    renderScreen()

    expect(await screen.findByText('File missing')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Open Doc 1/ })).not.toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Download/ })).not.toBeInTheDocument()

    await userEvent.click(screen.getByRole('button', { name: 'Restore Doc 1 from backup' }))
    await waitFor(() => expect(restoreDocument).toHaveBeenCalledWith(1, expect.anything()))
    await waitFor(() => expect(listDocuments).toHaveBeenCalledTimes(2))
  })

  it('shows the reason when a restore fails', async () => {
    vi.mocked(listDocuments).mockResolvedValue([doc(1, { fileMissing: true })])
    vi.mocked(restoreDocument).mockRejectedValue({
      response: { status: 409, data: new Blob([JSON.stringify({ code: 'NOT_IN_BACKUP' })]) },
    })
    renderScreen()

    await userEvent.click(await screen.findByRole('button', { name: 'Restore Doc 1 from backup' }))

    expect(await screen.findByRole('alert')).toHaveTextContent('No copy of this document was found in your backups.')
  })

  it('shows an unreadable row with a warning chip, a link to delete it, and no Open/Download/Restore', async () => {
    vi.mocked(listDocuments).mockResolvedValue([doc(1, { title: '(unreadable document)', unreadable: true, fileMissing: true })])
    renderScreen()

    expect(await screen.findByText('(unreadable document)')).toBeInTheDocument()
    expect(screen.getByText('Cannot be decrypted')).toBeInTheDocument()
    expect(screen.queryByRole('button', { name: /Open|Download|Restore/ })).not.toBeInTheDocument()
    expect(screen.getByRole('link', { name: '(unreadable document)' })).toHaveAttribute('href', '/edit-document/1')
  })
})
