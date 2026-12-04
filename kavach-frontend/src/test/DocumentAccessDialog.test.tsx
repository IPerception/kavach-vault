import { describe, it, expect, vi, beforeEach } from 'vitest'
import { render, screen, waitFor } from '@testing-library/react'
import userEvent from '@testing-library/user-event'
import { DocumentAccessDialog } from '../components/DocumentAccessDialog'
import { fetchDocumentContent, fetchDocumentDownload } from '../api/documents'
import { openPdf } from '../lib/pdfjs'
import { saveBlob } from '../lib/download'
import type { DocumentSummary } from '../api/types'

vi.mock('../api/documents', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../api/documents')>()),
  fetchDocumentContent: vi.fn(),
  fetchDocumentDownload: vi.fn(),
}))
vi.mock('../lib/pdfjs', () => ({ openPdf: vi.fn() }))
vi.mock('../lib/download', async (importOriginal) => ({
  ...(await importOriginal<typeof import('../lib/download')>()),
  saveBlob: vi.fn(),
}))

const pdfDoc: DocumentSummary = {
  id: 7, title: 'Passport', mimeType: 'application/pdf', sizeBytes: 1000,
  createdAt: '2026-12-01T10:00:00', updatedAt: '2026-12-01T10:00:00', fileMissing: false, unreadable: false,
}
const imageDoc: DocumentSummary = { ...pdfDoc, id: 8, title: 'Photo', mimeType: 'image/png' }

function problem(status: number, body: object = {}) {
  return { response: { status, data: new Blob([JSON.stringify(body)]) } }
}

function fakePdf(numPages = 3) {
  const destroy = vi.fn().mockResolvedValue(undefined)
  const page = {
    getViewport: () => ({ width: 100, height: 100 }),
    render: () => ({ promise: Promise.resolve(), cancel: vi.fn() }),
  }
  return { numPages, getPage: vi.fn().mockResolvedValue(page), loadingTask: { destroy }, destroy }
}

async function enterCode(code = '123456') {
  await userEvent.type(await screen.findByLabelText(/authenticator code/i), code)
}

