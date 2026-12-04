import { describe, it, expect, vi, beforeEach } from 'vitest'
import client from '../api/client'
import {
  documentErrorMessage,
  fetchDocumentContent,
  fetchDocumentDownload,
  uploadDocument,
} from '../api/documents'

vi.mock('../api/client', () => ({ default: { get: vi.fn(), post: vi.fn(), put: vi.fn(), delete: vi.fn() } }))

function problem(status: number, body: object) {
  return { response: { status, data: new Blob([JSON.stringify(body)], { type: 'application/problem+json' }) } }
}

describe('api/documents', () => {
  beforeEach(() => vi.clearAllMocks())

  it('uploads under a generic part filename, never the real one', async () => {
    vi.mocked(client.post).mockResolvedValue({ data: { id: 1 } })
    const file = new File(['%PDF-1.7'], 'passport-scan-JANE-DOE.pdf', { type: 'application/pdf' })

    await uploadDocument(file, 'Passport')

    const [url, form] = vi.mocked(client.post).mock.calls[0] as [string, FormData]
    expect(url).toBe('/documents')
    const part = form.get('file') as File
    expect(part.name).toBe('upload')
    expect(form.get('title')).toBe('Passport')
    const serialised = [...form.entries()].map(([k, v]) => `${k}=${v instanceof File ? v.name : v}`).join('|')
    expect(serialised).not.toContain('passport-scan')
  })

  it('reports upload progress as a fraction', async () => {
    const onProgress = vi.fn()
    vi.mocked(client.post).mockImplementation(async (_url, _body, config) => {
      ;(config as { onUploadProgress: (e: { loaded: number; total: number }) => void }).onUploadProgress({ loaded: 50, total: 200 })
      return { data: { id: 1 } }
    })

    await uploadDocument(new File(['x'], 'a.png'), 'A', onProgress)

    expect(onProgress).toHaveBeenCalledWith(0.25)
  })

  it('asks for blobs and sends the code in the body for content and download', async () => {
    vi.mocked(client.post).mockResolvedValue({ data: new Blob(['x']) })

    await fetchDocumentContent(7, '123456')
    await fetchDocumentDownload(7, '654321')

    expect(client.post).toHaveBeenNthCalledWith(1, '/documents/7/content', { otp: '123456' }, { responseType: 'blob' })
    expect(client.post).toHaveBeenNthCalledWith(2, '/documents/7/download', { otp: '654321' }, { responseType: 'blob' })
  })

  describe('documentErrorMessage', () => {
    it.each([
      [problem(401, { status: 401 }), 'Invalid code'],
      [problem(401, { status: 401, code: 'CODE_ALREADY_USED' }), 'This code was already used. Wait for the next one.'],
      [problem(429, { status: 429 }), 'Too many wrong codes. Try again in a few minutes.'],
      [problem(409, { code: 'DOCUMENT_FILE_MISSING' }), 'The encrypted file for this document is missing. Restore it from a backup.'],
      [problem(409, { code: 'DOCUMENT_FILE_CORRUPT' }), "This document's file is damaged and cannot be decrypted. Restore it from a backup."],
      [problem(409, { code: 'NO_BACKUP_DESTINATION' }), 'No backup folder is set. Choose one in Settings, then back up again.'],
      [problem(409, { code: 'NOT_IN_BACKUP' }), 'No copy of this document was found in your backups.'],
      [problem(409, { code: 'BACKUP_COPY_CORRUPT' }), 'The backup copy of this document is damaged and cannot be used.'],
      [problem(413, {}), 'That file is too large. The limit is 50 MB.'],
      [problem(415, {}), 'That file type is not supported. Use a PDF, PNG, JPEG, GIF or WebP file.'],
      [problem(404, {}), 'This document no longer exists.'],
      [problem(400, { detail: 'Title is required' }), 'Title is required'],
      [{ response: { status: 401, data: { code: 'CODE_ALREADY_USED' } } }, 'This code was already used. Wait for the next one.'],
      [{ response: { status: 500, data: new Blob(['not json']) } }, 'Something went wrong. Try again.'],
      [new Error('network'), 'Could not reach Kavach. Try again.'],
    ])('maps %# to a clear message', async (err, message) => {
      expect(await documentErrorMessage(err)).toBe(message)
    })
  })
})
