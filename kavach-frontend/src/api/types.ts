export interface VaultStatus {
  initialized: boolean
  /** Non-secret per-vault id (absent before setup); keys the remembered username. */
  vaultId?: string
  /** Profile name; null when Kavach runs without profiles (explicit data dir). */
  profile?: string | null
}

export interface CredentialSummary {
  id: number
  purpose: string
  username?: string
  url?: string | null
  notes?: string | null
  tags?: string[]
  credentialType?: 'PASSWORD' | 'NOTE'
  favourite?: boolean
  createdAt: string
  updatedAt: string
  passwordChangedAt?: string | null
}

export interface RevealResponse {
  password: string
}

export interface AuditLogEntry {
  id: number
  action: string
  purpose: string | null
  timestamp: string
  ipAddress: string | null
}

export interface Page<T> {
  content: T[]
  totalElements: number
  totalPages: number
  number: number
}

export interface ProblemDetail {
  status: number
  title: string
  detail: string
}

export interface CredentialHealth {
  id: number
  purpose: string
  strengthScore: 0 | 1 | 2 | 3 | 4
  strengthLabel: string
  duplicate: boolean
  updatedAt: string
  passwordChangedAt?: string | null
}

/** An export file. Version 2 carries its own key setup; version 1 (older Kavach) is just version + data. */
export interface VaultExport {
  version: number
  kdf?: string
  iterations?: number
  salt?: string
  data: string
}

export interface ImportResult {
  imported: number
  skipped: number
}

export interface BreachResult {
  id: number
  purpose: string
  breached: boolean
  count: number
}

export type BadgeVariant = 'default' | 'success' | 'warning' | 'danger'

export interface TotpSetupData {
  secret: string
  qrCodeUri: string
}

export interface DocumentSummary {
  id: number
  title: string
  mimeType: string
  sizeBytes: number
  createdAt: string
  updatedAt: string
  /** The row exists but its encrypted file is gone from disk (restore from a backup). */
  fileMissing: boolean
  /** The row's key or title cannot be decrypted; the title is a placeholder. */
  unreadable: boolean
}
