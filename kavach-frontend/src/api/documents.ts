import type { AxiosProgressEvent } from 'axios'
import client from './client'
import type { DocumentSummary } from './types'
import { INVALID_CODE_MESSAGE, otpErrorMessage } from '../lib/otpErrors'

export const MAX_DOCUMENT_BYTES = 50 * 1024 * 1024

export const listDocuments = () =>
  client.get<DocumentSummary[]>('/documents').then((r) => r.data)

/**
 * The original filename never leaves the browser: the file goes up under a generic part
 * filename and the title (which the user chose) is its own field.
 */
export const uploadDocument = (
  file: File,
  title: string,
  onProgress?: (fraction: number) => void,
) => {
  const form = new FormData()
  form.append('file', file, 'upload')
  form.append('title', title)
  return client
    .post<DocumentSummary>('/documents', form, {
      onUploadProgress: (e: AxiosProgressEvent) => {
        if (onProgress && e.total) onProgress(Math.min(1, e.loaded / e.total))
      },
    })
    .then((r) => r.data)
}

export const renameDocument = (id: number, title: string) =>
  client.put<DocumentSummary>(`/documents/${id}`, { title }).then((r) => r.data)

export const deleteDocument = (id: number) => client.delete(`/documents/${id}`)

export const restoreDocument = (id: number) => client.post(`/documents/${id}/restore`)

/** Decrypted bytes for viewing. Needs a fresh authenticator code. */
export const fetchDocumentContent = (id: number, code: string) =>
  client.post<Blob>(`/documents/${id}/content`, { otp: code }, { responseType: 'blob' }).then((r) => r.data)

/** Decrypted bytes for saving to disk. Needs its own fresh authenticator code. */
export const fetchDocumentDownload = (id: number, code: string) =>
  client.post<Blob>(`/documents/${id}/download`, { otp: code }, { responseType: 'blob' }).then((r) => r.data)

const CODE_MESSAGES: Record<string, string> = {
  DOCUMENT_FILE_MISSING: 'The encrypted file for this document is missing. Restore it from a backup.',
  DOCUMENT_FILE_CORRUPT: 'This document\'s file is damaged and cannot be decrypted. Restore it from a backup.',
  NO_BACKUP_DESTINATION: 'No backup folder is set. Choose one in Settings, then back up again.',
  NOT_IN_BACKUP: 'No copy of this document was found in your backups.',
  BACKUP_COPY_CORRUPT: 'The backup copy of this document is damaged and cannot be used.',
}

interface ProblemBody {
  detail?: string
  code?: string
}

// With responseType 'blob' an error body arrives as a Blob, so it has to be read as text.
async function problemBody(data: unknown): Promise<ProblemBody> {
  try {
    if (data instanceof Blob) return JSON.parse(await data.text()) as ProblemBody
    if (data && typeof data === 'object') return data as ProblemBody
  } catch {
    // not JSON: fall through to the generic message
  }
  return {}
}

/** A user-facing message for a failed documents call (code entry, upload, restore...). */
export async function documentErrorMessage(err: unknown): Promise<string> {
  const response = (err as { response?: { status?: number; data?: unknown } } | null)?.response
  if (!response) return 'Could not reach Kavach. Try again.'
  const { status, data } = response
  const body = await problemBody(data)

  const otp = otpErrorMessage(status, body.code)
  if (otp) return otp
  if (status === 401) return INVALID_CODE_MESSAGE
  if (body.code && CODE_MESSAGES[body.code]) return CODE_MESSAGES[body.code]
  if (status === 413) return 'That file is too large. The limit is 50 MB.'
  if (status === 415) return 'That file type is not supported. Use a PDF, PNG, JPEG, GIF or WebP file.'
  if (status === 404) return 'This document no longer exists.'
  return body.detail ?? 'Something went wrong. Try again.'
}
