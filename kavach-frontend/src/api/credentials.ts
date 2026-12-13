import client from './client'
import type { BreachResult, CredentialHealth, CredentialSummary, ImportResult, RevealResponse, VaultExport } from './types'

interface CreateCredentialBody {
  purpose: string
  username?: string
  password: string
  url?: string
  notes?: string
  tags?: string[]
}

interface UpdateCredentialBody {
  username?: string
  password?: string
  url?: string
  notes?: string
  tags?: string[]
}

export const listCredentials = () =>
  client.get<CredentialSummary[]>('/credentials').then((r) => r.data)

export const createCredential = (body: CreateCredentialBody) =>
  client.post<CredentialSummary>('/credentials', body).then((r) => r.data)

export const updateCredential = (id: number, body: UpdateCredentialBody) =>
  client.put<CredentialSummary>(`/credentials/${id}`, body).then((r) => r.data)

export const deleteCredential = (id: number) => client.delete(`/credentials/${id}`)

export const revealPassword = (id: number, code: string) =>
  client.post<RevealResponse>(`/credentials/${id}/reveal`, { otp: code }).then((r) => r.data)

export const getHealthReport = () =>
  client.get<CredentialHealth[]>('/credentials/health').then((r) => r.data)

/** Needs an authenticator code; the file opens in any vault with this password. */
export const exportVault = (password: string, code: string) =>
  client.post<VaultExport>('/credentials/export', { password, otp: code }).then((r) => r.data)

/** Version 2 files need the export password; version 1 files are sent as they are. */
export const importVault = (payload: VaultExport, password?: string) =>
  client
    .post<ImportResult>('/credentials/import', password ? { ...payload, password } : payload)
    .then((r) => r.data)

export const importCsv = (file: File) => {
  const form = new FormData()
  form.append('file', file)
  return client.post<ImportResult>('/credentials/import-csv', form).then((r) => r.data)
}

export const createNote = (body: { title: string; body: string; tags?: string[] }) =>
  client.post<CredentialSummary>('/credentials/notes', body).then((r) => r.data)

export const toggleFavourite = (id: number) =>
  client.put<CredentialSummary>(`/credentials/${id}/favourite`).then((r) => r.data)

export const checkBreaches = () =>
  client.get<BreachResult[]>('/credentials/breach-check').then((r) => r.data)
