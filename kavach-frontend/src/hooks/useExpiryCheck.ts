import { useQuery } from '@tanstack/react-query'
import { listCredentials } from '../api/credentials'
import type { CredentialSummary } from '../api/types'
import { daysSince, passwordAgeDate } from '../lib/attention'
import { useVaultStatus } from '../lib/rememberedUser'

export const EXPIRY_DAYS_KEY = 'kavach_expiry_days'
export const EXPIRY_WARNING_KEY = 'kavach_expiry_warning_days'
export const DEFAULT_EXPIRY_DAYS = 90
export const DEFAULT_WARNING_DAYS = 14

// The reminder settings are kept per VAULT (`<key>:<vaultId>`): localStorage is per origin and
// several vaults can be served from one (see lib/rememberedUser.ts). The pre-profiles unkeyed
// key is the fallback until a vault saves its own value, so existing settings carry over.
// Without a vaultId (status not loaded) the unkeyed key is used as before.
function expiryKey(base: string, vaultId: string | undefined): string {
  return vaultId ? `${base}:${vaultId}` : base
}

function readSetting(base: string, vaultId: string | undefined, fallback: number): number {
  const value = localStorage.getItem(expiryKey(base, vaultId)) ?? localStorage.getItem(base)
  return parseInt(value ?? String(fallback))
}

export function getExpiryDays(vaultId?: string): number {
  return readSetting(EXPIRY_DAYS_KEY, vaultId, DEFAULT_EXPIRY_DAYS)
}

export function getWarningDays(vaultId?: string): number {
  return readSetting(EXPIRY_WARNING_KEY, vaultId, DEFAULT_WARNING_DAYS)
}

export function saveExpirySettings(vaultId: string | undefined, expiryDays: number, warningDays: number): void {
  localStorage.setItem(expiryKey(EXPIRY_DAYS_KEY, vaultId), String(expiryDays))
  localStorage.setItem(expiryKey(EXPIRY_WARNING_KEY, vaultId), String(warningDays))
}

export interface ExpiryCheckResult {
  expired: CredentialSummary[]
  expiringSoon: CredentialSummary[]
  expiryDays: number
  warningDays: number
}

export function useExpiryCheck(): ExpiryCheckResult {
  const { data: vaultStatus } = useVaultStatus()
  const expiryDays = getExpiryDays(vaultStatus?.vaultId)
  const warningDays = getWarningDays(vaultStatus?.vaultId)

  const { data: credentials = [] } = useQuery({
    queryKey: ['credentials'],
    queryFn: listCredentials,
  })

  const passwords = credentials.filter((c) => c.credentialType !== 'NOTE')

  const expired = passwords.filter((c) => daysSince(passwordAgeDate(c)) >= expiryDays)
  const expiringSoon = passwords.filter((c) => {
    const days = daysSince(passwordAgeDate(c))
    return days >= expiryDays - warningDays && days < expiryDays
  })

  return { expired, expiringSoon, expiryDays, warningDays }
}