describe('DocumentAccessDialog', () => {
  beforeEach(() => {
    vi.clearAllMocks()
    let n = 0
    URL.createObjectURL = vi.fn(() => `blob:t/${++n}`)
    URL.revokeObjectURL = vi.fn()
  })

  it('asks for a code and opens an image in the viewer through a blob URL', async () => {
    vi.mocked(fetchDocumentContent).mockResolvedValue(new Blob(['png'], { type: 'image/png' }))
    render(<DocumentAccessDialog doc={imageDoc} mode="view"><button>Open</button></DocumentAccessDialog>)

    await userEvent.click(screen.getByRole('button', { name: 'Open' }))
    expect(screen.getByText('Each code works only once.')).toBeInTheDocument()
    await enterCode()
    await userEvent.click(screen.getByRole('button', { name: 'Open', hidden: false }))

    const img = await screen.findByRole('img', { name: 'Photo' })
    expect(img).toHaveAttribute('src', 'blob:t/1')
    expect(fetchDocumentContent).toHaveBeenCalledWith(8, '123456')
  })

  it('renders a PDF page by page with navigation and zoom, and destroys it on close', async () => {
    const pdf = fakePdf(3)
    vi.mocked(openPdf).mockResolvedValue(pdf as never)
    vi.mocked(fetchDocumentContent).mockResolvedValue(new Blob(['%PDF'], { type: 'application/pdf' }))
    render(<DocumentAccessDialog doc={pdfDoc} mode="view"><button>Launch</button></DocumentAccessDialog>)

    await userEvent.click(screen.getByRole('button', { name: 'Launch' }))
    await enterCode()
    await userEvent.click(screen.getByRole('button', { name: 'Open' }))

    expect(await screen.findByText('Page 1 of 3')).toBeInTheDocument()
    await waitFor(() => expect(pdf.getPage).toHaveBeenCalledWith(1))
    await userEvent.click(screen.getByRole('button', { name: 'Next page' }))
    expect(await screen.findByText('Page 2 of 3')).toBeInTheDocument()
    await userEvent.click(screen.getByRole('button', { name: 'Zoom in' }))
    expect(screen.getByText('125%')).toBeInTheDocument()

    await userEvent.click(screen.getAllByRole('button', { name: 'Close' })[0])
    await waitFor(() => expect(pdf.loadingTask.destroy).toHaveBeenCalled())
  })

  it('drops the decrypted bytes (revokes the blob URL) when the viewer is unmounted, as a lock does', async () => {
    vi.mocked(fetchDocumentContent).mockResolvedValue(new Blob(['png'], { type: 'image/png' }))
    const { unmount } = render(<DocumentAccessDialog doc={imageDoc} mode="view"><button>Launch</button></DocumentAccessDialog>)
    await userEvent.click(screen.getByRole('button', { name: 'Launch' }))
    await enterCode()
    await userEvent.click(screen.getByRole('button', { name: 'Open' }))
    await screen.findByRole('img', { name: 'Photo' })

    unmount()

    expect(URL.revokeObjectURL).toHaveBeenCalledWith('blob:t/1')
  })

  it.each([
    [401, {}, 'Invalid code'],
    [401, { code: 'CODE_ALREADY_USED' }, 'This code was already used. Wait for the next one.'],
    [429, {}, 'Too many wrong codes. Try again in a few minutes.'],
    [409, { code: 'DOCUMENT_FILE_MISSING' }, 'The encrypted file for this document is missing. Restore it from a backup.'],
    [409, { code: 'DOCUMENT_FILE_CORRUPT' }, "This document's file is damaged and cannot be decrypted. Restore it from a backup."],
  ])('shows the message for a %i %j failure and keeps the code box', async (status, body, message) => {
    vi.mocked(fetchDocumentContent).mockRejectedValue(problem(status, body))
    render(<DocumentAccessDialog doc={pdfDoc} mode="view"><button>Launch</button></DocumentAccessDialog>)

    await userEvent.click(screen.getByRole('button', { name: 'Launch' }))
    await enterCode('000000')
    await userEvent.click(screen.getByRole('button', { name: 'Open' }))

    expect(await screen.findByText(message)).toBeInTheDocument()
    expect(screen.getByLabelText(/authenticator code/i)).toBeInTheDocument()
  })

  it('download asks for its own, fresh code and says so', async () => {
    const blob = new Blob(['%PDF'], { type: 'application/pdf' })
    vi.mocked(fetchDocumentDownload).mockResolvedValue(blob)
    render(<DocumentAccessDialog doc={pdfDoc} mode="download"><button>Get</button></DocumentAccessDialog>)

    await userEvent.click(screen.getByRole('button', { name: 'Get' }))
    expect(screen.getByText(/use the next code from your authenticator/i)).toBeInTheDocument()
    await enterCode('654321')
    await userEvent.click(screen.getByRole('button', { name: 'Download' }))

    await waitFor(() => expect(saveBlob).toHaveBeenCalledWith(blob, 'Passport.pdf'))
    expect(fetchDocumentDownload).toHaveBeenCalledWith(7, '654321')
    expect(fetchDocumentContent).not.toHaveBeenCalled()
    await waitFor(() => expect(screen.queryByRole('dialog')).not.toBeInTheDocument())
  })

  it('does not save anything when the download code is rejected', async () => {
    vi.mocked(fetchDocumentDownload).mockRejectedValue(problem(401, { code: 'CODE_ALREADY_USED' }))
    render(<DocumentAccessDialog doc={pdfDoc} mode="download"><button>Get</button></DocumentAccessDialog>)

    await userEvent.click(screen.getByRole('button', { name: 'Get' }))
    await enterCode()
    await userEvent.click(screen.getByRole('button', { name: 'Download' }))

    expect(await screen.findByText('This code was already used. Wait for the next one.')).toBeInTheDocument()
    expect(saveBlob).not.toHaveBeenCalled()
  })
})
